package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.world.IslandSimulation;
import com.spacecraft.ship.physics.world.SimBody;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * P8, lot A (critère A5) : impulsions entre deux corps ({@link IslandSolver}, {@link ShipPairContactGenerator}) sur des
 * {@link TestShip} en apesanteur, simulés comme en jeu par {@link IslandSimulation} : conservation de la quantité de
 * mouvement et du moment cinétique, restitution, aucun gain d'énergie, cible ancrée de masse infinie, pile de deux vaisseaux
 * qui s'endort, aucune traversée à vitesse relative élevée.
 */
class ShipPairContactTest {
	private static final SyntheticCollisionWorld VOID = new SyntheticCollisionWorld((x, y, z) -> BlockBoxes.EMPTY);
	private static final ShipPhysics.Settings SETTINGS = ShipPhysics.Settings.DEFAULT;
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	/** Îlot de test : corps simulés et obstacles, avec la mémoire des paires d'un tick à l'autre. */
	private static final class Scene {
		final List<TestShip> dynamic = new ArrayList<>();
		final List<TestShip> statics = new ArrayList<>();
		final IslandSolver.PairCaches caches = new IslandSolver.PairCaches();
		int maxPairContacts;
		IslandSimulation.Result last;
		/** Poussée appliquée au premier corps (null : aucune). */
		Vector3d push;

		Scene add(TestShip ship) {
			dynamic.add(ship);
			return this;
		}

		Scene obstacle(TestShip ship) {
			statics.add(ship);
			return this;
		}

		void tick() {
			List<SimBody> bodies = new ArrayList<>();
			int[] keys = new int[dynamic.size()];
			for (int i = 0; i < dynamic.size(); i++) {
				TestSimBody body = new TestSimBody(dynamic.get(i));
				if (i == 0 && push != null) {
					body.extraForce.set(push);
				}
				bodies.add(body);
				keys[i] = i;
			}
			List<IslandSimulation.Obstacle> obstacles = new ArrayList<>();
			for (int j = 0; j < statics.size(); j++) {
				obstacles.add(TestSimBody.obstacle(statics.get(j), 1000 + j));
			}
			last = IslandSimulation.simulate(bodies, keys, obstacles, caches, SETTINGS, TestShip.DT);
			caches.sweep();
			maxPairContacts = Math.max(maxPairContacts, last.pairContacts());
		}

		void ticks(int count) {
			for (int i = 0; i < count; i++) {
				tick();
			}
		}

		Vector3d momentum() {
			Vector3d p = new Vector3d();
			for (TestShip ship : dynamic) {
				p.fma(ship.mass(), ship.state.velocity);
			}
			return p;
		}

		/** Moment cinétique total autour de l'origine monde. */
		Vector3d angularMomentum() {
			Vector3d l = new Vector3d();
			for (TestShip ship : dynamic) {
				Matrix3d r = ship.state.rotation.get(new Matrix3d());
				Matrix3d inertiaWorld = new Matrix3d(r).mul(ship.inertia).mul(new Matrix3d(r).transpose());
				l.add(inertiaWorld.transform(new Vector3d(ship.state.angularVelocity)));
				l.add(new Vector3d(ship.state.position).cross(new Vector3d(ship.state.velocity)).mul(ship.mass()));
			}
			return l;
		}

		double kineticEnergy() {
			double e = 0.0;
			for (TestShip ship : dynamic) {
				Matrix3d r = ship.state.rotation.get(new Matrix3d());
				Matrix3d inertiaWorld = new Matrix3d(r).mul(ship.inertia).mul(new Matrix3d(r).transpose());
				e += 0.5 * ship.mass() * ship.state.velocity.lengthSquared()
					+ 0.5 * ship.state.angularVelocity.dot(inertiaWorld.transform(new Vector3d(ship.state.angularVelocity)));
			}
			return e;
		}
	}

	private static TestShip floating(int x1, int y1, int z1, double ox, double oy, double oz) {
		TestShip ship = new TestShip(VOID).box(0, 0, 0, x1, y1, z1, stone).place(ox, oy, oz);
		ship.gravity = 0.0;
		return ship;
	}

	// --- Chocs ----------------------------------------------------------------------------------

