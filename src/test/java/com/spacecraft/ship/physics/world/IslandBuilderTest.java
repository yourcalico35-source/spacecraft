package com.spacecraft.ship.physics.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** P8, lot A (critère A4) : phase large entre vaisseaux ({@link IslandBuilder}) : union-find, obstacles statiques, ordre. */
class IslandBuilderTest {
	private static double[] box(double x0, double y0, double z0, double x1, double y1, double z1) {
		return new double[] {x0, y0, z0, x1, y1, z1};
	}

	@Test
	void separatedBodiesFormSingleIslands() {
		List<IslandBuilder.Island> islands = IslandBuilder.build(
			List.of(box(0, 0, 0, 1, 1, 1), box(5, 0, 0, 6, 1, 1), box(0, 5, 0, 1, 6, 1)), List.of());
		assertEquals(3, islands.size());
		for (IslandBuilder.Island island : islands) {
			assertTrue(island.isSingle());
		}
	}

	@Test
	void overlappingBodiesAreUnitedTransitively() {
		// 0 touche 1, 1 touche 2 (pas 0 et 2) ; 3 isolé.
		List<IslandBuilder.Island> islands = IslandBuilder.build(List.of(
			box(0, 0, 0, 2, 1, 1), box(1.5, 0, 0, 4, 1, 1), box(3.5, 0, 0, 6, 1, 1), box(20, 0, 0, 21, 1, 1)), List.of());
		assertEquals(2, islands.size());
		assertArrayEquals(new int[] {0, 1, 2}, islands.get(0).dynamic());
		assertArrayEquals(new int[] {3}, islands.get(1).dynamic());
		// Les boîtes doivent se recouper sur les trois axes : même x, autre y.
		assertEquals(2, IslandBuilder.build(List.of(box(0, 0, 0, 1, 1, 1), box(0, 3, 0, 1, 4, 1)), List.of()).size());
	}

	@Test
	void obstaclesAttachWithoutJoiningIslands() {
		// Deux corps séparés posés sur le même obstacle : deux îlots, chacun avec l'obstacle (immobile, il ne transmet rien).
		List<IslandBuilder.Island> islands = IslandBuilder.build(
			List.of(box(0, 1, 0, 1, 2, 1), box(5, 1, 0, 6, 2, 1)), List.of(box(-1, 0, -1, 8, 1, 2), box(50, 0, 0, 51, 1, 1)));
		assertEquals(2, islands.size());
		assertArrayEquals(new int[] {0}, islands.get(0).obstacles());
		assertArrayEquals(new int[] {0}, islands.get(1).obstacles());
		assertFalse(islands.get(0).isSingle(), "un corps et un obstacle : îlot à résoudre en commun");
		// Obstacles entre eux : jamais d'îlot.
		assertEquals(0, IslandBuilder.build(List.of(), List.of(box(0, 0, 0, 1, 1, 1), box(0, 0, 0, 1, 1, 1))).size());
	}

	@Test
	void matchesBruteForceOnRandomScenes() {
		Random random = new Random(42L);
		for (int scene = 0; scene < 200; scene++) {
			List<double[]> dynamic = new ArrayList<>();
			List<double[]> obstacles = new ArrayList<>();
			int n = 1 + random.nextInt(12);
			int m = random.nextInt(6);
			for (int i = 0; i < n + m; i++) {
				double x = random.nextDouble() * 30;
				double y = random.nextDouble() * 10;
				double z = random.nextDouble() * 30;
				double[] b = box(x, y, z, x + 1 + random.nextDouble() * 5, y + 1 + random.nextDouble() * 3, z + 1 + random.nextDouble() * 5);
				(i < n ? dynamic : obstacles).add(b);
			}
			List<IslandBuilder.Island> islands = IslandBuilder.build(dynamic, obstacles);
			int[] islandOf = new int[n];
			int covered = 0;
			for (int k = 0; k < islands.size(); k++) {
				for (int body : islands.get(k).dynamic()) {
					islandOf[body] = k;
					covered++;
				}
			}
			assertEquals(n, covered, "chaque corps dans exactement un îlot");
			for (int i = 0; i < n; i++) {
				for (int j = i + 1; j < n; j++) {
					if (IslandBuilder.overlaps(dynamic.get(i), dynamic.get(j))) {
						assertEquals(islandOf[i], islandOf[j], "corps qui se recoupent dans le même îlot");
					}
				}
				for (int o = 0; o < m; o++) {
					boolean touches = IslandBuilder.overlaps(dynamic.get(i), obstacles.get(o));
					boolean listed = false;
					for (int listedObstacle : islands.get(islandOf[i]).obstacles()) {
						listed |= listedObstacle == o;
					}
					if (touches) {
						assertTrue(listed, "obstacle touché rattaché à l'îlot");
					}
				}
			}
			// Aucune fusion abusive : deux îlots distincts n'ont aucune paire de corps qui se recoupent (vérifié ci-dessus) et
			// chaque îlot est connexe.
			for (IslandBuilder.Island island : islands) {
				assertConnected(island.dynamic(), dynamic);
			}
		}
	}

