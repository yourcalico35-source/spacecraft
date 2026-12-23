package com.spacecraft.ship.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.ShipSettings;
import com.spacecraft.space.orbit.OrbitSettings;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Vitesse d'impact d'une chute depuis l'arrivée d'une rentrée dans l'Overworld (COLLISION_DAMAGE.md §1) : même intégration que
 * la simulation des vaisseaux ({@link ShipPhysics#integrateVelocity} puis {@link ShipPhysics#integratePose}, pas d'un tick,
 * vitesse bornée), gravité de {@link GravityField} (profil de l'Overworld), sans propulseur ni traînée.
 */
class CrashSpeedTest {
	/** Sol de référence (niveau de la mer). */
	private static final double GROUND_Y = 64.0;

	private static double fallFromArrival(double maxSpeed) {
		RigidBodyState state = new RigidBodyState();
		state.position.set(0.0, OrbitSettings.overworldArrivalY(), 0.0);
		ShipPhysics.Settings settings = new ShipPhysics.Settings(maxSpeed, ShipSettings.maxAngularSpeed, 0.0, 0.0);
		double mass = 10_000.0;
		Vector3d force = new Vector3d();
		for (int tick = 0; tick < 20 * 600 && state.position.y > GROUND_Y; tick++) {
			double g = GravityField.STANDARD * GravityField.altitudeFactor(state.position.y, ShipSettings.gravityFullUntilY, ShipSettings.orbitAltitudeY);
			force.set(0.0, -mass * g, 0.0);
			ShipPhysics.integrateVelocity(state, 1.0 / mass, null, force, null, settings, ShipPhysics.TICK_SECONDS);
			ShipPhysics.integratePose(state, ShipPhysics.TICK_SECONDS);
		}
		assertTrue(state.position.y <= GROUND_Y, "le vaisseau n'a pas atteint le sol");
		return -state.velocity.y;
	}

	@Test
	void fallFromAReentryHitsTheGroundAtMaximumSpeed() {
		assertEquals(1168.0, OrbitSettings.overworldArrivalY(), 1e-9, "arrivée d'une rentrée");
		assertEquals(ShipSettings.maxLinearSpeed, fallFromArrival(ShipSettings.maxLinearSpeed), 1e-9, "vitesse d'impact (bornée)");
		double unbounded = fallFromArrival(1.0e6);
		// v² = 2·(9,81/880·(880² − 32²)/2 + 9,81·(320 − 64)) : 116 m/s sans la borne.
		double expected = Math.sqrt(2.0 * (9.81 / 880.0 * (880.0 * 880.0 - 32.0 * 32.0) / 2.0 + 9.81 * (320.0 - GROUND_Y)));
		assertEquals(expected, unbounded, 1.5, "vitesse sans borne");
		assertTrue(unbounded > ShipSettings.maxLinearSpeed, "la borne de 100 m/s est atteinte avant le sol");
	}
}
