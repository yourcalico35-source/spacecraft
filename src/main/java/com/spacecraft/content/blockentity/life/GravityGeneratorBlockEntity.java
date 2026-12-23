package com.spacecraft.content.blockentity.life;

import com.spacecraft.content.block.life.GravityGeneratorBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.GravityGeneratorMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipGravityFields;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.gravity.ArtificialGravity;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import com.spacecraft.space.gravity.GravityFieldSpec;
import net.fabricmc.fabric.api.menu.v1.ExtendedMenuProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Générateur de gravité artificielle (P6B_DESIGN §6) : consommateur de priorité {@link PowerPriority#UTILITY} dont la
 * demande suit la taille et l'intensité du champ ({@link ArtificialGravity#powerMW}). Le champ est <em>actif</em> si le
 * générateur est en marche, fonctionnel (P4) et pleinement alimenté au dernier bilan (satisfaction ≥ 0,99) : binaire,
 * pas de champ partiel en pénurie, ce qui garde la parité entre client et serveur.
 *
 * <p>Dans le monde, son champ s'inscrit dans l'index du niveau ({@link ArtificialGravityIndex}, client et serveur) et agit
 * sur les entités par sa seule composante verticale (mixin M3), jamais vers le haut (intensité ramenée dans [0, 1], y
 * compris pour un générateur réglé à bord puis désassemblé) ; le client reçoit la spécification par la donnée de mise à
 * jour de la block entity. À bord, il s'inscrit dans les champs du vaisseau, en repère local, et agit sur tout ce que contient sa boîte
 * (joueurs, créatures, objets, projectiles), à bord ou non, dans la direction du bas du générateur ; au plus
 * {@link ShipGravityFields#MAX_FIELDS} champs actifs par vaisseau, les générateurs au-delà restent inactifs, sans demande d'énergie
 * ({@link Status#TOO_MANY_FIELDS}). Jamais sur les vaisseaux eux-mêmes.
 */
public class GravityGeneratorBlockEntity extends SEBlockEntity implements PowerConsumer, ExtendedMenuProvider<GravityGeneratorMenu.Target> {
	private static final String HX = "hx";
	private static final String HY = "hy";
	private static final String HZ = "hz";
	private static final String STRENGTH = "strength";
	/** Donnée de mise à jour seulement (dérivée, jamais sauvegardée) : champ actif. */
	private static final String ACTIVE = "active";
	/** Pas de réglage de l'intensité (g). */
	public static final float STRENGTH_STEP = 0.05F;

	private int hx = BlockDefinitions.GRAVITY_DEFAULT_HALF_X;
	private int hy = BlockDefinitions.GRAVITY_DEFAULT_HALF_Y;
	private int hz = BlockDefinitions.GRAVITY_DEFAULT_HALF_Z;
	private float strength = 1.0F;
	/** Côté client : état actif reçu ; côté serveur : état publié au dernier tick. */
	private boolean active;
	/** Serveur, à bord : le plafond de champs actifs du vaisseau est atteint, ce générateur reste inactif. */
	private boolean capped;
	private final SuppliedPower supplied = new SuppliedPower();
	/** Champ publié (index du niveau ou champs du vaisseau), null s'il n'y en a pas. */
	private @Nullable GravityFieldSpec published;
	private @Nullable ShipEntity publishedShip;

	/**
	 * État affiché par l'écran. {@code NO_EFFECT_OUTSIDE_SHIP} : couché ou retourné dans le monde, où seule la gravité vers le bas agit.
	 * {@code CANCELLED} : gravité naturelle de 0,5 g ou plus, le champ est nul ; {@code ATTENUATED} : en dessous, il est seulement affaibli.
	 */
	public enum Status {
		ACTIVE, OFF, UNPOWERED, ATTENUATED, NO_EFFECT_OUTSIDE_SHIP, NOT_FUNCTIONAL, TOO_MANY_FIELDS, CANCELLED;

		public static Status byOrdinal(int ordinal) {
			Status[] values = values();
			return ordinal >= 0 && ordinal < values.length ? values[ordinal] : OFF;
		}
	}

	private final ContainerData data = new ContainerData() {
		@Override
		public int get(int index) {
			return switch (index) {
				case GravityGeneratorMenu.DATA_HX -> hx;
				case GravityGeneratorMenu.DATA_HY -> hy;
				case GravityGeneratorMenu.DATA_HZ -> hz;
				case GravityGeneratorMenu.DATA_STRENGTH -> Math.round(strength * 100.0F);
				case GravityGeneratorMenu.DATA_DEMAND -> (int) Math.round(demandWhenOn() * 10000.0);
				case GravityGeneratorMenu.DATA_STATUS -> status().ordinal();
				case GravityGeneratorMenu.DATA_ON_SHIP -> isHosted() ? 1 : 0;
				default -> 0;
			};
		}

		@Override
		public void set(int index, int value) {
		}

		@Override
		public int getCount() {
			return GravityGeneratorMenu.DATA_COUNT;
		}
	};

	public GravityGeneratorBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.GRAVITY_GENERATOR, pos, state);
	}

	// --- Énergie --------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() && !capped ? demandWhenOn() : 0.0;
	}

	@Override
	public double maxDemand() {
		return demandWhenOn();
	}

	/** Puissance du champ réglé, en marche (MW). */
	public double demandWhenOn() {
		return ArtificialGravity.powerMW(hx, hy, hz, effectiveStrength());
	}

	/** Intensité appliquée : réglée à bord ([−1, 1]) ; dans le monde, jamais vers le haut ([0, 1]). */
	private float effectiveStrength() {
		return isHosted() ? strength : Math.max(0.0F, strength);
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			// Une classe sans demande reçoit 1 : seule compte la satisfaction d'une vraie demande.
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	// --- Champ ----------------------------------------------------------------------------------------

	/** Spécification courante du champ (repère de la grille). */
	public GravityFieldSpec spec() {
		return new GravityFieldSpec(gridPos(), GravityGeneratorBlock.down(getBlockState()), hx, hy, hz, effectiveStrength(), active);
	}

	@Override
	public void serverTick(GridContext context) {
		ShipEntity ship = context.ship().orElse(null) instanceof ShipEntity hosted ? hosted : null;
		if (ship == null && strength < 0.0F) {
			// Réglé à bord vers le haut, puis désassemblé : dans le monde, un champ ne pousse jamais vers le haut.
			strength = 0.0F;
			setChanged();
		}
		boolean wanted = isWorking();
		capped = wanted && ship != null && !ship.gravityFields().admitsActive(gridPos());
		active = wanted && !capped && supplied.get(context.level().getGameTime()) >= 0.99;
		GravityFieldSpec spec = spec();
		if (spec.equals(published)) {
			return;
		}
		published = spec;
		if (ship != null) {
			publishedShip = ship;
			ship.gravityFields().put(gridPos(), spec);
		} else {
			ArtificialGravityIndex.put(context.level(), gridPos(), spec);
			context.syncBlockEntity(gridPos());
		}
	}

	/** Dans le monde (pas à bord) : le champ entre dans l'index du niveau (client : dès la donnée de mise à jour). */
	@Override
	public void clearRemoved() {
		super.clearRemoved();
		if (level != null && level.isClientSide() && !isHosted()) {
			ArtificialGravityIndex.put(level, worldPosition, spec());
		}
	}

	/** Bloc retiré, déchargé ou vaisseau déchargé : son champ disparaît. */
	@Override
	public void setRemoved() {
		super.setRemoved();
		if (level == null) {
			return;
		}
		if (isHosted() || publishedShip != null) {
			if (publishedShip != null) {
				publishedShip.gravityFields().remove(gridPos());
			}
		} else {
			ArtificialGravityIndex.remove(level, worldPosition);
		}
		published = null;
	}

	/** État pour l'écran (et la raison d'un champ sans effet). */
	public Status status() {
		if (!isFunctional()) {
			return Status.NOT_FUNCTIONAL;
		}
		if (!isEnabled()) {
			return Status.OFF;
		}
		if (capped) {
			return Status.TOO_MANY_FIELDS;
		}
		if (!active) {
			return Status.UNPOWERED;
		}
		double attenuation = level != null ? ArtificialGravity.attenuation(naturalFactor()) : 1.0;
		if (attenuation == 0.0) {
			return Status.CANCELLED;
		}
		if (!isHosted() && GravityGeneratorBlock.down(getBlockState()) != Direction.DOWN) {
			return Status.NO_EFFECT_OUTSIDE_SHIP;
		}
		return attenuation < 1.0 ? Status.ATTENUATED : Status.ACTIVE;
	}

	private double naturalFactor() {
		if (publishedShip != null) {
			return EntityGravity.factor(publishedShip.level().dimension(), publishedShip.getY());
		}
		return EntityGravity.factor(level.dimension(), worldPosition.getY() + 0.5);
	}

	// --- Réglages (menu) ------------------------------------------------------------------------------

	/**
	 * Bouton du menu : 0 marche/arrêt ; 1 à 6 demi-côtés x, y, z ± 1 (bornés à [1, 32]) ; 7 et 8 intensité ± 0,05 (monde
	 * [0, 1] : un champ du monde ne pousse jamais vers le haut ; à bord [−1, 1]). Faux pour un identifiant inconnu.
	 */
	public boolean applyButton(int button) {
		int max = BlockDefinitions.GRAVITY_GENERATOR.maxHalfExtent();
		switch (button) {
			case GravityGeneratorMenu.BUTTON_TOGGLE -> setEnabled(!isEnabled());
			case 1 -> hx = Mth.clamp(hx - 1, 1, max);
			case 2 -> hx = Mth.clamp(hx + 1, 1, max);
			case 3 -> hy = Mth.clamp(hy - 1, 1, max);
			case 4 -> hy = Mth.clamp(hy + 1, 1, max);
			case 5 -> hz = Mth.clamp(hz - 1, 1, max);
			case 6 -> hz = Mth.clamp(hz + 1, 1, max);
			case 7, 8 -> {
				float min = isHosted() ? -1.0F : 0.0F;
				float step = button == 7 ? -STRENGTH_STEP : STRENGTH_STEP;
				strength = Mth.clamp(Math.round((strength + step) * 20.0F) / 20.0F, min, 1.0F);
			}
			default -> {
				return false;
			}
		}
		setChanged();
		return true;
	}

	/** Réglage direct (tests, commandes) : valeurs bornées comme au menu. */
	public void configure(int hx, int hy, int hz, float strength, boolean enabled) {
		int max = BlockDefinitions.GRAVITY_GENERATOR.maxHalfExtent();
		this.hx = Mth.clamp(hx, 1, max);
		this.hy = Mth.clamp(hy, 1, max);
		this.hz = Mth.clamp(hz, 1, max);
		this.strength = Mth.clamp(strength, isHosted() ? -1.0F : 0.0F, 1.0F);
		setEnabled(enabled);
		setChanged();
	}

	public boolean isActive() {
		return active;
	}

	@Override
	public Component getDisplayName() {
		return Component.translatable(getBlockState().getBlock().getDescriptionId());
	}

	@Override
	public GravityGeneratorMenu.Target getScreenOpeningData(ServerPlayer player) {
		GridContext context = gridContext();
		int shipId = context != null && context.ship().isPresent() ? context.ship().get().getId() : -1;
		return new GravityGeneratorMenu.Target(shipId, gridPos());
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new GravityGeneratorMenu(containerId, inventory, getScreenOpeningData((ServerPlayer) player), data, this);
	}

	// --- Sauvegarde et synchronisation ----------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		int max = BlockDefinitions.GRAVITY_GENERATOR.maxHalfExtent();
		hx = Mth.clamp(input.getIntOr(HX, BlockDefinitions.GRAVITY_DEFAULT_HALF_X), 1, max);
		hy = Mth.clamp(input.getIntOr(HY, BlockDefinitions.GRAVITY_DEFAULT_HALF_Y), 1, max);
		hz = Mth.clamp(input.getIntOr(HZ, BlockDefinitions.GRAVITY_DEFAULT_HALF_Z), 1, max);
		float read = input.getFloatOr(STRENGTH, 1.0F);
		strength = Float.isFinite(read) ? Mth.clamp(read, -1.0F, 1.0F) : 1.0F;
		active = input.getBooleanOr(ACTIVE, false);
		if (level != null && level.isClientSide() && !isRemoved() && !isHosted()) {
			// Donnée de mise à jour reçue : le champ de l'index client suit.
			ArtificialGravityIndex.put(level, worldPosition, spec());
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt(HX, hx);
		output.putInt(HY, hy);
		output.putInt(HZ, hz);
		output.putFloat(STRENGTH, strength);
	}

	/** Copie de réglages sauvegardés, dimensions du champ (axes de la grille) tournées par {@code rotation} avec la grille. */
	public static CompoundTag rotated(CompoundTag data, AxisRotation rotation) {
		CompoundTag turned = data.copy();
		BlockPos half = rotation.apply(data.getIntOr(HX, BlockDefinitions.GRAVITY_DEFAULT_HALF_X), data.getIntOr(HY, BlockDefinitions.GRAVITY_DEFAULT_HALF_Y),
			data.getIntOr(HZ, BlockDefinitions.GRAVITY_DEFAULT_HALF_Z));
		turned.putInt(HX, Math.abs(half.getX()));
		turned.putInt(HY, Math.abs(half.getY()));
		turned.putInt(HZ, Math.abs(half.getZ()));
		return turned;
	}

	/** Donnée de mise à jour : réglages et état actif (le client calcule M3 avec les mêmes données que le serveur). */
	@Override
	public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
		CompoundTag tag = saveCustomOnly(registries);
		tag.putBoolean(ACTIVE, active);
		return tag;
	}

	@Override
	public Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}
}
