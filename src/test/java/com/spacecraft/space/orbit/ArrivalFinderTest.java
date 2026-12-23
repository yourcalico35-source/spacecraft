package com.spacecraft.space.orbit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.earth.EarthFace;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Recherche du point d'arrivée (P6B_DESIGN §3.4, P6C_DESIGN §C) sur un monde synthétique : ordre des candidats (le long de
 * la direction vers l'intérieur, puis anneaux dans le plan des tangentes), bornes verticales, refus, chunk non prêt, boîte
 * seule d'un joueur.
 */
class ArrivalFinderTest {
	/** Vaisseau de 3 × 2 × 3 blocs, centre de masse au milieu. */
	private static final List<AABB> BOXES = new ArrayList<>();
	private static final AABB BOUNDS = new AABB(0, 0, 0, 3, 2, 3);
	/** Montée par la face est d'une Terre : le long de +X, anneaux dans le plan (−Y, Z), boîte bornée à ±2016. */
	private static final ArrivalFinder.Search EAST = new ArrivalFinder.Search(EarthFace.EAST.normal(), EarthFace.EAST.tangentU(),
		EarthFace.EAST.tangentV(), -2016.0, 2016.0);

	static {
		for (int x = 0; x < 3; x++) {
			for (int y = 0; y < 2; y++) {
				for (int z = 0; z < 3; z++) {
					BOXES.add(new AABB(x, y, z, x + 1, y + 1, z + 1));
				}
			}
		}
	}

	private static ShipTransform pose(double x, double y, double z) {
		return new ShipTransform(new Vector3d(x, y, z), new Quaterniond(), new Vector3d(1.5, 1.0, 1.5));
	}

	/** Monde synthétique : boîtes pleines et zone non chargée. */
	private record World(List<AABB> solids, AABB notReady) implements OccupancyProbe {
		World(List<AABB> solids) {
			this(solids, new AABB(1e9, 1e9, 1e9, 1e9 + 1, 1e9 + 1, 1e9 + 1));
		}

		@Override
		public Occupancy test(AABB box) {
			if (box.intersects(notReady)) {
				return Occupancy.NOT_READY;
			}
			for (AABB solid : solids) {
				if (solid.intersects(box)) {
					return Occupancy.BLOCKED;
				}
			}
			return Occupancy.FREE;
		}
	}

	@Test
	void freePlannedPoseIsKept() {
		ArrivalFinder.Result result = ArrivalFinder.find(new World(List.of()), BOXES, BOUNDS, pose(10, 600, 10), ArrivalFinder.Search.UP);
		assertEquals(ArrivalFinder.Outcome.FOUND, result.outcome());
		assertEquals(600.0, result.pose().position().y(), 1.0e-12);
	}

	@Test
	void obstructedArrivalMovesInwardFirst() {
		// Un vaisseau sur la pose prévue : le premier pas de 8 vers le haut est libre (tranche, montée par le dessus).
		World world = new World(List.of(new AABB(5, 595, 5, 15, 602, 15)));
		ArrivalFinder.Result result = ArrivalFinder.find(world, BOXES, BOUNDS, pose(10, 600, 10), ArrivalFinder.Search.UP);
		assertEquals(ArrivalFinder.Outcome.FOUND, result.outcome());
		assertEquals(608.0, result.pose().position().y(), 1.0e-12);
		assertEquals(10.0, result.pose().position().x(), 1.0e-12);

		// Rentrée dans l'Overworld : vers le bas.
		World ground = new World(List.of(new AABB(5, 1166, 5, 15, 1172, 15)));
		ArrivalFinder.Result down = ArrivalFinder.find(ground, BOXES, BOUNDS, pose(10, 1168, 10), ArrivalFinder.Search.DOWN);
		assertEquals(ArrivalFinder.Outcome.FOUND, down.outcome());
		assertEquals(1160.0, down.pose().position().y(), 1.0e-12);
	}

	@Test
	void sideFaceSearchGoesAlongTheNormalThenInTheFacePlane() {
		List<Vector3d> candidates = ArrivalFinder.candidates(EAST, new AABB(-2, -2, -2, 2, 2, 2));
		assertEquals(new Vector3d(), candidates.get(0));
		assertEquals(new Vector3d(8, 0, 0), candidates.get(1), "premier pas le long de la normale (+X)");
		assertEquals(new Vector3d(ArrivalFinder.MAX_INWARD, 0, 0), candidates.get(ArrivalFinder.MAX_INWARD / ArrivalFinder.STEP));
		for (Vector3d offset : candidates.subList(1 + ArrivalFinder.MAX_INWARD / ArrivalFinder.STEP, candidates.size())) {
			assertEquals(0.0, offset.x, 1.0e-12, "anneau hors du plan de la face : " + offset);
		}
		// Colonne bloquée le long de la normale : premier anneau (rayon 16), dans le plan (−Y, Z), à la même distance.
		World column = new World(List.of(new AABB(600, 595, 5, 760, 605, 15)));
		ArrivalFinder.Result result = ArrivalFinder.find(column, BOXES, BOUNDS, pose(610, 600, 10), EAST);
		assertEquals(ArrivalFinder.Outcome.FOUND, result.outcome());
		assertEquals(610.0, result.pose().position().x(), 1.0e-12, "même distance de la face");
		double moved = Math.hypot(result.pose().position().y() - 600, result.pose().position().z() - 10);
		assertEquals(16.0, moved, 0.6, "premier anneau de rayon 16");
	}

