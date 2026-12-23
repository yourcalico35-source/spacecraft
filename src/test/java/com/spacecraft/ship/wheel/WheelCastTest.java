package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.ContactSolver;
import com.spacecraft.ship.physics.MassProperties;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Lot R0 (WHEELS_DESIGN §1) : rayons, profil, normale de support bornée, contacts « jante », contact des roues, clés, volume
 * balayé et obstruction ({@link WheelCast}, {@link WheelGeometry}), sur un monde synthétique.
 */
class WheelCastTest {
	private static final int FLOOR = 64;
	private static final double EPSILON = 1.0e-9;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Corps d'un bloc portant une roue sur sa face +X (sens de roulement −Z), point A posé où l'on veut. */
	private static final class Probe {
		final ShipBlockStorage storage = new ShipBlockStorage();
		final RigidBodyState state = new RigidBodyState();
		final CollisionBody body = new CollisionBody();
		final Vector3d center = new Vector3d();
		final Matrix3d inverseInertia = new Matrix3d();
		final WheelSet wheels;
		final CollisionWorld world;
		double inverseMass;

		Probe(CollisionWorld world, WheelSize size) {
			this.world = world;
			storage.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
			MassProperties mass = new MassProperties();
			mass.add(0, 0, 0, 1000.0);
			mass.centerOfMass(center);
			ShipPhysics.invertInertia(mass.inertiaAboutCenterOfMass(new Matrix3d()), inverseInertia);
			inverseMass = 1.0 / mass.mass();
			body.setStorage(storage);
			wheels = new WheelSet(List.of(WheelSet.Spec.builder(size).at(0.5, 0.5, 0.5).axis(1.0, 0.0, 0.0).build()));
			body.setWheels(wheels);
		}

		/** Point A de la roue au point monde donné, corps tourné de {@code rotation} autour de A. */
		Probe topAt(double x, double y, double z, Quaterniond rotation) {
			double[] a = new double[3];
			WheelGeometry.topCenter(wheels.spec(0), a);
			Vector3d offset = rotation.transform(new Vector3d(a[0], a[1], a[2]).sub(center));
			state.position.set(x, y, z).sub(offset);
			state.rotation.set(rotation);
			return this;
		}

		Probe topAt(double x, double y, double z) {
			return topAt(x, y, z, new Quaterniond());
		}

		/** Début de tick puis génération des roues d'un sous-pas : état de la roue 0. */
		WheelState generate() {
			body.setStorage(storage);
			body.setBody(state, inverseMass, inverseInertia, center);
			body.setAccelerationBounds(9.81, 0.0);
			assertTrue(ContactSolver.beginTick(body, world, ShipPhysics.TICK_SECONDS), "corps simulable");
			body.refreshPose();
			WheelSolver.generate(body, wheels, ShipPhysics.TICK_SECONDS);
			return wheels.states[0];
		}

		WheelCast.WheelContact contact() {
			body.setBody(state, inverseMass, inverseInertia, center);
			return WheelCast.contact(body, world);
		}
	}

	// --- Rayons -------------------------------------------------------------------------------------------

