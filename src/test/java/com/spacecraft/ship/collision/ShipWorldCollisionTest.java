package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.ShipTransform;
import java.util.Locale;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Collisions vaisseau↔monde sur des mondes synthétiques (ARCHITECTURE §4.1, critères P2b). */
class ShipWorldCollisionTest {
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	// --- Échantillons de coque ------------------------------------------------------------------

	@Test
	void hullSamplesCoverEachExposedFaceEveryHalfBlock() {
		TestShip cube = new TestShip(SyntheticCollisionWorld.floor(0)).block(0, 0, 0, stone);
		// 8 sommets + 12 milieux d'arêtes + 6 centres de faces.
		assertEquals(26, cube.body.hull().size());

		TestShip pair = new TestShip(SyntheticCollisionWorld.floor(0)).box(0, 0, 0, 1, 0, 0, stone);
		// Treillis 5×3×3 de la surface d'une boîte 2×1×1, sans les faces intérieures ni doublons.
		assertEquals(5 * 3 * 3 - 3, pair.body.hull().size());

		TestShip slab = new TestShip(SyntheticCollisionWorld.floor(0)).block(0, 0, 0, Blocks.STONE_SLAB.defaultBlockState());
		// Dalle basse : boîte 1×0,5×1, dont le dessus (y = 0,5) est échantillonné.
		assertEquals(3 * 2 * 3, slab.body.hull().size());
		double maxY = 0.0;
		for (int i = 0; i < slab.body.hull().size(); i++) {
			maxY = Math.max(maxY, slab.body.hull().y(i));
		}
		assertEquals(0.5, maxY, 1.0e-12);

		// Un bloc entièrement entouré n'apporte aucun échantillon : 3×3×3 = surface d'une boîte 7×7×7 points.
		TestShip solid = new TestShip(SyntheticCollisionWorld.floor(0)).box(0, 0, 0, 2, 2, 2, stone);
		assertEquals(7 * 7 * 7 - 5 * 5 * 5, solid.body.hull().size());

		// Un bloc modifié invalide le cache.
		HullSamples before = solid.body.hull();
		solid.storage.setBlockState(1, 1, 1, Blocks.AIR.defaultBlockState());
		solid.body.invalidateHull();
		assertTrue(solid.body.hull() != before);
		assertTrue(solid.body.hull().size() > before.size(), "la cavité intérieure doit être échantillonnée");
	}

	// --- Pose sur un sol plat -------------------------------------------------------------------