	@Test
	void candidatesStayWithinTheVerticalBounds() {
		ArrivalFinder.Search top = new ArrivalFinder.Search(new Vec3(0, 1, 0), new Vec3(1, 0, 0), new Vec3(0, 0, 1), -2016.0, 2016.0);
		AABB planned = new AABB(-2, 1990, -2, 2, 2000, 2);
		for (Vector3d offset : ArrivalFinder.candidates(top, planned)) {
			assertTrue(planned.maxY + offset.y <= 2016.0, "candidat hors des bornes : " + offset);
		}
		assertEquals(1 + 2 + 24, ArrivalFinder.candidates(top, planned).size(), "deux pas vers le haut, puis les anneaux");
		assertTrue(ArrivalFinder.candidates(top, new AABB(-2, 2010, -2, 2, 2020, 2)).isEmpty(), "pose prévue hors bornes");
	}

	@Test
	void everythingBlockedIsObstructed() {
		World full = new World(List.of(new AABB(-1000, -1000, -1000, 1000, 2000, 1000)));
		ArrivalFinder.Result result = ArrivalFinder.find(full, BOXES, BOUNDS, pose(10, 600, 10), ArrivalFinder.Search.UP);
		assertEquals(ArrivalFinder.Outcome.OBSTRUCTED, result.outcome());
	}

	@Test
	void unloadedChunkStopsTheSearch() {
		World world = new World(List.of(new AABB(5, 595, 5, 15, 602, 15)), new AABB(5, 600, 5, 15, 620, 15));
		ArrivalFinder.Result result = ArrivalFinder.find(world, BOXES, BOUNDS, pose(10, 600, 10), ArrivalFinder.Search.UP);
		assertEquals(ArrivalFinder.Outcome.NOT_READY, result.outcome());
	}

	@Test
	void playerBoxUsesTheSameCandidates() {
		AABB player = new AABB(-0.3, 2016.0, -0.3, 0.3, 2017.8, 0.3);
		ArrivalFinder.BoxResult free = ArrivalFinder.findBox(new World(List.of()), player, ArrivalFinder.Search.DOWN);
		assertEquals(ArrivalFinder.Outcome.FOUND, free.outcome());
		assertEquals(Vec3.ZERO, free.offset());
		World ship = new World(List.of(new AABB(-3, 2014, -3, 3, 2019, 3)));
		ArrivalFinder.BoxResult moved = ArrivalFinder.findBox(ship, player, ArrivalFinder.Search.DOWN);
		assertEquals(ArrivalFinder.Outcome.FOUND, moved.outcome());
		assertEquals(new Vec3(0, -8, 0), moved.offset(), "un pas dans le sens du déplacement");
	}

	@Test
	void rotatedShipIsTestedBlockByBlock() {
		// Vaisseau en L tourné de 90° autour de Y : la boîte englobante recoupe un obstacle que seuls les blocs évitent.
		List<AABB> l = List.of(new AABB(0, 0, 0, 1, 1, 1), new AABB(0, 0, 1, 1, 1, 2), new AABB(0, 0, 2, 1, 1, 3), new AABB(1, 0, 2, 2, 1, 3),
			new AABB(2, 0, 2, 3, 1, 3));
		AABB bounds = new AABB(0, 0, 0, 3, 1, 3);
		ShipTransform pose = new ShipTransform(new Vector3d(0, 0, 0), new Quaterniond().rotationY(Math.PI / 2), new Vector3d(1.5, 0.5, 1.5));
		AABB world = pose.toWorldAabb(bounds);
		// Obstacle dans le coin vide de la boîte englobante du L (repéré en monde).
		AABB emptyCorner = pose.toWorldAabb(new AABB(2.3, 0.3, 0.3, 2.7, 0.7, 0.7));
		World probe = new World(List.of(emptyCorner));
		assertEquals(OccupancyProbe.Occupancy.BLOCKED, probe.test(world));
		ArrivalFinder.Result result = ArrivalFinder.find(probe, l, bounds, pose, ArrivalFinder.Search.UP);
		assertNotNull(result.pose());
		assertEquals(0.0, result.pose().position().y(), 1.0e-12, "la pose prévue est libre bloc par bloc");
	}
}