	@Test
	void raysMeasureDistanceAlongTheirDirection() {
		WheelCast cast = new WheelCast();
		CollisionWorld floor = WheelTestWorld.floor(FLOOR);
		assertEquals(2.0, cast.ray(floor, 0.5, 66.0, 0.5, 0.0, -1.0, 0.0, 3.0), EPSILON, "jusqu'à la face haute du sol");
		assertEquals(Double.POSITIVE_INFINITY, cast.ray(floor, 0.5, 66.0, 0.5, 0.0, -1.0, 0.0, 1.5), "au-delà de la longueur : rien");
		assertEquals(0.0, cast.ray(floor, 0.5, 64.0, 0.5, 0.0, -1.0, 0.0, 1.0), EPSILON, "départ sur la face : contact immédiat");
		assertEquals(-0.6, cast.ray(floor, 0.5, 63.4, 0.5, 0.0, -1.0, 0.0, 1.0), EPSILON, "départ dans un bloc : −(distance jusqu'à sa face haute)");
		assertEquals(-1.5, cast.ray(floor, 0.5, 62.5, 0.5, 0.0, -1.0, 0.0, 1.0), 1.0e-5, "à travers les boîtes empilées");
		double diagonal = Math.sqrt(0.5);
		assertEquals(Math.sqrt(2.0), cast.ray(floor, 0.5, 65.0, 0.5, diagonal, -diagonal, 0.0, 3.0), EPSILON, "rayon oblique");
		BlockBoxes slab = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
		WheelTestWorld slabs = new WheelTestWorld((x, y, z) -> y == FLOOR ? slab : y < FLOOR ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		assertEquals(1.5, cast.ray(slabs, 0.5, 66.0, 0.5, 0.0, -1.0, 0.0, 3.0), EPSILON, "dalle : face haute à mi-bloc");
	}

	// --- Profil et normale --------------------------------------------------------------------------------------

	@Test
	void flatGroundGivesExactGapAndVerticalNormal() {
		Probe probe = new Probe(WheelTestWorld.floor(FLOOR), WheelSize.SMALL);
		WheelState wheel = probe.topAt(10.25, FLOOR + 0.65, 10.5).generate();
		WheelSet.Spec spec = probe.wheels.spec(0);
		assertTrue(wheel.touching, "roue au sol");
		assertEquals(0.15, wheel.gap, EPSILON, "c = t − r sous le centre");
		assertEquals(spec.travel() - 0.15, wheel.compression, EPSILON, "x = course − c");
		assertEquals(0.0, wheel.nx, EPSILON);
		assertEquals(1.0, wheel.ny, EPSILON, "normale verticale");
		assertEquals(FLOOR, wheel.py, EPSILON, "point d'application au bas de la roue");
		assertEquals(27, probe.wheels.cast.rays, "1×1 : une ligne médiane de 9 rayons et deux lignes de bord");
		for (int ray = WheelGeometry.RAYS_PER_LINE; ray < probe.wheels.cast.rays; ray++) {
			assertEquals(Double.POSITIVE_INFINITY, probe.wheels.cast.gaps[ray], "sol uniforme : les lignes de bord ne comptent pas");
		}
		double r = spec.radius();
		assertEquals(0.65 - Math.sqrt(r * r - Math.pow(0.35 * r, 2.0)), probe.wheels.cast.gaps[1], EPSILON, "c_k = t_k − √(r² − x_k²)");
		assertEquals(Double.POSITIVE_INFINITY, probe.wheels.cast.gaps[7], "rayon à 0,95·r : sol au-delà de course + √(r² − x_k²)");

		WheelState high = probe.topAt(10.25, FLOOR + 0.5 + spec.travel() + 0.01, 10.5).generate();
		assertFalse(high.touching, "c > course : en l'air");
		assertEquals(0.0, high.compression, EPSILON);
	}

	@Test
	void pitchedVehicleKeepsTheFloorNormal() {
		Probe probe = new Probe(WheelTestWorld.floor(FLOOR), WheelSize.SMALL);
		WheelState wheel = probe.topAt(10.25, FLOOR + 0.65, 10.5, new Quaterniond().rotationAxis(Math.toRadians(5.0), 1.0, 0.0, 0.0)).generate();
		assertTrue(wheel.touching);
		assertEquals(1.0, wheel.ny, EPSILON, "sol plat : la normale reste celle de la face, pas celle du véhicule penché");
	}

	@Test
	void stepEdgeTiltsTheNormalBackwardBoundedAtFortyFiveDegrees() {
		// Dalle de 0,5 devant la roue (sens de roulement −Z) : son arête est 0,4 bloc devant le centre de la roue.
		BlockBoxes slab = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR || y == FLOOR && z < 10 ? (y == FLOOR ? slab : BlockBoxes.FULL)
			: BlockBoxes.EMPTY);
		Probe probe = new Probe(world, WheelSize.SMALL);
		WheelState wheel = probe.topAt(5.25, FLOOR + 1.05, 10.4).generate();
		assertTrue(wheel.touching, "la roue porte sur l'arête");
		assertEquals(Math.sqrt(0.5), wheel.ny, EPSILON, "inclinaison bornée à 45°");
		assertTrue(wheel.nz > 0.7, "normale tournée vers l'arrière (+Z) : la marche résiste à l'avance : " + wheel.nz);
		assertEquals(-1, probe.wheels.cast.planeSupport(0.5), "arête, pas un plan");
	}

