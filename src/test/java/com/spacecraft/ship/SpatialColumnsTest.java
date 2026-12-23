package com.spacecraft.ship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Audit de sécurité du 2026-12-05, 5.H1 : index spatial par colonnes ({@link SpatialColumns}), contre une recherche exhaustive. */
class SpatialColumnsTest {
	private static boolean overlaps(double[] a, double minX, double minZ, double maxX, double maxZ) {
		return a[0] <= maxX && minX <= a[2] && a[1] <= maxZ && minZ <= a[3];
	}

	private static void assertSortedUnique(IntArrayList keys) {
		for (int i = 1; i < keys.size(); i++) {
			assertTrue(keys.getInt(i - 1) < keys.getInt(i), "clés triées et sans doublon");
		}
	}

	@Test
	void queriesAreSupersetsOfBruteForceOnRandomScenes() {
		Random random = new Random(20261205L);
		SpatialColumns index = new SpatialColumns();
		Map<Integer, double[]> boxes = new HashMap<>();
		IntArrayList out = new IntArrayList();
		for (int round = 0; round < 3_000; round++) {
			int key = random.nextInt(300);
			int action = random.nextInt(10);
			if (action == 0) {
				index.remove(key);
				boxes.remove(key);
			} else {
				double x = (random.nextDouble() - 0.5) * 2_000.0;
				double z = (random.nextDouble() - 0.5) * 2_000.0;
				double w = random.nextInt(8) == 0 ? random.nextDouble() * 400.0 : random.nextDouble() * 40.0;
				double d = random.nextInt(8) == 0 ? random.nextDouble() * 400.0 : random.nextDouble() * 40.0;
				double[] box = {x, z, x + w, z + d};
				if (random.nextInt(50) == 0) {
					box[2] = Double.NaN;
				}
				index.put(key, box[0], box[1], box[2], box[3]);
				boxes.put(key, box);
			}
			assertEquals(boxes.size(), index.size());
			double qx = (random.nextDouble() - 0.5) * 2_000.0;
			double qz = (random.nextDouble() - 0.5) * 2_000.0;
			double qw = random.nextDouble() * 120.0;
			double qd = random.nextDouble() * 120.0;
			assertTrue(index.query(qx, qz, qx + qw, qz + qd, out));
			assertSortedUnique(out);
			for (Map.Entry<Integer, double[]> entry : boxes.entrySet()) {
				double[] box = entry.getValue();
				boolean wide = Double.isNaN(box[2]);
				if (wide || overlaps(box, qx, qz, qx + qw, qz + qd)) {
					assertTrue(out.contains(entry.getKey().intValue()), "clé " + entry.getKey() + " manquante");
				}
			}
			for (int i = 0; i < out.size(); i++) {
				assertTrue(boxes.containsKey(out.getInt(i)), "clé retirée encore rendue");
			}
		}
	}

	@Test
	void touchingBoundsAreFound() {
		SpatialColumns index = new SpatialColumns();
		IntArrayList out = new IntArrayList();
		// Bord commun exactement sur une limite de colonne (32), puis en un seul point, puis aux coordonnées négatives.
		index.put(1, 0.0, 0.0, 32.0, 32.0);
		index.put(2, -64.5, -64.5, -32.0, -32.0);
		assertTrue(index.query(32.0, 32.0, 40.0, 40.0, out));
		assertTrue(out.contains(1));
		assertTrue(index.query(-32.0, -32.0, -31.0, -31.0, out));
		assertTrue(out.contains(2));
		assertTrue(index.query(-1.0e-9, -1.0e-9, -1.0e-9, -1.0e-9, out));
		assertFalse(out.contains(1), "juste avant le bord : colonne voisine, sans cette clé");
	}

	@Test
	void nonFiniteOrHugeBoxesAreReturnedByEveryQuery() {
		SpatialColumns index = new SpatialColumns();
		IntArrayList out = new IntArrayList();
		index.put(1, Double.NEGATIVE_INFINITY, 0.0, 10.0, 10.0);
		index.put(2, 0.0, 0.0, 10_000.0, 10.0);
		index.put(3, 5.0, 5.0, 1.0, 1.0);
		index.put(4, 3.0e9, 0.0, 3.0e9 + 1.0, 1.0);
		assertTrue(index.query(5_000.0, 5_000.0, 5_001.0, 5_001.0, out));
		assertEquals(IntArrayList.of(1, 2, 3, 4), out);
		// Rangée à part, puis replacée normalement : plus rendue au loin.
		index.put(2, 0.0, 0.0, 10.0, 10.0);
		assertTrue(index.query(5_000.0, 5_000.0, 5_001.0, 5_001.0, out));
		assertEquals(IntArrayList.of(1, 3, 4), out);
		index.putWide(2);
		assertTrue(index.query(5_000.0, 5_000.0, 5_001.0, 5_001.0, out));
		assertEquals(IntArrayList.of(1, 2, 3, 4), out);
	}

	@Test
	void hugeOrNonFiniteQueriesAreRefused() {
		SpatialColumns index = new SpatialColumns();
		IntArrayList out = new IntArrayList();
		index.put(1, 0.0, 0.0, 1.0, 1.0);
		assertFalse(index.query(0.0, 0.0, 100_000.0, 1.0, out));
		assertTrue(out.isEmpty());
		assertFalse(index.query(Double.NaN, 0.0, 1.0, 1.0, out));
		assertFalse(index.query(0.0, 0.0, Double.POSITIVE_INFINITY, 1.0, out));
	}

	@Test
	void movingAndRemovingKeepsColumnsClean() {
		SpatialColumns index = new SpatialColumns();
		IntArrayList out = new IntArrayList();
		index.put(7, 0.0, 0.0, 5.0, 5.0);
		index.put(7, 100.0, 100.0, 105.0, 105.0);
		assertTrue(index.query(0.0, 0.0, 5.0, 5.0, out));
		assertTrue(out.isEmpty(), "ancienne place oubliée");
		assertTrue(index.query(100.0, 100.0, 101.0, 101.0, out));
		assertEquals(IntArrayList.of(7), out);
		index.remove(7);
		assertFalse(index.contains(7));
		assertEquals(0, index.size());
		assertTrue(index.query(100.0, 100.0, 101.0, 101.0, out));
		assertTrue(out.isEmpty());
	}
}
