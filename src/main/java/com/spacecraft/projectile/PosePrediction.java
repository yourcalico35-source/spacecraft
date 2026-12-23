package com.spacecraft.projectile;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Pose prédite d'un vaisseau à la fin du tick (docs/PROJECTILES_DESIGN.md §2), pure : pendant le tick des entités, le vaisseau
 * est encore à sa pose P (instantané), la physique ({@code END_LEVEL_TICK}) l'amènera à Q. Q est extrapolée à vitesses
 * constantes, comme l'intégrateur ({@link ShipPhysics#integratePose}) : {@code position + v·dt}, rotation {@code exp(½·ω·dt) ⊗ R},
 * centre de masse inchangé. L'écart à la vraie pose (accélération, contacts) est au plus {@code ½·a·dt²} ; la règle du départ
 * intérieur des projectiles en fait un arrêt, jamais une traversée.
 */
public final class PosePrediction {
	/** Durée d'un tick (s). */
	public static final double TICK = ShipPhysics.TICK_SECONDS;
	private static final double EPSILON = 1.0e-12;

	private PosePrediction() {
	}

	/**
	 * Pose {@code pose} avancée de {@code dt} secondes à la vitesse {@code velocity} (m/s) et la vitesse angulaire
	 * {@code angularVelocity} (rad/s), toutes deux monde. Sans mouvement, la même instance.
	 */
	public static ShipTransform predict(ShipTransform pose, Vector3dc velocity, Vector3dc angularVelocity, double dt) {
		boolean moves = velocity.lengthSquared() > EPSILON * EPSILON;
		double speed = angularVelocity.length();
		boolean turns = speed > EPSILON;
		if (!moves && !turns || dt == 0.0) {
			return pose;
		}
		Vector3d position = new Vector3d(velocity).mul(dt).add(pose.position());
		Quaterniond rotation = new Quaterniond(pose.rotation());
		if (turns) {
			rotation.premul(new Quaterniond().rotationAxis(speed * dt, angularVelocity.x() / speed, angularVelocity.y() / speed,
				angularVelocity.z() / speed));
		}
		return new ShipTransform(position, rotation, pose.centerOfMass());
	}
}
