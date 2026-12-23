package com.spacecraft.ship.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

class ShipPhysicsTest {
	private static final double DT = ShipPhysics.TICK_SECONDS;

	@Test
	void pureRotationKeepsUnitQuaternionAndExactAngle() {
		RigidBodyState state = new RigidBodyState();
		Vector3d omega = new Vector3d(0.3, 0.7, -0.2);
		state.angularVelocity.set(omega);
		int steps = 20 * 60 * 5; // 5 minutes de jeu
		for (int i = 0; i < steps; i++) {
			ShipPhysics.integrate(state, ShipPhysics.Settings.DEFAULT, DT);
			assertEquals(1.0, state.rotation.lengthSquared(), 1.0e-12);
		}
		// Vitesse angulaire constante autour d'un axe fixe : rotation d'angle |ω|·t autour de cet axe.
		double angle = omega.length() * steps * DT;
		Vector3d axis = new Vector3d(omega).normalize();
		Quaterniond expected = new Quaterniond().rotationAxis(angle, axis.x, axis.y, axis.z);
		// q et −q représentent la même rotation.
		double dot = Math.abs(expected.dot(state.rotation));
		assertEquals(1.0, dot, 1.0e-9);
		assertEquals(0.0, state.position.length(), 0.0);
	}

	@Test
	void constantVelocityTranslation() {
		RigidBodyState state = new RigidBodyState();
		state.position.set(10, 64, -5);
		state.velocity.set(1, 2, 3);
		for (int i = 0; i < 20; i++) {
			ShipPhysics.integrate(state, ShipPhysics.Settings.DEFAULT, DT);
		}
		assertEquals(11.0, state.position.x, 1.0e-9);
		assertEquals(66.0, state.position.y, 1.0e-9);
		assertEquals(-2.0, state.position.z, 1.0e-9);
	}

	@Test
	void speedIsClamped() {
		RigidBodyState state = new RigidBodyState();
		state.velocity.set(300, 0, 400);
		state.angularVelocity.set(0, 50, 0);
		ShipPhysics.integrate(state, ShipPhysics.Settings.DEFAULT, DT);
		assertEquals(100.0, state.velocity.length(), 1.0e-9);
		assertEquals(Math.PI, state.angularVelocity.length(), 1.0e-9);
	}

	@Test
	void forceAndTorqueFollowNewtonEuler() {
		RigidBodyState state = new RigidBodyState();
		double mass = 1000.0;
		// Inertie diagonale ; le corps est tourné de 90° autour de Y pour vérifier le passage local → monde.
		Matrix3d inertia = new Matrix3d().scaling(100, 200, 400);
		state.rotation.rotationY(Math.PI / 2);
		Matrix3d inverse = ShipPhysics.invertInertia(inertia, new Matrix3d());
		Vector3d force = new Vector3d(0, 500, 0);
		Vector3d torque = new Vector3d(40, 0, 0); // axe monde X = axe local Z (après rotation de 90° autour de Y)
		ShipPhysics.Settings settings = new ShipPhysics.Settings(100, 10, 0, 0);
		ShipPhysics.step(state, 1.0 / mass, inverse, force, torque, settings, 1.0);
		assertEquals(0.5, state.velocity.y, 1.0e-9);
		assertEquals(40.0 / 400.0, state.angularVelocity.x, 1.0e-9);
		assertEquals(0.0, state.angularVelocity.y, 1.0e-9);
		assertEquals(0.0, state.angularVelocity.z, 1.0e-9);
	}

	@Test
	void dampingSlowsDown() {
		RigidBodyState state = new RigidBodyState();
		state.velocity.set(10, 0, 0);
		ShipPhysics.Settings settings = new ShipPhysics.Settings(100, Math.PI, 1.0, 0.0);
		for (int i = 0; i < 20; i++) {
			ShipPhysics.integrate(state, settings, DT);
		}
		assertTrue(state.velocity.x < 4.0 && state.velocity.x > 3.0, "amortissement ~ e^-1 sur 1 s : " + state.velocity.x);
	}

	@Test
	void substepsAreBounded() {
		assertEquals(1, ShipPhysics.substeps(new Vector3d(), DT));
		assertEquals(1, ShipPhysics.substeps(new Vector3d(5, 0, 0), DT));
		assertEquals(12, ShipPhysics.substeps(new Vector3d(1000, 0, 0), DT));
	}
}
