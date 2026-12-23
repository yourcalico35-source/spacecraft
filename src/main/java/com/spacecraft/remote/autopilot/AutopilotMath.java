package com.spacecraft.remote.autopilot;

import com.spacecraft.combat.MissileGuidance;
import com.spacecraft.ship.control.ThrustAllocator;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Calculs du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5), logique pure : vitesse visée vers le but ({@link #desiredVelocity}),
 * freinage disponible ({@link #brakeAcceleration}), rotation visée ({@link #angularCommand}) et, au lot 7, point d'interception d'une
 * cible mobile ({@link #interceptAim}).
 */
public final class AutopilotMath {
	/** Part du freinage disponible qu'on s'autorise pour arriver (marge : poussée qui varie, gravité, rotation en route). */
	public static final double BRAKE_MARGIN = 0.8;
	/** Gain de la rotation près du but (1/s) : ω = k·angle, sous la vitesse permise par le freinage angulaire. */
	public static final double TURN_GAIN = 1.5;
	/** Zone morte de la rotation (rad) : 0,5°. */
	public static final double TURN_DEADZONE = Math.toRadians(0.5);
	/** Rayon d'arrivée à un point (m) : à cette distance au plus et sous {@link #ARRIVAL_SPEED}, le point est atteint. */
	public static final double ARRIVAL_RADIUS = 2.0;
	/** Vitesse (m/s) sous laquelle un vaisseau dans le rayon d'arrivée a atteint son point. */
	public static final double ARRIVAL_SPEED = 0.5;
	/** Gravité (m/s²) à partir de laquelle le pilote automatique vole à plat (haut contre la gravité). */
	public static final double LEVEL_GRAVITY = 0.5;
	/** But à moins de cet angle de la verticale (rad, 5°) : en gravité, le cap est gardé. */
	public static final double VERTICAL_CONE = Math.toRadians(5.0);
	/** Près du but (m) : le cap est gardé, le vaisseau ne tourne plus vers un but qu'il pourrait dépasser de peu. */
	public static final double HOLD_DISTANCE = 4.0;
	/** Vitesse angulaire visée au plus (rad/s), celle du pilote à pleine commande de rotation. */
	public static final double MAX_TURN_RATE = 1.0;
	/** Ticks d'affilée sans assez de poussée avant la coupure « poussée insuffisante » (démarrage des réacteurs, énergie). */
	public static final int STARVED_TICKS = 20;
	/** Freinage (m/s²) sous lequel le vaisseau ne peut pas s'arrêter au but : poussée insuffisante. */
	public static final double MIN_BRAKE = 1.0e-3;
	/**
	 * Composante d'un vecteur unitaire sous laquelle un axe ne compte pas dans le freinage : sin 1°, au-dessus de la zone morte de la
	 * rotation (revue du lot 5, I-1 : le reste laissé par la zone morte vers un axe sans propulseur ne bloque plus le départ).
	 */
	static final double AXIS_EPSILON = Math.sin(Math.toRadians(1.0));
	/** Décalage (m) sur un axe du but qui ne demande pas de freinage sur cet axe : la moitié du rayon d'arrivée. */
	public static final double LATERAL_TOLERANCE = 0.5 * ARRIVAL_RADIUS;

	private static final Direction[] POSITIVE = {Direction.EAST, Direction.UP, Direction.SOUTH};
	private static final Direction[] NEGATIVE = {Direction.WEST, Direction.DOWN, Direction.NORTH};

	private AutopilotMath() {
	}

	/** Décélération planifiée au plus (m/s², 3 g) : un drone très puissant freine encore sur plusieurs ticks (consigne posée par tick). */
	public static final double MAX_PLANNED_DECELERATION = 30.0;
	/** Temps de réponse des amortisseurs qui suivent la consigne ({@link ThrustAllocator#DAMPENER_TIME}). */
	public static final double RESPONSE_TIME = ThrustAllocator.DAMPENER_TIME;

	/** Horizon de l'interception du mode cible (s, lot 7) : au-delà, anticipation à la vitesse de croisière ({@link MissileGuidance#aimPoint}). */
	public static final double INTERCEPT_HORIZON = 30.0;

	/**
	 * Point d'interception (monde, dans {@code dest}) du mode cible (lot 7) : la cible en {@code target} à {@code targetVelocity} (m/s,
	 * mouvement uniforme), le vaisseau en {@code position}, qui va à {@code speed} m/s et accélère de {@code acceleration} m/s² (poussée
	 * avant / masse) jusqu'à {@code cap} m/s : {@link MissileGuidance#aimPoint} avec un tireur immobile (la vitesse du vaisseau est
	 * dans {@code speed}), horizon {@value #INTERCEPT_HORIZON} s ; sans solution (cible qui fuit plus vite), anticipation à la vitesse de
	 * croisière. Cible immobile, ou résultat non fini : la cible elle-même.
	 */
	public static Vector3d interceptAim(Vector3dc position, Vector3dc target, Vector3dc targetVelocity, double speed, double acceleration,
			double cap, Vector3d dest) {
		if (targetVelocity.lengthSquared() < 1.0e-12) {
			return dest.set(target);
		}
		Vec3 aim = MissileGuidance.aimPoint(new Vec3(position.x(), position.y(), position.z()), Vec3.ZERO, new Vec3(target.x(), target.y(),
			target.z()), new Vec3(targetVelocity.x(), targetVelocity.y(), targetVelocity.z()), Math.max(0.0, speed), Math.max(0.0, acceleration),
			Math.max(0.0, cap), INTERCEPT_HORIZON);
		if (!Double.isFinite(aim.x) || !Double.isFinite(aim.y) || !Double.isFinite(aim.z)) {
			return dest.set(target);
		}
		return dest.set(aim.x, aim.y, aim.z);
	}

	/** Décélération planifiée vers le but : {@value #BRAKE_MARGIN} du freinage disponible, au plus {@value #MAX_PLANNED_DECELERATION} m/s². */
	public static double plannedDeceleration(double brakeAcceleration) {
		return Math.min(BRAKE_MARGIN * Math.max(0.0, brakeAcceleration), MAX_PLANNED_DECELERATION);
	}

	/**
	 * Vitesse visée (m/s) à {@code distance} m du but : sans éperon, {@code v = min(vmax, √(2·a·max(0, d − r/2)))}, {@code a} la
	 * décélération planifiée ({@link #plannedDeceleration} : 0,8 du freinage, bornée), nulle à moins d'un demi-rayon d'arrivée ; avec
	 * éperon (lot 7, cible à percuter), {@code vmax} sans freiner.
	 */
	public static double desiredSpeed(double distance, double maxSpeed, double brakeAcceleration, double arrivalRadius, boolean ram) {
		if (!(maxSpeed > 0.0) || !(distance > 0.0)) {
			return 0.0;
		}
		if (ram) {
			return maxSpeed;
		}
		double braking = Math.max(0.0, distance - arrivalRadius / 2.0);
		return Math.min(maxSpeed, Math.sqrt(2.0 * plannedDeceleration(brakeAcceleration) * braking));
	}

	/**
	 * Consigne de vitesse (monde, dans {@code dest}) de {@code position}, à la vitesse {@code velocity}, vers {@code goal} : direction
	 * du but, norme {@link #desiredSpeed}, moins, en phase de freinage (sous {@code vmax}), une avance {@code τ·a·min(1, v∥/v)} : les
	 * amortisseurs suivent la consigne avec un retard {@link #RESPONSE_TIME} ; la vitesse du profil baisse de {@code a·v∥/v} par seconde
	 * quand le vaisseau avance à {@code v∥} vers le but, la consigne la devance d'autant (rien à l'arrêt : il part vers le but). Nulle
	 * au but.
	 */
	public static Vector3d desiredVelocity(Vector3dc position, Vector3dc velocity, Vector3dc goal, double maxSpeed, double brakeAcceleration,
			double arrivalRadius, boolean ram, Vector3d dest) {
		goal.sub(position, dest);
		double distance = dest.length();
		if (distance < 1.0e-9) {
			return dest.zero();
		}
		double speed = desiredSpeed(distance, maxSpeed, brakeAcceleration, arrivalRadius, ram);
		if (!ram && speed > 0.0 && speed < maxSpeed) {
			double along = velocity.dot(dest) / distance;
			speed -= RESPONSE_TIME * plannedDeceleration(brakeAcceleration) * Math.clamp(along / speed, 0.0, 1.0);
		}
		return dest.mul(speed / distance);
	}

	/**
	 * Décélération (m/s²) que les propulseurs peuvent donner contre un déplacement de direction unitaire {@code directionLocal}
	 * (repère du vaisseau), prudente : axe par axe, la poussée qui s'oppose au déplacement ({@code maxThrust}, indexée par
	 * {@link Direction#ordinal()}, divisée par la masse), plus la gravité locale {@code gravityLocal} si elle freine aussi sur cet
	 * axe (moins si elle pousse), ramenée à la direction par sa composante ; la plus petite des valeurs des axes concernés, jamais
	 * négative. Zéro sans masse ou sans direction.
	 */
	public static double brakeAcceleration(double[] maxThrust, double mass, Vector3dc directionLocal, Vector3dc gravityLocal) {
		return brakeAcceleration(maxThrust, mass, directionLocal, gravityLocal, AXIS_EPSILON);
	}

	/**
	 * Comme {@link #brakeAcceleration(double[], double, Vector3dc, Vector3dc)}, les axes de composante sous {@code ignored} laissés
	 * de côté, sauf le plus grand (toujours compté) : voir {@link #ignoredComponent}.
	 */
	public static double brakeAcceleration(double[] maxThrust, double mass, Vector3dc directionLocal, Vector3dc gravityLocal, double ignored) {
		if (!(mass > 0.0)) {
			return 0.0;
		}
		int dominant = Math.abs(directionLocal.x()) >= Math.abs(directionLocal.y())
			? (Math.abs(directionLocal.x()) >= Math.abs(directionLocal.z()) ? 0 : 2)
			: (Math.abs(directionLocal.y()) >= Math.abs(directionLocal.z()) ? 1 : 2);
		double best = Double.POSITIVE_INFINITY;
		for (int axis = 0; axis < 3; axis++) {
			double component = directionLocal.get(axis);
			if (Math.abs(component) < AXIS_EPSILON || (axis != dominant && Math.abs(component) < ignored)) {
				continue;
			}
			// Freiner un déplacement positif demande une poussée négative, et inversement.
			Direction opposing = component > 0.0 ? NEGATIVE[axis] : POSITIVE[axis];
			double brakeSign = component > 0.0 ? -1.0 : 1.0;
			double available = Math.max(0.0, maxThrust[opposing.ordinal()]) / mass + brakeSign * gravityLocal.get(axis);
			best = Math.min(best, Math.max(0.0, available) / Math.abs(component));
		}
		return best == Double.POSITIVE_INFINITY ? 0.0 : best;
	}

	/**
	 * Composante de la direction du but sous laquelle un axe ne compte pas dans le freinage à {@code distance} (m) du but (revue du
	 * lot 5, I-1) : sous sin 1° (reste de la zone morte de la rotation), ou si le décalage sur cet axe (composante × distance) est
	 * sous {@link #LATERAL_TOLERANCE} : un drone sans propulseurs latéraux, cap gardé près du but, arrive quand même dans le rayon
	 * d'arrivée au lieu de s'arrêter faute de pouvoir freiner de côté.
	 */
	public static double ignoredComponent(double distance) {
		return distance > LATERAL_TOLERANCE ? Math.max(AXIS_EPSILON, LATERAL_TOLERANCE / distance) : 1.0;
	}

	/**
	 * Poussée (N) que les propulseurs peuvent donner le long de la direction unitaire {@code directionLocal} : maximum de
	 * {@code F·u} sur la boîte des poussées par axe, {@code Σ |u_i|·Fmax(signe de u_i)}. Sert au vol stationnaire (poussée vers
	 * le haut contre le poids).
	 */
	public static double thrustAlong(double[] maxThrust, Vector3dc directionLocal) {
		double total = 0.0;
		for (int axis = 0; axis < 3; axis++) {
			double component = directionLocal.get(axis);
			Direction push = component > 0.0 ? POSITIVE[axis] : NEGATIVE[axis];
			total += Math.abs(component) * Math.max(0.0, maxThrust[push.ordinal()]);
		}
		return total;
	}

	/**
	 * Accélération angulaire (rad/s²) sûre des gyroscopes : couple maximal par axe divisé par une borne du plus grand moment
	 * d'inertie (norme ligne du tenseur, qui majore sa plus grande valeur propre). Zéro sans couple ou sans inertie.
	 */
	public static double angularAcceleration(double maxTorque, Matrix3dc inertia) {
		double norm = Math.max(Math.abs(inertia.m00()) + Math.abs(inertia.m10()) + Math.abs(inertia.m20()),
			Math.max(Math.abs(inertia.m01()) + Math.abs(inertia.m11()) + Math.abs(inertia.m21()),
				Math.abs(inertia.m02()) + Math.abs(inertia.m12()) + Math.abs(inertia.m22())));
		return maxTorque > 0.0 && norm > 0.0 ? maxTorque / norm : 0.0;
	}

	/**
	 * Rotation visée (rad/s, même repère que les vecteurs donnés, dans {@code dest}) pour amener l'avant {@code forward} sur
	 * {@code wantedForward} et, si {@code wantedUp} n'est pas null, le haut {@code up} sur {@code wantedUp} (vol à plat ; sinon la
	 * plus courte rotation de l'avant, sans roulis). Axe et angle de l'erreur, puis
	 * {@code ω = axe·min(ωmax, √(αmax·angle), k·angle)} ; nulle sous la zone morte de 0,5°. Vecteurs unitaires ; un avant voulu
	 * nul ne commande rien.
	 */
	public static Vector3d angularCommand(Vector3dc forward, Vector3dc up, Vector3dc wantedForward, @Nullable Vector3dc wantedUp, double maxRate,
			double maxAcceleration, Vector3d dest) {
		dest.zero();
		if (wantedForward.lengthSquared() < 1.0e-12) {
			return dest;
		}
		double angle;
		if (wantedUp == null) {
			// Plus courte rotation de l'avant : axe avant × voulu, perpendiculaire à l'avant (aucun roulis).
			forward.cross(wantedForward, dest);
			double sin = dest.length();
			double cos = forward.dot(wantedForward);
			angle = Math.atan2(sin, cos);
			if (sin < 1.0e-9) {
				if (cos > 0.0) {
					return dest.zero();
				}
				// Demi-tour : n'importe quel axe perpendiculaire à l'avant ; le haut l'est.
				dest.set(up);
			}
		} else {
			// Erreur de repère : D·Cᵀ, repères (droite, haut, arrière) actuel C et voulu D, en axe et angle.
			Vector3d right = forward.cross(up, new Vector3d());
			Vector3d wantedRight = wantedForward.cross(wantedUp, new Vector3d());
			// Axe de l'erreur, 2·sin(angle)·axe = Σ cᵢ × dᵢ ; cos(angle) = (Σ cᵢ·dᵢ − 1) / 2.
			Vector3d back = forward.negate(new Vector3d());
			Vector3d wantedBack = wantedForward.negate(new Vector3d());
			Vector3d axis = right.cross(wantedRight, new Vector3d()).add(up.cross(wantedUp, new Vector3d())).add(back.cross(wantedBack,
				new Vector3d()));
			double trace = right.dot(wantedRight) + up.dot(wantedUp) + back.dot(wantedBack);
			double cos = Math.clamp((trace - 1.0) / 2.0, -1.0, 1.0);
			double sin = axis.length() / 2.0;
			angle = Math.atan2(sin, cos);
			if (sin < 1.0e-9) {
				if (cos > 0.0) {
					return dest.zero();
				}
				dest.set(up);
			} else {
				dest.set(axis);
			}
		}
		if (angle < TURN_DEADZONE) {
			return dest.zero();
		}
		double rate = Math.min(maxRate, Math.min(Math.sqrt(Math.max(0.0, maxAcceleration) * angle), TURN_GAIN * angle));
		return dest.normalize(rate);
	}
}
