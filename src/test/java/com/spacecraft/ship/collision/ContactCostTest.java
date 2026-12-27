package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.Locale;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Mesure (journalisée, bornes larges) du coût des contacts d'un vaisseau de 5 000 blocs posé à plat, phase par phase :
 * début de tick (zone, cache, points saillants), génération des contacts, solveur, fin de tick (P8 lot A, budget §16 :
 * 1 ms/tick en jeu).
 */
class ContactCostTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Sol plein sous y = 64, balayage de zone au grain des sections comme le monde réel (pas cellule par cellule). */
	private static final class SectionFloor implements CollisionWorld {
		@Override
		public Region scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
			return minY < 64 ? (maxY >> 4 >= 0 && minY >> 4 <= 3 ? Region.BLOCKS : Region.EMPTY) : Region.EMPTY;
		}

		@Override
		public BlockBoxes boxesAt(int x, int y, int z) {
			return y < 64 ? BlockBoxes.FULL : BlockBoxes.EMPTY;
		}
	}

	@Test
	void fiveThousandBlocksRestingOnFloor() {
		int cap = ShipSettings.islandMaxContacts;
		try {
			for (int variant : new int[] {cap, 512, 256}) {
				ShipSettings.islandMaxContacts = variant;
				measure();
			}
		} finally {
			ShipSettings.islandMaxContacts = cap;
		}
	}

	private static void measure() {
		TestShip ship = new TestShip(new SectionFloor()).box(0, 0, 0, 19, 9, 24, Blocks.STONE.defaultBlockState()).place(10, 64.0, 10);
		long[] phases = new long[5];
		for (int tick = 0; tick < 400; tick++) {
			tick(ship, tick >= 200 ? phases : new long[5]);
		}
		double runs = 200.0;
		int contacts = ship.body.lastContactCount();
		System.out.printf(Locale.ROOT, "[collisions] 5 000 blocs posés (%d contacts, plafond %d) : début %.3f, contacts %.3f, solveur %.3f, "
				+ "fin %.3f, total %.3f ms/tick%n", contacts, ShipSettings.islandMaxContacts, phases[0] / 1e6 / runs, phases[1] / 1e6 / runs,
			phases[2] / 1e6 / runs, phases[3] / 1e6 / runs, (phases[0] + phases[1] + phases[2] + phases[3]) / 1e6 / runs);
		assertTrue(ship.body.isSupported(), "posé");
		assertTrue(Math.abs(ship.minSampleY() - 64.0) < 0.05, "posé à plat : " + ship.minSampleY());
	}

	/** Îlot de deux vaisseaux de 2 048 blocs (16 × 8 × 16) l'un sur l'autre, sur le sol : coût d'un tick d'îlot (cible 1,5 ms en jeu). */
	@Test
	void twoStackedLargeShipsIsland() {
		stackedIsland("");
	}

	/** Le même îlot quand les poussées entre vaisseaux sont relevées (armes coupées en multijoueur, {@link ShipPushes}). */
	@Test
	void twoStackedLargeShipsIslandWithPushes() {
		ShipPushes.listen((ship, pusher, impulse) -> {
		});
		try {
			stackedIsland(", poussées relevées");
		} finally {
			ShipPushes.listen(null);
		}
	}

	private static void stackedIsland(String label) {
		TestShip bottom = new TestShip(new SectionFloor()).box(0, 0, 0, 15, 7, 15, Blocks.STONE.defaultBlockState()).place(0, 64.0, 0);
		TestShip top = new TestShip(new SectionFloor()).box(0, 0, 0, 15, 7, 15, Blocks.STONE.defaultBlockState()).place(0, 72.0, 0);
		IslandSolver.PairCaches caches = new IslandSolver.PairCaches();
		java.util.List<com.spacecraft.ship.physics.world.SimBody> bodies = java.util.List.of(new TestSimBody(bottom), new TestSimBody(top));
		for (int tick = 0; tick < 200; tick++) {
			com.spacecraft.ship.physics.world.IslandSimulation.simulate(bodies, new int[] {1, 2}, java.util.List.of(), caches, ShipPhysics.Settings.DEFAULT, TestShip.DT);
			caches.sweep();
		}
		int runs = 200;
		long start = System.nanoTime();
		int pairs = 0;
		for (int tick = 0; tick < runs; tick++) {
			pairs = com.spacecraft.ship.physics.world.IslandSimulation.simulate(bodies, new int[] {1, 2}, java.util.List.of(), caches,
				ShipPhysics.Settings.DEFAULT, TestShip.DT).pairContacts();
			caches.sweep();
		}
		double perTick = (System.nanoTime() - start) / 1.0e6 / runs;
		System.out.printf(Locale.ROOT, "[collisions] îlot 2 × 2 048 blocs en appui%s : %.3f ms/tick (%d contacts entre vaisseaux, %d au sol)%n", label, perTick,
			pairs, bottom.body.lastContactCount());
		assertTrue(Math.abs(top.minSampleY() - 72.0) < 0.05, "le dessus repose sur le dessous : " + top.minSampleY());
		assertTrue(perTick < 20.0, "coût anormal : " + perTick);
	}

	/** {@link TestShip#tick()} découpé en phases chronométrées. */
	private static void tick(TestShip ship, long[] phases) {
		CollisionBody body = ship.body;
		long t0 = System.nanoTime();
		body.setStorage(ship.storage);
		body.setBody(ship.state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
		body.setAccelerationBounds(Math.abs(ship.gravity), 0.0);
		boolean go = ContactSolver.beginTick(body, ship.world, TestShip.DT);
		phases[0] += System.nanoTime() - t0;
		if (!go) {
			return;
		}
		double pointSpeed = ship.state.velocity.length() + ship.state.angularVelocity.length() * body.boundingRadius();
		int substeps = ShipPhysics.substeps(pointSpeed, TestShip.DT);
		double h = TestShip.DT / substeps;
		Vector3d force = new Vector3d();
		for (int i = 0; i < substeps; i++) {
			force.set(0.0, -ship.gravity * ship.mass(), 0.0);
			ShipPhysics.integrateVelocity(ship.state, ship.inverseMass, ship.inverseInertia, force, null, ShipPhysics.Settings.DEFAULT, h);
			long t1 = System.nanoTime();
			ContactSolver.generateContacts(body, h);
			body.capContacts(ShipSettings.islandMaxContacts);
			long t2 = System.nanoTime();
			phases[1] += t2 - t1;
			if (body.contactCount > 0 && body.isDynamic()) {
				ContactSolver.prepare(body, h);
				for (int iteration = 0; iteration < ContactSolver.ITERATIONS; iteration++) {
					ContactSolver.solveVelocityIteration(body);
				}
				if (ContactSolver.needsPositionCorrection(body)) {
					body.pseudoVelocity.zero();
					body.pseudoAngularVelocity.zero();
					for (int iteration = 0; iteration < ContactSolver.ITERATIONS; iteration++) {
						ContactSolver.positionIteration(body, h);
					}
					ContactSolver.applyPositionCorrection(body, h);
				}
			}
			ContactSolver.finishContacts(body, h);
			body.snapshotApproach();
			phases[2] += System.nanoTime() - t2;
			ShipPhysics.integratePose(ship.state, h);
		}
		long t3 = System.nanoTime();
		ContactSolver.endTick(body);
		phases[3] += System.nanoTime() - t3;
	}
}
