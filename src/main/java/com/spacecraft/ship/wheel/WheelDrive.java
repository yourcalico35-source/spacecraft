package com.spacecraft.ship.wheel;

import org.joml.Vector3dc;

/**
 * Commandes des roues (WHEELS_DESIGN §2 « Braquage global », « Commandes », « Réglages par roue ») : pur, sans monde ni corps.
 * Du braquage global {@code s} et des entrées du pilote, tire pour chaque roue son mode, sa commande de propulsion, son angle
 * de braquage et son sens de roulement orienté ({@link #apply}). Le serveur et la prédiction du pilote appellent le même code au
 * même moment ; {@code s} est un état du vaisseau ({@code ShipControlState}, lot R2), avancé par {@link #steer}.
 */
public final class WheelDrive {
	/** Vitesse de {@code s} vers la consigne (1/s). */
	public static final double STEER_RATE = 2.5;
	/** Vitesse de {@code s} vers le centre (1/s). */
	public static final double STEER_RETURN_RATE = 4.0;
	/** Distance (blocs) au centre de masse, le long de l'avant, en deçà de laquelle une roue ne braque pas. */
	public static final double CENTER_DEADBAND = 0.25;
	/** Vitesse (m/s) jusqu'à laquelle le braquage est entier ; au-delà, réduit comme {@code 6/v}. */
	public static final double STEER_FULL_SPEED = 6.0;
	/** Réduction maximale du braquage avec la vitesse. */
	public static final double STEER_MIN_FACTOR = 0.3;
	/** Commande de propulsion sous laquelle une roue ne propulse pas. */
	static final double DRIVE_EPSILON = 1.0e-6;
	/**
	 * Part de l'adhérence {@code μ·g} que l'accélération latérale demandée par le braquage ne dépasse pas (à vitesse) : marge pour
	 * le report de charge et les transitoires, le véhicule suit sa trajectoire au lieu de glisser (WHEELS_DESIGN « Adhérence en
	 * virage »).
	 */
	public static final double LATERAL_GRIP_SHARE = 0.8;
	/**
	 * Part de cette borne gardée quand un frein serre (frein, frein à main) : le frein prend presque tout le disque de frottement de
	 * la roue ; la trajectoire demandée s'ouvre jusqu'à {@code 0,6 × 0,8·μ·g}, ce que le disque laisse encore à la latérale, au lieu
	 * de partir en glissade ou en tête-à-queue.
	 */
	public static final double BRAKING_GRIP_SHARE = 0.6;
	/** Gravité de référence de la borne d'adhérence du braquage (m/s²) : celle de l'Overworld (ailleurs, l'adhérence réelle décide). */
	static final double REFERENCE_GRAVITY = 9.81;
	/** Rôles des roues dans l'épure de braquage. */
	private static final byte ROLE_NONE = 0;
	private static final byte ROLE_STEERED = 1;
	private static final byte ROLE_FIXED = 2;

	/** Mode de la rangée longitudinale d'une roue (WHEELS_DESIGN §1). */
	public enum Mode {
		/** MOTEUR : vitesse visée {@code ±v_max·commande}, force bornée par {@code F_max} et la puissance ; roulement en plus. */
		MOTOR,
		/** FREIN : vitesse de roulement visée nulle, toute l'adhérence (frein, frein à main, frein permanent). */
		BRAKE,
		/**
		 * FREIN_AMORT (amortisseurs actifs, sans propulsion) : arrêt doux à {@code 0,5·F_max} au plus, toute l'adhérence sous
		 * 0,5 m/s (maintien en pente, même pilote parti).
		 */
		DAMPENER_BRAKE,
		/** LIBRE (roue libre) : seule la résistance au roulement. */
		FREE
	}

