package com.spacecraft.projectile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Calculs de la sortie des perles (docs/PROJECTILES_DESIGN.md §6, contre-revue K1 et mineur 7, troisième contre-revue M-2) : instants
 * d'entrée et de sortie d'une boîte mobile dans des bornes ; dérive d'un chemin ; cases d'une zone et budget d'une arrivée.
 */
class HullEscapeTest {
	private static final double EPSILON = 1.0e-9;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void boxInsideBoundsLeavesAtFarFace() {
		double[] span = new double[2];
		AABB extent = new AABB(0.0, 0.0, 0.0, 10.0, 5.0, 5.0);
		AABB box = AABB.ofSize(new Vec3(2.0, 2.5, 2.5), 0.6, 0.6, 0.6);
		assertTrue(HullEscape.overlap(box, new Vec3(1.0, 0.0, 0.0), extent, span));
		assertTrue(span[0] < 0.0, "déjà dedans au départ");
		assertEquals(10.0 - 1.7, span[1], EPSILON);
		assertTrue(HullEscape.overlap(box, new Vec3(-1.0, 0.0, 0.0), extent, span));
		assertEquals(2.3, span[1], EPSILON);
	}

	@Test
	void boxAheadOfBoundsEntersThenLeaves() {
		double[] span = new double[2];
		AABB extent = new AABB(5.0, 0.0, 0.0, 8.0, 4.0, 4.0);
		AABB box = AABB.ofSize(new Vec3(1.0, 2.0, 2.0), 0.6, 0.6, 0.6);
		assertTrue(HullEscape.overlap(box, new Vec3(1.0, 0.0, 0.0), extent, span));
		assertEquals(5.0 - 1.3, span[0], EPSILON);
		assertEquals(8.0 - 0.7, span[1], EPSILON);
	}

	@Test
	void boxBesideOrBehindBoundsNeverOverlaps() {
		double[] span = new double[2];
		AABB extent = new AABB(5.0, 0.0, 0.0, 8.0, 4.0, 4.0);
		// À côté : jamais dans l'intervalle en z.
		assertFalse(HullEscape.overlap(AABB.ofSize(new Vec3(1.0, 2.0, 6.0), 0.6, 0.6, 0.6), new Vec3(1.0, 0.0, 0.0), extent, span));
		// Bord à bord : contact sans recouvrement.
		assertFalse(HullEscape.overlap(new AABB(1.0, 1.0, 4.0, 1.6, 1.6, 4.6), new Vec3(1.0, 0.0, 0.0), extent, span));
		// Derrière : le recouvrement est dans le passé.
		assertTrue(HullEscape.overlap(AABB.ofSize(new Vec3(10.0, 2.0, 2.0), 0.6, 0.6, 0.6), new Vec3(1.0, 0.0, 0.0), extent, span));
		assertTrue(span[1] < 0.0);
	}

	@Test
	void diagonalPathUsesLatestEntryAndEarliestExit() {
		double[] span = new double[2];
		AABB extent = new AABB(2.0, 2.0, 0.0, 6.0, 4.0, 1.0);
		AABB box = new AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0);
		Vec3 direction = new Vec3(1.0, 1.0, 0.0).normalize();
		assertTrue(HullEscape.overlap(box, direction, extent, span));
		double scale = Math.sqrt(2.0);
		assertEquals(1.0 * scale, span[0], EPSILON);
		assertEquals(4.0 * scale, span[1], EPSILON);
	}

	@Test
	void driftIsTheLateralGapFromTheNearestWorldAxis() {
		assertEquals(0.0, HullEscape.drift(new Vec3(1.0, 0.0, 0.0), 60.0), EPSILON);
		assertEquals(0.0, HullEscape.drift(new Vec3(0.0, 0.0, -1.0), 60.0), EPSILON);
		// Tourné de 1e-7 rad : 6e-6 bloc sur 60, sous le seuil d'une seule boîte.
		Vec3 tilted = new Vec3(Math.cos(1.0e-7), 0.0, Math.sin(1.0e-7));
		assertEquals(6.0e-6, HullEscape.drift(tilted, 60.0), 1.0e-12);
		assertTrue(HullEscape.drift(tilted, 60.0) <= HullEscape.ALIGNED_DRIFT);
		// En biais : la dérive est l'écart à l'axe le plus proche.
		Vec3 diagonal = new Vec3(3.0, 4.0, 0.0).normalize();
		assertEquals(0.6 * 10.0, HullEscape.drift(diagonal, 10.0), 1.0e-9);
		assertFalse(HullEscape.drift(diagonal, 10.0) <= HullEscape.ALIGNED_DRIFT);
	}

	@Test
	void cellsCountTheOneBlockRing() {
		assertEquals(27L, HullEscape.Budget.cells(new AABB(0.2, 0.2, 0.2, 0.8, 0.8, 0.8)));
		assertEquals(4L * 3L * 3L, HullEscape.Budget.cells(new AABB(0.7, 0.2, 0.2, 1.3, 0.8, 0.8)));
		assertEquals(13L * 3L * 3L, HullEscape.Budget.cells(new AABB(0.2, 0.2, 0.2, 10.5, 0.8, 0.8)));
	}

	@Test
	void budgetRefusesWithoutSpendingWhenShort() {
		HullEscape.Budget budget = new HullEscape.Budget(60L);
		AABB cell = new AABB(0.2, 0.2, 0.2, 0.8, 0.8, 0.8);
		assertTrue(budget.spend(cell));
		assertEquals(33L, budget.left());
		assertFalse(budget.spend(cell, 2), "54 cases pour 33");
		assertEquals(33L, budget.left(), "rien pris");
		assertTrue(budget.spend(cell));
		assertEquals(6L, budget.left());
		assertFalse(budget.spend(cell));
	}
}
