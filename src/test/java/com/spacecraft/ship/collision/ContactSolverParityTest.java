package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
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
 * P8, lot A (critère A3) : les briques de {@link ContactSolver} ({@code resolve}) et le solveur d'îlot réduit à un seul
 * corps sans paire ({@link IslandSolver}) donnent des états identiques bit à bit à l'ancien solveur monobloc
 * ({@link LegacyContactSolver}), sur les scènes de {@code ShipWorldCollisionTest} (sol, dalles, escalier, mur à 100 m/s,
 * rotations) : même coque, mêmes contacts, mêmes impulsions.
 */
class ContactSolverParityTest {
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	/** Voie de résolution d'un sous-pas pour un {@link TestShip}. */
	private enum Path {
		LEGACY, BRICKS, ISLAND
	}

	private record Scene(String name, Supplier<TestShip> ship, int ticks) {
	}

	private static Scene[] scenes() {
		BlockBoxes slabBoxes = BlockBoxes.of(Blocks.STONE_SLAB.defaultBlockState(), net.minecraft.core.BlockPos.ZERO);
		return new Scene[] {
			new Scene("dalle lâchée inclinée en tournant", () -> {
				TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 2, 0, 2, stone)
					.place(10, 67, 10, new Quaterniond().rotationXYZ(0.35, 0.4, -0.25));
				ship.state.velocity.set(1.0, 0.0, -0.5);
				ship.state.angularVelocity.set(0.6, 1.2, -0.4);
				return ship;
			}, 160),
			new Scene("posée sur des dalles", () -> new TestShip(
				new SyntheticCollisionWorld((x, y, z) -> y == 63 ? slabBoxes : BlockBoxes.EMPTY)).box(0, 0, 0, 2, 0, 2, stone).place(10.3, 66, 9.6), 80),
			new Scene("cube sur l'escalier", () -> new TestShip(new SyntheticCollisionWorld(
				(x, y, z) -> y < Math.floorDiv(x, 2) && y > -40 ? BlockBoxes.FULL : BlockBoxes.EMPTY)).box(0, 0, 0, 1, 1, 1, stone).place(3.0, 3.5, 0.0), 160),
			new Scene("barre contre un mur à 100 m/s", () -> {
				TestShip ship = new TestShip(new SyntheticCollisionWorld(
					(x, y, z) -> x == 20 && y > -100 && y < 100 ? BlockBoxes.FULL : BlockBoxes.EMPTY)).box(0, 0, 0, 4, 0, 1, stone).place(8.0, 5.0, 0.0);
				ship.gravity = 0.0;
				ship.state.velocity.set(new Vector3d(1, 0, 1).normalize(100.0));
				ship.state.angularVelocity.set(0.7, 2.5, 1.1);
				return ship;
			}, 40),
			new Scene("cube qui culbute", () -> {
				TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 1, 1, 1, stone)
					.place(10, 64.4, 10, new Quaterniond().rotationZ(0.4));
				ship.state.velocity.set(2.0, -1.0, 0.0);
				ship.state.angularVelocity.set(1.0, 0.0, 4.0);
				return ship;
			}, 160),
		};
	}

	@Test
	void bricksAndSingleBodyIslandMatchLegacySolverBitForBit() {
		for (Scene scene : scenes()) {
			TestShip legacy = scene.ship().get();
			TestShip bricks = scene.ship().get();
			TestShip island = scene.ship().get();
			int contacts = 0;
			for (int tick = 0; tick < scene.ticks(); tick++) {
				step(legacy, Path.LEGACY);
				step(bricks, Path.BRICKS);
				step(island, Path.ISLAND);
				contacts += legacy.body.lastContactCount();
				assertSame(scene.name() + ", tick " + tick + " (briques)", legacy.state, bricks.state);
				assertSame(scene.name() + ", tick " + tick + " (îlot d'un corps)", legacy.state, island.state);
				assertEquals(legacy.body.isSupported(), bricks.body.isSupported(), scene.name() + " : appui");
				assertEquals(legacy.body.isSupported(), island.body.isSupported(), scene.name() + " : appui (îlot)");
			}
			assertTrue(contacts > 0, scene.name() + " : la scène doit produire des contacts");
		}
	}

	/** Un tick de {@link TestShip#tick()} dont seul le sous-pas de contacts change selon la voie. */
	private static void step(TestShip ship, Path path) {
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
		IslandSolver solver = path == Path.ISLAND ? new IslandSolver() : null;
		if (solver != null) {
			solver.addDynamic(body, null);
		}
		Vector3d force = new Vector3d();
		for (int i = 0; i < substeps; i++) {
			force.set(0.0, -ship.gravity * ship.mass(), 0.0);
			ShipPhysics.integrateVelocity(ship.state, ship.inverseMass, ship.inverseInertia, force, null, ShipPhysics.Settings.DEFAULT, h);
			switch (path) {
				case LEGACY -> LegacyContactSolver.resolve(body, h);
				case BRICKS -> ContactSolver.resolve(body, h);
				case ISLAND -> solver.resolve(h);
			}
			ShipPhysics.integratePose(ship.state, h);
		}
		ContactSolver.endTick(body);
	}

	private static void assertSame(String label, RigidBodyState expected, RigidBodyState actual) {
		assertBits(label + " position", expected.position, actual.position);
		assertBits(label + " vitesse", expected.velocity, actual.velocity);
		assertBits(label + " vitesse angulaire", expected.angularVelocity, actual.angularVelocity);
		assertEquals(Double.doubleToRawLongBits(expected.rotation.x), Double.doubleToRawLongBits(actual.rotation.x), label + " rotation x");
		assertEquals(Double.doubleToRawLongBits(expected.rotation.y), Double.doubleToRawLongBits(actual.rotation.y), label + " rotation y");
		assertEquals(Double.doubleToRawLongBits(expected.rotation.z), Double.doubleToRawLongBits(actual.rotation.z), label + " rotation z");
		assertEquals(Double.doubleToRawLongBits(expected.rotation.w), Double.doubleToRawLongBits(actual.rotation.w), label + " rotation w");
	}

	private static void assertBits(String label, Vector3d expected, Vector3d actual) {
		assertEquals(Double.doubleToRawLongBits(expected.x), Double.doubleToRawLongBits(actual.x), label + " x : " + expected + " / " + actual);
		assertEquals(Double.doubleToRawLongBits(expected.y), Double.doubleToRawLongBits(actual.y), label + " y : " + expected + " / " + actual);
		assertEquals(Double.doubleToRawLongBits(expected.z), Double.doubleToRawLongBits(actual.z), label + " z : " + expected + " / " + actual);
	}
}