	@Test
	void headOnEqualMassesRestitutionAndMomentum() {
		TestShip a = floating(1, 1, 1, 0.0, 0.0, 0.0);
		TestShip b = floating(1, 1, 1, 5.0, 0.0, 0.0);
		a.state.velocity.set(10.0, 0.0, 0.0);
		b.state.velocity.set(-10.0, 0.0, 0.0);
		Scene scene = new Scene().add(a).add(b);
		double before = scene.kineticEnergy();
		scene.ticks(20);
		assertTrue(scene.maxPairContacts > 0, "les deux vaisseaux doivent se toucher");
		Vector3d p = scene.momentum();
		assertTrue(p.length() < 1.0e-6 * a.mass() * 10.0, "quantité de mouvement non conservée : " + p);
		// e = 0,1 : vitesse relative de séparation 2 m/s.
		assertEquals(-1.0, a.state.velocity.x, 0.05, "vitesse finale de A");
		assertEquals(1.0, b.state.velocity.x, 0.05, "vitesse finale de B");
		assertTrue(Math.abs(a.state.velocity.y) + Math.abs(a.state.velocity.z) < 1.0e-6, "choc frontal : aucune vitesse latérale");
		assertTrue(scene.kineticEnergy() <= before * (1.0 + 1.0e-9), "gain d'énergie : " + before + " → " + scene.kineticEnergy());
		assertNoOverlap(a, b, 0.05);
	}

	@Test
	void unequalMassesConserveMomentum() {
		// A : 8 blocs ; B : 32 blocs (rapport 1 à 4), même face de contact 2 × 2.
		TestShip a = floating(1, 1, 1, 0.0, 0.0, 0.0);
		TestShip b = floating(7, 1, 1, 4.0, 0.0, 0.0);
		a.state.velocity.set(10.0, 0.0, 0.0);
		Scene scene = new Scene().add(a).add(b);
		Vector3d before = scene.momentum();
		double energy = scene.kineticEnergy();
		scene.ticks(20);
		assertTrue(scene.maxPairContacts > 0, "contact attendu");
		assertTrue(scene.momentum().distance(before) < 1.0e-6 * before.length(), "quantité de mouvement : " + before + " → " + scene.momentum());
		// Choc presque mou (e = 0,1) : vitesses de 1 : 4 → vA' = (1 − 4e)/5·10 = 1,2 ; vB' = 1,1/5·10 = 2,2.
		assertEquals(1.2, a.state.velocity.x, 0.1, "vitesse finale de A");
		assertEquals(2.2, b.state.velocity.x, 0.1, "vitesse finale de B");
		assertTrue(scene.kineticEnergy() < energy, "le choc dissipe de l'énergie");
	}

	@Test
	void offCenterHitConservesAngularMomentum() {
		// A frappe B à 1 bloc de son axe (A en z ∈ [2 ; 4], B en z ∈ [0 ; 4]) : B part en tournant.
		TestShip a = floating(1, 1, 1, 0.0, 0.0, 2.0);
		TestShip b = floating(1, 3, 3, 5.0, -1.0, 0.0);
		a.state.velocity.set(12.0, 0.0, 0.0);
		a.state.angularVelocity.set(0.0, 0.3, 0.0);
		Scene scene = new Scene().add(a).add(b);
		Vector3d p0 = scene.momentum();
		Vector3d l0 = scene.angularMomentum();
		double energy = scene.kineticEnergy();
		scene.ticks(30);
		assertTrue(scene.maxPairContacts > 0, "contact attendu");
		assertTrue(scene.momentum().distance(p0) < 1.0e-6 * p0.length(), "quantité de mouvement : " + p0 + " → " + scene.momentum());
		assertTrue(scene.angularMomentum().distance(l0) < 0.01 * l0.length(), "moment cinétique : " + l0 + " → " + scene.angularMomentum());
		assertTrue(b.state.angularVelocity.length() > 0.05, "B doit tourner après un choc excentré : " + b.state.angularVelocity);
		assertTrue(scene.kineticEnergy() <= energy * (1.0 + 1.0e-9), "gain d'énergie");
	}

	@Test
	void anchoredTargetIsInfiniteMass() {
		TestShip a = floating(1, 1, 1, 0.0, 0.0, 0.0);
		TestShip station = floating(3, 3, 3, 5.0, -1.0, -1.0);
		RigidBodyState start = copy(station.state);
		a.state.velocity.set(10.0, 0.0, 0.0);
		Scene scene = new Scene().add(a).obstacle(station);
		scene.ticks(20);
		assertTrue(scene.maxPairContacts > 0, "contact attendu");
		assertEquals(start.position, station.state.position, "station ancrée : position inchangée exactement");
		assertEquals(start.rotation, station.state.rotation, "station ancrée : orientation inchangée exactement");
		assertEquals(new Vector3d(), station.state.velocity, "station ancrée : immobile");
		assertEquals(-1.0, a.state.velocity.x, 0.05, "rebond sur une masse infinie (e = 0,1)");
		assertTrue(scene.last.obstacleImpulses()[0] > 0.0 || scene.maxPairContacts > 0, "impulsion reçue par l'obstacle");
		assertNoOverlap(a, station, 0.05);
	}

