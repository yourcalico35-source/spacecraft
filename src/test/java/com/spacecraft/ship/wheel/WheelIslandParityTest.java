package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.physics.RigidBodyState;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Lot R0 : un véhicule à roues donne les mêmes états, bit à bit, résolu par {@code ContactSolver.resolve} (vaisseau seul,
 * prédiction du pilote) et par un îlot d'un seul corps sans paire ({@code IslandSolver}), comme les corps sans roue
 * ({@code ContactSolverParityTest}) : même ordre des briques (roues puis contacts), mêmes contacts « jante ».
 */
class WheelIslandParityTest {
	private static final int FLOOR = 64;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Piste : sol plat, une marche de dalles puis un mur d'un bloc au bout. */
	private static CollisionWorld track() {
		BlockBoxes slab = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
		return new WheelTestWorld((x, y, z) -> {
			if (y < FLOOR) {
				return BlockBoxes.FULL;
			}
			if (y == FLOOR && z <= -2 && z > -12) {
				return slab;
			}
			return y == FLOOR && z == -30 ? BlockBoxes.FULL : BlockBoxes.EMPTY;
		});
	}

	/** Script de conduite : repos, plein gaz, virage, marche, frein, roue libre, mur. */
	private static WheelDrive.Controls script(int tick) {
		if (tick < 20) {
			return WheelRig.controls(0, 0, 0, 0, false, true, false);
		}
		if (tick < 80) {
			return WheelRig.controls(0, 0, -1, tick < 50 ? 0.0 : 0.6, false, true, false);
		}
		if (tick < 120) {
			return WheelRig.controls(0, 0, 0, -0.4, true, true, false);
		}
		if (tick < 160) {
			return WheelRig.controls(0, 0, 0, 0, false, false, false);
		}
		return WheelRig.controls(0, 0, -1, 0, false, true, false);
	}

	@Test
	void singleBodyIslandMatchesContactSolverBitForBit() {
		WheelRig solo = WheelRig.rover(track()).placeOnGround(10.0, FLOOR + 0.3, 6.0);
		WheelRig island = WheelRig.rover(track()).placeOnGround(10.0, FLOOR + 0.3, 6.0);
		island.island = true;
		int contacts = 0;
		for (int tick = 0; tick < 260; tick++) {
			solo.controls = script(tick);
			island.controls = script(tick);
			solo.tick();
			island.tick();
			contacts += solo.body.lastContactCount();
			assertSame("tick " + tick, solo.state, island.state);
			assertEquals(solo.body.isSupported(), island.body.isSupported(), "appui, tick " + tick);
			assertEquals(solo.body.wheelsTouching(), island.body.wheelsTouching(), "roues au sol, tick " + tick);
			assertEquals(solo.wheels.totalPower(), island.wheels.totalPower(), "puissance, tick " + tick);
		}
		assertEquals(solo.impacts.size(), island.impacts.size(), "mêmes chocs");
		assertTrue(contacts > 0, "la piste produit des contacts (jante, coque)");
	}

	private static void assertSame(String label, RigidBodyState expected, RigidBodyState actual) {
		assertEquals(expected.position, actual.position, label + " : position");
		assertEquals(expected.rotation, actual.rotation, label + " : orientation");
		assertEquals(expected.velocity, actual.velocity, label + " : vitesse");
		assertEquals(expected.angularVelocity, actual.angularVelocity, label + " : vitesse angulaire");
	}
}
