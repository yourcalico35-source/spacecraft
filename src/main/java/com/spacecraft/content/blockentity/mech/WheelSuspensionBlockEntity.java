package com.spacecraft.content.blockentity.mech;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Block entity d'une suspension à roue (WHEELS_DESIGN, lot R1) : réglages par roue ({@link WheelParams}, NBT {@value #KEY}),
 * consommateur d'énergie, bloc réglable par l'écran générique (champs 16 à 32) et état détaillé au terminal.
 *
 * <p><b>Ce que fait le lot R1.</b> Rien de physique : la block entity porte les réglages, expose à la physique de R2 de quoi la
 * piloter ({@link #setPowerDemand}, {@link #noteTelemetry}, {@link #setReportedState}) et lit ce qu'elle y dépose. Tant qu'aucune
 * physique ne l'alimente, la demande d'énergie est nulle, la télémétrie au repos et l'état « au sol » (ou « hors service » si le
 * bloc est arrêté ou en dessous de son seuil critique).
 *
 * <p><b>Énergie.</b> Priorité {@link PowerPriority#THRUSTERS} (classe « Propulsion »), demande horodatée comme celle des propulseurs
 * ({@code ThrusterBlockEntity#setCommand}) : valable pour le tick où elle est fixée et le suivant, 0 ensuite et pour un bloc qui ne
 * travaille pas ({@link #isWorking}). La satisfaction reçue est lue par {@link #satisfaction()}.
 *
 * <p><b>Client.</b> Les réglages sont poussés aux clients du monde par l'étiquette de mise à jour ({@link #getUpdateTag}) : le
 * rendu d'une roue de la grille statique les lit (la roue d'un vaisseau les reçoit par les payloads de R3).
 */
public class WheelSuspensionBlockEntity extends SEBlockEntity implements PowerConsumer, Configurable, StatusDetail {
	public static final String KEY = "wheel";

	// Champs du schéma de configuration (≥ 16), dans l'ordre du tableau « Réglages par roue » de WHEELS_DESIGN.
	public static final int FIELD_STRENGTH = 16;
	public static final int FIELD_DAMPING = 17;
	public static final int FIELD_HEIGHT = 18;
	public static final int FIELD_TRAVEL = 19;
	public static final int FIELD_FRICTION = 20;
	public static final int FIELD_POWER = 21;
	public static final int FIELD_MAX_SPEED = 22;
	public static final int FIELD_MAX_STEER = 23;
	public static final int FIELD_INVERT_PROPULSION = 24;
	public static final int FIELD_INVERT_STEERING = 25;
	public static final int FIELD_PROPULSION = 26;
	public static final int FIELD_STEERING = 27;
	public static final int FIELD_BRAKE = 28;
	public static final int FIELD_HANDBRAKE = 29;
	public static final int FIELD_PROPULSION_OVERRIDE = 30;
	public static final int FIELD_STEERING_OVERRIDE = 31;
	/** État (lecture seule : {@link #configure} le refuse). */
	public static final int FIELD_STATE = 32;

	/**
	 * Champs reportés sur d'autres roues de la même taille. Communs : la mécanique, course <b>avant</b> hauteur (ses bornes en
	 * dépendent). Propres : le sens, le rôle (motrice, directrice), les freins et les forçages, qui dépendent de la place de la
	 * roue ; donnés à toutes les roues, ils casseraient le véhicule, et une propulsion forcée le ferait rouler sans pilote.
	 */
	private static final CopyableSettings COPYABLE = new CopyableSettings(
		List.of(FIELD_STRENGTH, FIELD_DAMPING, FIELD_TRAVEL, FIELD_HEIGHT, FIELD_FRICTION, FIELD_POWER, FIELD_MAX_SPEED, FIELD_MAX_STEER),
		List.of(FIELD_INVERT_PROPULSION, FIELD_INVERT_STEERING, FIELD_PROPULSION, FIELD_STEERING, FIELD_BRAKE, FIELD_HANDBRAKE,
			FIELD_PROPULSION_OVERRIDE, FIELD_STEERING_OVERRIDE));

	/** Au-delà de tant de ticks sans nouvelle mesure de la physique, la vitesse et le freinage retombent à 0 (la pose, elle, est gardée). */
	public static final long TELEMETRY_VALIDITY_TICKS = 2;
	private static final long NEVER = Long.MIN_VALUE;

	/**
	 * État de la roue (champ 32, propriété {@code grounded} et ligne d'état du terminal). L'ordre est celui des options du champ :
	 * il ne change pas (les rangs sont transmis). {@code OBSTRUCTED} : roue gênée par un bloc de l'ensemble ou une autre roue sur son
	 * volume balayé (avertissement, jamais bloquant) ; {@code NO_POWER} : propulsion demandée sans énergie.
	 */
	public enum WheelState {
		GROUNDED, AIRBORNE, OBSTRUCTED, NO_POWER, OUT_OF_SERVICE;

		public String key() {
			return "gui.spacecraft.wheel.state." + name().toLowerCase(Locale.ROOT);
		}

		/** État d'alerte (rouge à l'écran et au terminal). */
		public boolean bad() {
			return this == OBSTRUCTED || this == NO_POWER;
		}

		static List<String> keys() {
			return Arrays.stream(values()).map(WheelState::key).toList();
		}
	}

	/**
	 * Mesures déposées par la physique (R2) pour le terminal et l'écran : vitesse le long du roulement (m/s, signée), compression
	 * (fraction de la course, de 0 à 1), braquage (degrés), contact, freinage effectif, gêne.
	 */
	public record Telemetry(double speed, double compression, double steerDeg, boolean grounded, boolean braking, boolean obstructed) {
		/** Roue sans physique : immobile, détendue, droite, en l'air. */
		public static final Telemetry REST = new Telemetry(0.0, 0.0, 0.0, false, false, false);

		public Telemetry {
			speed = Double.isFinite(speed) ? speed : 0.0;
			compression = Double.isFinite(compression) ? Math.clamp(compression, 0.0, 1.0) : 0.0;
			steerDeg = Double.isFinite(steerDeg) ? steerDeg : 0.0;
		}
	}

	private @Nullable WheelParams params;
	/** Demande d'énergie fixée par la physique (MW) et son tick de jeu. */
	private double powerDemand;
	private long powerDemandTick = NEVER;
	/** Satisfaction reçue de la dernière résolution du réseau, horodatée (0 si plus aucun réseau ne la résout). */
	private final SuppliedPower satisfaction = new SuppliedPower();
	/** Dernier état déclaré par la physique (jamais sauvegardé) : « au sol » tant qu'elle n'a rien dit. */
	private WheelState reportedState = WheelState.GROUNDED;
	private Telemetry telemetry = Telemetry.REST;
	private long telemetryTick = NEVER;

	public WheelSuspensionBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.WHEEL_SUSPENSION, pos, state);
	}

	// --- Nature ----------------------------------------------------------------------------------------------

	public WheelSize size() {
		return getBlockState().getBlock() instanceof WheelSuspensionBlock block ? block.size() : WheelSize.SMALL;
	}

	public WheelDefinition definition() {
		return size().definition();
	}

	/** Face de montage (côté de la roue, axe de la roue), dans le repère de la grille. */
	public Direction mount() {
		return WheelSuspensionBlock.mount(getBlockState());
	}

	/** Roue en état de rouler : fonctionnelle, en marche et au palier de construction opérationnel ({@code BuildStage#isOperational}). */
	public boolean isOperational() {
		return isWorking() && BuildStage.isOperational(getBlockState());
	}

	// --- Réglages ----------------------------------------------------------------------------------------------

	/** Réglages courants (toujours dans les bornes de la taille). */
	public WheelParams params() {
		WheelParams current = params;
		if (current == null) {
			// Taille connue seulement une fois le bloc posé : valeurs d'usine à la première lecture.
			current = WheelParams.defaults(size());
			params = current;
		}
		return current;
	}

	/** Remplace les réglages (ramenés dans les bornes) ; vrai s'ils ont changé. Sauvegarde et prévient les clients. */
	public boolean setParams(WheelParams next) {
		WheelParams clean = next.sanitized(size());
		if (clean.equals(params())) {
			return false;
		}
		params = clean;
		setChanged();
		GridContext context = gridContext();
		if (context != null) {
			context.syncBlockEntity(gridPos());
		}
		return true;
	}

	/** Modifie les réglages par une fonction ; vrai s'ils ont changé (usage des actions du terminal). */
	public boolean update(UnaryOperator<WheelParams> change) {
		return setParams(change.apply(params()));
	}

	// --- Énergie ----------------------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.THRUSTERS;
	}

	/**
	 * Demande de ce tick (MW) : celle que la physique a fixée au tick courant ou au précédent, nulle sinon (aucune physique, vaisseau
	 * endormi) et pour un bloc qui ne travaille pas.
	 */
	@Override
	public double demand() {
		return isWorking() ? powerDemand() : 0.0;
	}

	/** Roue motrice à sa puissance réglée (borne de la physique, {@code WheelSpecs}) ; une roue non motrice ne demande rien. */
	@Override
	public double maxDemand() {
		return params().propulsion() ? definition().maxPowerMW() * params().powerFraction() : 0.0;
	}

	/** Demande fixée par la physique, valable pour le tick de jeu {@code gameTime} et le suivant (comme la commande d'un propulseur). */
	public void setPowerDemand(double megawatts, long gameTime) {
		this.powerDemand = Double.isFinite(megawatts) ? Math.clamp(megawatts, 0.0, definition().maxPowerMW()) : 0.0;
		this.powerDemandTick = gameTime;
	}

	/** Demande en vigueur (MW), indépendamment de la marche du bloc. */
	public double powerDemand() {
		return level != null && powerDemandTick != NEVER && level.getGameTime() - powerDemandTick <= SuppliedPower.VALIDITY_TICKS ? powerDemand : 0.0;
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			this.satisfaction.set(satisfaction, level.getGameTime());
		}
	}

	/** Satisfaction reçue à la dernière résolution du réseau (valable ce tick et le suivant, sinon 0). */
	public double satisfaction() {
		return level != null ? satisfaction.get(level.getGameTime()) : 0.0;
	}

	// --- État et mesures (déposés par la physique de R2) --------------------------------------------------------

	/**
	 * État de la roue : « hors service » si le bloc est arrêté ou sous son seuil critique, sinon le dernier état déclaré par la physique
	 * (« au sol » tant qu'elle n'a rien déclaré).
	 */
	public WheelState state() {
		return isWorking() ? reportedState : WheelState.OUT_OF_SERVICE;
	}

	/** Déclare l'état courant (physique de R2) ; {@code OUT_OF_SERVICE} est calculé, jamais déclaré. */
	public void setReportedState(WheelState state) {
		if (state != WheelState.OUT_OF_SERVICE) {
			this.reportedState = state;
		}
	}

	/** Dépose les mesures du tick {@code gameTime} (physique de R2). */
	public void noteTelemetry(Telemetry measured, long gameTime) {
		this.telemetry = measured;
		this.telemetryTick = gameTime;
	}

	/**
	 * Dernières mesures : la pose (compression, braquage, contact, gêne) est gardée, la vitesse et le freinage retombent à 0 quand la
	 * physique ne les a pas renouvelées depuis {@value #TELEMETRY_VALIDITY_TICKS} ticks (vaisseau endormi ou garé).
	 */
	public Telemetry telemetry() {
		if (telemetryTick != NEVER && level != null && level.getGameTime() - telemetryTick > TELEMETRY_VALIDITY_TICKS) {
			return new Telemetry(0.0, telemetry.compression(), telemetry.steerDeg(), telemetry.grounded(), false, telemetry.obstructed());
		}
		return telemetry;
	}

	/** Freinage effectif : le frein permanent (réglage), ou celui que la physique déclare. */
	public boolean isBraking() {
		return isWorking() && (params().brake() || telemetry().braking());
	}

	@Override
	public Status statusDetail() {
		WheelState state = state();
		return new Status(state.key(), "", state.bad());
	}

	/** Ligne d'état de l'écran générique ({@link BlockConfigService#STATUS}), comme les autres blocs réglables. */
	@Override
	public CompoundTag screenState() {
		Status detail = statusDetail();
		CompoundTag tag = new CompoundTag();
		tag.putString(BlockConfigService.STATUS, detail.key());
		if (detail.bad()) {
			tag.putBoolean(BlockConfigService.STATUS_BAD, true);
		}
		return tag;
	}

	// --- Configuration (écran générique, champs 16 à 32) ---------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		WheelSize size = size();
		WheelParams current = params();
		String prefix = "gui.spacecraft.wheel.";
		double step = WheelParams.LENGTH_STEP;
		double percent = WheelParams.PERCENT_STEP;
		double heightLimit = WheelParams.maxHeight(current.travel());
		List<ConfigField> fields = new ArrayList<>();
		fields.add(ConfigField.number(FIELD_STRENGTH, prefix + "strength", WheelParams.MIN_STRENGTH_PCT, 100, percent));
		fields.add(ConfigField.number(FIELD_DAMPING, prefix + "damping", 0, 100, percent));
		fields.add(ConfigField.number(FIELD_HEIGHT, prefix + "height", -heightLimit, heightLimit, step));
		fields.add(ConfigField.number(FIELD_TRAVEL, prefix + "travel", WheelParams.minTravel(size), WheelParams.maxTravel(size), step));
		fields.add(ConfigField.number(FIELD_FRICTION, prefix + "friction", 0, 100, percent));
		fields.add(ConfigField.number(FIELD_POWER, prefix + "power", 0, 100, percent));
		fields.add(ConfigField.number(FIELD_MAX_SPEED, prefix + "max_speed", 0, WheelParams.maxSpeedCap(size), 1.0));
		fields.add(ConfigField.number(FIELD_MAX_STEER, prefix + "max_steer", 0, WheelParams.MAX_STEER_DEG, 1.0));
		fields.add(ConfigField.bool(FIELD_INVERT_PROPULSION, prefix + "invert_propulsion"));
		fields.add(ConfigField.bool(FIELD_INVERT_STEERING, prefix + "invert_steering"));
		fields.add(ConfigField.bool(FIELD_PROPULSION, prefix + "propulsion"));
		fields.add(ConfigField.bool(FIELD_STEERING, prefix + "steering"));
		fields.add(ConfigField.bool(FIELD_BRAKE, prefix + "brake"));
		fields.add(ConfigField.bool(FIELD_HANDBRAKE, prefix + "handbrake"));
		fields.add(ConfigField.number(FIELD_PROPULSION_OVERRIDE, prefix + "propulsion_override", -WheelParams.OVERRIDE_LIMIT_PCT,
			WheelParams.OVERRIDE_LIMIT_PCT, percent));
		fields.add(ConfigField.number(FIELD_STEERING_OVERRIDE, prefix + "steering_override", -WheelParams.OVERRIDE_LIMIT_PCT,
			WheelParams.OVERRIDE_LIMIT_PCT, percent));
		fields.add(ConfigField.choice(FIELD_STATE, prefix + "state", WheelState.keys()));
		return new ConfigSchema(fields);
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue configValue) {
		double number = configValue instanceof ConfigValue.Num num ? num.value() : 0.0;
		boolean flag = configValue instanceof ConfigValue.Bool bool && bool.value();
		WheelSize size = size();
		int rounded = (int) Math.round(number);
		return switch (fieldId) {
			case FIELD_STRENGTH -> update(p -> p.withStrengthPct(rounded, size));
			case FIELD_DAMPING -> update(p -> p.withDampingPct(rounded, size));
			case FIELD_HEIGHT -> update(p -> p.withHeight(number, size));
			case FIELD_TRAVEL -> update(p -> p.withTravel(number, size));
			case FIELD_FRICTION -> update(p -> p.withFrictionPct(rounded, size));
			case FIELD_POWER -> update(p -> p.withPowerPct(rounded, size));
			case FIELD_MAX_SPEED -> update(p -> p.withMaxSpeed(number, size));
			case FIELD_MAX_STEER -> update(p -> p.withMaxSteerDeg(number, size));
			case FIELD_INVERT_PROPULSION -> update(p -> p.withInvertPropulsion(flag));
			case FIELD_INVERT_STEERING -> update(p -> p.withInvertSteering(flag));
			case FIELD_PROPULSION -> update(p -> p.withPropulsion(flag));
			case FIELD_STEERING -> update(p -> p.withSteering(flag));
			case FIELD_BRAKE -> update(p -> p.withBrake(flag));
			case FIELD_HANDBRAKE -> update(p -> p.withHandbrake(flag));
			case FIELD_PROPULSION_OVERRIDE -> update(p -> p.withPropulsionOverridePct(rounded, size));
			case FIELD_STEERING_OVERRIDE -> update(p -> p.withSteeringOverridePct(rounded, size));
			// Le champ d'état est en lecture seule : un clic sur son bouton ne change rien.
			default -> false;
		};
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		WheelParams p = params();
		return switch (fieldId) {
			case FIELD_STRENGTH -> new ConfigValue.Num(p.strengthPct());
			case FIELD_DAMPING -> new ConfigValue.Num(p.dampingPct());
			case FIELD_HEIGHT -> new ConfigValue.Num(p.height());
			case FIELD_TRAVEL -> new ConfigValue.Num(p.travel());
			case FIELD_FRICTION -> new ConfigValue.Num(p.frictionPct());
			case FIELD_POWER -> new ConfigValue.Num(p.powerPct());
			case FIELD_MAX_SPEED -> new ConfigValue.Num(p.maxSpeed());
			case FIELD_MAX_STEER -> new ConfigValue.Num(p.maxSteerDeg());
			case FIELD_INVERT_PROPULSION -> new ConfigValue.Bool(p.invertPropulsion());
			case FIELD_INVERT_STEERING -> new ConfigValue.Bool(p.invertSteering());
			case FIELD_PROPULSION -> new ConfigValue.Bool(p.propulsion());
			case FIELD_STEERING -> new ConfigValue.Bool(p.steering());
			case FIELD_BRAKE -> new ConfigValue.Bool(p.brake());
			case FIELD_HANDBRAKE -> new ConfigValue.Bool(p.handbrake());
			case FIELD_PROPULSION_OVERRIDE -> new ConfigValue.Num(p.propulsionOverridePct());
			case FIELD_STEERING_OVERRIDE -> new ConfigValue.Num(p.steeringOverridePct());
			case FIELD_STATE -> new ConfigValue.Num(state().ordinal());
			default -> null;
		};
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	// --- Sauvegarde et étiquette de mise à jour ---------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		WheelSize size = size();
		params = input.read(KEY, WheelParams.codec(size)).orElse(WheelParams.defaults(size));
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.store(KEY, WheelParams.codec(size()), params());
	}

	/**
	 * Étiquette de mise à jour (chunk envoyé, {@link #getUpdatePacket}) : seulement les réglages. Sans l'identifiant stable ni le poseur
	 * de la block entity, qui n'ont rien à faire côté client.
	 */
	@Override
	public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(problemPath(), SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, registries);
			output.store(KEY, WheelParams.codec(size()), params());
			return output.buildResult();
		}
	}

	@Override
	public Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}
}
