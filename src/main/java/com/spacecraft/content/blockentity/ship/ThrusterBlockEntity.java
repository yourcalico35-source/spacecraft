package com.spacecraft.content.blockentity.ship;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.FootprintThrusterBlock;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.block.ship.ThrusterTypeBlock;
import com.spacecraft.content.block.ship.ThrusterVisual;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.thrust.FlameRays;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Propulseur : consommateur du réseau électrique (priorité {@link PowerPriority#THRUSTERS}) dont la demande suit la
 * commande que lui fixe le contrôleur du vaisseau ({@code ShipController}). La commande n'est pas sauvegardée :
 * elle est recalculée à chaque tick de vol. Dans le monde (grille statique), elle reste nulle.
 *
 * <p>Réglable par l'écran générique ({@link Configurable}), le terminal de grille et les actions : limite de puissance, de 0 à 100 %
 * de la poussée maximale (NBT {@code power_limit}, absent à 100 %). Le contrôleur la compte dans la poussée disponible et dans la
 * commande : énergie, hydrogène et flamme suivent. À 0 %, le propulseur est muet ({@code ShipController#flameMuted}).
 */
public class ThrusterBlockEntity extends SEBlockEntity implements PowerConsumer, Configurable {
	/** Limite de puissance d'usine (%), qui est aussi la plus haute. */
	public static final int FULL_POWER_PCT = 100;
	/** Pas des boutons de l'écran de configuration et de la jauge du terminal (%) ; la limite elle-même est au pas de 1. */
	public static final int POWER_LIMIT_STEP = 5;
	/** Pas des actions {@code thrust_limit_inc} et {@code thrust_limit_dec} et des boutons du terminal (%). */
	public static final int POWER_LIMIT_NUDGE = 10;
	/** Champ de la limite de puissance (%). */
	public static final int FIELD_POWER_LIMIT = ConfigSchema.FIRST_BLOCK_FIELD;
	private static final String POWER_LIMIT_KEY = "power_limit";
	private static final ConfigSchema SCHEMA = ConfigSchema.of(ConfigField.number(FIELD_POWER_LIMIT, "gui.spacecraft.config.thruster.power_limit",
		0.0, FULL_POWER_PCT, 1.0, POWER_LIMIT_STEP));
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(FIELD_POWER_LIMIT), List.of());

	private int powerLimitPct = FULL_POWER_PCT;
	/** Fraction de la poussée maximale commandée, limite de puissance comprise, dans [0, 1], et tick de jeu de la commande. */
	private double command;
	private long commandTick = Long.MIN_VALUE;
	/** Satisfaction reçue de la dernière résolution du réseau, horodatée : 0 si plus aucun réseau ne la résout. */
	private final SuppliedPower satisfaction = new SuppliedPower();
	/** Propulseur à hydrogène : fraction du carburant demandé effectivement reçue, horodatée ({@code ShipController}). */
	private final SuppliedPower fuelSatisfaction = new SuppliedPower();

	/**
	 * Bouche d'une flamme pour les dégâts (THRUSTER_DAMAGE_DESIGN §3.8) : ancre dans le repère de la grille, profondeur {@code s0} de la
	 * face avant ({@link FlameRays#start}) et faisceau de rayons ({@link FlameRays#beam}).
	 */
	public record FlameMouth(ThrusterAnchors.Mouth mouth, double start, FlameRays.Beam beam) {
	}

	/** Bouches de flamme en cache (transitoire, jamais sauvegardé), avec l'état et la position pour lesquels elles ont été résolues. */
	private List<FlameMouth> flameMouths = List.of();
	private @Nullable BlockState flameState;
	private @Nullable BlockPos flamePos;

	public ThrusterBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.THRUSTER, pos, state);
	}

	public ThrusterType thrusterType() {
		return getBlockState().getBlock() instanceof ThrusterTypeBlock thruster ? thruster.type() : ThrusterType.ATMOSPHERIC;
	}

	/** Poussée, puissance et masse du bloc (grands propulseurs : leur propre définition). */
	public BlockDefinitions.ThrusterDefinition definition() {
		return getBlockState().getBlock() instanceof ThrusterTypeBlock thruster ? thruster.definition() : thrusterType().definition();
	}

	/**
	 * Direction (repère de la grille) vers laquelle la tuyère éjecte : le vaisseau est poussé dans le sens opposé. Tous les
	 * propulseurs sont à empreinte ({@code FootprintThrusterBlock}) : c'est l'avant tourné du modèle, {@code orientation.north()}, lu
	 * par {@code SEBlock.facing} sur la case principale, qui porte la block entity (toutes les cases rendent la même direction).
	 */
	public Direction nozzle() {
		return SEBlock.facing(getBlockState());
	}

	/**
	 * Bouches de flamme de ce propulseur (dégâts des flammes) : ancres résolues ({@link ThrusterAnchors#resolve}) pour l'état et la case
	 * principale courants, recalculées seulement quand l'un d'eux change ; vide sans bouche (atmosphérique tant qu'il n'a pas de flamme).
	 */
	public List<FlameMouth> flameMouths() {
		BlockState state = getBlockState();
		BlockPos pos = gridPos();
		if (state != flameState || !pos.equals(flamePos)) {
			flameMouths = resolveFlameMouths(state, pos);
			flameState = state;
			flamePos = pos.immutable();
		}
		return flameMouths;
	}

	/**
	 * Bouches de flamme du propulseur d'état {@code state} dont la case principale est en {@code pos} (repère de la grille) : ancres,
	 * {@code s0} et faisceau ; vide sans bouche. Partagé avec l'occultation de la flamme dessinée côté client (lot F), qui n'a pas de
	 * block entity.
	 */
	public static List<FlameMouth> resolveFlameMouths(BlockState state, BlockPos pos) {
		ThrusterAnchors.Resolved anchors = ThrusterAnchors.resolve(state, pos);
		if (anchors == null || !(state.getBlock() instanceof FootprintThrusterBlock block)) {
			return List.of();
		}
		List<ThrusterVisual.Nozzle> nozzles = block.visual().nozzles();
		List<FlameMouth> mouths = new ArrayList<>(anchors.mouths().size());
		for (int i = 0; i < anchors.mouths().size() && i < nozzles.size(); i++) {
			ThrusterAnchors.Mouth mouth = anchors.mouths().get(i);
			mouths.add(new FlameMouth(mouth, FlameRays.start(nozzles.get(i)), FlameRays.beam(block.type(), mouth.radius())));
		}
		return List.copyOf(mouths);
	}

	// --- Limite de puissance ----------------------------------------------------------------------------

	/** Limite de puissance (%), dans [0, {@value #FULL_POWER_PCT}]. */
	public int powerLimitPct() {
		return powerLimitPct;
	}

	/** Limite de puissance, en fraction de la poussée maximale, dans [0, 1]. */
	public double powerLimit() {
		return (double) powerLimitPct / FULL_POWER_PCT;
	}

	/** Règle la limite de puissance (%), ramenée dans ses bornes ; vrai si elle a changé. */
	public boolean setPowerLimitPct(int percent) {
		int clean = Mth.clamp(percent, 0, FULL_POWER_PCT);
		if (clean == powerLimitPct) {
			return false;
		}
		powerLimitPct = clean;
		setChanged();
		return true;
	}

	@Override
	public ConfigSchema schema() {
		return SCHEMA;
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return fieldId == FIELD_POWER_LIMIT && value instanceof ConfigValue.Num num && setPowerLimitPct((int) Math.round(num.value()));
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return fieldId == FIELD_POWER_LIMIT ? new ConfigValue.Num(powerLimitPct) : null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		powerLimitPct = Mth.clamp(input.getIntOr(POWER_LIMIT_KEY, FULL_POWER_PCT), 0, FULL_POWER_PCT);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (powerLimitPct != FULL_POWER_PCT) {
			output.putInt(POWER_LIMIT_KEY, powerLimitPct);
		}
	}

	// --- Commande et énergie ----------------------------------------------------------------------------

	/** Commande en vigueur : elle ne vaut que pour le tick où elle a été fixée et le suivant (résolution électrique). */
	public double command() {
		return level != null && commandTick != Long.MIN_VALUE && level.getGameTime() - commandTick <= 1 ? command : 0.0;
	}

	public void setCommand(double command, long gameTime) {
		this.command = Mth.clamp(command, 0.0, 1.0);
		this.commandTick = gameTime;
	}

	/** Satisfaction reçue à la dernière résolution du réseau (valable ce tick et le suivant, sinon 0). */
	public double satisfaction() {
		return level != null ? satisfaction.get(level.getGameTime()) : 0.0;
	}

	/** Carburant reçu (propulseur H2), dans [0, 1] ; valable ce tick et le suivant. */
	public double fuelSatisfaction() {
		return level != null ? fuelSatisfaction.get(level.getGameTime()) : 0.0;
	}

	public void setFuelSatisfaction(double fuel, long gameTime) {
		fuelSatisfaction.set(Mth.clamp(fuel, 0.0, 1.0), gameTime);
	}

	@Override
	public PowerPriority priority() {
		return PowerPriority.THRUSTERS;
	}

	/** Nulle sous le seuil critique (P4) : le contrôleur ne compte pas ce propulseur. */
	@Override
	public double demand() {
		return isWorking() ? definition().maxPowerMW() * command() : 0.0;
	}

	/** Poussée à sa limite de puissance (la commande la compte déjà) ; 0 pour un propulseur à hydrogène. */
	@Override
	public double maxDemand() {
		return definition().maxPowerMW() * powerLimit();
	}

	/** Faux pour un propulseur à hydrogène. */
	@Override
	public boolean usesPower() {
		return definition().maxPowerMW() > 0.0;
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			this.satisfaction.set(satisfaction, level.getGameTime());
		}
	}
}
