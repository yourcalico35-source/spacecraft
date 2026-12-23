package com.spacecraft.ship.control;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.physics.RigidBodyState;
import org.joml.Matrix3dc;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Forces de commande d'un sous-pas (P8, lot E), logique pure commune au serveur ({@link ShipController}) et au modèle de vol
 * client ({@link PredictedFlight}) : poussée allouée sur les 6 groupes ({@link ThrustAllocator}, amortisseurs et
 * compensation de la gravité compris), appliquée au centre de masse, et couple des gyroscopes ({@link GyroController}).
 * Un seul chemin de calcul : la prédiction donne exactement les forces du serveur, aux mêmes paramètres.
 *
 * <p>Une instance porte ses vecteurs de travail : une par fil (le client et le serveur intégré tournent en même temps).
 */
public final class FlightForces {
	private final Vector3d velocityLocal = new Vector3d();
	private final Vector3d gravityLocal = new Vector3d();
	private final Vector3d targetLocal = new Vector3d();
	private final Vector3d omegaLocal = new Vector3d();
	private final Vector3d forceLocal = new Vector3d();
	private final Vector3d torqueLocal = new Vector3d();

	/**
	 * Ajoute à {@code force} et {@code torque} (repère monde) la poussée et le couple de commande pour l'état {@code state}.
	 *
	 * @param moveCommand consigne de translation, repère local (composantes dans [-1, 1])
	 * @param targetOmega vitesse angulaire visée, repère local (rad/s)
	 * @param maxThrust   poussée disponible par direction de poussée (N)
	 * @param maxTorque   couple maximal par axe (N·m)
	 * @param dampeners   amortisseurs inertiels actifs
	 * @param mass        masse vue par le contrôleur (kg)
	 * @param inertia     tenseur d'inertie autour du centre de masse, repère local
	 * @param gravity     gravité monde à compenser par les amortisseurs, ou null (gravité désactivée, patins au sol)
	 * @param throttle    sortie : sollicitation de chaque groupe de propulseurs
	 * @return sollicitation des gyroscopes dans [0, 1]
	 */
	public double accumulate(Vector3dc moveCommand, Vector3dc targetOmega, double[] maxThrust, double maxTorque, boolean dampeners,
			double mass, Matrix3dc inertia, RigidBodyState state, @Nullable Vector3dc gravity, double[] throttle, Vector3d force,
			Vector3d torque) {
		return accumulate(moveCommand, targetOmega, maxThrust, maxTorque, dampeners, mass, inertia, state, gravity, -1, throttle, force, torque);
	}

	/**
	 * Comme la méthode précédente, l'axe local {@code freeYawAxis} (0, 1, 2) laissé libre par les gyroscopes
	 * ({@link GyroController#torque(Vector3dc, Vector3dc, Matrix3dc, double, int, Vector3d)}) : lacet d'un véhicule dont les roues
	 * touchent, sans commande de lacet (WHEELS_DESIGN, « Commandes ») ; −1 : calcul identique.
	 */
	public double accumulate(Vector3dc moveCommand, Vector3dc targetOmega, double[] maxThrust, double maxTorque, boolean dampeners,
			double mass, Matrix3dc inertia, RigidBodyState state, @Nullable Vector3dc gravity, int freeYawAxis, double[] throttle,
			Vector3d force, Vector3d torque) {
		return accumulate(moveCommand, targetOmega, maxThrust, maxTorque, dampeners, mass, inertia, state, gravity, freeYawAxis, null, throttle,
			force, torque);
	}

	/**
	 * Comme la méthode précédente, avec une consigne de vitesse {@code targetVelocity} (repère monde, m/s ; pilote automatique,
	 * REMOTE_CONTROL_DESIGN lot 5) ramenée au repère local à chaque sous-pas, que les amortisseurs rejoignent sur les axes sans
	 * entrée ({@link ThrustAllocator#allocate(Vector3dc, double[], boolean, double, Vector3dc, Vector3dc, Vector3dc, double[], Vector3d)}) ;
	 * null : calcul identique.
	 */
	public double accumulate(Vector3dc moveCommand, Vector3dc targetOmega, double[] maxThrust, double maxTorque, boolean dampeners,
			double mass, Matrix3dc inertia, RigidBodyState state, @Nullable Vector3dc gravity, int freeYawAxis,
			@Nullable Vector3dc targetVelocity, double[] throttle, Vector3d force, Vector3d torque) {
		Quaterniondc rotation = state.rotation;
		rotation.transformInverse(state.velocity, velocityLocal);
		if (gravity != null) {
			rotation.transformInverse(gravity, gravityLocal);
		} else {
			gravityLocal.zero();
		}
		Vector3dc target = null;
		if (targetVelocity != null) {
			target = rotation.transformInverse(targetVelocity, targetLocal);
		}
		ThrustAllocator.allocate(moveCommand, maxThrust, dampeners, mass, velocityLocal, gravityLocal, target, throttle, forceLocal);
		force.add(rotation.transform(forceLocal));

		rotation.transformInverse(state.angularVelocity, omegaLocal);
		double gyroUsage = GyroController.torque(targetOmega, omegaLocal, inertia, maxTorque, freeYawAxis, torqueLocal);
		torque.add(rotation.transform(torqueLocal));
		return gyroUsage;
	}

	/**
	 * Consignes du pilote dans le repère du vaisseau, comme au début de chaque tick serveur ({@code ShipController#prepare}) :
	 * la vitesse de rotation visée dépend du couple des gyroscopes et de l'inertie ({@link GyroController#pilotTarget}).
	 */
	public static void commands(PilotInput input, ShapeOrientation orientation, double maxTorque, Matrix3dc inertia, Vector3d moveCommand,
			Vector3d targetOmega) {
		SeatFrame.moveToLocal(input, orientation, moveCommand);
		GyroController.pilotTarget(SeatFrame.rotationToLocal(input, orientation, targetOmega), inertia, maxTorque,
			ShipController.PILOT_ANGULAR_SPEED, ShipSettings.maxAngularSpeed);
	}
}