	/**
	 * Audit de sécurité du 2026-12-05, 5.H1 : mêmes îlots, mêmes obstacles, même ordre que l'ancien balayage à liste active commune
	 * ({@link #legacyBuild}, copie de la version d'avant l'audit), y compris pour des boîtes non finies, NaN, inversées ou égales.
	 */
	@Test
	void matchesPreviousSweepExactly() {
		Random random = new Random(20261205L);
		double[] specials = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.0, 0.0, 1.0, 1.0};
		for (int scene = 0; scene < 4_000; scene++) {
			int n = random.nextInt(14);
			int m = random.nextInt(24);
			boolean exotic = scene % 3 == 0;
			List<double[]> dynamic = new ArrayList<>();
			List<double[]> obstacles = new ArrayList<>();
			for (int i = 0; i < n + m; i++) {
				double x = random.nextInt(4) == 0 ? random.nextInt(6) : random.nextDouble() * 40;
				double y = random.nextDouble() * 6;
				double z = random.nextDouble() * 40;
				double[] b = box(x, y, z, x + random.nextDouble() * 8, y + 1 + random.nextDouble() * 3, z + random.nextDouble() * 8);
				if (exotic && random.nextInt(4) == 0) {
					b[random.nextInt(6)] = specials[random.nextInt(specials.length)];
				}
				if (exotic && random.nextInt(8) == 0) {
					// Boîte inversée (la boîte « impossible » d'un corps vide en est une).
					double swap = b[0];
					b[0] = b[3];
					b[3] = swap;
				}
				(i < n ? dynamic : obstacles).add(b);
			}
			assertSameIslands(legacyBuild(dynamic, obstacles), IslandBuilder.build(dynamic, obstacles), scene);
		}
	}

	/** 5.H1 : deux obstacles ne sont jamais comparés ; 2 000 vaisseaux endormis sur la même colonne x coûtent O(n), et non O(n²). */
	@Test
	void obstaclesAreNeverComparedWithEachOther() {
		List<double[]> obstacles = new ArrayList<>();
		for (int i = 0; i < 2_000; i++) {
			obstacles.add(box(0, 0, i * 4.0, 3, 3, i * 4.0 + 3));
		}
		List<double[]> dynamic = List.of(box(0, 0, -10, 3, 3, -8), box(1, 0, 7_990, 2, 3, 7_995));
		List<IslandBuilder.Island> islands = IslandBuilder.build(dynamic, obstacles);
		assertSameIslands(legacyBuild(dynamic, obstacles), islands, 0);
		assertArrayEquals(new int[] {1997, 1998}, islands.get(1).obstacles());
		assertTrue(IslandBuilder.lastComparisons() <= 3L * (dynamic.size() + obstacles.size()),
			"comparaisons : " + IslandBuilder.lastComparisons() + " (l'ancien balayage en faisait de l'ordre de 2 000 000)");
	}

	private static void assertSameIslands(List<IslandBuilder.Island> expected, List<IslandBuilder.Island> actual, int scene) {
		assertEquals(expected.size(), actual.size(), "scène " + scene + " : nombre d'îlots");
		for (int k = 0; k < expected.size(); k++) {
			assertArrayEquals(expected.get(k).dynamic(), actual.get(k).dynamic(), "scène " + scene + ", îlot " + k + " : corps");
			assertArrayEquals(expected.get(k).obstacles(), actual.get(k).obstacles(), "scène " + scene + ", îlot " + k + " : obstacles");
		}
	}

	/** Copie de {@code IslandBuilder.build} d'avant l'audit du 2026-12-05 (liste active commune) : référence de l'équivalence. */
	private static List<IslandBuilder.Island> legacyBuild(List<double[]> dynamicBoxes, List<double[]> obstacleBoxes) {
		int dynamicCount = dynamicBoxes.size();
		int total = dynamicCount + obstacleBoxes.size();
		int[] parent = new int[dynamicCount];
		for (int i = 0; i < dynamicCount; i++) {
			parent[i] = i;
		}
		List<IntArrayList> touched = new ArrayList<>(dynamicCount);
		for (int i = 0; i < dynamicCount; i++) {
			touched.add(new IntArrayList(0));
		}
		Integer[] order = new Integer[total];
		for (int i = 0; i < total; i++) {
			order[i] = i;
		}
		Arrays.sort(order, (left, right) -> {
			int byMin = Double.compare(legacyBox(dynamicBoxes, obstacleBoxes, left)[0], legacyBox(dynamicBoxes, obstacleBoxes, right)[0]);
			return byMin != 0 ? byMin : Integer.compare(left, right);
		});
		IntArrayList active = new IntArrayList();
		for (int index : order) {
			double[] current = legacyBox(dynamicBoxes, obstacleBoxes, index);
			for (int k = active.size() - 1; k >= 0; k--) {
				int other = active.getInt(k);
				double[] candidate = legacyBox(dynamicBoxes, obstacleBoxes, other);
				if (candidate[3] < current[0]) {
					active.removeInt(k);
					continue;
				}
				if (!(current[1] <= candidate[4] && candidate[1] <= current[4] && current[2] <= candidate[5] && candidate[2] <= current[5])) {
					continue;
				}
				boolean currentDynamic = index < dynamicCount;
				boolean otherDynamic = other < dynamicCount;
				if (currentDynamic && otherDynamic) {
					legacyUnion(parent, index, other);
				} else if (currentDynamic) {
					touched.get(index).add(other - dynamicCount);
				} else if (otherDynamic) {
					touched.get(other).add(index - dynamicCount);
				}
			}
			active.add(index);
		}
		List<IntArrayList> members = new ArrayList<>();
		int[] islandOf = new int[dynamicCount];
		Arrays.fill(islandOf, -1);
		for (int i = 0; i < dynamicCount; i++) {
			int root = legacyFind(parent, i);
			if (islandOf[root] < 0) {
				islandOf[root] = members.size();
				members.add(new IntArrayList());
			}
			members.get(islandOf[root]).add(i);
		}
		List<IslandBuilder.Island> islands = new ArrayList<>(members.size());
		for (IntArrayList bodies : members) {
			IntArrayList obstacles = new IntArrayList();
			for (int i = 0; i < bodies.size(); i++) {
				obstacles.addAll(touched.get(bodies.getInt(i)));
			}
			islands.add(new IslandBuilder.Island(bodies.toIntArray(), obstacles.intStream().distinct().sorted().toArray()));
		}
		return islands;
	}

	private static double[] legacyBox(List<double[]> dynamicBoxes, List<double[]> obstacleBoxes, int index) {
		return index < dynamicBoxes.size() ? dynamicBoxes.get(index) : obstacleBoxes.get(index - dynamicBoxes.size());
	}

	private static int legacyFind(int[] parent, int i) {
		while (parent[i] != i) {
			parent[i] = parent[parent[i]];
			i = parent[i];
		}
		return i;
	}

	private static void legacyUnion(int[] parent, int a, int b) {
		int ra = legacyFind(parent, a);
		int rb = legacyFind(parent, b);
		if (ra != rb) {
			if (ra < rb) {
				parent[rb] = ra;
			} else {
				parent[ra] = rb;
			}
		}
	}

	private static void assertConnected(int[] members, List<double[]> boxes) {
		boolean[] reached = new boolean[members.length];
		reached[0] = true;
		boolean grew = true;
		while (grew) {
			grew = false;
			for (int i = 0; i < members.length; i++) {
				if (!reached[i]) {
					continue;
				}
				for (int j = 0; j < members.length; j++) {
					if (!reached[j] && IslandBuilder.overlaps(boxes.get(members[i]), boxes.get(members[j]))) {
						reached[j] = true;
						grew = true;
					}
				}
			}
		}
		for (boolean r : reached) {
			assertTrue(r, "îlot non connexe");
		}
	}
}
