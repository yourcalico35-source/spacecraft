package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Relevé des chocs du solveur (COLLISION_DAMAGE.md §2.1) : un corps posé que pousse une force constante (propulseurs, gravité)
 * ne rapporte aucun choc, même à {@code a·h} = 8 m/s ; un choc dur rapporte toute son impulsion (cumul sur les sous-pas) et sa
 * vraie vitesse d'approche (maximum par point, mesurée au début du sous-pas, avant forces et démarrage à chaud).
 */
class ShipImpactRecordingTest {
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	/** Dalle 3 × 1 × 3 posée sur un sol plat (surface y = 64), au repos. */
	private static TestShip restingSlab() {
		TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 2, 0, 2, stone).place(10, 64.0, 10);
		for (int tick = 0; tick < 40; tick++) {
			ship.tick();
			ship.body.drainImpacts();
		}
		return ship;
	}

	@Test
	void restingBodyPushedByAConstantForceReportsNoImpact() {
		// a·h = 3, 8, 20 puis 50 m/s par sous-pas (un sous-pas par tick au repos) : jamais un choc.
		for (double accelerationTimesStep : new double[] {3.0, 8.0, 20.0, 50.0}) {
			TestShip ship = restingSlab();
			ship.gravity = accelerationTimesStep / TestShip.DT;
			ship.accelerationBound = ship.gravity;
			for (int tick = 0; tick < 100; tick++) {
				ship.tick();
				List<ShipImpact> impacts = ship.body.drainImpacts();
				assertTrue(impacts.isEmpty(), "a·h = " + accelerationTimesStep + " m/s, tick " + tick + " : " + impacts.size() + " choc(s), approche "
					+ (impacts.isEmpty() ? 0.0 : impacts.getFirst().approachSpeed()));
			}
			// Un appui très poussé vibre (restitution, physique inchangée) mais reste au sol.
			assertTrue(Math.abs(ship.minSampleY() - 64.0) < 0.5, "au sol : " + ship.minSampleY());
		}
	}

	@Test
	void hardLandingReportsTheWholeImpulseAndTheTrueApproach() {
		for (double speed : new double[] {20.0, 40.0, 100.0}) {
			TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 2, 0, 2, stone).place(10, 72.0, 10);
			ship.gravity = 0.0;
			ship.state.velocity.set(0.0, -speed, 0.0);
			double impulse = 0.0;
			double approach = 0.0;
			for (int tick = 0; tick < 20; tick++) {
				ship.tick();
				for (ShipImpact impact : ship.body.drainImpacts()) {
					impulse += impact.impulse();
					approach = Math.max(approach, impact.approachSpeed());
				}
			}
			double momentum = ship.mass() * speed;
			assertTrue(impulse > 0.97 * momentum && impulse < 1.15 * momentum, speed + " m/s : impulsion " + impulse + " pour m·v = " + momentum);
			assertEquals(speed, approach, 0.02 * speed, "vitesse d'approche relevée à " + speed + " m/s");
		}
	}
}