	@Test
	void slabDroppedOnFlatFloorSettles() {
		TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 2, 0, 2, stone).place(10, 67, 10);
		ship.ticks(100);
		assertSettled(ship, 64.0, "dalle lâchée à plat");
	}

	@Test
	void tiltedSpinningSlabSettlesFlat() {
		Quaterniond tilt = new Quaterniond().rotationXYZ(0.35, 0.4, -0.25);
		TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 2, 0, 2, stone).place(10, 67, 10, tilt);
		ship.state.velocity.set(1.0, 0.0, -0.5);
		ship.state.angularVelocity.set(0.6, 1.2, -0.4);
		ship.ticks(200);
		assertSettled(ship, 64.0, "dalle lâchée inclinée en tournant");
		// Posée sur sa grande face : son axe local Y est vertical.
		Vector3d up = ship.state.rotation.transform(new Vector3d(0, 1, 0));
		assertTrue(Math.abs(up.y) > 0.999, "dalle à plat attendue, axe vertical " + up);
	}

	/** Posé : à moins de 0,05 bloc de la surface, dérive inférieure à 0,01 bloc/s sur la seconde suivante. */
	private static void assertSettled(TestShip ship, double surfaceY, String label) {
		double gap = ship.minSampleY() - surfaceY;
		assertTrue(Math.abs(gap) < 0.05, label + " : écart à la surface " + gap);
		Vector3d before = new Vector3d(ship.state.position);
		Quaterniond orientation = new Quaterniond(ship.state.rotation);
		ship.ticks(20);
		double drift = ship.state.position.distance(before);
		assertTrue(drift < 0.01, label + " : dérive " + drift + " bloc/s");
		assertTrue(Math.abs(Math.abs(orientation.dot(ship.state.rotation)) - 1.0) < 1.0e-6, label + " : l'orientation dérive");
		assertTrue(ship.state.velocity.length() < 0.01 && ship.state.angularVelocity.length() < 0.001,
			label + " : vitesses résiduelles " + ship.state.velocity + " / " + ship.state.angularVelocity);
		assertTrue(ship.body.isSupported(), label + " : le vaisseau posé doit être en appui");
		assertTrue(Math.abs(ship.minSampleY() - surfaceY) < 0.05, label + " : écart final " + (ship.minSampleY() - surfaceY));
	}

	@Test
	void slabRestsOnVanillaSlabs() {
		BlockState bottomSlab = Blocks.STONE_SLAB.defaultBlockState();
		BlockBoxes slabBoxes = BlockBoxes.of(bottomSlab, net.minecraft.core.BlockPos.ZERO);
		SyntheticCollisionWorld world = new SyntheticCollisionWorld((x, y, z) -> y == 63 ? slabBoxes : BlockBoxes.EMPTY);
		TestShip ship = new TestShip(world).box(0, 0, 0, 2, 0, 2, stone).place(10.3, 66, 9.6);
		ship.ticks(100);
		assertSettled(ship, 63.5, "dalle posée sur des dalles");
	}

	// --- Pas de traversée -----------------------------------------------------------------------

	@Test
	void noTunnelingThroughOneBlockWallAt100MetersPerSecond() {
		// Mur d'un bloc d'épaisseur en x = 20, sans gravité.
		SyntheticCollisionWorld world = new SyntheticCollisionWorld((x, y, z) -> x == 20 && y > -100 && y < 100 ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		Vector3d diagonal = new Vector3d(1, 0, 1).normalize(100.0);
		assertStopsAtWall(new TestShip(world).block(0, 0, 0, stone).place(12.0, 5.0, 0.0), diagonal, Vector3d::new, "bloc seul à 45°");
		assertStopsAtWall(new TestShip(world).box(0, 0, 0, 2, 2, 2, stone).place(10.0, 5.0, 0.0), diagonal, Vector3d::new, "cube 3×3×3 à 45°");
		assertStopsAtWall(new TestShip(world).box(0, 0, 0, 2, 0, 2, stone).place(10.0, 5.0, 0.0, new Quaterniond().rotationY(Math.PI / 4)),
			diagonal, Vector3d::new, "dalle tournée de 45°");
		assertStopsAtWall(new TestShip(world).box(0, 0, 0, 4, 0, 1, stone).place(8.0, 5.0, 0.0), diagonal,
			() -> new Vector3d(0.7, 2.5, 1.1), "barre en rotation rapide");
	}

	private static void assertStopsAtWall(TestShip ship, Vector3d velocity, java.util.function.Supplier<Vector3d> spin, String label) {
		ship.gravity = 0.0;
		ship.state.velocity.set(velocity);
		ship.state.angularVelocity.set(spin.get());
		double maxPenetration = 0.0;
		for (int tick = 0; tick < 40; tick++) {
			ship.tick();
			double front = ship.maxSampleX();
			assertTrue(front < 21.0, label + " : la coque est passée à travers le mur (x = " + front + ") au tick " + tick);
			maxPenetration = Math.max(maxPenetration, front - 20.0);
		}
		assertTrue(ship.state.position.x < 20.0, label + " : centre de masse derrière le mur");
		assertTrue(ship.state.velocity.x <= 1.0e-6, label + " : le vaisseau devrait s'éloigner du mur, vx = " + ship.state.velocity.x);
		assertTrue(maxPenetration < 0.1, label + " : pénétration maximale " + maxPenetration);
	}

	// --- Pente en escalier ----------------------------------------------------------------------

	@Test
	void cubeOnStaircaseDoesNotSink() {
		// Marches de 2 blocs de large et 1 de haut, montant vers +x (pente moyenne ~27°, sous l'angle de frottement).
		SyntheticCollisionWorld world = new SyntheticCollisionWorld(
			(x, y, z) -> y < Math.floorDiv(x, 2) && y > -40 ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		// Cube 2×2×2 à cheval sur le nez de marche x = 4 (dessus des marches : y = 1 à gauche, y = 2 à droite).
		TestShip ship = new TestShip(world).box(0, 0, 0, 1, 1, 1, stone).place(3.0, 3.5, 0.0);
		double maxSink = 0.0;
		for (int tick = 0; tick < 200; tick++) {
			ship.tick();
			maxSink = Math.max(maxSink, sink(ship, world));
		}
		double finalSink = sink(ship, world);
		assertTrue(maxSink < 0.08, "enfoncement maximal pendant la pose " + maxSink);
		assertTrue(finalSink < 0.03, "enfoncement au repos " + finalSink);
		assertTrue(ship.state.velocity.length() < 0.05, "le cube doit s'immobiliser : " + ship.state.velocity);
	}

	/** Enfoncement : de la coque dans le monde, et des nez de marche (arêtes convexes) dans le cube. */
	private static double sink(TestShip ship, SyntheticCollisionWorld world) {
		double sink = ship.maxHullPenetration();
		ShipTransform pose = ship.transform();
		ShipShapes shapes = new ShipShapes(ship.storage);
		for (int x = -20; x <= 20; x += 2) {
			for (double z = -0.5; z <= 2.5; z += 0.25) {
				Vector3d local = pose.worldToLocal(x, Math.floorDiv(x, 2), z, new Vector3d());
				sink = Math.max(sink, TestShip.depthInside(shapes, local.x, local.y, local.z));
			}
		}
		return sink;
	}

	// --- Énergie --------------------------------------------------------------------------------

	@Test
	void spinningSlabOnFloorOnlyLosesEnergy() {
		TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 2, 0, 2, stone).place(10, 64, 10);
		ship.state.angularVelocity.set(0, 3.0, 0);
		double initial = ship.energy();
		double previous = initial;
		for (int tick = 0; tick < 100; tick++) {
			ship.tick();
			double energy = ship.energy();
			assertTrue(energy <= previous + 1.0e-6 * Math.abs(initial), String.format(Locale.ROOT,
				"énergie en hausse au tick %d : %.6f → %.6f", tick, previous, energy));
			previous = energy;
		}
		assertTrue(ship.state.angularVelocity.length() < 0.01, "le frottement doit arrêter la rotation : " + ship.state.angularVelocity);
	}

	@Test
	void tumblingCubeNeverGainsEnergy() {
		TestShip ship = new TestShip(SyntheticCollisionWorld.floor(64)).box(0, 0, 0, 1, 1, 1, stone)
			.place(10, 64.4, 10, new Quaterniond().rotationZ(0.4));
		ship.state.velocity.set(2.0, -1.0, 0.0);
		ship.state.angularVelocity.set(1.0, 0.0, 4.0);
		double initial = ship.energy();
		double reference = ship.mass() * ship.gravity * 64.0;
		double max = initial;
		for (int tick = 0; tick < 200; tick++) {
			ship.tick();
			max = Math.max(max, ship.energy());
		}
		// Énergie comptée au-dessus du sol pour juger l'écart relatif.
		double gain = (max - initial) / (initial - reference);
		assertTrue(gain < 0.005, String.format(Locale.ROOT, "gain d'énergie relatif %.4f", gain));
		assertTrue(ship.energy() < initial, "l'énergie finale doit être inférieure à l'initiale");
		assertTrue(ship.maxHullPenetration() < 0.03, "enfoncement final " + ship.maxHullPenetration());
	}

	// --- Phase large et gel ---------------------------------------------------------------------

	@Test
	void unavailableChunkFreezesShipWithVelocityKept() {
		// Chunk x ∈ [32, 47] indisponible ; le vaisseau file vers lui à 20 m/s, sans gravité.
		SyntheticCollisionWorld world = SyntheticCollisionWorld.floor(0).markUnavailable(2, 0);
		TestShip ship = new TestShip(world).block(0, 0, 0, stone).place(20.0, 50.0, 4.0);
		ship.gravity = 0.0;
		ship.state.velocity.set(20.0, 0.0, 0.0);
		int frozenAt = -1;
		for (int tick = 0; tick < 20 && frozenAt < 0; tick++) {
			if (!ship.tick()) {
				frozenAt = tick;
			}
		}
		assertTrue(frozenAt > 0, "le vaisseau aurait dû être gelé avant d'entrer dans le chunk indisponible");
		Vector3d frozenPosition = new Vector3d(ship.state.position);
		assertTrue(frozenPosition.x + 0.5 < 32.0, "gelé avant le chunk indisponible : x = " + frozenPosition.x);
		for (int tick = 0; tick < 10; tick++) {
			assertFalse(ship.tick(), "toujours gelé");
		}
		assertTrue(ship.body.isFrozen());
		assertEquals(frozenPosition, ship.state.position, "gelé : pose inchangée");
		assertEquals(new Vector3d(20.0, 0.0, 0.0), ship.state.velocity, "gelé : vitesse conservée");

		world.markAvailable(2, 0);
		assertTrue(ship.tick(), "dégelé quand le chunk devient disponible");
		assertFalse(ship.body.isFrozen());
		assertTrue(ship.state.position.x > frozenPosition.x, "le vaisseau repart");
	}

	@Test
	void emptySpaceSkipsTheNarrowPhase() {
		SyntheticCollisionWorld world = SyntheticCollisionWorld.floor(0);
		TestShip ship = new TestShip(world).box(0, 0, 0, 4, 2, 4, stone).place(0, 100, 0);
		ship.gravity = 0.0;
		ship.state.velocity.set(10, 0, 3);
		ship.state.angularVelocity.set(0.2, 0.3, 0.1);
		ship.ticks(40);
		assertEquals(0L, world.lookups, "aucune lecture de bloc loin du sol");
		assertEquals(CollisionWorld.Region.EMPTY, ship.body.region);
		assertEquals(0, ship.body.lastContactCount());
	}

	/**
	 * Revue P2b/P2c, point 6 : une zone indisponible dans la marge d'un sous-pas (chunk non chargé juste derrière un
	 * vaisseau rapide) ne doit pas faire sauter les contacts avec les blocs connus, devant lui. Bloc tourné de 45° filant
	 * à 100 m/s (12 sous-pas de 0,42 bloc), arête avant à 0,14 bloc d'une paroi mince (0,1 bloc) ; la zone du tick est
	 * entièrement disponible (pas de gel), mais celle du premier sous-pas, plus large vers l'arrière, touche le chunk
	 * indisponible. Traitée comme vide, elle laissait l'arête traverser la paroi en un sous-pas.
	 */
	@Test
	void unavailableChunkBehindFastShipDoesNotSkipContacts() {
		BlockBoxes thinWall = BlockBoxes.ofBoxes(0.9, 0.0, 0.0, 1.0, 1.0, 1.0);
		SyntheticCollisionWorld world = new SyntheticCollisionWorld((x, y, z) -> x == 17 ? thinWall : BlockBoxes.EMPTY).markUnavailable(0, 0);
		// Boîte monde du bloc tourné : x ∈ [16,35 ; 17,76] (demi-largeur √2/2 autour de x = 17,057) ; paroi en x ∈ [17,9 ; 18].
		TestShip ship = new TestShip(world).block(0, 0, 0, stone).place(16.557, 50.0, 4.0, new Quaterniond().rotationY(Math.PI / 4));
		ship.gravity = 0.0;
		ship.state.velocity.set(100.0, 0.0, 0.0);
		assertTrue(ship.maxSampleX() < 17.9 && ship.maxSampleX() > 17.6, "précondition : arête avant à " + ship.maxSampleX());
		assertTrue(ship.tick(), "zone du tick disponible : pas de gel");
		assertTrue(ship.maxSampleX() < 17.9 + 0.03, "l'arête avant a traversé la paroi : x = " + ship.maxSampleX());
	}

	/**
	 * Revue P2b/P2c, point 7 : la marge de la zone d'un tick suit l'accélération que les forces peuvent donner. À
	 * 300 m/s² (petit vaisseau à pleine poussée), un bloc au repos à 0,5 bloc du sol parcourt 0,75 bloc dès le premier
	 * tick : avec la marge fixe de 0,25 bloc, la zone semblait vide et il s'enfonçait dans le sol.
	 */
	@Test
	void tickMarginFollowsMaximalAcceleration() {
		SyntheticCollisionWorld world = SyntheticCollisionWorld.floor(0);

		TestShip fixedMargin = new TestShip(world).block(0, 0, 0, stone).place(0.0, 0.5, 4.0);
		fixedMargin.gravity = 300.0;
		fixedMargin.accelerationBound = 0.0;
		fixedMargin.tick();
		assertTrue(fixedMargin.maxHullPenetration() > 0.1, "sans borne d'accélération, l'ancien défaut doit se reproduire : "
			+ fixedMargin.maxHullPenetration());

		TestShip ship = new TestShip(world).block(0, 0, 0, stone).place(0.0, 0.5, 4.0);
		ship.gravity = 300.0;
		ship.tick();
		assertEquals(CollisionWorld.Region.BLOCKS, ship.body.region, "le sol doit être dans la zone du tick");
		assertTrue(ship.maxHullPenetration() < 0.03, "pénétration au premier tick " + ship.maxHullPenetration());
		// Il rebondit un peu (restitution au-delà de 1 m/s d'approche) sans jamais s'enfoncer.
		for (int tick = 0; tick < 20; tick++) {
			ship.tick();
			assertTrue(ship.maxHullPenetration() < 0.03, "pénétration au tick " + tick + " : " + ship.maxHullPenetration());
		}
	}

	@Test
	void tickSweepGrowsWithAccelerations() {
		double dt = TestShip.DT;
		assertEquals(WorldContactGenerator.TICK_MARGIN, WorldContactGenerator.tickSweep(0.0, 5.0, 0.0, 0.0, dt), 1.0e-12, "marge minimale");
		assertEquals(290.0 * dt * dt + WorldContactGenerator.ACCELERATION_ROUNDING, WorldContactGenerator.tickSweep(0.0, 5.0, 290.0, 0.0, dt),
			1.0e-12, "marge d'un petit vaisseau à pleine poussée");
		// Rotation : vitesse angulaire atteignable pendant le tick, bornée à ω max.
		assertEquals(0.5 * 10.0 * dt + WorldContactGenerator.TICK_MARGIN, WorldContactGenerator.tickSweep(0.5, 10.0, 0.0, 0.0, dt), 1.0e-12);
		assertEquals((0.5 + 4.0 * dt) * 10.0 * dt + WorldContactGenerator.TICK_MARGIN, WorldContactGenerator.tickSweep(0.5, 10.0, 0.0, 4.0, dt),
			1.0e-12);
		assertEquals(Math.PI * 10.0 * dt + WorldContactGenerator.TICK_MARGIN, WorldContactGenerator.tickSweep(0.5, 10.0, 0.0, 1.0e6, dt), 1.0e-12);
	}

	// --- Mesure ---------------------------------------------------------------------------------

	/** Coût d'un tick de contact pour un vaisseau d'environ 1000 échantillons (journalisé ; borne large). */
	@Test
	void contactCostForAboutThousandSamples() {
		SyntheticCollisionWorld world = SyntheticCollisionWorld.floor(64);
		TestShip ship = new TestShip(world).box(0, 0, 0, 7, 2, 7, stone).place(10, 64.0, 10);
		int samples = ship.body.hull().size();
		ship.ticks(60);
		ship.solverNanos = 0;
		int runs = 200;
		ship.ticks(runs);
		double resting = ship.solverNanos / 1.0e6 / runs;
		int contacts = ship.body.lastContactCount();

		// Rase-mottes à 0,1 bloc du sol : phase étroite sur tous les échantillons, sans contact.
		TestShip low = new TestShip(world).box(0, 0, 0, 7, 2, 7, stone).place(10, 64.1, 10);
		low.gravity = 0.0;
		low.state.velocity.set(3.0, 0.0, 0.0);
		low.ticks(5);
		low.solverNanos = 0;
		low.ticks(runs);
		double skimming = low.solverNanos / 1.0e6 / runs;

		System.out.printf(Locale.ROOT, "[collisions] %d échantillons : posé (%d contacts) %.3f ms/tick, rase-mottes %.3f ms/tick%n",
			samples, contacts, resting, skimming);
		assertTrue(samples > 800 && samples < 1300, "taille du vaisseau de mesure : " + samples);
		assertTrue(resting < 20.0 && skimming < 20.0, "coût anormal : " + resting + " / " + skimming + " ms");
	}
}
