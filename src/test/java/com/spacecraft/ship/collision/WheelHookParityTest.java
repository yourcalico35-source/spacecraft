package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.wheel.WheelSet;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Roues, lot R0 (règle d'or : un corps sans roue ne voit aucun chemin changé) : les branchements des roues dans
 * {@link ContactSolver} et {@link IslandSolver} sont inertes pour un corps dont le jeu de roues est vide, états identiques bit à
 * bit à ceux du même corps sans jeu de roues (sans roue du tout, le chemin est celui d'avant : {@code ContactSolverParityTest}).
 */
class WheelHookParityTest {
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	private static List<Supplier<TestShip>> scenes() {
		return List.of(
			() -> {
				TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 2, 0, 2, stone)
					.place(10, 67, 10, new Quaterniond().rotationXYZ(0.35, 0.4, -0.25));
				ship.state.velocity.set(1.0, 0.0, -0.5);
				ship.state.angularVelocity.set(0.6, 1.2, -0.4);
				return ship;
			},
			() -> new TestShip(new SyntheticCollisionWorld((x, y, z) -> y < Math.floorDiv(x, 2) && y > -40 ? BlockBoxes.FULL : BlockBoxes.EMPTY))
				.box(0, 0, 0, 1, 1, 1, stone).place(3.0, 3.5, 0.0),
			() -> {
				TestShip ship = new TestShip(new SyntheticCollisionWorld((x, y, z) -> x == 20 && y > -100 && y < 100 ? BlockBoxes.FULL : BlockBoxes.EMPTY))
					.box(0, 0, 0, 4, 0, 1, stone).place(8.0, 5.0, 0.0);
				ship.gravity = 0.0;
				ship.state.velocity.set(new Vector3d(1, 0, 1).normalize(100.0));
				ship.state.angularVelocity.set(0.7, 2.5, 1.1);
				return ship;
			});
	}

	@Test
	void emptyWheelSetLeavesSolversBitForBit() {
		for (boolean island : new boolean[] {false, true}) {
			int scene = 0;
			for (Supplier<TestShip> supplier : scenes()) {
				TestShip plain = supplier.get();
				TestShip hooked = supplier.get();
				hooked.body.setWheels(new WheelSet(List.of()));
				int contacts = 0;
				for (int tick = 0; tick < 120; tick++) {
					step(plain, island);
					step(hooked, island);
					contacts += plain.body.lastContactCount();
					String label = "scène " + scene + (island ? " (îlot)" : "") + ", tick " + tick;
					assertSame(label, plain.state, hooked.state);
					assertEquals(plain.body.isSupported(), hooked.body.isSupported(), label + " : appui");
					assertEquals(plain.body.lastContactCount(), hooked.body.lastContactCount(), label + " : contacts");
					assertEquals(false, hooked.body.wheelsTouching(), label);
				}
				assertTrue(contacts > 0, "la scène produit des contacts");
				scene++;
			}
		}
	}

	private static void step(TestShip ship, boolean island) {
		CollisionBody body = ship.body;
		body.setStorage(ship.storage);
		body.setBody(ship.state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
		body.setAccelerationBounds(Math.abs(ship.gravity), 0.0);
		if (!ContactSolver.beginTick(body, ship.world, TestShip.DT)) {
			return;
		}
		double pointSpeed = ship.state.velocity.length() + ship.state.angularVelocity.length() * body.boundingRadius();
		int substeps = ShipPhysics.substeps(pointSpeed, TestShip.DT);
		double h = TestShip.DT / substeps;
		IslandSolver solver = island ? new IslandSolver() : null;
		if (solver != null) {
			solver.addDynamic(body, null);
		}
		Vector3d force = new Vector3d();
		for (int i = 0; i < substeps; i++) {
			force.set(0.0, -ship.gravity * ship.mass(), 0.0);
			ShipPhysics.integrateVelocity(ship.state, ship.inverseMass, ship.inverseInertia, force, null, ShipPhysics.Settings.DEFAULT, h);
			if (solver != null) {
				solver.resolve(h);
			} else {
				ContactSolver.resolve(body, h);
			}
			ShipPhysics.integratePose(ship.state, h);
		}
		ContactSolver.endTick(body);
	}

	private static void assertSame(String label, RigidBodyState expected, RigidBodyState actual) {
		assertEquals(expected.position, actual.position, label + " : position");
		assertEquals(expected.rotation, actual.rotation, label + " : orientation");
		assertEquals(expected.velocity, actual.velocity, label + " : vitesse");
		assertEquals(expected.angularVelocity, actual.angularVelocity, label + " : vitesse angulaire");
	}
}
