package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.Random;
import java.util.function.Consumer;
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
 * Trajectoires identiques bit à bit avec le cache de zone allégé ({@link WorldRegionCache}) et avec les contacts de la 0.3.0
 * ({@link LegacyWorldContacts}) : mêmes arêtes, mêmes contacts dans le même ordre à chaque sous-pas, mêmes poses et vitesses, sur des chocs,
 * des glissades et des vaisseaux posés, dans un terrain de vraies sections ({@link SectionTestWorld}). Comprend des vaisseaux larges, lus hors
 * cache par la 0.3.0 et dans le cache maintenant.
 */
class WorldContactParityTest {
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	/** Relief de pierre entre y = 0 et 12, coiffé de dalles, d'escaliers, de clôtures et de bambous, sur une couche de sections pleines. */
	private static SectionTestWorld hills(int radius) {
		SectionTestWorld world = new SectionTestWorld(-32, 63);
		int sections = (radius >> 4) + 1;
		for (int sx = -sections; sx < sections; sx++) {
			for (int sz = -sections; sz < sections; sz++) {
				world.uniform(sx, -2, sz, stone);
				world.uniform(sx, -1, sz, stone);
			}
		}
		Random random = new Random(5);
		BlockState[] tops = {Blocks.STONE_SLAB.defaultBlockState(), Blocks.OAK_STAIRS.defaultBlockState(), Blocks.OAK_FENCE.defaultBlockState(),
			Blocks.BAMBOO.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState(), Blocks.WATER.defaultBlockState(), Blocks.SAND.defaultBlockState()};
		for (int x = -radius; x < radius; x++) {
			for (int z = -radius; z < radius; z++) {
				int height = height(x, z);
				for (int y = 0; y < height; y++) {
					world.set(x, y, z, stone);
				}
				if (random.nextInt(4) == 0) {
					world.set(x, height, z, tops[random.nextInt(tops.length)]);
				}
			}
		}
		return world;
	}

	private static int height(int x, int z) {
		return 5 + (int) Math.round(3.0 * Math.sin(x * 0.21) * Math.cos(z * 0.17)) + Math.floorMod(x * 31 + z * 17, 7) / 5;
	}

	private static SectionTestWorld flat(int radius) {
		SectionTestWorld world = new SectionTestWorld(0, 63);
		int sections = (radius >> 4) + 1;
		for (int sx = -sections; sx < sections; sx++) {
			for (int sz = -sections; sz < sections; sz++) {
				world.uniform(sx, 0, sz, stone);
			}
		}
		return world;
	}

	/** Cube de pierre, plein ou en coque creuse. */
	private static Consumer<TestShip> box(int sizeX, int sizeY, int sizeZ) {
		return ship -> ship.box(0, 0, 0, sizeX - 1, sizeY - 1, sizeZ - 1, stone);
	}

	/** Deux ponts reliés par des piliers : grande zone pour peu de blocs. */
	private static Consumer<TestShip> decks(int sizeX, int height, int sizeZ) {
		return ship -> {
			ship.box(0, 0, 0, sizeX - 1, 0, sizeZ - 1, stone).box(0, height - 1, 0, sizeX - 1, height - 1, sizeZ - 1, stone);
			for (int x = 0; x < sizeX; x += 24) {
				ship.box(x, 1, x % sizeZ, x, height - 2, x % sizeZ, stone);
			}
		};
	}

	private static TestShip ship(CollisionWorld world, Consumer<TestShip> blocks, double x, double y, double z, Quaterniond rotation, Vector3d velocity,
			Vector3d spin) {
		TestShip ship = new TestShip(world);
		blocks.accept(ship);
		ship.place(x, y, z, rotation);
		ship.state.velocity.set(velocity);
		ship.state.angularVelocity.set(spin);
		return ship;
	}

