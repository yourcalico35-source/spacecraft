package com.spacecraft.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Ressort d'orientation (CAMERA_DESIGN décision 2) : plus court chemin, saut au-delà de 170°, retard à vitesse constante. */
class RotationSpringTest {
	private static final double OMEGA = 12.0;

	@Test
	void stepOf170DegreesTakesTheShortestPathAndStaysNormalised() {
		RotationSpring spring = new RotationSpring();
		spring.reset(new Quaterniond());
		Quaterniond target = new Quaterniond().rotationYXZ(Math.toRadians(169.0), 0.0, 0.0);
		double dt = 1.0 / 60.0;
		double previous = 0.0;
		for (int i = 0; i < 120; i++) {
			spring.step(target, OMEGA, dt);
			Quaterniond q = new Quaterniond(spring.rotation());
			assertEquals(1.0, Math.sqrt(q.lengthSquared()), 1.0e-9, "quaternion normé");
			Vector3d forward = q.transform(new Vector3d(0.0, 0.0, -1.0));
			// Rotation autour de Y seulement, dans le sens positif (plus court chemin vers +169°).
			assertEquals(0.0, forward.y, 1.0e-9, "pas de composante hors de l'axe");
			double yaw = Math.toDegrees(Math.atan2(-forward.x, -forward.z));
			assertTrue(yaw >= previous - 1.0e-6, "le lacet ne revient pas en arrière : " + previous + " → " + yaw);
			previous = yaw;
		}
		assertEquals(0, spring.snaps);
		assertTrue(spring.angleTo(target) < Math.toRadians(0.5), "presque arrivé après 2 s");
	}

	@Test
	void beyond170DegreesItJumps() {
		RotationSpring spring = new RotationSpring();
		spring.reset(new Quaterniond());
		Quaterniond target = new Quaterniond().rotationYXZ(Math.toRadians(175.0), 0.0, 0.0);
		spring.step(target, OMEGA, 1.0 / 60.0);
		assertEquals(1, spring.snaps);
		assertTrue(spring.angleTo(target) < 1.0e-9, "saut direct sur la cible");
	}

	@Test
	void lagAtConstantAngularSpeedIsTwoOmegaOverOmega() {
		RotationSpring spring = new RotationSpring();
		double rate = Math.toRadians(90.0);
		double dt = 1.0 / 120.0;
		Quaterniond target = new Quaterniond();
		spring.reset(target);
		for (int i = 1; i <= 360; i++) {
			target.rotationYXZ(0.0, rate * i * dt, 0.0);
			spring.step(target, OMEGA, dt);
		}
		double lag = spring.angleTo(target);
		double expected = 2.0 * rate / OMEGA;
		assertEquals(expected, lag, expected * 0.05, "retard ≈ 2Ω/ω");
	}

	@Test
	void rigidIsExact() {
		RotationSpring spring = new RotationSpring();
		spring.reset(new Quaterniond());
		Quaterniond target = new Quaterniond().rotationYXZ(1.0, 0.5, 0.2);
		spring.step(target, Double.POSITIVE_INFINITY, 1.0 / 60.0);
		assertTrue(spring.angleTo(target) < 1.0e-12);
	}
}
