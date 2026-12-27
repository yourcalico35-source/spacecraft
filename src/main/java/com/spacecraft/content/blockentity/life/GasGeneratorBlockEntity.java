package com.spacecraft.content.blockentity.life;

import com.spacecraft.content.blockentity.SEContainerBlockEntity;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.content.menu.GasGeneratorMenu;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.content.menu.MenuValues;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasNode;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModTags;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Générateur O2/H2 (P5_DESIGN §7.4) : électrolyse de la glace en oxygène et hydrogène, à la puissance d'une raffinerie
 * ({@link BlockDefinitions#OXYGEN_HYDROGEN_GENERATOR}). Un emplacement de glace, rempli à la main, par entonnoir ou tiré
 * du réseau de convoyeurs ; la glace entre dans une réserve (en unités : compactée 9, bleue 81) quand il travaille.
 *
 * <p>À chaque tick : ses tampons se vident dans les réservoirs du réseau, puis il produit à la satisfaction électrique
 * reçue, tant qu'un des deux gaz a de la place (l'excès de l'autre est évacué, comme quand un seul réservoir est
 * branché), et pousse à nouveau. Réservoirs et tampons pleins : il s'arrête et ne demande plus d'énergie. Sans
 * énergie, rien n'est produit et la glace n'est pas consommée.
 *
 * <p>Cases à bouteilles : chaque bouteille posée se remplit de son gaz ({@link BlockDefinitions#GAS_BOTTLE_FILL_RATE}), pris au
 * réseau comme au clic, même sans énergie, tant que le générateur est en marche. Elles se posent et se reprennent à la main
 * seulement : ni entonnoir, ni convoyeur.
 *
 * <p>Ses tampons sont un nœud de gaz qui fournit sans accepter (priorité d'extraction 0) : bouteilles, combinaisons et
 * moteurs y puisent d'abord, sans double comptage.
 */
public class GasGeneratorBlockEntity extends SEContainerBlockEntity implements PowerConsumer, ConveyorEndpoint, GasNode, WorldlyContainer {
	public static final int SLOT_ICE = 0;
	public static final int SLOT_BOTTLES = 1;
	public static final int BOTTLE_SLOTS = 6;
	public static final int SLOT_COUNT = SLOT_BOTTLES + BOTTLE_SLOTS;
	/** Emplacements ouverts aux entonnoirs. */
	private static final int[] SLOTS = {SLOT_ICE};
	private static final String ICE_KEY = "ice_reserve";
	private static final String OXYGEN_KEY = "oxygen";
	private static final String HYDROGEN_KEY = "hydrogen";
	private static final double EPSILON = 1.0E-9;

	/** Satisfaction de la dernière résolution, horodatée. */
	private final SuppliedPower supplied = new SuppliedPower();
	private final ContainerData data = new GeneratorData();
	private double iceReserve;
	private double oxygen;
	private double hydrogen;
	private long lastWorkTick = Long.MIN_VALUE;
	private int conveyorCooldown;
	private Status status = Status.NO_ICE;
	/** Réservoirs du réseau permis au générateur, relevés au dernier tick (affichage). */
	private double networkOxygen;
	private double networkOxygenCapacity;
	private double networkHydrogen;
	private double networkHydrogenCapacity;

	/** État affiché par l'écran. */
	public enum Status {
		NO_ICE, NO_POWER, WORKING, FULL;

		public static Status byOrdinal(int ordinal) {
			Status[] values = values();
			return ordinal >= 0 && ordinal < values.length ? values[ordinal] : NO_ICE;
		}
	}

	public GasGeneratorBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.OXYGEN_HYDROGEN_GENERATOR, pos, state, SLOT_COUNT);
		this.conveyorCooldown = Math.floorMod(pos.hashCode(), BlockDefinitions.CONVEYOR_INTERVAL) + 1;
	}

	private static BlockDefinitions.GasGeneratorDefinition definition() {
		return BlockDefinitions.OXYGEN_HYDROGEN_GENERATOR;
	}

	// --- Tick -----------------------------------------------------------------------------------------

	/** Sous son seuil critique (P4), il ne fait rien : ni convoyeurs, ni bouteilles, ni production, ni demande d'énergie. */
	@Override
	public void serverTick(GridContext context) {
		if (!isWorking()) {
			status = Status.NO_POWER;
			return;
		}
		long now = context.level().getGameTime();
		ConveyorNetwork network = context.grid().conveyorNetwork(gridPos());
		// Réservoirs publics ou d'alliés seulement (docs/OWNERSHIP.md) : dépôt, bouteilles et quantités affichées.
		GasPool pool = network != null ? network.gasFor(this) : GasPool.empty();
		if (--conveyorCooldown <= 0) {
			conveyorCooldown = BlockDefinitions.CONVEYOR_INTERVAL;
			pullIce(network);
		}
		fillBottles(pool);
		push(pool);

		BlockDefinitions.GasGeneratorDefinition definition = definition();
		double oxygenSpace = definition.oxygenBuffer() - oxygen;
		double hydrogenSpace = definition.hydrogenBuffer() - hydrogen;
		// Glace utile ce tick : bornée par la place du gaz qui en a le plus (l'autre est évacué).
		double useful = Math.max(oxygenSpace / definition.oxygenPerIce(), hydrogenSpace / definition.hydrogenPerIce());
		boolean hasIce = iceReserve > EPSILON || ModTags.iceUnits(getItem(SLOT_ICE)) > 0;
		if (!hasIce) {
			status = Status.NO_ICE;
		} else if (useful <= EPSILON) {
			status = Status.FULL;
		} else {
			// Il veut travailler : demande d'énergie au tick suivant, production à la satisfaction reçue.
			lastWorkTick = now;
			double power = supplied.get(now);
			if (power <= EPSILON) {
				status = Status.NO_POWER;
			} else {
				status = Status.WORKING;
				produce(Math.min(power / definition.ticksPerIce(), useful));
				push(pool);
			}
		}
		recordNetwork(pool);
	}

	/** Électrolyse de {@code ice} unités de glace au plus (réserve rechargée depuis l'emplacement si besoin). */
	private void produce(double ice) {
		if (iceReserve < ice) {
			ItemStack stack = getItem(SLOT_ICE);
			int units = ModTags.iceUnits(stack);
			if (units > 0) {
				stack.shrink(1);
				setItem(SLOT_ICE, stack);
				iceReserve += units;
			}
		}
		double used = Math.min(ice, iceReserve);
		if (used <= EPSILON) {
			return;
		}
		BlockDefinitions.GasGeneratorDefinition definition = definition();
		iceReserve -= used;
		oxygen = Math.min(definition.oxygenBuffer(), oxygen + used * definition.oxygenPerIce());
		hydrogen = Math.min(definition.hydrogenBuffer(), hydrogen + used * definition.hydrogenPerIce());
		setChanged();
	}

	/** Les tampons se vident dans les réservoirs du réseau (le générateur, qui n'accepte rien, n'en reçoit pas). */
	private void push(GasPool pool) {
		if (oxygen > EPSILON) {
			oxygen -= pool.insert(GasType.OXYGEN, oxygen);
		}
		if (hydrogen > EPSILON) {
			hydrogen -= pool.insert(GasType.HYDROGEN, hydrogen);
		}
	}

	/** Bouteilles des cases, chacune à son débit : tampons d'abord, puis réservoirs ; relié à rien, ses seuls tampons. */
	private void fillBottles(GasPool pool) {
		GasPool source = null;
		for (int slot = SLOT_BOTTLES; slot < SLOT_COUNT; slot++) {
			ItemStack stack = getItem(slot);
			if (!GasBottleItem.isFillable(stack)) {
				continue;
			}
			if (source == null) {
				source = pool.isEmpty() ? new GasPool(List.of(this)) : pool;
			}
			if (GasBottleItem.fill(stack, source, BlockDefinitions.GAS_BOTTLE_FILL_RATE) > 0.0) {
				setChanged();
			}
		}
	}

	private void pullIce(@Nullable ConveyorNetwork network) {
		if (network == null) {
			return;
		}
		ItemStack current = getItem(SLOT_ICE);
		int space = current.isEmpty() ? 64 : Math.min(getMaxStackSize(current), current.getMaxStackSize()) - current.getCount();
		if (space <= 0) {
			return;
		}
		if (current.isEmpty()) {
			network.pull(stack -> ModTags.iceUnits(stack) > 0, space, this, this, SLOT_ICE, SLOT_ICE + 1);
		} else {
			network.pull(stack -> ItemStack.isSameItemSameComponents(stack, current), space, this, this, SLOT_ICE, SLOT_ICE + 1);
		}
	}

	private void recordNetwork(GasPool pool) {
		networkOxygen = pool.stored(GasType.OXYGEN);
		networkOxygenCapacity = pool.capacity(GasType.OXYGEN);
		networkHydrogen = pool.stored(GasType.HYDROGEN);
		networkHydrogenCapacity = pool.capacity(GasType.HYDROGEN);
	}

	public Status status() {
		return status;
	}

	public double iceReserve() {
		return iceReserve;
	}

	// --- Énergie --------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	/** Puissance d'une raffinerie tant qu'il veut travailler (tické au tick précédent) et qu'il est fonctionnel. */
	@Override
	public double demand() {
		return isWorking() && isProcessing() ? definition().powerMW() : 0.0;
	}

	@Override
	public double maxDemand() {
		return definition().powerMW();
	}

	public boolean isProcessing() {
		return level != null && lastWorkTick != Long.MIN_VALUE && level.getGameTime() - lastWorkTick <= 1;
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	public double satisfaction() {
		return level != null ? supplied.get(level.getGameTime()) : 0.0;
	}

	// --- Gaz ------------------------------------------------------------------------------------------

	@Override
	public double gasAmount(GasType type) {
		return type == GasType.OXYGEN ? oxygen : hydrogen;
	}

	@Override
	public double gasCapacity(GasType type) {
		return type == GasType.OXYGEN ? definition().oxygenBuffer() : definition().hydrogenBuffer();
	}

	@Override
	public boolean acceptsGas(GasType type) {
		return false;
	}

	/** Ses tampons ne servent plus sous le seuil critique (P4). */
	@Override
	public boolean providesGas(GasType type) {
		return isFunctional();
	}

	@Override
	public void setGasAmount(GasType type, double litres) {
		double clamped = Mth.clamp(litres, 0.0, gasCapacity(type));
		if (type == GasType.OXYGEN) {
			oxygen = clamped;
		} else {
			hydrogen = clamped;
		}
		setChanged();
	}

	@Override
	public int extractPriority() {
		return 0;
	}

	// --- Inventaire -----------------------------------------------------------------------------------

	@Override
	public boolean canPlaceItem(int slot, ItemStack stack) {
		return slot == SLOT_ICE ? ModTags.iceUnits(stack) > 0 : stack.getItem() instanceof GasBottleItem;
	}

	@Override
	public int[] getSlotsForFace(Direction direction) {
		return SLOTS;
	}

	@Override
	public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction direction) {
		return slot == SLOT_ICE && canPlaceItem(slot, stack);
	}

	@Override
	public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction direction) {
		return false;
	}

	@Override
	public Container conveyorInventory() {
		return this;
	}

	/** Le réseau ne reprend pas la glace d'un générateur, ni n'y dépose rien (il tire lui-même). */
	@Override
	public boolean canConveyorExtract(int slot) {
		return false;
	}

	@Override
	public boolean canConveyorInsert(int slot, ItemStack stack) {
		return false;
	}

	@Override
	public boolean takesDeposits() {
		return false;
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new GasGeneratorMenu(containerId, inventory, this, data, this);
	}

	// --- Sauvegarde -----------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		iceReserve = Math.max(0.0, input.getDoubleOr(ICE_KEY, 0.0));
		oxygen = Mth.clamp(input.getDoubleOr(OXYGEN_KEY, 0.0), 0.0, definition().oxygenBuffer());
		hydrogen = Mth.clamp(input.getDoubleOr(HYDROGEN_KEY, 0.0), 0.0, definition().hydrogenBuffer());
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putDouble(ICE_KEY, iceReserve);
		output.putDouble(OXYGEN_KEY, oxygen);
		output.putDouble(HYDROGEN_KEY, hydrogen);
	}

	/** Valeurs synchronisées vers l'écran, voir {@link GasGeneratorMenu}. */
	private final class GeneratorData implements ContainerData {
		@Override
		public int get(int index) {
			return switch (index) {
				case GasGeneratorMenu.DATA_ICE -> (int) Math.round(Math.min(iceReserve, 300.0) * 100.0);
				case GasGeneratorMenu.DATA_OXYGEN -> (int) Math.round(oxygen);
				case GasGeneratorMenu.DATA_HYDROGEN -> (int) Math.round(hydrogen);
				case GasGeneratorMenu.DATA_SATISFACTION -> (int) Math.round(satisfaction() * 1000.0);
				case GasGeneratorMenu.DATA_DEMAND -> MachineMenu.encodePower(demand());
				case GasGeneratorMenu.DATA_STATUS -> status.ordinal();
				case GasGeneratorMenu.DATA_NETWORK -> MenuValues.high(MenuValues.clamp(networkOxygen));
				case GasGeneratorMenu.DATA_NETWORK + 1 -> MenuValues.low(MenuValues.clamp(networkOxygen));
				case GasGeneratorMenu.DATA_NETWORK + 2 -> MenuValues.high(MenuValues.clamp(networkOxygenCapacity));
				case GasGeneratorMenu.DATA_NETWORK + 3 -> MenuValues.low(MenuValues.clamp(networkOxygenCapacity));
				case GasGeneratorMenu.DATA_NETWORK + 4 -> MenuValues.high(MenuValues.clamp(networkHydrogen));
				case GasGeneratorMenu.DATA_NETWORK + 5 -> MenuValues.low(MenuValues.clamp(networkHydrogen));
				case GasGeneratorMenu.DATA_NETWORK + 6 -> MenuValues.high(MenuValues.clamp(networkHydrogenCapacity));
				case GasGeneratorMenu.DATA_NETWORK + 7 -> MenuValues.low(MenuValues.clamp(networkHydrogenCapacity));
				default -> 0;
			};
		}

		@Override
		public void set(int index, int value) {
		}

		@Override
		public int getCount() {
			return GasGeneratorMenu.DATA_COUNT;
		}
	}
}