	@Test
	void crashesOnHills() {
		SectionTestWorld world = hills(96);
		for (int seed = 0; seed < 6; seed++) {
			Random random = new Random(seed);
			double speed = 15.0 + 20.0 * seed;
			Supplier<TestShip> ship = seeded(random.nextLong(), world, box(2 + seed, 2, 3 + seed), 14.0 + 3.0 * seed, speed);
			assertSameTrajectory("choc n° " + seed + " à " + speed + " m/s", world, ship, 60, 50, Zone.CACHED_BEFORE);
		}
	}

	private static Supplier<TestShip> seeded(long seed, CollisionWorld world, Consumer<TestShip> blocks, double height, double speed) {
		return () -> {
			Random random = new Random(seed);
			Vector3d velocity = new Vector3d(random.nextDouble() - 0.5, -0.4 - random.nextDouble(), random.nextDouble() - 0.5).normalize(speed);
			Vector3d spin = new Vector3d(random.nextDouble() - 0.5, random.nextDouble() - 0.5, random.nextDouble() - 0.5).mul(4.0);
			Quaterniond rotation = new Quaterniond().rotationXYZ(random.nextDouble() * 6.0, random.nextDouble() * 6.0, random.nextDouble() * 6.0);
			return ship(world, blocks, random.nextDouble() * 10.0, height, random.nextDouble() * 10.0, rotation, velocity, spin);
		};
	}

	@Test
	void slidesOnFlatGroundAndHills() {
		SectionTestWorld flat = flat(96);
		assertSameTrajectory("glissade à plat", flat, () -> ship(flat, box(5, 2, 7), -40.0, 16.0, 0.0, new Quaterniond().rotationY(0.4),
			new Vector3d(18.0, 0.0, 3.0), new Vector3d(0.0, 0.5, 0.0)), 120, 1_000, Zone.CACHED_WITHOUT_EDGES);
		SectionTestWorld hills = hills(96);
		assertSameTrajectory("glissade sur le relief", hills, () -> ship(hills, box(9, 3, 12), -50.0, 10.0, -10.0, new Quaterniond().rotationY(1.1),
			new Vector3d(25.0, 0.0, 12.0), new Vector3d()), 150, 500, Zone.CACHED_BEFORE);
	}

	@Test
	void restsOnFlatGroundAndHills() {
		SectionTestWorld flat = flat(48);
		assertSameTrajectory("posé à plat", flat, () -> ship(flat, box(6, 3, 6), 3.0, 16.0, -5.0, new Quaterniond(), new Vector3d(), new Vector3d()),
			100, 1_000, Zone.CACHED_WITHOUT_EDGES);
		SectionTestWorld hills = hills(48);
		assertSameTrajectory("échoué sur le relief", hills, () -> ship(hills, box(12, 4, 20), -6.0, 10.0, -8.0, new Quaterniond().rotationY(0.5),
			new Vector3d(), new Vector3d()), 200, 1_000, Zone.CACHED_BEFORE);
	}

	/** Vaisseau large (zone de plus de 65 536 cases) : la 0.3.0 lisait le monde directement, il passe maintenant dans le cache. */
	@Test
	void wideShipEntersTheCache() {
		SectionTestWorld world = hills(112);
		assertSameTrajectory("vaisseau large en choc", world, () -> ship(world, box(72, 3, 72), -36.0, 14.0, -36.0,
			new Quaterniond().rotationXYZ(0.05, 0.5, -0.04), new Vector3d(12.0, -9.0, 4.0), new Vector3d(0.0, 0.1, 0.05)), 40, 1_000, Zone.DIRECT_BEFORE);
	}

	/** Au-delà de 262 144 cases, aucun point saillant n'est relevé (limite d'origine), mais la zone passe quand même dans le cache. */
	@Test
	void hugeShipKeepsItsFeatureLimit() {
		SectionTestWorld world = hills(112);
		assertSameTrajectory("très grand vaisseau posé", world, () -> ship(world, decks(100, 20, 100), -50.0, 9.0, -50.0,
			new Quaterniond().rotationY(0.4), new Vector3d(3.0, -4.0, 0.0), new Vector3d()), 25, 1_000, Zone.DIRECT_WITHOUT_EDGES);
	}

