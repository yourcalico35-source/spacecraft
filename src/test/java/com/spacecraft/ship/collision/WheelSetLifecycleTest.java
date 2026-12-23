package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Vie d'un jeu de roues sur un corps (WHEELS_DESIGN, corrections après la revue de R3) : contacts « jante » bornés par ligne de
 * rayons ; contacts « jante » du démarrage à chaud oubliés quand le jeu est refait (clés tirées de l'indice de la roue) ; jeu déplacé
 * en place (articulation qui bouge) sans perdre les roues au sol ni le démarrage à chaud.
 */
class WheelSetLifecycleTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Rover 3 × 1 × 5 de pierre (15 t), quatre roues 1×1 aux coins, posé {@code drop} au-dessus de sa garde au sol à pleine détente. */
	private static TestShip rover(double drop) {
		TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 2, 0, 4, Blocks.STONE.defaultBlockState());
		ship.body.setWheels(new WheelSet(specs(0.0)));
		double clearance = WheelSize.SMALL.definition().axleDrop() + WheelSize.SMALL.definition().radius() - 0.5;
		ship.place(0.0, 64.0 + clearance + drop, 0.0);
		return ship;
	}

	/** Roues aux coins, décalées de {@code dx} le long de x (repère du corps). */
	private static List<WheelSet.Spec> specs(double dx) {
		List<WheelSet.Spec> specs = new ArrayList<>();
		for (int z : new int[] {0, 4}) {
			specs.add(WheelSet.Spec.builder(WheelSize.SMALL).at(0.5 + dx, 0.5, z + 0.5).axis(-1.0, 0.0, 0.0).build());
			specs.add(WheelSet.Spec.builder(WheelSize.SMALL).at(2.5 + dx, 0.5, z + 0.5).axis(1.0, 0.0, 0.0).build());
		}
		return specs;
	}

	/** Un tick (comme {@code WheelHookParityTest}) ; renvoie le plus grand nombre de contacts « jante » d'un sous-pas. */
	private static int step(TestShip ship) {
		CollisionBody body = ship.body;
		body.setStorage(ship.storage);
		body.setBody(ship.state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
		body.setAccelerationBounds(Math.abs(ship.gravity), 0.0);
		if (!ContactSolver.beginTick(body, ship.world, TestShip.DT)) {
			return 0;
		}
		double pointSpeed = ship.state.velocity.length() + ship.state.angularVelocity.length() * body.boundingRadius();
		int substeps = ShipPhysics.substeps(pointSpeed, TestShip.DT);
		double h = TestShip.DT / substeps;
		Vector3d force = new Vector3d();
		int rims = 0;
		for (int i = 0; i < substeps; i++) {
			force.set(0.0, -ship.gravity * ship.mass(), 0.0);
			ShipPhysics.integrateVelocity(ship.state, ship.inverseMass, ship.inverseInertia, force, null, ShipPhysics.Settings.DEFAULT, h);
			ContactSolver.resolve(body, h);
			// Contacts du sous-pas, devenus le démarrage à chaud du suivant : ceux des jantes.
			rims = Math.max(rims, (int) rimContactsKept(body));
			ShipPhysics.integratePose(ship.state, h);
		}
		ContactSolver.endTick(body);
		return rims;
	}

	private static long rimContactsKept(CollisionBody body) {
		return body.previous.values().stream().filter(contact -> contact.rim).count();
	}

	@Test
	void rimContactsAreCappedAndForgottenWhenTheSetIsRebuilt() {
		// Chute de 2 blocs : la suspension va en butée, la jante touche par tous les rayons (9 par roue), 3 au plus sont gardés.
		TestShip ship = rover(2.0);
		int maxRims = 0;
		long keptAtImpact = 0;
		for (int tick = 0; tick < 60; tick++) {
			int rims = step(ship);
			if (rims > maxRims) {
				maxRims = rims;
				keptAtImpact = rimContactsKept(ship.body);
			}
		}
		assertTrue(maxRims > 0, "la jante doit toucher à la réception");
		assertTrue(maxRims <= 4 * 3, "au plus 3 contacts « jante » par ligne et par roue : " + maxRims);
		assertTrue(keptAtImpact > 0, "contacts « jante » gardés pour le démarrage à chaud");
		// Jeu refait (autres roues, indices décalés) : aucun contact « jante » de l'ancien jeu ne reste.
		TestShip again = rover(2.0);
		for (int tick = 0; tick < 60 && rimContactsKept(again.body) == 0; tick++) {
			step(again);
		}
		assertTrue(rimContactsKept(again.body) > 0, "contacts « jante » au démarrage à chaud");
		again.body.setWheels(new WheelSet(specs(0.0).subList(1, 4)));
		assertEquals(0, rimContactsKept(again.body), "contacts « jante » oubliés au jeu refait");
		System.out.printf("[WheelSetLifecycle] chute de 2 blocs : %d contacts « jante » au plus par sous-pas (4 roues)%n", maxRims);
	}

	@Test
	void relocatedSetKeepsTouchingAndWarmStart() {
		TestShip ship = rover(0.0);
		for (int tick = 0; tick < 40; tick++) {
			step(ship);
		}
		WheelSet set = ship.body.wheels();
		assertTrue(ship.body.wheelsTouching(), "posé sur ses roues");
		double[] warm = set.warmStart();
		double minX = set.bound(0);
		// Même objet reposé : rien n'est remis à zéro.
		ship.body.setWheels(set);
		assertTrue(ship.body.wheelsTouching(), "jeu reposé : roues au sol gardées");
		// Déplacé en place (transformations d'une partie changées) : roues au sol et démarrage à chaud gardés, géométrie suivie.
		set.relocate(specs(0.25));
		assertSame(set, ship.body.wheels());
		assertTrue(ship.body.wheelsTouching(), "jeu déplacé : roues au sol gardées");
		assertArrayEquals(warm, set.warmStart(), 0.0, "démarrage à chaud gardé");
		assertEquals(minX + 0.25, set.bound(0), 1.0e-12, "volumes balayés déplacés");
		assertEquals(0.75, set.spec(0).x(), 0.0);
		set.relocate(specs(0.0));
		for (int tick = 0; tick < 20; tick++) {
			step(ship);
		}
		assertTrue(ship.body.wheelsTouching(), "toujours posé");
		// Un jeu neuf, lui, repart sans roues au sol.
		ship.body.setWheels(new WheelSet(specs(0.0)));
		assertFalse(ship.body.wheelsTouching(), "jeu neuf : roues au sol oubliées");
	}
}