	/**
	 * Entrées d'un tick, dans le repère du corps.
	 *
	 * @param moveX     commande de translation du pilote ({@code moveCommand}, chaque composante dans [−1, 1])
	 * @param steer     braquage global {@code s ∈ [−1, 1]} déjà limité en vitesse ({@link #steer}), positif à droite
	 * @param brake     frein (Espace) : toutes les roues freinent
	 * @param dampeners amortisseurs inertiels : sans propulsion, les roues freinent ({@link Mode#DAMPENER_BRAKE})
	 * @param handbrake frein à main : les roues qui l'autorisent freinent, aucune ne propulse
	 * @param energy    facteur d'énergie de la propulsion dans [0, 1] (0 : ni propulsion ni braquage)
	 * @param forwardX  avant du poste (unitaire)
	 * @param upX       haut du poste (unitaire, ⟂ avant) ; droite = avant × haut
	 * @param speed     vitesse du véhicule (m/s), pour la réduction du braquage
	 */
	public record Controls(double moveX, double moveY, double moveZ, double steer, boolean brake, boolean dampeners, boolean handbrake,
			double energy, double forwardX, double forwardY, double forwardZ, double upX, double upY, double upZ, double speed) {
		/** Aucune entrée (véhicule sans pilote) : amortisseurs actifs, énergie pleine, poste vers −Z, haut +Y. */
		public static final Controls IDLE = new Controls(0.0, 0.0, 0.0, 0.0, false, true, false, 1.0, 0.0, 0.0, -1.0, 0.0, 1.0, 0.0, 0.0);
	}

	private WheelDrive() {
	}

	/**
	 * Braquage global avancé de {@code dt} vers la consigne {@code target ∈ [−1, 1]} : {@value #STEER_RETURN_RATE}/s tant
	 * qu'il revient vers le centre, {@value #STEER_RATE}/s en s'en écartant ; sans énergie ({@code powered} faux), retour au
	 * centre.
	 */
	public static double steer(double current, double target, boolean powered, double dt) {
		double s = Double.isFinite(current) ? Math.clamp(current, -1.0, 1.0) : 0.0;
		double goal = powered && Double.isFinite(target) ? Math.clamp(target, -1.0, 1.0) : 0.0;
		double remaining = Math.max(0.0, dt);
		if (s != 0.0 && (goal * s <= 0.0 || Math.abs(goal) < Math.abs(s))) {
			// Vers le centre : jusqu'à la consigne si elle est du même côté, sinon jusqu'à 0.
			double stop = goal * s > 0.0 ? goal : 0.0;
			double distance = Math.abs(s - stop);
			double step = STEER_RETURN_RATE * remaining;
			if (distance >= step) {
				return s + Math.signum(stop - s) * step;
			}
			s = stop;
			remaining -= distance / STEER_RETURN_RATE;
		}
		double distance = Math.abs(goal - s);
		double step = STEER_RATE * remaining;
		return distance <= step ? goal : s + Math.signum(goal - s) * step;
	}

	/** Consigne de braquage des touches A/D : composante de {@code moveCommand} le long de la droite du poste. */
	public static double steerInput(Controls controls) {
		double rightX = controls.forwardY() * controls.upZ() - controls.forwardZ() * controls.upY();
		double rightY = controls.forwardZ() * controls.upX() - controls.forwardX() * controls.upZ();
		double rightZ = controls.forwardX() * controls.upY() - controls.forwardY() * controls.upX();
		return Math.clamp(controls.moveX() * rightX + controls.moveY() * rightY + controls.moveZ() * rightZ, -1.0, 1.0);
	}

	/** Réduction du braquage avec la vitesse : {@code clamp(6 / max(v, 6), 0,3, 1)}. */
	public static double speedReduction(double speed) {
		double v = Double.isFinite(speed) ? Math.abs(speed) : 0.0;
		return Math.clamp(STEER_FULL_SPEED / Math.max(v, STEER_FULL_SPEED), STEER_MIN_FACTOR, 1.0);
	}