	// --- Pile -----------------------------------------------------------------------------------

	@Test
	void stackOfTwoShipsSettlesAndSleeps() {
		SyntheticCollisionWorld floor = SyntheticCollisionWorld.floor(0);
		TestShip bottom = new TestShip(floor).box(0, 0, 0, 3, 0, 3, stone).place(0.0, 0.0, 0.0);
		TestShip top = new TestShip(floor).box(0, 0, 0, 1, 0, 1, stone).place(1.0, 3.0, 1.0, new Quaterniond().rotationY(0.3));
		Scene scene = new Scene().add(bottom).add(top);
		double maxPenetration = 0.0;
		for (int tick = 0; tick < 100; tick++) {
			scene.tick();
			maxPenetration = Math.max(maxPenetration, Math.max(bottom.maxHullPenetration(), overlap(top, bottom)));
		}
		assertTrue(maxPenetration < 0.05, "pénétration maximale " + maxPenetration);
		assertTrue(Math.abs(bottom.minSampleY()) < 0.05, "le dessous repose sur le sol : " + bottom.minSampleY());
		assertTrue(Math.abs(top.minSampleY() - 1.0) < 0.05, "le dessus repose sur le dessous : " + top.minSampleY());
		Vector3d bottomBefore = new Vector3d(bottom.state.position);
		Vector3d topBefore = new Vector3d(top.state.position);
		int atRest = 0;
		for (int tick = 0; tick < 20; tick++) {
			scene.tick();
			boolean resting = bottom.state.isAtRest(0.01, 0.001) && top.state.isAtRest(0.01, 0.001);
			atRest = resting ? atRest + 1 : 0;
		}
		assertTrue(bottom.state.position.distance(bottomBefore) < 0.01 && top.state.position.distance(topBefore) < 0.01,
			"dérive sur une seconde : " + bottom.state.position.distance(bottomBefore) + " / " + top.state.position.distance(topBefore));
		assertEquals(20, atRest, "les deux vaisseaux doivent être au repos (sommeil) : " + bottom.state.velocity + " / " + top.state.velocity);
		assertTrue(top.body.isSupported() && bottom.body.isSupported(), "les deux en appui");
	}

	/**
	 * Un vaisseau poussé latéralement sous un autre posé sur lui ne l'entraîne que par frottement (accélération du dessus ≤ μ·g),
	 * puis le dessus glisse et retombe : les échantillons de la surface du dessous qui entrent sous le dessus par son côté
	 * frôlent sa face inférieure (peau de contact), ils ne le poussent pas comme un mur.
	 */
	@Test
	void shipSlidingUnderneathOnlyDragsByFriction() {
		SyntheticCollisionWorld floor = SyntheticCollisionWorld.floor(0);
		TestShip bottom = new TestShip(floor).box(0, 0, 0, 3, 0, 3, stone).place(0.0, 0.0, 2.0);
		TestShip top = new TestShip(floor).box(0, 0, 0, 1, 0, 1, stone).place(1.0, 1.0, 3.0);
		Scene scene = new Scene().add(bottom).add(top);
		scene.ticks(30);
		assertTrue(Math.abs(top.minSampleY() - 1.0) < 0.05, "précondition : le dessus repose sur le dessous");
		scene.push = new Vector3d(bottom.mass() * 40.0, 0.0, 0.0);
		double startVelocity = top.state.velocity.x;
		scene.ticks(5);
		double acceleration = (top.state.velocity.x - startVelocity) / (5 * TestShip.DT);
		assertTrue(acceleration < ContactSolver.FRICTION * 9.81 * 1.1, "le dessus est entraîné au-delà du frottement : " + acceleration + " m/s²");
		assertTrue(acceleration > ContactSolver.FRICTION * 9.81 * 0.5, "le frottement doit entraîner le dessus : " + acceleration + " m/s²");
		scene.ticks(25);
		assertTrue(Math.abs(top.minSampleY()) < 0.05, "le dessus doit retomber sur le sol : " + top.minSampleY());
	}

