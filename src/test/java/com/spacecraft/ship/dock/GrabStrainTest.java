package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Tension d'une saisie par patin (P8_DESIGN §5.6, remorquage) : la poussée du vaisseau saisi qui l'éloigne du remorqueur compte
 * entière, celle qui le pousse contre lui ne compte que par son cisaillement ; tenue = réglage × nombre de patins, 0 = incassable.
 */
class GrabStrainTest {
	private static final double EPS = 1.0e-9;
	/** Face du patin en repère monde : plaque du remorqueur tournée vers le bas, sur l'épave. */
	private static final Vector3d DOWN = new Vector3d(0.0, -1.0, 0.0);

	@Test
	void fullPullAwayFromTheTowCounts() {
		assertEquals(500_000.0, GrabStrain.strain(new Vector3d(0.0, -500_000.0, 0.0), DOWN), EPS);
		// En biais, mais en s'éloignant : la poussée entière.
		assertEquals(5.0, GrabStrain.strain(new Vector3d(3.0, -4.0, 0.0), DOWN), EPS);
	}

	@Test
	void pushTowardTheTowIsIgnored() {
		assertEquals(0.0, GrabStrain.strain(new Vector3d(0.0, 800_000.0, 0.0), DOWN), EPS);
	}

	@Test
	void shearCountsEvenWhenPushingTowardTheTow() {
		assertEquals(3.0, GrabStrain.strain(new Vector3d(3.0, 4.0, 0.0), DOWN), EPS);
		assertEquals(5.0, GrabStrain.strain(new Vector3d(3.0, 7.0, -4.0), DOWN), EPS);
		// Cisaillement pur.
		assertEquals(2.0, GrabStrain.strain(new Vector3d(0.0, 0.0, 2.0), DOWN), EPS);
	}

	@Test
	void unnormalizedOrMissingNormal() {
		assertEquals(3.0, GrabStrain.strain(new Vector3d(3.0, 4.0, 0.0), new Vector3d(0.0, -7.0, 0.0)), EPS);
		// Faces opposées qui s'annulent (patins sur deux faces) : la poussée entière, par prudence.
		assertEquals(5.0, GrabStrain.strain(new Vector3d(3.0, 4.0, 0.0), new Vector3d()), EPS);
	}

	@Test
	void padsAddTheirHold() {
		assertEquals(3_000_000.0, GrabStrain.holdNewtons(3_000, 1), EPS);
		assertEquals(9_000_000.0, GrabStrain.holdNewtons(3_000, 3), EPS);
		assertEquals(1_000.0, GrabStrain.holdNewtons(1, 1), EPS);
	}

	@Test
	void zeroMeansUnbreakable() {
		assertEquals(Double.POSITIVE_INFINITY, GrabStrain.holdNewtons(0, 4));
		assertFalse(GrabStrain.breaks(Double.MAX_VALUE, GrabStrain.holdNewtons(0, 1)));
		assertTrue(GrabStrain.breaks(3_000_001.0, GrabStrain.holdNewtons(3_000, 1)));
		assertFalse(GrabStrain.breaks(3_000_000.0, GrabStrain.holdNewtons(3_000, 1)), "il faut dépasser la tenue");
	}

	@Test
	void timings() {
		assertEquals(20, GrabStrain.BREAKAWAY_TICKS);
		assertEquals(100, GrabStrain.GRAB_COOLDOWN_TICKS);
	}
}