	/** Un chunk indisponible gèle le corps devant lui, au même tick. */
	@Test
	void unavailableChunkFreezesTheSameWay() {
		SectionTestWorld world = hills(96).markUnavailable(3, 0).markUnavailable(3, -1);
		TestShip[] ships = assertSameTrajectory("chunk indisponible", world, () -> ship(world, box(4, 2, 4), 20.0, 11.0, 0.0, new Quaterniond().rotationZ(0.3),
			new Vector3d(30.0, 2.5, 0.0), new Vector3d(1.0, 0.0, 2.0)), 60, 0, Zone.CACHED_BEFORE);
		assertTrue(ships[0].frozenTicks > 0, "le vaisseau doit atteindre le chunk indisponible");
	}

	/**
	 * Voie que prenait la zone dans la 0.3.0, pour vérifier que chaque scène exerce bien ce qu'elle annonce : dans le cache (avec des
	 * arêtes, ou sur un sol plat qui n'en a pas), hors cache, hors cache et trop grande pour le relevé des arêtes.
	 */
	private enum Zone {
		CACHED_BEFORE, CACHED_WITHOUT_EDGES, DIRECT_BEFORE, DIRECT_WITHOUT_EDGES;

		boolean cached() {
			return this == CACHED_BEFORE || this == CACHED_WITHOUT_EDGES;
		}

		boolean edges() {
			return this == CACHED_BEFORE || this == DIRECT_BEFORE;
		}
	}

	/** Simule deux fois la même scène, un vaisseau par voie, et compare tout à chaque sous-pas ; rend les deux vaisseaux (référence d'abord). */
	private static TestShip[] assertSameTrajectory(String name, SectionTestWorld world, Supplier<TestShip> scene, int ticks, int minContacts, Zone zone) {
		TestShip reference = scene.get();
		TestShip ship = scene.get();
		LegacyWorldContacts legacy = new LegacyWorldContacts();
		int contacts = 0;
		int features = 0;
		boolean zoneSeen = false;
		for (int tick = 0; tick < ticks; tick++) {
			String at = name + ", tick " + tick;
			boolean expected = begin(reference, legacy);
			boolean actual = begin(ship, null);
			assertEquals(expected, actual, at + " : gel");
			if (!expected) {
				reference.frozenTicks++;
				ship.frozenTicks++;
				continue;
			}
			CollisionBody before = reference.body;
			CollisionBody after = ship.body;
			assertEquals(before.region, after.region, at + " : région");
			assertArrayEquals(before.featureKeys.toLongArray(), after.featureKeys.toLongArray(), at + " : clés des arêtes");
			assertArrayEquals(before.worldFeatures.toDoubleArray(), after.worldFeatures.toDoubleArray(), 0.0, at + " : arêtes");
			features += before.featureKeys.size();
			if (before.region == CollisionWorld.Region.BLOCKS) {
				assertTrue(after.regionCache.active(), at + " : la zone doit passer dans le cache");
				assertFalse(before.regionCache.active(), at + " : la référence garde son propre cache");
				zoneSeen |= legacy.cache.active() == zone.cached();
			}
			double pointSpeed = reference.state.velocity.length() + reference.state.angularVelocity.length() * before.boundingRadius();
			int substeps = ShipPhysics.substeps(pointSpeed, TestShip.DT);
			for (int step = 0; step < substeps; step++) {
				double h = TestShip.DT / substeps;
				forces(reference, h);
				forces(ship, h);
				before.refreshPose();
				legacy.generate(before, h);
				ContactSolver.generateContacts(after, h);
				assertSameContacts(at + ", sous-pas " + step, before, after);
				contacts += before.contactCount;
				solve(before, h);
				solve(after, h);
				ShipPhysics.integratePose(reference.state, h);
				ShipPhysics.integratePose(ship.state, h);
				assertSameState(at + ", sous-pas " + step, reference, ship);
			}
			ContactSolver.endTick(before);
			legacy.cache.clear();
			ContactSolver.endTick(after);
			assertEquals(before.isSupported(), after.isSupported(), at + " : appui");
			assertFalse(after.regionCache.active(), at + " : cache rendu en fin de tick");
		}
		assertTrue(contacts >= minContacts, name + " : contacts vus : " + contacts);
		assertTrue(zoneSeen, name + " : la zone n'a jamais pris la voie annoncée (" + zone + ")");
		assertEquals(zone.edges(), features > 0, name + " : arêtes relevées : " + features);
		return new TestShip[] {reference, ship};
	}