	/**
	 * Côté de la roue par rapport au centre de masse, le long de l'avant : +1 devant, −1 derrière, 0 à moins de
	 * {@value #CENTER_DEADBAND} bloc (pas de braquage).
	 */
	public static int positionSign(WheelSet.Spec spec, Vector3dc centerOfMass, double forwardX, double forwardY, double forwardZ) {
		double along = (spec.x() - centerOfMass.x()) * forwardX + (spec.y() - centerOfMass.y()) * forwardY
			+ (spec.z() - centerOfMass.z()) * forwardZ;
		return Math.abs(along) < CENTER_DEADBAND ? 0 : along > 0.0 ? 1 : -1;
	}

	/**
	 * Épure de braquage des roues braquées par {@code s} (angles nominaux dans {@code wheels.driveAngles}), WHEELS_DESIGN
	 * « Adhérence en virage ».
	 * <ol>
	 *   <li>Centre de virage commun, sur une latérale du véhicule : position le long de l'avant {@code x_c} et courbure {@code k}
	 *       (inverse de sa distance à l'axe du véhicule) ajustées aux moindres carrés sur {@code tan δ_i = a_i·k − x_c·k} (roue
	 *       ramenée sur l'axe, {@code δ} nominal ; 0 pour une roue qui ne braque pas, dont l'essieu fixe alors le centre). Quatre
	 *       roues braquées symétriquement : le centre est sur la latérale du centre de masse, comme avant.</li>
	 *   <li>Chaque roue vise ce centre depuis sa vraie position : {@code tan δ_i = (a_i·k − x_c·k)/(1 − y_i·k)} (épure
	 *       d'Ackermann : la roue intérieure braque plus que l'extérieure, aucune ne ripe contre les autres) ; la courbure est
	 *       réduite (centre écarté) jusqu'à ce qu'aucune roue ne dépasse son angle nominal : la plus braquée le garde.</li>
	 *   <li>Courbure bornée par l'adhérence : {@code v²·k ≤ }{@value #LATERAL_GRIP_SHARE}{@code ·μ·g} ({@code μ} moyen réglé des
	 *       roues, {@code g} de référence), {@code × }{@value #BRAKING_GRIP_SHARE} quand un frein serre ; à basse vitesse (sous ≈ 6 m/s
	 *       pour le rover) le braquage plein reste permis, au-delà le véhicule suit la trajectoire qu'il peut tenir au lieu de glisser
	 *       (sur la glace, l'adhérence réelle est bien plus faible : il glisse).</li>
	 * </ol>
	 */
	private static void steerGeometry(WheelSet wheels, double speed, double gripShare) {
		byte[] roles = wheels.driveRoles;
		double[] along = wheels.driveAlong;
		double[] across = wheels.driveAcross;
		double[] angles = wheels.driveAngles;
		int n = 0;
		double sumA = 0.0;
		double sumAA = 0.0;
		double sumT = 0.0;
		double sumAT = 0.0;
		double friction = 0.0;
		for (int i = 0; i < wheels.size(); i++) {
			if (roles[i] == ROLE_NONE) {
				continue;
			}
			double a = along[i];
			double t = roles[i] == ROLE_STEERED ? Math.tan(angles[i]) : 0.0;
			n++;
			sumA += a;
			sumAA += a * a;
			sumT += t;
			sumAT += a * t;
			friction += wheels.spec(i).friction();
		}
		double determinant = sumAA * n - sumA * sumA;
		double k;
		double m;
		if (determinant > 1.0e-9 * Math.max(1.0, sumAA * n)) {
			k = (n * sumAT - sumA * sumT) / determinant;
			m = (sumA * sumAT - sumAA * sumT) / determinant;
		} else if (sumAA > 1.0e-12) {
			// Roues toutes à la même position le long de l'avant : centre sur la latérale du centre de masse.
			k = sumAT / sumAA;
			m = 0.0;
		} else {
			return;
		}
		// Aucune roue au-delà de son angle nominal : la courbure (et x_c·k avec elle) est réduite d'un facteur commun.
		double scale = 1.0;
		for (int i = 0; i < wheels.size(); i++) {
			if (roles[i] != ROLE_STEERED) {
				continue;
			}
			double limit = Math.abs(Math.tan(angles[i]));
			double denominator = Math.abs(along[i] * k - m) + limit * across[i] * k;
			if (denominator > 0.0) {
				scale = Math.min(scale, limit / denominator);
			}
		}
		// Accélération latérale demandée bornée par l'adhérence.
		double grip = LATERAL_GRIP_SHARE * gripShare * (friction / n) * REFERENCE_GRAVITY;
		double demand = speed * speed * Math.abs(k) * scale;
		if (Double.isFinite(speed) && demand > grip && demand > 0.0) {
			scale *= grip / demand;
		}
		for (int i = 0; i < wheels.size(); i++) {
			if (roles[i] != ROLE_STEERED) {
				continue;
			}
			double numerator = scale * (along[i] * k - m);
			double denominator = 1.0 - scale * across[i] * k;
			angles[i] = denominator > 0.0 ? Math.atan2(numerator, denominator) : angles[i];
		}
	}

