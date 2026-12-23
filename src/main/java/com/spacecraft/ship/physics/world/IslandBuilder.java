package com.spacecraft.ship.physics.world;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Phase large entre vaisseaux (P8_DESIGN §4.2, lot A) : regroupe en îlots les corps simulés dont les boîtes balayées du
 * tick se recoupent, et rattache à chaque îlot les obstacles (vaisseaux non simulés ce tick : masse infinie) que touche
 * l'un de ses corps. Balayage et tri sur x, puis union-find. Pur (aucune dépendance au jeu), testé en JUnit.
 *
 * <p>Un obstacle peut appartenir à plusieurs îlots : immobile, il ne transmet rien d'un îlot à l'autre. Les îlots et leurs
 * listes sont triés par indice croissant : à entrées ordonnées (identifiants d'entité croissants), résultat déterministe.
 *
 * <p>Audit de sécurité du 2026-12-05, 5.H1 : le balayage tient deux listes actives, corps simulés et obstacles. Deux obstacles ne
 * sont jamais comparés (aucune paire ne peut en sortir) : le coût suit le nombre de corps simulés et non plus le carré du nombre de
 * vaisseaux. Les paires retenues sont exactement celles de l'ancien balayage (une liste active commune), boîtes non finies ou
 * inversées comprises : un obstacle actif n'est examiné qu'au passage d'un corps simulé, et son retrait reproduit celui que les
 * passages d'obstacles auraient fait entre-temps (le plus grand x minimal non NaN vu depuis son entrée, les x minimaux étant
 * triés). Résultat identique, vérifié contre l'ancienne méthode sur des cas aléatoires ({@code IslandBuilderTest}).
 */
public final class IslandBuilder {
	/** Comparaisons de boîtes de la dernière construction (mesures, tests de coût). Un seul thread : celui du serveur. */
	private static long lastComparisons;

	private IslandBuilder() {
	}

	/** Îlot : indices des corps simulés et des obstacles rattachés, triés. */
	public record Island(int[] dynamic, int[] obstacles) {
		/** Un seul corps, aucun obstacle : chemin d'un corps seul ({@code ShipSimulation}), inchangé. */
		public boolean isSingle() {
			return dynamic.length == 1 && obstacles.length == 0;
		}
	}

	/** Comparaisons de boîtes (paires examinées) de la dernière construction. */
	public static long lastComparisons() {
		return lastComparisons;
	}

	/**
	 * @param dynamicBoxes  boîtes monde balayées des corps simulés ({@code minX, minY, minZ, maxX, maxY, maxZ})
	 * @param obstacleBoxes boîtes monde des obstacles
	 */
	public static List<Island> build(List<double[]> dynamicBoxes, List<double[]> obstacleBoxes) {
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
		// Balayage et tri sur x : indices globaux (corps simulés d'abord, puis obstacles), égalités par indice.
		double[][] boxes = new double[total][];
		for (int i = 0; i < total; i++) {
			boxes[i] = box(dynamicBoxes, obstacleBoxes, i);
		}
		int[] order = new int[total];
		for (int i = 0; i < total; i++) {
			order[i] = i;
		}
		IntArrays.quickSort(order, (left, right) -> {
			int byMin = Double.compare(boxes[left][0], boxes[right][0]);
			return byMin != 0 ? byMin : Integer.compare(left, right);
		});
		int[] position = new int[total];
		for (int p = 0; p < total; p++) {
			position[order[p]] = p;
		}
		long comparisons = 0;
		IntArrayList activeDynamic = new IntArrayList();
		IntArrayList activeObstacles = new IntArrayList();
		// Dernier passage dont le x minimal n'est pas NaN : sa position dans l'ordre et ce x (non décroissant d'un passage à l'autre).
		int lastFinitePosition = -1;
		double lastFiniteMinX = Double.NEGATIVE_INFINITY;
		for (int p = 0; p < total; p++) {
			int index = order[p];
			double[] current = boxes[index];
			boolean currentDynamic = index < dynamicCount;
			if (!Double.isNaN(current[0])) {
				lastFinitePosition = p;
				lastFiniteMinX = current[0];
			}
			// Corps simulés actifs : examinés à chaque passage, comme dans l'ancien balayage.
			for (int k = activeDynamic.size() - 1; k >= 0; k--) {
				int other = activeDynamic.getInt(k);
				double[] candidate = boxes[other];
				comparisons++;
				if (candidate[3] < current[0]) {
					activeDynamic.removeInt(k);
					continue;
				}
				if (!overlapsYZ(current, candidate)) {
					continue;
				}
				if (currentDynamic) {
					union(parent, index, other);
				} else {
					touched.get(other).add(index - dynamicCount);
				}
			}
			if (currentDynamic) {
				// Obstacles actifs : retirés comme les passages d'obstacles l'auraient fait depuis leur entrée, puis comparés.
				for (int k = activeObstacles.size() - 1; k >= 0; k--) {
					int other = activeObstacles.getInt(k);
					double[] candidate = boxes[other];
					comparisons++;
					if (lastFinitePosition > position[other] && candidate[3] < lastFiniteMinX) {
						activeObstacles.removeInt(k);
						continue;
					}
					if (overlapsYZ(current, candidate)) {
						touched.get(index).add(other - dynamicCount);
					}
				}
				activeDynamic.add(index);
			} else {
				activeObstacles.add(index);
			}
		}
		lastComparisons = comparisons;
		// Composantes : îlots ordonnés par leur plus petit corps.
		List<IntArrayList> members = new ArrayList<>();
		int[] islandOf = new int[dynamicCount];
		Arrays.fill(islandOf, -1);
		for (int i = 0; i < dynamicCount; i++) {
			int root = find(parent, i);
			if (islandOf[root] < 0) {
				islandOf[root] = members.size();
				members.add(new IntArrayList());
			}
			members.get(islandOf[root]).add(i);
		}
		List<Island> islands = new ArrayList<>(members.size());
		for (IntArrayList bodies : members) {
			IntArrayList obstacles = new IntArrayList();
			for (int i = 0; i < bodies.size(); i++) {
				obstacles.addAll(touched.get(bodies.getInt(i)));
			}
			int[] sortedObstacles = obstacles.intStream().distinct().sorted().toArray();
			islands.add(new Island(bodies.toIntArray(), sortedObstacles));
		}
		return islands;
	}

	/** Vrai si les deux boîtes se recoupent (bornes comprises) sur les trois axes. */
	public static boolean overlaps(double[] a, double[] b) {
		return a[0] <= b[3] && b[0] <= a[3] && overlapsYZ(a, b);
	}

	private static boolean overlapsYZ(double[] a, double[] b) {
		return a[1] <= b[4] && b[1] <= a[4] && a[2] <= b[5] && b[2] <= a[5];
	}

	private static double[] box(List<double[]> dynamicBoxes, List<double[]> obstacleBoxes, int index) {
		return index < dynamicBoxes.size() ? dynamicBoxes.get(index) : obstacleBoxes.get(index - dynamicBoxes.size());
	}

	private static int find(int[] parent, int i) {
		while (parent[i] != i) {
			parent[i] = parent[parent[i]];
			i = parent[i];
		}
		return i;
	}

	private static void union(int[] parent, int a, int b) {
		int ra = find(parent, a);
		int rb = find(parent, b);
		if (ra != rb) {
			// Racine = plus petit indice : ordre stable.
			if (ra < rb) {
				parent[rb] = ra;
			} else {
				parent[ra] = rb;
			}
		}
	}
}