	private static boolean begin(TestShip ship, LegacyWorldContacts legacy) {
		CollisionBody body = ship.body;
		body.setStorage(ship.storage);
		body.setBody(ship.state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
		body.setAccelerationBounds(Math.abs(ship.gravity), 0.0);
		if (legacy == null) {
			return ContactSolver.beginTick(body, ship.world, TestShip.DT);
		}
		body.tickContactCount = 0;
		body.snapshotApproach();
		body.frozen = legacy.beginTick(body, ship.world, TestShip.DT) == CollisionWorld.Region.UNAVAILABLE;
		if (body.frozen) {
			body.clearContacts();
		}
		return !body.frozen;
	}

	private static void forces(TestShip ship, double h) {
		Vector3d force = new Vector3d(0.0, -ship.gravity * ship.mass(), 0.0);
		ShipPhysics.integrateVelocity(ship.state, ship.inverseMass, ship.inverseInertia, force, null, ShipPhysics.Settings.DEFAULT, h);
	}

	/** Suite de {@link ContactSolver#resolve} après la génération des contacts, pour un corps sans roue. */
	private static void solve(CollisionBody body, double h) {
		body.capContacts(ShipSettings.islandMaxContacts);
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
	}

	private static void assertSameContacts(String at, CollisionBody expected, CollisionBody actual) {
		assertEquals(expected.contactCount, actual.contactCount, at + " : nombre de contacts");
		for (int i = 0; i < expected.contactCount; i++) {
			Contact a = expected.contact(i);
			Contact b = actual.contact(i);
			boolean same = a.key == b.key && a.part == b.part && a.face == b.face && same(a.separation, b.separation)
				&& same(a.px, b.px) && same(a.py, b.py) && same(a.pz, b.pz) && same(a.nx, b.nx) && same(a.ny, b.ny) && same(a.nz, b.nz)
				&& same(a.localX, b.localX) && same(a.localY, b.localY) && same(a.localZ, b.localZ);
			assertTrue(same, at + " : contact " + i + " différent, face " + a.face + " / " + b.face + ", écart " + a.separation + " / " + b.separation);
		}
	}

	private static void assertSameState(String at, TestShip expected, TestShip actual) {
		assertTrue(same(expected.state.position, actual.state.position), at + " : position " + expected.state.position + " / " + actual.state.position);
		assertTrue(same(expected.state.velocity, actual.state.velocity), at + " : vitesse " + expected.state.velocity + " / " + actual.state.velocity);
		assertTrue(same(expected.state.angularVelocity, actual.state.angularVelocity), at + " : rotation " + expected.state.angularVelocity + " / "
			+ actual.state.angularVelocity);
		Quaterniond a = expected.state.rotation;
		Quaterniond b = actual.state.rotation;
		assertTrue(same(a.x, b.x) && same(a.y, b.y) && same(a.z, b.z) && same(a.w, b.w), at + " : orientation " + a + " / " + b);
	}

	private static boolean same(Vector3d a, Vector3d b) {
		return same(a.x, b.x) && same(a.y, b.y) && same(a.z, b.z);
	}

	private static boolean same(double a, double b) {
		return Double.doubleToRawLongBits(a) == Double.doubleToRawLongBits(b);
	}
}