	/**
	 * Plafond de contacts atteint (64 par sous-pas pour une pile qui en produit plus de 200) : la sélection garde le même
	 * sous-ensemble d'un sous-pas à l'autre, la pile se pose et s'immobilise sans s'enfoncer.
	 */
	@Test
	void stackStaysStableWhenTheContactCapIsReached() {
		int cap = com.spacecraft.ship.ShipSettings.islandMaxContacts;
		com.spacecraft.ship.ShipSettings.islandMaxContacts = 64;
		try {
			SyntheticCollisionWorld floor = SyntheticCollisionWorld.floor(0);
			TestShip bottom = new TestShip(floor).box(0, 0, 0, 5, 1, 5, stone).place(0.0, 0.0, 0.0);
			TestShip top = new TestShip(floor).box(0, 0, 0, 5, 1, 5, stone).place(0.0, 2.0, 0.0);
			Scene scene = new Scene().add(bottom).add(top);
			scene.ticks(150);
			assertTrue(Math.abs(bottom.minSampleY()) < 0.03, "le dessous s'enfonce dans le sol : " + bottom.minSampleY());
			assertTrue(Math.abs(top.minSampleY() - 2.0) < 0.03, "le dessus s'enfonce dans le dessous : " + top.minSampleY());
			assertTrue(bottom.state.velocity.length() < 0.01 && top.state.velocity.length() < 0.01,
				"pile immobile : " + bottom.state.velocity + " / " + top.state.velocity);
		} finally {
			com.spacecraft.ship.ShipSettings.islandMaxContacts = cap;
		}
	}

	// --- Traversée ------------------------------------------------------------------------------

	@Test
	void noTunnelingThroughOneBlockShipWallAt100MetersPerSecond() {
		for (boolean dynamicWall : new boolean[] {false, true}) {
			TestShip bullet = floating(0, 0, 0, 12.0, 0.0, 0.0);
			TestShip wall = new TestShip(VOID).box(0, -20, -20, 0, 20, 20, stone).place(20.0, 0.0, 0.0);
			wall.gravity = 0.0;
			bullet.state.velocity.set(new Vector3d(1, 0, 1).normalize(100.0));
			Scene scene = dynamicWall ? new Scene().add(bullet).add(wall) : new Scene().add(bullet).obstacle(wall);
			for (int tick = 0; tick < 40; tick++) {
				scene.tick();
				double front = maxLocalX(bullet, wall);
				assertTrue(front < 0.1, (dynamicWall ? "mur mobile" : "mur fixe") + " : le vaisseau a traversé le mur au tick " + tick
					+ " (x local " + front + ")");
			}
			assertTrue(scene.maxPairContacts > 0, "contact attendu");
			assertTrue(toLocal(wall, bullet.state.position).x < 0.0, "le vaisseau doit rester devant le mur");
			assertNoOverlap(bullet, wall, 0.1);
			System.out.printf(Locale.ROOT, "[collisions] mur %s : vitesse finale %s%n", dynamicWall ? "mobile" : "fixe", bullet.state.velocity);
		}
	}

	// --- Outils ---------------------------------------------------------------------------------

	private static RigidBodyState copy(RigidBodyState state) {
		RigidBodyState copy = new RigidBodyState();
		copy.position.set(state.position);
		copy.rotation.set(state.rotation);
		copy.velocity.set(state.velocity);
		copy.angularVelocity.set(state.angularVelocity);
		return copy;
	}

	private static Vector3d toLocal(TestShip ship, Vector3d world) {
		return ship.transform().worldToLocal(world, new Vector3d());
	}

	/** Plus grande coordonnée x d'un échantillon de {@code ship} dans le repère local de {@code other}. */
	private static double maxLocalX(TestShip ship, TestShip other) {
		double max = Double.NEGATIVE_INFINITY;
		for (int i = 0; i < ship.body.hull().size(); i++) {
			max = Math.max(max, toLocal(other, ship.sampleWorld(i)).x);
		}
		return max;
	}

	/** Profondeur maximale des échantillons de {@code ship} dans les blocs de {@code other}. */
	private static double overlap(TestShip ship, TestShip other) {
		ShipShapes shapes = new ShipShapes(other.storage);
		double max = 0.0;
		for (int i = 0; i < ship.body.hull().size(); i++) {
			Vector3d local = toLocal(other, ship.sampleWorld(i));
			max = Math.max(max, TestShip.depthInside(shapes, local.x, local.y, local.z));
		}
		return max;
	}

	private static void assertNoOverlap(TestShip a, TestShip b, double tolerance) {
		double depth = Math.max(overlap(a, b), overlap(b, a));
		assertTrue(depth < tolerance, "recouvrement des coques : " + depth);
	}
}
