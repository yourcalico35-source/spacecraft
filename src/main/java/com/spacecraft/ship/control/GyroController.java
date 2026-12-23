package com.spacecraft.ship.control;

import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Couple des gyroscopes (ARCHITECTURE §3.3), logique pure : régulateur proportionnel vers la vitesse angulaire
 * cible, {@code τ = I·(ω_cible − ω)/τ_g}, borné par axe à {@code ±τ_max}. Sans entrée la cible est nulle : les
 * gyroscopes freinent la rotation, comme dans Space Engineers. La vitesse visée à pleine commande croît avec l'autorité des
 * gyroscopes ({@link #turnRate}) : un vaisseau dont les gyroscopes suivent déjà la consigne de base gagne encore en vitesse
 * de rotation à chaque gyroscope ajouté.
 */
public final class GyroController {
	/** Constante de temps de la régulation (s) : la consigne est atteinte en quelques dixièmes de seconde. */
	public static final double RESPONSE_TIME = 0.15;

	private GyroController() {
	}

	/**
	 * Vitesse de rotation à pleine commande autour d'un axe (rad/s), selon l'autorité des gyroscopes {@code α = τ_max / I_axe} :
	 * {@code base} tant que α ne dépasse pas {@code base / RESPONSE_TIME} (le couple suffit tout juste à suivre la consigne de
	 * base dans le temps de réponse ; en dessous, c'est l'accélération qui limite), puis {@code base·√(α·RESPONSE_TIME/base)}
	 * (4 fois plus de couple, 2 fois plus vite), jamais plus que {@code cap}.
	 *
	 * @param axisInertia moment d'inertie autour de l'axe (kg·m²)
	 */
	public static double turnRate(double maxTorque, double axisInertia, double base, double cap) {
		double authority = axisInertia > 0.0 ? maxTorque / axisInertia : 0.0;
		return Math.min(cap, base * Math.sqrt(Math.max(1.0, authority * RESPONSE_TIME / base)));
	}

	/**
	 * Consigne de rotation : {@code command} (commande du pilote dans le repère local, composantes dans [-1, 1]) devient, axe
	 * par axe, une vitesse angulaire visée en rad/s ({@link #turnRate}, avec le moment d'inertie de chaque axe local).
	 */
	public static Vector3d pilotTarget(Vector3d command, Matrix3dc inertia, double maxTorque, double base, double cap) {
		return command.set(command.x * turnRate(maxTorque, inertia.m00(), base, cap), command.y * turnRate(maxTorque, inertia.m11(), base, cap),
			command.z * turnRate(maxTorque, inertia.m22(), base, cap));
	}

	/**
	 * @param targetOmega vitesse angulaire visée, repère local (rad/s)
	 * @param omega       vitesse angulaire actuelle, repère local (rad/s)
	 * @param inertia     tenseur d'inertie autour du centre de masse, repère local (kg·m²)
	 * @param maxTorque   couple maximal par axe (N·m), déjà multiplié par l'énergie disponible
	 * @param torque      sortie : couple, repère local (N·m)
	 * @return sollicitation des gyroscopes dans [0, 1] (plus grande composante rapportée au maximum)
	 */
	public static double torque(Vector3dc targetOmega, Vector3dc omega, Matrix3dc inertia, double maxTorque, Vector3d torque) {
		return torque(targetOmega, omega, inertia, maxTorque, -1, torque);
	}

	/**
	 * Comme {@link #torque(Vector3dc, Vector3dc, Matrix3dc, double, Vector3d)}, l'axe local {@code freeAxis} (0, 1, 2) laissé libre :
	 * aucune correction de vitesse ni aucun couple autour de lui (lacet d'un véhicule dont les roues touchent, WHEELS_DESIGN) ;
	 * {@code freeAxis = −1} : tous les axes régulés, calcul identique.
	 */
	public static double torque(Vector3dc targetOmega, Vector3dc omega, Matrix3dc inertia, double maxTorque, int freeAxis, Vector3d torque) {
		if (maxTorque <= 0.0) {
			torque.zero();
			return 0.0;
		}
		targetOmega.sub(omega, torque);
		if (freeAxis >= 0) {
			torque.setComponent(freeAxis, 0.0);
		}
		inertia.transform(torque);
		torque.div(RESPONSE_TIME);
		double usage = 0.0;
		for (int axis = 0; axis < 3; axis++) {
			double value = axis == freeAxis ? 0.0 : Math.clamp(torque.get(axis), -maxTorque, maxTorque);
			torque.setComponent(axis, value);
			usage = Math.max(usage, Math.abs(value) / maxTorque);
		}
		return usage;
	}
}
