package com.spacecraft.ship.wheel;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;

/**
 * Réglages d'une roue (WHEELS_DESIGN, « Réglages par roue », champs 16 à 31 ; le champ 32, l'état, est en lecture seule et
 * n'est pas un réglage). Valeurs immuables, toujours dans leurs bornes : le constructeur ne contrôle rien (les bornes dépendent de
 * la taille de la roue, que le record ne porte pas), c'est {@link #sanitized(WheelSize)} qui ramène un jeu quelconque (NBT, réseau,
 * action) dans les bornes ; les codecs l'appliquent à la lecture.
 *
 * <p>Pourcentages entiers ; hauteur et course en blocs ; vitesse en m/s ; braquage en degrés.
 *
 * @param strengthPct          force de la suspension, 5 à 100 % (raideur k = 2 × % × k_ref)
 * @param dampingPct           amortissement, 0 à 100 % (taux d'amortissement ζ = % / 50)
 * @param height               décalage de la hauteur de caisse, ± {@link #maxHeight(double)} (blocs)
 * @param travel               course utile, de {@link #minTravel(WheelSize)} à la course maximale de la taille (blocs)
 * @param frictionPct          adhérence, 0 à 100 % (μ = % / 100)
 * @param powerPct             puissance, 0 à 100 % de la puissance maximale
 * @param maxSpeed             vitesse maximale (m/s), de 0 à la borne de la taille
 * @param maxSteerDeg          braquage maximal (degrés), 0 à 45
 * @param invertPropulsion     propulsion inversée
 * @param invertSteering       braquage inversé
 * @param propulsion           roue motrice (sinon : roule librement)
 * @param steering             roue directrice
 * @param brake                frein permanent
 * @param handbrake            la roue obéit au frein à main
 * @param propulsionOverridePct forçage de la propulsion, −100 à 100 % (non nul : remplace la commande du pilote)
 * @param steeringOverridePct  forçage du braquage, −100 à 100 % (non nul : remplace la commande du pilote)
 */
