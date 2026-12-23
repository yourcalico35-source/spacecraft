package com.spacecraft.content.blockentity.power;

import com.spacecraft.content.block.power.FuelReactorBlock;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.blockentity.SEContainerBlockEntity;
import com.spacecraft.content.blockentity.VisualStateSync;
import com.spacecraft.content.menu.ReactorMenu;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.grid.power.PowerProducer;
import com.spacecraft.grid.power.ReactorFuel;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
 * Réacteur (P6B_DESIGN §5.1) : producteur à carburant, sollicité après le solaire (et avec les moteurs à hydrogène). Il
 * brûle l'énergie de ses lingots d'uranium ({@link BlockDefinitions#URANIUM_INGOT_MWH} chacun) en proportion de la
 * puissance réellement tirée par le réseau ; le surplus du réseau recharge les batteries. Sa sortie disponible est bornée
 * par le combustible restant : sans uranium, il ne produit rien.
 *
 * <p>Uranium seulement, déposé à la main, par entonnoir, poussé par le réseau (produit d'une raffinerie) ou tiré des
 * cargos par le réacteur lui-même tous les {@link BlockDefinitions#CONVEYOR_INTERVAL} ticks ; ni le réseau ni un entonnoir n'en
 * reprennent rien (pas de boucle d'alimentation, pas de vidage par-dessous). Sauvegardés : l'énergie restante du lingot entamé et la marche. Cassé, il répand ses
 * lingots ; le lingot entamé est perdu, comme la charge d'un réservoir. Fonctionne à bord sans changement.
 *
 * <p><b>En marche</b> (état visible {@link ReactorBlock#ACTIVE} : cœur allumé) = {@link #ready} : en service (fonctionnel au-delà
 * du seuil critique et activé) et alimenté (uranium dans l'inventaire ou lingot entamé). Ce n'est pas « produit en ce moment » : un
 * réacteur prêt reste allumé sans consommateur (sa production suit la demande, sans faire clignoter le cœur), et s'éteint quand on
 * le coupe, quand il passe sous son seuil critique ou quand l'uranium est épuisé. Recopie sur les cases visuelles du bloc par
 * {@link VisualStateSync#writeCells} : au tick suivant un changement d'inventaire, de marche ou de combustible imposé, sinon toutes les
 * 10 ticks (seuil critique ; le battement rattrape aussi une case d'un chunk voisin pas encore chargé).
 */
public class ReactorBlockEntity extends SEContainerBlockEntity implements PowerProducer, ConveyorEndpoint, WorldlyContainer {
	private static final String FUEL_KEY = "fuel";
	/** Battement de la recopie de l'état visible (changements non signalés : seuil critique, lingot entamé épuisé). */
	private static final int VISUAL_UPDATE_INTERVAL = 10;
	/** Tirage depuis les convoyeurs : au plus une pile partielle par passage. */
	private static final int PULL_MAX = 16;

	private final ReactorFuel fuel = new ReactorFuel();
	private double lastOutput;
	private long lastOutputTick = Long.MIN_VALUE;
	private int conveyorCooldown;
	/** Recopie de l'état visible {@code active}. */
	private final VisualStateSync visual = new VisualStateSync(VISUAL_UPDATE_INTERVAL);

	private final ContainerData data = new ContainerData() {
		@Override
		public int get(int index) {
			return switch (index) {
				case ReactorMenu.DATA_FUEL -> (int) Math.round(fuel.fuelMWh() / BlockDefinitions.URANIUM_INGOT_MWH * 1000.0);
				case ReactorMenu.DATA_OUTPUT -> ReactorMenu.encodeKilowatts(output());
				case ReactorMenu.DATA_MAX_OUTPUT -> ReactorMenu.encodeKilowatts(definition().maxOutputMW());
				case ReactorMenu.DATA_ENABLED -> isEnabled() ? 1 : 0;
				case ReactorMenu.DATA_STATUS -> status().ordinal();
				default -> 0;
			};
		}

		@Override
		public void set(int index, int value) {
		}

		@Override
		public int getCount() {
			return ReactorMenu.DATA_COUNT;
		}
	};

	public ReactorBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.REACTOR, pos, state, definitionOf(state).slots());
		this.conveyorCooldown = Math.floorMod(pos.hashCode(), BlockDefinitions.CONVEYOR_INTERVAL) + 1;
	}

	private static BlockDefinitions.ReactorDefinition definitionOf(BlockState state) {
		return state.getBlock() instanceof FuelReactorBlock reactor ? reactor.definition() : BlockDefinitions.SMALL_REACTOR;
	}

	public BlockDefinitions.ReactorDefinition definition() {
		return definitionOf(getBlockState());
	}

	public static boolean isUranium(ItemStack stack) {
		return stack.is(ModItems.refined(OreType.URANIUM));
	}

	// --- Énergie --------------------------------------------------------------------------------------

	@Override
	public PowerSource source() {
		return PowerSource.FUEL;
	}

	/** Sortie maximale bornée par le combustible ; nulle à l'arrêt ou sous le seuil critique (P4). */
	@Override
	public double availableOutput() {
		if (!isWorking()) {
			return 0.0;
		}
		return fuel.available(definition().maxOutputMW(), ingots(), PowerNetwork.TICK_HOURS);
	}

	/** Combustion de la puissance réellement tirée : le lingot entamé, puis des lingots entiers de l'inventaire. */
	@Override
	public void onOutput(double outputMW) {
		lastOutput = Math.max(0.0, outputMW);
		if (level != null) {
			lastOutputTick = level.getGameTime();
		}
		if (lastOutput > 0.0) {
			fuel.burn(lastOutput, PowerNetwork.TICK_HOURS, new ReactorFuel.IngotSupply() {
				@Override
				public int ingots() {
					return ReactorBlockEntity.this.ingots();
				}

				@Override
				public boolean takeOne() {
					for (int slot = 0; slot < getContainerSize(); slot++) {
						if (isUranium(getItem(slot))) {
							// Sans setChanged : le réseau peut être résolu dans un chunk qui ne simule pas ses blocs (revue du lot 6B,
							// BL-1) ; noté une fois plus bas, sans ticket.
							getItem(slot).shrink(1);
							visual.invalidate();
							return true;
						}
					}
					return false;
				}
			});
			markChangedWithoutTicket();
		}
	}

	/** Puissance prélevée à la dernière résolution (MW), 0 si le réacteur n'est plus résolu. */
	public double output() {
		return level != null && lastOutputTick != Long.MIN_VALUE && level.getGameTime() - lastOutputTick <= 1 ? lastOutput : 0.0;
	}

	/** Lingots d'uranium entiers dans l'inventaire. */
	public int ingots() {
		int count = 0;
		for (ItemStack stack : items) {
			if (isUranium(stack)) {
				count += stack.getCount();
			}
		}
		return count;
	}

	/** Énergie restante du lingot entamé (MWh). */
	public double fuelMWh() {
		return fuel.fuelMWh();
	}

	/** Tests et administration : énergie du lingot entamé (bornée à un lingot). */
	public void setFuelMWh(double fuelMWh) {
		fuel.setFuelMWh(fuelMWh);
		visual.invalidate();
		setChanged();
	}

	/**
	 * En marche, au sens de l'état visible (cœur allumé) : en service (fonctionnel, activé) et alimenté (uranium ou lingot entamé),
	 * qu'il y ait ou non de la demande.
	 */
	public boolean ready() {
		return isWorking() && fuelled();
	}

	/** Uranium dans l'inventaire ou lingot entamé. */
	private boolean fuelled() {
		return fuel.fuelMWh() > 0.0 || ingots() > 0;
	}

	/** Statut de l'écran, cohérent avec le cœur ({@link ReactorMenu.Status#lit} ⇔ {@link #ready}). */
	public ReactorMenu.Status status() {
		if (!isEnabled()) {
			return ReactorMenu.Status.OFF;
		}
		if (!isFunctional()) {
			return ReactorMenu.Status.OUT_OF_SERVICE;
		}
		if (!fuelled()) {
			return ReactorMenu.Status.NO_FUEL;
		}
		return output() > 0.0 ? ReactorMenu.Status.PRODUCING : ReactorMenu.Status.READY;
	}

	// --- Tick -----------------------------------------------------------------------------------------

	/** Tirage d'uranium depuis les convoyeurs, état visuel. Sous son seuil critique (P4), il ne tire rien. */
	@Override
	public void serverTick(GridContext context) {
		if (isFunctional() && --conveyorCooldown <= 0) {
			conveyorCooldown = BlockDefinitions.CONVEYOR_INTERVAL;
			ConveyorNetwork network = context.grid().conveyorNetwork(gridPos());
			if (network != null) {
				network.pull(ReactorBlockEntity::isUranium, PULL_MAX, this, this, 0, getContainerSize());
			}
		}
		updateVisual(context);
	}

	private void updateVisual(GridContext context) {
		if (!visual.takeRequest() && !visual.periodic(context.level().getGameTime())) {
			return;
		}
		VisualStateSync.writeCells(context, gridPos(), getBlockState(), ReactorBlock.ACTIVE, ready());
	}

	@Override
	protected void onEnabledChanged() {
		super.onEnabledChanged();
		visual.invalidate();
	}

	@Override
	public void setItem(int slot, ItemStack stack) {
		super.setItem(slot, stack);
		visual.invalidate();
	}

	@Override
	public ItemStack removeItem(int slot, int count) {
		ItemStack removed = super.removeItem(slot, count);
		visual.invalidate();
		return removed;
	}

	@Override
	public ItemStack removeItemNoUpdate(int slot) {
		ItemStack removed = super.removeItemNoUpdate(slot);
		visual.invalidate();
		return removed;
	}

	// --- Inventaire -----------------------------------------------------------------------------------

	@Override
	public boolean canPlaceItem(int slot, ItemStack stack) {
		return isUranium(stack);
	}

	/** Entonnoirs : toutes les faces donnent accès aux emplacements (dépôt d'uranium). */
	@Override
	public int[] getSlotsForFace(Direction direction) {
		int[] slots = new int[getContainerSize()];
		for (int i = 0; i < slots.length; i++) {
			slots[i] = i;
		}
		return slots;
	}

	@Override
	public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction direction) {
		return isUranium(stack);
	}

	/** Un entonnoir ne reprend jamais l'uranium d'un réacteur (comme le réseau : pas de boucle, pas de vidage par-dessous). */
	@Override
	public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction direction) {
		return false;
	}

	@Override
	public Container conveyorInventory() {
		return this;
	}

	/** Le réseau ne reprend pas l'uranium d'un réacteur (pas de boucle d'alimentation). */
	@Override
	public boolean canConveyorExtract(int slot) {
		return false;
	}

	@Override
	public boolean canConveyorInsert(int slot, ItemStack stack) {
		return isUranium(stack);
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new ReactorMenu(containerId, inventory, this, data, this);
	}

	// --- Sauvegarde -----------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		fuel.setFuelMWh(input.getDoubleOr(FUEL_KEY, 0.0));
		visual.invalidate();
	}

	/** {@code enabled} est écrit et relu par {@code SEBlockEntity} (même clé qu'avant le lot S). */
	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putDouble(FUEL_KEY, fuel.fuelMWh());
	}
}
