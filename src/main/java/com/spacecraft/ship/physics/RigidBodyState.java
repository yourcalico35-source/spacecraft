package com.spacecraft.ship.physics;

import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * État cinématique d'un corps rigide (mutable, une instance par vaisseau).
 * Unités : mètres (= blocs), m/s, rad/s ; la vitesse angulaire est exprimée dans le repère monde.
 */
public final class RigidBodyState {
	/** Position monde du centre de masse. */
	public final Vector3d position = new Vector3d();
	/** Orientation local → monde (unitaire). */
	public final Quaterniond rotation = new Quaterniond();
	/** Vitesse linéaire (m/s). */
	public final Vector3d velocity = new Vector3d();
	/** Vitesse angulaire, repère monde (rad/s). */
	public final Vector3d angularVelocity = new Vector3d();

	public boolean isAtRest(double linearThreshold, double angularThreshold) {
		return velocity.lengthSquared() <= linearThreshold * linearThreshold
			&& angularVelocity.lengthSquared() <= angularThreshold * angularThreshold;
	}

	public void stop() {
		velocity.zero();
		angularVelocity.zero();
	}
}