	/**
	 * Commandes du tick de chaque roue du jeu {@code wheels} (centre de masse {@code centerOfMass}, repère du corps).
	 * <ul>
	 *   <li>Sens de roulement {@code f0} orienté vers l'avant du poste (vers la droite pour une roue « en crabe »).</li>
	 *   <li>Braquage (roues qui braquent, avec énergie) : forçage {@code o ≠ 0} → {@code o × braquage max × côté} (instantané, sans
	 *       réduction ; côté +1 au centre) ; sinon, roues non « en crabe », angle nominal {@code s × braquage max × côté × réduction(v)}
	 *       puis épure de braquage ({@link #steerGeometry} : centre de virage commun, roue intérieure à l'angle nominal, accélération
	 *       latérale bornée par l'adhérence). Inversé si la roue l'est. Les roues derrière le centre de masse braquent donc à
	 *       l'opposé de celles de devant.</li>
	 *   <li>Propulsion : forçage {@code p ≠ 0} (même sans pilote), sinon {@code moveCommand · f0} (W/S pour les roues
	 *       ordinaires, A/D pour les roues « en crabe ») ; inversée si la roue l'est.</li>
	 *   <li>Mode : frein (Espace), frein permanent et frein à main (roues qui l'autorisent) → {@link Mode#BRAKE} ; frein à main sur
	 *       une roue qui ne l'autorise pas → {@link Mode#FREE} ; propulsion active, commande non nulle et énergie →
	 *       {@link Mode#MOTOR} ; les autres roulent libres si une roue propulse, sinon freinent si les amortisseurs sont actifs
	 *       ({@link Mode#DAMPENER_BRAKE}), libres sinon.</li>
	 * </ul>
	 */
	public static void apply(WheelSet wheels, Controls controls, Vector3dc centerOfMass) {
		double fx = controls.forwardX();
		double fy = controls.forwardY();
		double fz = controls.forwardZ();
		double rightX = fy * controls.upZ() - fz * controls.upY();
		double rightY = fz * controls.upX() - fx * controls.upZ();
		double rightZ = fx * controls.upY() - fy * controls.upX();
		double energy = Double.isFinite(controls.energy()) ? Math.clamp(controls.energy(), 0.0, 1.0) : 0.0;
		boolean powered = energy > 0.0;
		double reduction = speedReduction(controls.speed());
		double[] f0 = wheels.driveF0;
		Mode[] modes = wheels.driveModes;
		double[] drives = wheels.driveCommands;
		double[] angles = wheels.driveAngles;
		java.util.Arrays.fill(modes, null);
		java.util.Arrays.fill(drives, 0.0);
		boolean anyMotor = false;
		byte[] roles = wheels.driveRoles;
		double[] along = wheels.driveAlong;
		double[] across = wheels.driveAcross;
		boolean anySteered = false;
		for (int i = 0; i < wheels.size(); i++) {
			WheelSet.Spec spec = wheels.spec(i);
			boolean crab = WheelGeometry.orientedRolling(spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), fx, fy, fz,
				rightX, rightY, rightZ, f0);
			wheels.orient(i, f0[0], f0[1], f0[2]);

			double angle = 0.0;
			roles[i] = ROLE_NONE;
			int side = positionSign(spec, centerOfMass, fx, fy, fz);
			if (spec.steering() && powered) {
				double invert = spec.invertSteering() ? -1.0 : 1.0;
				if (spec.steeringOverride() != 0.0) {
					angle = spec.steeringOverride() * spec.maxSteer() * (side == 0 ? 1 : side) * invert;
				} else if (!crab) {
					// Angle nominal sans l'inversion : l'épure le calcule comme pour une roue ordinaire, l'inversion en prend le miroir.
					angle = controls.steer() * spec.maxSteer() * side * reduction;
					// Roue au droit du centre de masse ou sans braquage (s nul, braquage max réglé à 0) : fixe pour l'épure.
					roles[i] = angle != 0.0 ? ROLE_STEERED : ROLE_FIXED;
					anySteered |= angle != 0.0;
				}
			} else if (!crab && spec.steeringOverride() == 0.0) {
				// Roue qui ne braque pas (braquage coupé) : son essieu fixe le centre de virage.
				roles[i] = ROLE_FIXED;
			}
			if (roles[i] != ROLE_NONE) {
				double ox = spec.x() - centerOfMass.x();
				double oy = spec.y() - centerOfMass.y();
				double oz = spec.z() - centerOfMass.z();
				double lateral = WheelGeometry.lateralOffset(spec.size());
				along[i] = ox * fx + oy * fy + oz * fz;
				across[i] = (ox + spec.axisX() * lateral) * rightX + (oy + spec.axisY() * lateral) * rightY + (oz + spec.axisZ() * lateral) * rightZ;
			}
			angles[i] = angle;
		}
		if (anySteered) {
			steerGeometry(wheels, controls.speed(), controls.brake() || controls.handbrake() ? BRAKING_GRIP_SHARE : 1.0);
		}
		for (int i = 0; i < wheels.size(); i++) {
			if (roles[i] == ROLE_STEERED && wheels.spec(i).invertSteering()) {
				angles[i] = -angles[i];
			}
		}
		for (int i = 0; i < wheels.size(); i++) {
			WheelSet.Spec spec = wheels.spec(i);
			wheels.orientedRolling(i, f0);
			double command = spec.propulsionOverride() != 0.0 ? spec.propulsionOverride()
				: controls.moveX() * f0[0] + controls.moveY() * f0[1] + controls.moveZ() * f0[2];
			command = Double.isFinite(command) ? Math.clamp(command, -1.0, 1.0) : 0.0;
			if (spec.invertPropulsion()) {
				command = -command;
			}
			if (controls.brake() || spec.permanentBrake() || controls.handbrake() && spec.handbrakeAllowed()) {
				modes[i] = Mode.BRAKE;
			} else if (controls.handbrake()) {
				modes[i] = Mode.FREE;
			} else if (spec.propulsion() && powered && Math.abs(command) > DRIVE_EPSILON) {
				modes[i] = Mode.MOTOR;
				drives[i] = command;
				anyMotor = true;
			}
		}
		Mode idle = anyMotor || !controls.dampeners() ? Mode.FREE : Mode.DAMPENER_BRAKE;
		for (int i = 0; i < wheels.size(); i++) {
			wheels.command(i, modes[i] != null ? modes[i] : idle, drives[i], angles[i]);
		}
		wheels.setEnergy(energy);
	}
}
