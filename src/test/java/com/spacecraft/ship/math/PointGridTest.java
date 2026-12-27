package com.spacecraft.ship.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Grille de points ({@link PointGrid}, audit de sécurité de la 0.3.0) : aucun voisin manqué, et peu de points passés pour rien. */
class PointGridTest {
	private static TreeSet<Integer> around(PointGrid grid, List<Vector3d> points, Vector3d center, double radius) {
		TreeSet<Integer> found = new TreeSet<>();
		grid.forNeighbors(center, i -> {
			if (points.get(i).distance(center) <= radius) {
				found.add(i);
			}
		});
		return found;
	}

	/** Mêmes voisins qu'en comparant tous les points, distances égales à la limite et coordonnées négatives ou lointaines comprises. */
	@Test
	void noNeighborIsMissed() {
		Random random = new Random(7);
		int found = 0;
		for (int trial = 0; trial < 300; trial++) {
			double radius = new double[] {0.0, 0.5, 1.0, 2.3}[trial % 4];
			Vector3d origin = new Vector3d(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1).mul(trial % 3 == 0 ? 2.9e7 : 3_000.0);
			List<Vector3d> points = new ArrayList<>();
			for (int i = 0; i < 120; i++) {
				// Une fois sur deux sur une grille d'un demi-bloc : distances exactement égales à la limite.
				Vector3d point = new Vector3d(random.nextInt(13), random.nextInt(13), random.nextInt(13)).mul(0.5);
				if (random.nextBoolean()) {
					point.add(random.nextDouble(), random.nextDouble(), random.nextDouble());
				}
				points.add(point.add(origin));
			}
			PointGrid grid = new PointGrid(points.size(), points::get, radius);
			for (Vector3d center : points) {
				TreeSet<Integer> expected = new TreeSet<>();
				for (int i = 0; i < points.size(); i++) {
					if (points.get(i).distance(center) <= radius) {
						expected.add(i);
					}
				}
				assertEquals(expected, around(grid, points, center, radius), "disposition " + trial);
				found += expected.size() - 1;
			}
		}
		assertTrue(found > 10_000, "dispositions utiles : " + found);
	}

	/** Deux plaques de 50 × 40 points face à face : quelques points passés par recherche, pas deux mille. */
	@Test
	void fewPointsAreVisited() {
		List<Vector3d> points = new ArrayList<>();
		for (int plate = 0; plate < 2; plate++) {
			for (int x = 0; x < 50; x++) {
				for (int z = 0; z < 40; z++) {
					points.add(new Vector3d(x + 0.5, 80.0 + 0.2 * plate, z + 0.5));
				}
			}
		}
		PointGrid grid = new PointGrid(points.size(), points::get, 0.5);
		int[] visited = new int[1];
		for (Vector3d point : points) {
			grid.forNeighbors(point, i -> visited[0]++);
		}
		assertTrue(visited[0] <= 16 * points.size(), "points passés : " + visited[0] + " pour " + points.size());
	}

	/** Coordonnées infinies, absurdes ou non définies : la recherche se termine, et retrouve les points ordinaires. */
	@Test
	void absurdCoordinatesEnd() {
		List<Vector3d> points = List.of(new Vector3d(1.0, 2.0, 3.0), new Vector3d(Double.POSITIVE_INFINITY, 0.0, 0.0), new Vector3d(1.0e300, -1.0e300, 0.0),
			new Vector3d(Double.NaN, 0.0, 0.0), new Vector3d(1.2, 2.0, 3.0));
		PointGrid grid = new PointGrid(points.size(), points::get, 0.5);
		for (Vector3d center : points) {
			grid.forNeighbors(center, i -> {
			});
		}
		assertEquals(new TreeSet<>(List.of(0, 4)), around(grid, points, points.getFirst(), 0.5));
	}
}