	@Test
	void outerLineFindsANarrowLedge() {
		// 3×3 (lignes à 1/3 de largeur) : un rebord mince sous la seule ligne extérieure suffit.
		BlockBoxes ledge = BlockBoxes.ofBoxes(0.7, 0.0, 0.0, 1.0, 1.0, 1.0);
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y == FLOOR && x == 11 ? ledge : BlockBoxes.EMPTY);
		Probe probe = new Probe(world, WheelSize.LARGE);
		double[] a = new double[3];
		WheelGeometry.topCenter(probe.wheels.spec(0), a);
		// Centre de roue en x = 11,5 : lignes en 11,17 ; 11,5 ; 11,83 (seule la dernière est au-dessus du rebord, x ∈ [11,7 ; 12]).
		WheelState wheel = probe.topAt(11.5, FLOOR + 1.0 + 1.5 + 0.2, 10.5).generate();
		assertEquals(45, probe.wheels.cast.rays, "3×3 : trois lignes de 9 rayons et deux de bord");
		assertTrue(wheel.touching, "la ligne extérieure porte");
		assertEquals(0.2, wheel.gap, EPSILON);
		Probe medium = new Probe(WheelTestWorld.floor(FLOOR), WheelSize.MEDIUM);
		medium.topAt(10.0, FLOOR + 1.1, 10.5).generate();
		assertEquals(36, medium.wheels.cast.rays, "2×2 : deux lignes et deux de bord");
	}

	@Test
	void edgeLinesCarryEverySizeOnTheRimOfABlock() {
		for (WheelSize size : WheelSize.values()) {
			double half = size.definition().width() / 2.0;
			double r = size.definition().radius();
			// Seuls les 4 derniers centièmes de la bande sont au-dessus des blocs x ≥ 12, d'un côté puis de l'autre.
			for (int side : new int[] {1, -1}) {
				WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR && (side > 0 ? x >= 12 : x < 12) ? BlockBoxes.FULL : BlockBoxes.EMPTY);
				WheelState wheel = new Probe(world, size).topAt(12.0 - side * (half - 0.04), FLOOR + r + 0.2, 10.5).generate();
				assertTrue(wheel.touching, size + " : le bord de la bande porte (côté " + side + ")");
				assertEquals(0.2, wheel.gap, EPSILON, size + " : écart sous le bord");
				assertEquals(1.0, wheel.ny, EPSILON, size + " : normale de la face");
			}
			// Mur plus haut que la roue, sous le seul bord : un flanc, la roue repose sur le sol à côté.
			WheelTestWorld wall = new WheelTestWorld((x, y, z) -> y < FLOOR || x >= 12 && y < FLOOR + 6 ? BlockBoxes.FULL : BlockBoxes.EMPTY);
			WheelState beside = new Probe(wall, size).topAt(12.0 - (half - 0.04), FLOOR + r + 0.2, 10.5).generate();
			assertEquals(0.2, beside.gap, EPSILON, size + " : le mur le long du flanc ne compte pas");
		}
	}

	// --- Jante et contact ------------------------------------------------------------------------------------------

	@Test
	void rimTouchesWhenTheWheelIsPushedIntoTheGround() {
		Probe probe = new Probe(WheelTestWorld.floor(FLOOR), WheelSize.SMALL);
		WheelState wheel = probe.topAt(10.25, FLOOR + 0.48, 10.5).generate();
		assertTrue(wheel.gap < 0.0, "jante enfoncée de 0,02 : " + wheel.gap);
		assertEquals(probe.wheels.spec(0).travel(), wheel.compression, EPSILON, "suspension en butée");
		// Un sous-pas complet : les contacts « jante » sont résolus avec les contacts ordinaires.
		probe.body.setBody(probe.state, probe.inverseMass, probe.inverseInertia, probe.center);
		ContactSolver.resolve(probe.body, ShipPhysics.TICK_SECONDS);
		assertTrue(probe.body.lastContactCount() >= 1, "contacts « jante » ajoutés : " + probe.body.lastContactCount());
		assertTrue(probe.state.velocity.y > 0.0, "la jante et la suspension repoussent le corps");
		assertTrue(probe.body.drainImpacts().isEmpty(), "né en chevauchement (premier sous-pas) : aucun choc");
	}

	@Test
	void contactDistinguishesTouchingFreeAndUnknown() {
		Probe probe = new Probe(WheelTestWorld.floor(FLOOR), WheelSize.SMALL);
		assertEquals(WheelCast.WheelContact.TOUCHING, probe.topAt(10.25, FLOOR + 0.65, 10.5).contact());
		assertEquals(WheelCast.WheelContact.FREE, probe.topAt(10.25, FLOOR + 3.0, 10.5).contact());
		Probe unloaded = new Probe(WheelTestWorld.floor(FLOOR).markUnavailable(0, 0), WheelSize.SMALL);
		assertEquals(WheelCast.WheelContact.UNKNOWN, unloaded.topAt(10.25, FLOOR + 0.65, 10.5).contact(),
			"au-dessus d'un chunk indisponible : on ne sait pas");
		CollisionBody bare = new CollisionBody();
		assertEquals(WheelCast.WheelContact.FREE, WheelCast.contact(bare, WheelTestWorld.floor(FLOOR)), "sans roue : libre");
	}

	@Test
	void surfaceComesFromTheBlockUnderTheWheel() {
		CollisionWorld ice = WheelTestWorld.floor(FLOOR).surfaces((x, y, z) -> CollisionWorld.Surface.of(0.98F, 1.0F));
		WheelState onIce = new Probe(ice, WheelSize.SMALL).topAt(10.25, FLOOR + 0.65, 10.5).generate();
		assertEquals(WheelSet.Spec.DEFAULT_FRICTION * 0.05, onIce.mu, EPSILON, "glace : μ ≈ 0,04");
		CollisionWorld soulSand = WheelTestWorld.floor(FLOOR).surfaces((x, y, z) -> CollisionWorld.Surface.of(0.6F, 0.4F));
		WheelState sunk = new Probe(soulSand, WheelSize.SMALL).topAt(10.25, FLOOR + 0.65, 10.5).generate();
		assertEquals(WheelSolver.ROLLING_RESISTANCE + 0.15, sunk.rolling, 1.0e-6, "sable des âmes : roulement + 0,15");
		assertEquals(CollisionWorld.Surface.NEUTRAL, CollisionWorld.Surface.of(Blocks.STONE.defaultBlockState()), "pierre : neutre");
		assertEquals(0.5, CollisionWorld.Surface.of(Blocks.SLIME_BLOCK.defaultBlockState()).grip(), 1.0e-6, "slime : adhérence ×0,5");
		assertEquals(0.05, CollisionWorld.Surface.of(Blocks.BLUE_ICE.defaultBlockState()).grip(), EPSILON, "glace bleue : plancher 0,05");
		assertEquals(0.15, CollisionWorld.Surface.of(Blocks.HONEY_BLOCK.defaultBlockState()).rolling(), 1.0e-6, "miel : roulement + 0,15");
	}

	@Test
	void rimKeysLiveOutsideHullAndWorldKeys() {
		LongOpenHashSet keys = new LongOpenHashSet();
		for (int wheel = 0; wheel < WheelSet.MAX_WHEELS; wheel++) {
			for (int ray = 0; ray < WheelGeometry.MAX_RAYS; ray++) {
				long key = WheelCast.rimKey(wheel, ray);
				assertTrue(keys.add(key), "clé unique");
				assertEquals(WheelCast.RIM_KEY_MARKER, key >>> 21 & 0x1FFFFFL, "y quantifié = 16 384 blocs");
				assertTrue(key >= 0 && (key & 1L << 62) == 0, "hors des clés de choc entre vaisseaux (bit 62)");
			}
			for (int side = 0; side < WheelCast.WALL_SIDES; side++) {
				long key = WheelCast.wallKey(wheel, side);
				assertTrue(keys.add(key), "clé de contact de mur unique");
				assertEquals(WheelCast.RIM_KEY_MARKER, key >>> 21 & 0x1FFFFFL, "même marque que la jante");
			}
		}
	}

	// --- Géométrie ---------------------------------------------------------------------------------------------------

	@Test
	void sweptBoxCoversTravelAndSteeringOutsideTheFace() {
		WheelSet.Spec straight = WheelSet.Spec.builder(WheelSize.SMALL).at(0.5, 0.5, 0.5).axis(1.0, 0.0, 0.0).steering(false).build();
		double[] box = new double[6];
		WheelGeometry.sweptBox(straight, box);
		assertEquals(1.0, box[0], EPSILON, "commence à la face de montage (jambe comprise)");
		assertEquals(1.0 + WheelGeometry.STRUT_GAP + 0.5, box[3], EPSILON, "jambe puis largeur 0,5");
		// Lu dans la définition (axe abaissé de la 1×1 : WheelParamsTest#smallWheelTuning fige les valeurs).
		double drop = WheelSize.SMALL.definition().axleDrop();
		double travel = WheelSize.SMALL.definition().maxTravel();
		assertEquals(0.5 - drop - 0.5, box[1], EPSILON, "bas de roue à pleine détente");
		assertEquals(0.5 - (drop - travel) + 0.5, box[4], EPSILON, "haut de roue en butée");
		assertEquals(0.0, box[2], EPSILON);
		assertEquals(1.0, box[5], EPSILON);
		WheelSet.Spec steered = straight.toBuilder().steering(true).build();
		WheelGeometry.sweptBox(steered, box);
		assertEquals(0.5 - Math.hypot(0.5, 0.25), box[2], EPSILON, "braquée de 30° : la roue balaie √(r² + (l/2)²) le long du roulement");
		assertEquals(1.0, box[0], EPSILON, "coupée à la face");

		double[] a = new double[3];
		WheelGeometry.topCenter(straight, a);
		assertEquals(0.5 + 0.5 + 0.375 + 0.25, a[0], EPSILON, "centre de roue : ½ + jambe 0,375 + ½ largeur (WheelLayout.axleOffset)");
		assertEquals(0.5 - (drop - travel), a[1], EPSILON, "A : axleDrop − course sous le centre du bloc");
		WheelGeometry.fullExtensionCenter(straight, a);
		assertEquals(0.5 - drop, a[1], EPSILON, "E : axleDrop sous le centre du bloc");
	}

	@Test
	void layoutMatchesTheRenderer() {
		// WheelLayout (lot R1, rendu) : centre de roue à ½ + 0,375 + ½ largeur du centre du carter le long de la face de montage, et à
		// axleDrop − compression sous lui. La physique doit donner les mêmes points A (butée) et E (pleine détente).
		double[] a = new double[3];
		for (WheelSize size : WheelSize.values()) {
			WheelSet.Spec spec = WheelSet.Spec.builder(size).at(0.5, 0.5, 0.5).axis(0.0, 0.0, 1.0).build();
			double axleOffset = 0.5 + 0.375 + size.definition().width() / 2.0;
			WheelGeometry.topCenter(spec, a);
			assertEquals(0.5 + axleOffset, a[2], EPSILON, size + " : décalage le long de la face de montage");
			assertEquals(0.5, a[0], EPSILON, size + " : pas de décalage le long du roulement");
			assertEquals(0.5 - (size.definition().axleDrop() - size.definition().maxTravel()), a[1], EPSILON, size + " : butée haute");
			WheelGeometry.fullExtensionCenter(spec, a);
			assertEquals(0.5 - size.definition().axleDrop(), a[1], EPSILON, size + " : pleine détente");
		}
	}

	@Test
	void obstructionWarnsAboutAssemblyBlocksAndOtherWheels() {
		WheelSet.Spec wheel = WheelSet.Spec.builder(WheelSize.SMALL).at(0.5, 0.5, 0.5).axis(1.0, 0.0, 0.0).build();
		assertFalse(WheelGeometry.obstructed(wheel, (x, y, z) -> x == 0 && y == 0 && z == 0), "son propre bloc ne gêne pas");
		assertTrue(WheelGeometry.obstructed(wheel, (x, y, z) -> x == 1 && y == 0 && z == 0), "bloc devant la face de montage");
		assertTrue(WheelGeometry.obstructed(wheel, (x, y, z) -> x == 1 && y == -1 && z == 0), "bloc sous la roue");
		assertFalse(WheelGeometry.obstructed(wheel, (x, y, z) -> x == 1 && y == -2 && z == 0),
			"axe abaissé : la 1×1 à pleine détente ne descend pas jusqu'à la deuxième rangée sous le carter");
		assertFalse(WheelGeometry.obstructed(wheel, (x, y, z) -> x == -1 || y == 1 || x == 0), "châssis voisin, côté opposé, dessus : libres");
		assertTrue(WheelGeometry.obstructed(wheel, (x, y, z) -> x == 1 && y == 0 && z == 1), "braquée : le coin voisin est balayé");
		assertFalse(WheelGeometry.obstructed(wheel.toBuilder().steering(false).build(), (x, y, z) -> x == 1 && y == 0 && z == 1),
			"sans braquage : le coin voisin est libre");
		WheelSet.Spec facing = WheelSet.Spec.builder(WheelSize.SMALL).at(2.5, 0.5, 0.5).axis(-1.0, 0.0, 0.0).build();
		assertTrue(WheelGeometry.overlaps(wheel, facing), "deux roues face à face dans un vide d'un bloc se gênent");
		WheelSet.Spec far = WheelSet.Spec.builder(WheelSize.SMALL).at(4.5, 0.5, 0.5).axis(1.0, 0.0, 0.0).build();
		assertFalse(WheelGeometry.overlaps(wheel, far));
	}

	@Test
	void bodyBoundsIncludeTheWheelVolumes() {
		Probe probe = new Probe(WheelTestWorld.floor(FLOOR), WheelSize.LARGE);
		probe.topAt(10.0, FLOOR + 5.0, 10.0);
		double[] withWheels = new double[6];
		assertTrue(probe.body.worldBox(probe.state, probe.center, 0.0, 0.0, 0.0, withWheels));
		probe.body.setWheels(null);
		double[] hullOnly = new double[6];
		assertTrue(probe.body.worldBox(probe.state, probe.center, 0.0, 0.0, 0.0, hullOnly));
		double blockBottom = hullOnly[1];
		assertEquals(blockBottom + 0.5 - 1.30 - 1.5, withWheels[1], EPSILON, "3×3 : jusqu'à 2,3 blocs sous le bas du carter");
		assertTrue(withWheels[3] > hullOnly[3] + 1.0, "et hors de la face de montage");
	}
}