public record WheelParams(int strengthPct, int dampingPct, double height, double travel, int frictionPct, int powerPct, double maxSpeed,
	double maxSteerDeg, boolean invertPropulsion, boolean invertSteering, boolean propulsion, boolean steering, boolean brake,
	boolean handbrake, int propulsionOverridePct, int steeringOverridePct) {
	public static final int MIN_STRENGTH_PCT = 5;
	public static final int DEFAULT_STRENGTH_PCT = 50;
	public static final int DEFAULT_DAMPING_PCT = 40;
	public static final int DEFAULT_FRICTION_PCT = 80;
	public static final int DEFAULT_POWER_PCT = 100;
	/** Braquage maximal réglable (degrés). */
	public static final double MAX_STEER_DEG = 45.0;
	/** Pas de la hauteur et de la course (blocs) ; les bornes sont des multiples de ce pas. */
	public static final double LENGTH_STEP = 0.05;
	/** Pas des pourcentages et de la vitesse proposés par l'écran de configuration. */
	public static final int PERCENT_STEP = 5;
	/** Cible d'une propulsion forcée ou d'un braquage forcé à pleine valeur (%). */
	public static final int OVERRIDE_LIMIT_PCT = 100;

	/** Réglages d'usine d'une taille (tableau de WHEELS_DESIGN) : course maximale, vitesse et braquage de la définition. */
	public static WheelParams defaults(WheelSize size) {
		WheelDefinition definition = size.definition();
		return new WheelParams(DEFAULT_STRENGTH_PCT, DEFAULT_DAMPING_PCT, 0.0, definition.maxTravel(), DEFAULT_FRICTION_PCT,
			DEFAULT_POWER_PCT, definition.defaultMaxSpeed(), definition.defaultSteerDeg(), false, false, true, true, false, true, 0, 0);
	}

	/**
	 * Course minimale réglable : un dixième de la course maximale, ramené au pas de {@link #LENGTH_STEP} (au moins un pas), pour que
	 * toutes les valeurs de la course soient des multiples du pas (0,05 / 0,05 / 0,10 blocs).
	 */
	public static double minTravel(WheelSize size) {
		double tenth = size.definition().maxTravel() / 10.0;
		return Math.max(LENGTH_STEP, Math.rint(tenth / LENGTH_STEP) * LENGTH_STEP);
	}

	/** Course maximale réglable : celle de la définition. */
	public static double maxTravel(WheelSize size) {
		return size.definition().maxTravel();
	}

	/** Borne de la hauteur pour une course donnée : la moitié de la course, arrondie au pas inférieur (la hauteur 0 est toujours permise). */
	public static double maxHeight(double travel) {
		return Math.floor(Math.max(0.0, travel) / 2.0 / LENGTH_STEP + 1.0e-9) * LENGTH_STEP;
	}

	/** Borne du réglage de vitesse maximale (m/s). */
	public static double maxSpeedCap(WheelSize size) {
		return size.definition().maxSpeedCap();
	}

	/**
	 * Jeu ramené dans les bornes de la taille : pourcentages et valeurs bornés (une valeur non finie reprend celle d'usine), la hauteur
	 * suit la course (± {@link #maxHeight}). Aucune quantification : celle des pas est l'affaire de l'écran de configuration.
	 */
	public WheelParams sanitized(WheelSize size) {
		WheelParams defaults = defaults(size);
		double travel = Double.isFinite(this.travel) ? Math.clamp(this.travel, minTravel(size), maxTravel(size)) : defaults.travel;
		double limit = maxHeight(travel);
		double height = Double.isFinite(this.height) ? Math.clamp(this.height, -limit, limit) : 0.0;
		double speed = Double.isFinite(maxSpeed) ? Math.clamp(maxSpeed, 0.0, maxSpeedCap(size)) : defaults.maxSpeed;
		double steer = Double.isFinite(maxSteerDeg) ? Math.clamp(maxSteerDeg, 0.0, MAX_STEER_DEG) : defaults.maxSteerDeg;
		return new WheelParams(Math.clamp(strengthPct, MIN_STRENGTH_PCT, 100), Math.clamp(dampingPct, 0, 100), height, travel,
			Math.clamp(frictionPct, 0, 100), Math.clamp(powerPct, 0, 100), speed, steer, invertPropulsion, invertSteering, propulsion,
			steering, brake, handbrake, Math.clamp(propulsionOverridePct, -OVERRIDE_LIMIT_PCT, OVERRIDE_LIMIT_PCT),
			Math.clamp(steeringOverridePct, -OVERRIDE_LIMIT_PCT, OVERRIDE_LIMIT_PCT));
	}

	// --- Grandeurs dérivées (lues par la physique) -----------------------------------------------------------

	/** Raideur de la suspension (N/m) : {@code 2 × force % × k_ref} (k_ref à 50 %). */
	public double stiffness(WheelDefinition definition) {
		return 2.0 * (strengthPct / 100.0) * definition.stiffnessRef();
	}

	/** Taux d'amortissement ζ = amortissement % / 50 (0,8 par défaut). */
	public double dampingRatio() {
		return dampingPct / 50.0;
	}

	/** Coefficient d'adhérence μ = adhérence % / 100. */
	public double friction() {
		return frictionPct / 100.0;
	}

	/** Fraction de la puissance maximale autorisée, de 0 à 1. */
	public double powerFraction() {
		return powerPct / 100.0;
	}

	/** Braquage maximal en radians. */
	public double maxSteerRad() {
		return Math.toRadians(maxSteerDeg);
	}

	/** Forçage de la propulsion, de −1 à 1 (0 : aucun forçage). */
	public double propulsionOverride() {
		return propulsionOverridePct / 100.0;
	}

	/** Forçage du braquage, de −1 à 1 (0 : aucun forçage). */
	public double steeringOverride() {
		return steeringOverridePct / 100.0;
	}

	// --- Copies modifiées (chacune ramenée dans les bornes de la taille) -----------------------------------

	public WheelParams withStrengthPct(int value, WheelSize size) {
		return new WheelParams(value, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct).sanitized(size);
	}

	public WheelParams withDampingPct(int value, WheelSize size) {
		return new WheelParams(strengthPct, value, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct).sanitized(size);
	}

	public WheelParams withHeight(double value, WheelSize size) {
		return new WheelParams(strengthPct, dampingPct, value, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct).sanitized(size);
	}

	/** Nouvelle course ; la hauteur est ramenée dans ± la moitié de la nouvelle course. */
	public WheelParams withTravel(double value, WheelSize size) {
		return new WheelParams(strengthPct, dampingPct, height, value, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct).sanitized(size);
	}

	public WheelParams withFrictionPct(int value, WheelSize size) {
		return new WheelParams(strengthPct, dampingPct, height, travel, value, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct).sanitized(size);
	}

	public WheelParams withPowerPct(int value, WheelSize size) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, value, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct).sanitized(size);
	}

	public WheelParams withMaxSpeed(double value, WheelSize size) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, value, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct).sanitized(size);
	}

	public WheelParams withMaxSteerDeg(double value, WheelSize size) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, value, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct).sanitized(size);
	}

	public WheelParams withInvertPropulsion(boolean value) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, value,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct);
	}

	public WheelParams withInvertSteering(boolean value) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			value, propulsion, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct);
	}

	public WheelParams withPropulsion(boolean value) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, value, steering, brake, handbrake, propulsionOverridePct, steeringOverridePct);
	}

	public WheelParams withSteering(boolean value) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, value, brake, handbrake, propulsionOverridePct, steeringOverridePct);
	}

	public WheelParams withBrake(boolean value) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, value, handbrake, propulsionOverridePct, steeringOverridePct);
	}

	public WheelParams withHandbrake(boolean value) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, value, propulsionOverridePct, steeringOverridePct);
	}

	public WheelParams withPropulsionOverridePct(int value, WheelSize size) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, value, steeringOverridePct).sanitized(size);
	}

	public WheelParams withSteeringOverridePct(int value, WheelSize size) {
		return new WheelParams(strengthPct, dampingPct, height, travel, frictionPct, powerPct, maxSpeed, maxSteerDeg, invertPropulsion,
			invertSteering, propulsion, steering, brake, handbrake, propulsionOverridePct, value).sanitized(size);
	}

	// --- Sérialisation -------------------------------------------------------------------------------------

	/**
	 * Codec NBT (clé {@code wheel} de la block entity) : chaque champ est facultatif et reprend la valeur d'usine de la taille, la
	 * valeur lue est ramenée dans les bornes (NBT trafiqué ou ancien).
	 */
	public static Codec<WheelParams> codec(WheelSize size) {
		WheelParams defaults = defaults(size);
		Codec<WheelParams> raw = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.optionalFieldOf("strength", defaults.strengthPct).forGetter(WheelParams::strengthPct),
			Codec.INT.optionalFieldOf("damping", defaults.dampingPct).forGetter(WheelParams::dampingPct),
			Codec.DOUBLE.optionalFieldOf("height", defaults.height).forGetter(WheelParams::height),
			Codec.DOUBLE.optionalFieldOf("travel", defaults.travel).forGetter(WheelParams::travel),
			Codec.INT.optionalFieldOf("friction", defaults.frictionPct).forGetter(WheelParams::frictionPct),
			Codec.INT.optionalFieldOf("power", defaults.powerPct).forGetter(WheelParams::powerPct),
			Codec.DOUBLE.optionalFieldOf("max_speed", defaults.maxSpeed).forGetter(WheelParams::maxSpeed),
			Codec.DOUBLE.optionalFieldOf("max_steer", defaults.maxSteerDeg).forGetter(WheelParams::maxSteerDeg),
			Codec.BOOL.optionalFieldOf("invert_propulsion", defaults.invertPropulsion).forGetter(WheelParams::invertPropulsion),
			Codec.BOOL.optionalFieldOf("invert_steering", defaults.invertSteering).forGetter(WheelParams::invertSteering),
			Codec.BOOL.optionalFieldOf("propulsion", defaults.propulsion).forGetter(WheelParams::propulsion),
			Codec.BOOL.optionalFieldOf("steering", defaults.steering).forGetter(WheelParams::steering),
			Codec.BOOL.optionalFieldOf("brake", defaults.brake).forGetter(WheelParams::brake),
			Codec.BOOL.optionalFieldOf("handbrake", defaults.handbrake).forGetter(WheelParams::handbrake),
			Codec.INT.optionalFieldOf("propulsion_override", defaults.propulsionOverridePct).forGetter(WheelParams::propulsionOverridePct),
			Codec.INT.optionalFieldOf("steering_override", defaults.steeringOverridePct).forGetter(WheelParams::steeringOverridePct)
		).apply(instance, WheelParams::new));
		return raw.xmap(params -> params.sanitized(size), params -> params);
	}
}
