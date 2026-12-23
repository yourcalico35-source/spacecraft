package com.spacecraft.ship.control;

import java.util.Arrays;
import net.minecraft.core.Direction;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Allocation de la poussée sur les 6 groupes directionnels d'un vaisseau (ARCHITECTURE §3.3), logique pure.
 *
 * <p>Les propulseurs sont regroupés par direction de poussée (sens de la force exercée sur le vaisseau, opposé à la
 * tuyère), repère local. Pour chaque axe local :
 * <ul>
 *   <li>avec une entrée pilote {@code u ≠ 0} : {@code F = u·Fmax(signe)} ;</li>
 *   <li>sans entrée, amortisseurs actifs : {@code F = −m·(v/τ_d + g)}, régulateur proportionnel qui annule la vitesse
 *       en environ {@code τ_d} et compense la gravité (vol stationnaire) ; avec une consigne de vitesse {@code v_c} (pilote
 *       automatique, REMOTE_CONTROL_DESIGN lot 5), {@code F = −m·((v − v_c)/τ_d + g)} : la vitesse rejoint la consigne ;</li>
 *   <li>sinon rien ;</li>
 * </ul>
 * puis bornage par la poussée disponible dans le sens voulu. La poussée est appliquée au centre de masse.
 */
public final class ThrustAllocator {
	/** Constante de temps des amortisseurs inertiels (s). */
	public static final double DAMPENER_TIME = 0.3;
	/** En dessous, une entrée d'axe est considérée comme nulle (les amortisseurs reprennent la main). */
	public static final double INPUT_DEADZONE = 1.0e-3;

	private static final Direction[] POSITIVE = {Direction.EAST, Direction.UP, Direction.SOUTH};
	private static final Direction[] NEGATIVE = {Direction.WEST, Direction.DOWN, Direction.NORTH};

	private ThrustAllocator() {
	}

	/**
	 * @param command    consigne par axe local, composantes dans [-1, 1]
	 * @param maxThrust  poussée disponible par direction de poussée, indexée par {@link Direction#ordinal()} (N), déjà
	 *                   multipliée par l'efficacité et l'énergie disponible
	 * @param dampeners  amortisseurs inertiels actifs
	 * @param mass       masse du vaisseau (kg)
	 * @param velocity   vitesse du centre de masse, repère local (m/s)
	 * @param gravity    gravité naturelle, repère local (m/s²)
	 * @param throttle   sortie : fraction utilisée de chaque groupe, indexée comme {@code maxThrust}
	 * @param force      sortie : force totale, repère local (N)
	 * @return {@code force}
	 */
	public static Vector3d allocate(Vector3dc command, double[] maxThrust, boolean dampeners, double mass,
			Vector3dc velocity, Vector3dc gravity, double[] throttle, Vector3d force) {
		return allocate(command, maxThrust, dampeners, mass, velocity, gravity, null, throttle, force);
	}

	/**
	 * Comme la méthode précédente, avec une consigne de vitesse {@code targetVelocity} (repère local, m/s) que les amortisseurs
	 * rejoignent sur les axes sans entrée, au lieu de l'arrêt (pilote automatique) ; null : calcul identique.
	 */
	public static Vector3d allocate(Vector3dc command, double[] maxThrust, boolean dampeners, double mass, Vector3dc velocity,
			Vector3dc gravity, @Nullable Vector3dc targetVelocity, double[] throttle, Vector3d force) {
		Arrays.fill(throttle, 0.0);
		force.zero();
		for (int axis = 0; axis < 3; axis++) {
			double input = command.get(axis);
			Direction positive = POSITIVE[axis];
			Direction negative = NEGATIVE[axis];
			double capacityPositive = Math.max(0.0, maxThrust[positive.ordinal()]);
			double capacityNegative = Math.max(0.0, maxThrust[negative.ordinal()]);
			double requested;
			if (Math.abs(input) > INPUT_DEADZONE) {
				requested = input * (input > 0.0 ? capacityPositive : capacityNegative);
			} else if (dampeners) {
				double error = targetVelocity == null ? velocity.get(axis) : velocity.get(axis) - targetVelocity.get(axis);
				requested = -mass * (error / DAMPENER_TIME + gravity.get(axis));
			} else {
				requested = 0.0;
			}
			if (requested > 0.0 && capacityPositive > 0.0) {
				double applied = Math.min(requested, capacityPositive);
				throttle[positive.ordinal()] = applied / capacityPositive;
				force.setComponent(axis, applied);
			} else if (requested < 0.0 && capacityNegative > 0.0) {
				double applied = Math.min(-requested, capacityNegative);
				throttle[negative.ordinal()] = applied / capacityNegative;
				force.setComponent(axis, -applied);
			}
		}
		return force;
	}
}
