package com.spacecraft.space;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.OreType;
import com.spacecraft.space.AsteroidField.Group;
import com.spacecraft.space.AsteroidField.GroupKind;
import com.spacecraft.space.AsteroidMaterial.Ore;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * Champ d'astéroïdes v2 (P6C_DESIGN, « Répartition des astéroïdes v2 ») : déterminisme, cohérence entre remplissage,
 * échantillonnage et sommet de colonne, tirages par cellule (centres dans la cellule, loi de Poisson de la moyenne modulée),
 * requêtes qui trouvent exactement les astéroïdes des cellules voisines, composition des groupes (parts des types, tailles,
 * écarts, sans chevauchement interne), modulation basse fréquence, distance entre groupes voisins dans les cibles, continuité
 * entre tranches, aucun bloc près d'une frontière de tranche, hauteurs, marges globales de la Terre et du départ, alentours
 * de l'arrivée de la montée, astéroïdes fixes en tranche 0 seulement, minerais et glace, appels concurrents et coût par chunk.
 * Java pur : aucun registre du jeu.
 */
class AsteroidFieldTest {
	/** Bornes D1b d'une tranche. */
	private static final int MIN_Y = SpaceSlices.BLOCK_MIN_Y;
	private static final int MAX_Y = SpaceSlices.BLOCK_MAX_Y;
	/** Plus bas et plus haut bloc naturel permis : M_b au-dessus du fond, M_b sous le plafond. */
	private static final int LOWEST_BLOCK = MIN_Y + AsteroidField.SLICE_MARGIN;
	private static final int HIGHEST_BLOCK = MAX_Y - AsteroidField.SLICE_MARGIN;
	/** M_b + 48 : distance minimale entre un bloc naturel et une frontière de tranche. */
	private static final int FRONTIER_CLEARANCE = AsteroidField.SLICE_MARGIN + (SpaceSlices.HALF_PITCH + MIN_Y);
	private static final long SEED = 8_675_309L;
	private static final long[] SEEDS = {SEED, 20_261_015L, -7_777L};

	private static AsteroidField field(int slice) {
		return new AsteroidField(SEED, slice, MIN_Y, MAX_Y);
	}

	/**
	 * Groupes entiers (aucun astéroïde filtré) de la tranche, loin de la Terre et du départ : carrés de 10 km parcourus à
	 * partir de (20 km, 20 km).
	 */
	private static List<Group> groups(AsteroidField field, int count) {
		List<Group> found = new ArrayList<>();
		for (int tile = 0; tile < 40 && found.size() < count; tile++) {
			double x0 = 20_000 + tile * 10_000.0;
			for (Group group : AsteroidStats.groups(field, x0, 20_000, x0 + 9_999, 29_999)) {
				if (group.members().size() == group.drawn() && found.size() < count) {
					found.add(group);
				}
			}
		}
		assertEquals(count, found.size(), "groupes trouvés");
		return found;
	}

	/** Groupes de la tranche sur un carré, sans filtre. */
	private static List<Group> area(AsteroidField field, double x0, double z0, double size) {
		return AsteroidStats.groups(field, x0, z0, x0 + size, z0 + size);
	}

	/** Fenêtre de remplissage d'un chunk traversé par le premier astéroïde d'un groupe : tous ses astéroïdes en y, à 2 blocs près. */
	private record Window(AsteroidField field, int chunkX, int chunkZ, int y0, int y1) {
		static Window through(AsteroidField field, Group group) {
			Asteroid first = group.members().getFirst();
			int y0 = Math.max(MIN_Y, group.members().stream().mapToInt(Asteroid::minY).min().orElseThrow() - 2);
			int y1 = Math.min(MAX_Y, group.members().stream().mapToInt(Asteroid::maxY).max().orElseThrow() + 2);
			return new Window(field, Math.floorDiv((int) Math.floor(first.centerX()), 16), Math.floorDiv((int) Math.floor(first.centerZ()), 16), y0, y1);
		}

		int height() {
			return y1 - y0 + 1;
		}

		int index(int localX, int y, int localZ) {
			return (localX * 16 + localZ) * height() + (y - y0);
		}

		/** Codes matériau de la fenêtre, indexés {@link #index} (dernier livré = gagnant). */
		int[] fill() {
			int[] blocks = new int[16 * 16 * height()];
			int x0 = chunkX * 16;
			int z0 = chunkZ * 16;
			field.fill(x0, z0, x0 + 15, z0 + 15, y0, y1, (x, y, z, material) -> blocks[index(x - x0, y, z - z0)] = material);
			return blocks;
		}
	}

	private static int solidCount(int[] blocks) {
		int solid = 0;
		for (int material : blocks) {
			solid += material != AsteroidMaterial.EMPTY ? 1 : 0;
		}
		return solid;
	}

	/** Identité d'un astéroïde recalculé (pas d'{@code equals}) : boîte englobante, centre et famille. */
	private static String signature(Asteroid asteroid) {
		return asteroid.minX() + "," + asteroid.minY() + "," + asteroid.minZ() + "," + asteroid.maxX() + "," + asteroid.maxY() + ","
			+ asteroid.maxZ() + "," + asteroid.centerY() + "," + asteroid.kind();
	}

	/** Plus grand écart, sur un axe, entre les bords de la boîte englobante de l'astéroïde et le point donné. */
	private static double extent(Asteroid asteroid, double x, double y, double z) {
		double ex = Math.max(Math.abs(asteroid.minX() - x), Math.abs(asteroid.maxX() + 1 - x));
		double ey = Math.max(Math.abs(asteroid.minY() - y), Math.abs(asteroid.maxY() + 1 - y));
		double ez = Math.max(Math.abs(asteroid.minZ() - z), Math.abs(asteroid.maxZ() + 1 - z));
		return Math.max(ex, Math.max(ey, ez));
	}

	/** Cellules en Y global qui peuvent contenir un groupe ayant des astéroïdes dans la tranche. */
	private static int[] cellRangeY(int slice) {
		double base = (double) SpaceSlices.PITCH * slice;
		return new int[] {AsteroidField.cellOf(base + LOWEST_BLOCK - AsteroidField.MAX_GROUP_REACH),
			AsteroidField.cellOf(base + HIGHEST_BLOCK + AsteroidField.MAX_GROUP_REACH)};
	}

	// --- Déterminisme et cohérence -----------------------------------------------------------------------------------

	@Test
	void sameSeedSameBlocks() {
		AsteroidField first = field(2);
		AsteroidField second = field(2);
		AsteroidField otherSeed = new AsteroidField(SEED + 1, 2, MIN_Y, MAX_Y);
		AsteroidField otherSlice = field(3);
		boolean seedChanges = false;
		boolean sliceChanges = false;
		for (Group group : groups(first, 10)) {
			Window window = Window.through(first, group);
			int[] blocks = window.fill();
			assertTrue(solidCount(blocks) > 20, "chunk traversé par le groupe " + group);
			assertArrayEquals(blocks, new Window(second, window.chunkX(), window.chunkZ(), window.y0(), window.y1()).fill(), "même graine");
			seedChanges |= !Arrays.equals(blocks, new Window(otherSeed, window.chunkX(), window.chunkZ(), window.y0(), window.y1()).fill());
			sliceChanges |= !Arrays.equals(blocks, new Window(otherSlice, window.chunkX(), window.chunkZ(), window.y0(), window.y1()).fill());
		}
		assertTrue(seedChanges, "une autre graine doit donner un autre champ");
		assertTrue(sliceChanges, "une autre tranche a ses propres groupes");
	}

	/** {@code sample} (utilisé par getBaseColumn) et {@code topSolidY} (getBaseHeight) voient exactement les blocs du remplissage. */
	@Test
	void sampleAndTopMatchFill() {
		SplittableRandom random = new SplittableRandom(42);
		int checked = 0;
		for (int slice : new int[] {0, 3, -7}) {
			AsteroidField field = field(slice);
			for (Group group : groups(field, 3)) {
				Window window = Window.through(field, group);
				int[] blocks = window.fill();
				for (int i = 0; i < 6000; i++) {
					int lx = random.nextInt(16);
					int lz = random.nextInt(16);
					int y = window.y0() + random.nextInt(window.height());
					int expected = blocks[window.index(lx, y, lz)];
					assertEquals(expected, field.sample(window.chunkX() * 16 + lx, y, window.chunkZ() * 16 + lz));
					checked += expected != AsteroidMaterial.EMPTY ? 1 : 0;
				}
				for (int lx = 0; lx < 16; lx += 3) {
					for (int lz = 0; lz < 16; lz += 3) {
						int top = Integer.MIN_VALUE;
						for (int y = window.y1(); y >= window.y0(); y--) {
							if (blocks[window.index(lx, y, lz)] != AsteroidMaterial.EMPTY) {
								top = y;
								break;
							}
						}
						int x = window.chunkX() * 16 + lx;
						int z = window.chunkZ() * 16 + lz;
						// Un autre groupe peut occuper la même colonne plus haut : hors de la fenêtre, le sommet ne peut que monter.
						assertEquals(top, field.topSolidY(x, z, window.y0(), window.y1()), "sommet borné de la colonne " + x + ", " + z);
						assertTrue(field.topSolidY(x, z) >= top, "sommet de la colonne " + x + ", " + z);
					}
				}
				// Hors de la tranche, rien.
				assertEquals(AsteroidMaterial.EMPTY, field.sample(window.chunkX() * 16, MAX_Y + 100, window.chunkZ() * 16));
			}
		}
		assertTrue(checked > 300, "l'échantillon doit contenir des blocs pleins : " + checked);
	}

	// --- Tirages et requêtes -----------------------------------------------------------------------------------------

	/**
	 * Tirages par cellule (cx, cy, cz), cy en Y global, dans cinq tranches : au plus {@value AsteroidField#MAX_GROUPS_PER_CELL}
	 * groupes, centre dans sa cellule, portée bornée par celle du type (≤ R_max), astéroïdes dans la sphère du groupe, nombre
	 * d'astéroïdes dans les bornes du type, premier astéroïde rocheux (sauf un astéroïde seul de glace), géant de rayon ≥ 100.
	 */
	@Test
	void cellsDrawConsistentGroups() {
		int groups = 0;
		for (int slice : new int[] {-7, -1, 0, 3, 7}) {
			AsteroidField field = field(slice);
			int[] cellsY = cellRangeY(slice);
			for (int cellX = -20; cellX < 20; cellX++) {
				for (int cellY = cellsY[0]; cellY <= cellsY[1]; cellY++) {
					for (int cellZ = -20; cellZ < 20; cellZ++) {
						List<Group> drawn = field.groups(cellX, cellY, cellZ);
						assertTrue(drawn.size() <= field.drawnGroups(cellX, cellY, cellZ), "groupes gardés au plus tirés");
						assertTrue(field.drawnGroups(cellX, cellY, cellZ) <= AsteroidField.MAX_GROUPS_PER_CELL, "plafond par cellule");
						for (Group group : drawn) {
							groups++;
							String where = "groupe " + group;
							assertEquals(slice, group.slice());
							assertEquals(cellX, group.cellX());
							assertEquals(cellY, group.cellY());
							assertEquals(cellZ, group.cellZ());
							assertEquals(cellX, AsteroidField.cellOf(group.centerX()), where);
							assertEquals(cellY, AsteroidField.cellOf(group.globalY()), where);
							assertEquals(cellZ, AsteroidField.cellOf(group.centerZ()), where);
							assertTrue(group.radius() <= group.kind().maxReach + 1e-9 && group.kind().maxReach <= AsteroidField.MAX_GROUP_REACH, where);
							assertFalse(group.members().isEmpty(), where);
							assertTrue(group.members().size() <= group.drawn(), where);
							int max = switch (group.kind()) {
								case SINGLE -> 4;
								case CLUSTER -> AsteroidField.CLUSTER_MAX_SIZE;
								case FIELD -> AsteroidField.FIELD_MAX_SIZE;
								case GIANT -> 5;
							};
							assertTrue(group.drawn() >= 1 && group.drawn() <= max, "astéroïdes tirés : " + where);
							for (Asteroid member : group.members()) {
								assertTrue(extent(member, group.centerX(), group.centerY(), group.centerZ()) <= group.radius() + 1, "astéroïde hors du groupe");
							}
							if (group.members().size() == group.drawn()) {
								Asteroid first = group.members().getFirst();
								assertEquals(group.centerX(), first.centerX(), 1e-9, "le premier astéroïde est au centre");
								assertTrue(group.kind() == GroupKind.SINGLE || first.kind() != AsteroidKind.ICE, "premier rocheux : " + where);
								assertTrue(group.kind() != GroupKind.GIANT || first.radius() >= AsteroidField.GIANT_MIN_RADIUS, "géant : " + where);
							}
						}
					}
				}
			}
		}
		assertTrue(groups > 1000, "échantillon : " + groups + " groupes");
	}

	/**
	 * Une requête rend exactement, dans l'ordre canonique (cellules par x, Y global puis z, groupes, astéroïdes), les astéroïdes
	 * des groupes voisins qui coupent la boîte, recherchés ici sur deux cellules de plus de chaque côté : aucun groupe qui déborde
	 * n'est oublié. Boîtes de chunk (toute la hauteur ou une tranche de y) et colonnes, près de groupes.
	 */
	@Test
	void queriesFindExactlyTheNeighbouringAsteroids() {
		SplittableRandom random = new SplittableRandom(5);
		int nonEmpty = 0;
		for (int slice : new int[] {0, -4, 6}) {
			AsteroidField field = field(slice);
			int[] cellsY = cellRangeY(slice);
			List<Group> near = area(field, 20_000, 20_000, 8_000);
			for (int i = 0; i < 120; i++) {
				Group group = near.get(random.nextInt(near.size()));
				// Le plus souvent près d'un astéroïde du groupe, parfois n'importe où dans sa portée.
				Asteroid member = group.members().get(random.nextInt(group.members().size()));
				int spread = i % 4 == 3 ? 500 : 24;
				int x = (int) Math.floor(member.centerX()) + random.nextInt(-spread, spread);
				int z = (int) Math.floor(member.centerZ()) + random.nextInt(-spread, spread);
				int[] box = switch (i % 3) {
					case 0 -> new int[] {x & ~15, MIN_Y, z & ~15, (x & ~15) + 15, MAX_Y, (z & ~15) + 15};
					case 1 -> new int[] {x & ~15, (int) group.centerY() - 40, z & ~15, (x & ~15) + 15, (int) group.centerY() + 40, (z & ~15) + 15};
					default -> new int[] {x, MIN_Y, z, x, MAX_Y, z};
				};
				List<String> expected = new ArrayList<>(field.startAsteroids().stream()
					.filter(a -> a.intersects(box[0], box[1], box[2], box[3], box[4], box[5])).map(AsteroidFieldTest::signature).toList());
				for (int cellX = AsteroidField.cellOf(box[0]) - 2; cellX <= AsteroidField.cellOf(box[3]) + 2; cellX++) {
					for (int cellY = cellsY[0] - 1; cellY <= cellsY[1] + 1; cellY++) {
						for (int cellZ = AsteroidField.cellOf(box[2]) - 2; cellZ <= AsteroidField.cellOf(box[5]) + 2; cellZ++) {
							for (Group candidate : field.groups(cellX, cellY, cellZ)) {
								for (Asteroid other : candidate.members()) {
									if (other.intersects(box[0], box[1], box[2], box[3], box[4], box[5])) {
										expected.add(signature(other));
									}
								}
							}
						}
					}
				}
				List<String> actual = field.intersecting(box[0], box[1], box[2], box[3], box[4], box[5]).stream().map(AsteroidFieldTest::signature).toList();
				assertEquals(expected, actual, "requête " + Arrays.toString(box) + " en tranche " + slice);
				assertTrue(field.cellsConsulted(box[0], box[1], box[2], box[3], box[4], box[5]) <= 24, "cellules consultées");
				nonEmpty += actual.isEmpty() ? 0 : 1;
			}
		}
		assertTrue(nonEmpty > 150, "requêtes non vides : " + nonEmpty);
	}

	/** Dans un groupe, aucun bloc n'appartient à deux astéroïdes (boîtes qui se recoupent examinées bloc par bloc). */
	@Test
	void groupMembersNeverOverlap() {
		int pairs = 0;
		for (int slice : new int[] {1, -6}) {
			for (Group group : groups(field(slice), 150)) {
				List<Asteroid> members = group.members();
				for (int i = 0; i < members.size(); i++) {
					for (int j = i + 1; j < members.size(); j++) {
						Asteroid a = members.get(i);
						Asteroid b = members.get(j);
						if (!a.intersects(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ())) {
							continue;
						}
						pairs++;
						for (int x = Math.max(a.minX(), b.minX()); x <= Math.min(a.maxX(), b.maxX()); x++) {
							for (int y = Math.max(a.minY(), b.minY()); y <= Math.min(a.maxY(), b.maxY()); y++) {
								for (int z = Math.max(a.minZ(), b.minZ()); z <= Math.min(a.maxZ(), b.maxZ()); z++) {
									assertFalse(a.material(x, y, z) != AsteroidMaterial.EMPTY && b.material(x, y, z) != AsteroidMaterial.EMPTY,
										"bloc partagé dans le groupe " + group);
								}
							}
						}
					}
				}
			}
		}
		System.out.printf(Locale.ROOT, "[AsteroidField] boîtes recoupées dans un même groupe : %d paires examinées, aucun bloc partagé%n", pairs);
	}

	/**
	 * Composition, sur des groupes que le filtrage ne peut pas toucher (centre à plus de R_max des bandes de frontière, loin de
	 * la Terre) : parts des types à 4 écarts-types de 35 / 45 / 15 / 5 %, petits amas de 2 à 5 (3-4 le plus souvent), champs de 6
	 * à 12, débris autour d'un astéroïde seul une fois sur deux, géants de rayon 100 à 150, écart entre astéroïdes voisins d'un
	 * amas de 40 à 300 blocs, beaucoup de petits et moyens, peu de gros.
	 */
	@Test
	void groupCompositionMatchesTargets() {
		Map<GroupKind, Integer> kinds = new EnumMap<>(GroupKind.class);
		int[] clusterSizes = new int[AsteroidField.CLUSTER_MAX_SIZE + 1];
		int clusters = 0;
		int fields = 0;
		int fullFields = 0;
		int singles = 0;
		int singlesWithDebris = 0;
		List<Double> spacing = new ArrayList<>();
		int asteroids = 0;
		int small = 0;
		int big = 0;
		double limit = HIGHEST_BLOCK - AsteroidField.MAX_GROUP_REACH;
		for (int slice : new int[] {-5, -2, 2, 4, 6}) {
			for (Group group : area(field(slice), 20_000, 20_000, 80_000)) {
				if (Math.abs(group.centerY()) > limit) {
					continue;
				}
				assertEquals(group.drawn(), group.members().size(), "groupe filtré loin des frontières : " + group);
				kinds.merge(group.kind(), 1, Integer::sum);
				for (Asteroid member : group.members()) {
					asteroids++;
					small += member.radius() < 40 ? 1 : 0;
					big += member.radius() >= 100 ? 1 : 0;
				}
				switch (group.kind()) {
					case SINGLE -> {
						singles++;
						singlesWithDebris += group.drawn() > 1 ? 1 : 0;
					}
					case CLUSTER -> {
						clusters++;
						clusterSizes[group.drawn()]++;
						for (Asteroid member : group.members()) {
							double nearest = Double.MAX_VALUE;
							for (Asteroid other : group.members()) {
								if (other != member) {
									nearest = Math.min(nearest, AsteroidStats.distance(other, member.centerX(), member.centerY(), member.centerZ()));
								}
							}
							if (nearest < Double.MAX_VALUE) {
								spacing.add(nearest);
							}
						}
					}
					case FIELD -> {
						fields++;
						fullFields += group.drawn() >= AsteroidField.FIELD_MIN_SIZE ? 1 : 0;
					}
					case GIANT -> {
						double radius = group.members().getFirst().radius();
						assertTrue(radius >= AsteroidField.GIANT_MIN_RADIUS && radius <= AsteroidField.GIANT_MAX_RADIUS, "rayon du géant " + radius);
					}
				}
			}
		}
		int total = kinds.values().stream().mapToInt(Integer::intValue).sum();
		StringBuilder shares = new StringBuilder();
		for (GroupKind kind : GroupKind.values()) {
			double share = (double) kinds.getOrDefault(kind, 0) / total;
			shares.append(String.format(Locale.ROOT, "%s %.3f ", kind, share));
			assertEquals(kind.share, share, 4 * Math.sqrt(kind.share * (1 - kind.share) / total), "part des " + kind);
		}
		double[] gaps = spacing.stream().mapToDouble(Double::doubleValue).sorted().toArray();
		double inRange = Arrays.stream(gaps).filter(gap -> gap >= 35 && gap <= 320).count() / (double) gaps.length;
		System.out.printf(Locale.ROOT, "[AsteroidField] %d groupes : %s; petits amas par taille %s ; champs complets %d/%d ; seuls avec débris %d/%d ;"
				+ " écart au voisin dans un amas : Q1 %.0f, médiane %.0f, Q3 %.0f (%.1f %% de 35 à 320) ; %d astéroïdes, %.1f %% de rayon < 40, %.2f %% ≥ 100%n",
			total, shares, Arrays.toString(clusterSizes), fullFields, fields, singlesWithDebris, singles, AsteroidStats.quantile(gaps, 0.25),
			AsteroidStats.quantile(gaps, 0.5), AsteroidStats.quantile(gaps, 0.75), 100 * inRange, asteroids, 100.0 * small / asteroids, 100.0 * big / asteroids);
		assertTrue(total > 3000, "échantillon : " + total);
		assertTrue(clusterSizes[0] == 0 && (double) (clusterSizes[3] + clusterSizes[4]) / clusters > 0.6, "petits amas de 3-4 surtout");
		assertTrue(clusterSizes[1] < clusters * 0.03, "petits amas réduits à un astéroïde : " + clusterSizes[1]);
		assertTrue(fullFields > fields * 0.95, "champs de 6 à 12 : " + fullFields + "/" + fields);
		assertEquals(0.5, (double) singlesWithDebris / singles, 0.06, "débris autour d'un astéroïde seul");
		assertTrue(inRange > 0.9, "écarts dans les amas : " + inRange);
		assertTrue((double) small / asteroids > 0.85 && big > 0 && (double) big / asteroids < 0.03, "tailles");
	}

	/**
	 * Le nombre de groupes tirés par cellule suit une loi de Poisson de moyenne μ·f : somme des tirages à 4 écarts-types de la
	 * somme des moyennes sur 30 000 cellules, et inverse de la répartition exact (fréquences de 0 à 3 pour une moyenne de 0,7).
	 */
	@Test
	void groupCountsFollowPoissonOfTheModulatedMean() {
		AsteroidField field = field(0);
		double means = 0;
		long drawn = 0;
		for (int cellX = 40; cellX < 70; cellX++) {
			for (int cellY = -15; cellY < 15; cellY++) {
				for (int cellZ = 40; cellZ < 73; cellZ++) {
					means += field.meanGroups(cellX, cellY, cellZ);
					drawn += field.drawnGroups(cellX, cellY, cellZ);
				}
			}
		}
		System.out.printf(Locale.ROOT, "[AsteroidField] 29 700 cellules : %d groupes tirés pour %.1f attendus%n", drawn, means);
		assertEquals(means, drawn, 4 * Math.sqrt(means), "groupes tirés");
		int[] counts = new int[AsteroidField.MAX_GROUPS_PER_CELL + 1];
		int steps = 1_000_000;
		for (int i = 0; i < steps; i++) {
			counts[AsteroidField.poisson((i + 0.5) / steps, 0.7)]++;
		}
		double probability = Math.exp(-0.7);
		for (int k = 0; k <= 3; k++) {
			assertEquals(probability, counts[k] / (double) steps, 2e-6, "P(" + k + ")");
			probability *= 0.7 / (k + 1);
		}
		assertEquals(0, AsteroidField.poisson(0.0, 0.0));
		assertEquals(AsteroidField.MAX_GROUPS_PER_CELL, AsteroidField.poisson(Math.nextDown(1.0), 50.0), "plafond");
	}

	/**
	 * Modulation : dans [{@value AsteroidField#DENSITY_MIN} ; {@value AsteroidField#DENSITY_MAX}] (resserrée le 2026-10-15 : plus de
	 * vide de plusieurs kilomètres), des régions clairsemées (f ≤ 0,7) et riches (f ≥ 1,4) sur une part notable du volume, basse
	 * fréquence (corrélation forte à 1 km, faible à 25 km), la même dans toutes les tranches (coordonnées globales), propre à la
	 * graine.
	 */
	@Test
	void densityModulationIsLowFrequencyAndBounded() {
		AsteroidField field = field(0);
		AsteroidField other = field(5);
		AsteroidField otherSeed = new AsteroidField(SEED + 1, 0, MIN_Y, MAX_Y);
		SplittableRandom random = new SplittableRandom(3);
		int samples = 6000;
		double[] base = new double[samples];
		double[] near = new double[samples];
		double[] far = new double[samples];
		int voids = 0;
		int rich = 0;
		int seedDiffers = 0;
		double[] direction = new double[3];
		for (int i = 0; i < samples; i++) {
			double x = random.nextDouble(-80_000, 80_000);
			double y = random.nextDouble(-30_000, 30_000);
			double z = random.nextDouble(-80_000, 80_000);
			base[i] = field.density(x, y, z);
			assertTrue(base[i] >= AsteroidField.DENSITY_MIN - 1e-12 && base[i] <= AsteroidField.DENSITY_MAX + 1e-12, "borne de f : " + base[i]);
			assertEquals(base[i], other.density(x, y, z), 0.0, "même modulation dans toutes les tranches");
			seedDiffers += Math.abs(base[i] - otherSeed.density(x, y, z)) > 0.1 ? 1 : 0;
			double zz = random.nextDouble() * 2 - 1;
			double angle = random.nextDouble() * Math.PI * 2;
			direction[0] = Math.sqrt(1 - zz * zz) * Math.cos(angle);
			direction[1] = Math.sqrt(1 - zz * zz) * Math.sin(angle);
			direction[2] = zz;
			near[i] = field.density(x + 1000 * direction[0], y + 1000 * direction[1], z + 1000 * direction[2]);
			far[i] = field.density(x + 25_000 * direction[0], y + 25_000 * direction[1], z + 25_000 * direction[2]);
			voids += base[i] <= 0.7 ? 1 : 0;
			rich += base[i] >= 1.4 ? 1 : 0;
		}
		double nearCorrelation = correlation(base, near);
		double farCorrelation = correlation(base, far);
		System.out.printf(Locale.ROOT, "[AsteroidField] modulation : %.1f %% du volume à f ≤ 0,7, %.1f %% à f ≥ 1,4 ; corrélation à 1 km %.2f, à 25 km %.2f%n",
			100.0 * voids / samples, 100.0 * rich / samples, nearCorrelation, farCorrelation);
		assertEquals(0.5, AsteroidField.DENSITY_MIN, 0.0, "plancher de la modulation");
		assertEquals(1.6, AsteroidField.DENSITY_MAX, 0.0, "plafond de la modulation");
		assertTrue(voids > samples * 0.15 && voids < samples * 0.45, "régions clairsemées : " + voids);
		assertTrue(rich > samples * 0.15 && rich < samples * 0.45, "régions riches : " + rich);
		assertTrue(nearCorrelation > 0.8, "corrélation à 1 km : " + nearCorrelation);
		assertTrue(Math.abs(farCorrelation) < 0.25, "corrélation à 25 km : " + farCorrelation);
		assertTrue(seedDiffers > samples / 2, "la modulation dépend de la graine");
	}

	private static double correlation(double[] a, double[] b) {
		double meanA = Arrays.stream(a).average().orElseThrow();
		double meanB = Arrays.stream(b).average().orElseThrow();
		double covariance = 0;
		double varianceA = 0;
		double varianceB = 0;
		for (int i = 0; i < a.length; i++) {
			covariance += (a[i] - meanA) * (b[i] - meanB);
			varianceA += (a[i] - meanA) * (a[i] - meanA);
			varianceB += (b[i] - meanB) * (b[i] - meanB);
		}
		return covariance / Math.sqrt(varianceA * varianceB);
	}

	/**
	 * Distance au plus proche voisin entre groupes d'une même tranche (trois graines, tranches −3, +2 et +5, carrés de 40 km,
	 * voisins cherchés aussi dans une bordure de 3 km) : moyenne ≈ 1,05 km depuis le 2026-10-15 (densité de l'ancien halo de la
	 * Terre partout ; ≈ 1,4 km avant), près de la moitié des voisins à moins de 1 km.
	 */
	@Test
	void nearestNeighbourDistancesMatchTargets() {
		for (long seed : SEEDS) {
			List<Double> nearest = new ArrayList<>();
			for (int slice : new int[] {-3, 2, 5}) {
				nearest.addAll(AsteroidStats.sample(new AsteroidField(seed, slice, MIN_Y, MAX_Y), -20_000, -20_000, 20_000, 20_000, 3_000).nearest());
			}
			double[] d = nearest.stream().mapToDouble(Double::doubleValue).sorted().toArray();
			double mean = Arrays.stream(d).average().orElseThrow();
			double q1 = AsteroidStats.quantile(d, 0.25);
			double median = AsteroidStats.quantile(d, 0.5);
			double q3 = AsteroidStats.quantile(d, 0.75);
			double typical = Arrays.stream(d).filter(v -> v >= 1000 && v <= 2500).count() / (double) d.length;
			double close = Arrays.stream(d).filter(v -> v < 1000).count() / (double) d.length;
			System.out.printf(Locale.ROOT, "[AsteroidField] graine %d : %d groupes, plus proche voisin Q1 %.0f, médiane %.0f, Q3 %.0f, moyenne %.0f ;"
				+ " %.0f %% de 1 à 2,5 km, %.0f %% sous 1 km%n", seed, d.length, q1, median, q3, mean, 100 * typical, 100 * close);
			assertTrue(d.length > 600, "échantillon : " + d.length);
			assertTrue(mean >= 900 && mean <= 1250, "moyenne : " + mean);
			assertTrue(median >= 850 && median <= 1200, "médiane : " + median);
			assertTrue(q1 >= 550 && q3 <= 1600, "quartiles : " + q1 + " / " + q3);
			assertTrue(typical > 0.4, "part de 1 à 2,5 km : " + typical);
			assertTrue(close > 0.3 && close < 0.6, "part sous 1 km : " + close);
		}
	}

	/**
	 * Continuité entre tranches : les cellules autour de la frontière 0 / +1 (Y global 2 032) tirent les mêmes groupes vus des
	 * deux tranches (type, centre global, nombre d'astéroïdes tirés). Un groupe près de la frontière perd les astéroïdes de la
	 * bande ; ceux qui restent sont répartis entre les deux tranches selon leur centre, sans doublon.
	 */
	@Test
	void fieldIsContinuousAcrossSlices() {
		AsteroidField below = field(0);
		AsteroidField above = field(1);
		int cut = 0;
		int shared = 0;
		for (int cellX = 20; cellX < 80; cellX++) {
			for (int cellY = 1; cellY <= 2; cellY++) {
				for (int cellZ = 20; cellZ < 80; cellZ++) {
					List<Group> fromBelow = below.groups(cellX, cellY, cellZ);
					List<Group> fromAbove = above.groups(cellX, cellY, cellZ);
					for (Group group : fromBelow) {
						cut += group.members().size() < group.drawn() ? 1 : 0;
						assertTrue(group.members().stream().allMatch(a -> SpaceSlices.ownerOf(SpaceSlices.toGlobalY(0, a.centerY())) == 0), "centre hors de la tranche 0");
					}
					for (Group group : fromAbove) {
						cut += group.members().size() < group.drawn() ? 1 : 0;
						assertTrue(group.members().stream().allMatch(a -> SpaceSlices.ownerOf(SpaceSlices.toGlobalY(1, a.centerY())) == 1), "centre hors de la tranche +1");
					}
					for (Group low : fromBelow) {
						for (Group high : fromAbove) {
							if (low.index() != high.index()) {
								continue;
							}
							shared++;
							assertEquals(low.kind(), high.kind());
							assertEquals(low.drawn(), high.drawn());
							assertEquals(low.centerX(), high.centerX(), 0.0);
							assertEquals(low.centerZ(), high.centerZ(), 0.0);
							assertEquals(low.globalY(), high.globalY(), 1e-9);
							assertTrue(low.members().size() + high.members().size() <= low.drawn(), "astéroïdes en double");
						}
					}
				}
			}
		}
		System.out.printf(Locale.ROOT, "[AsteroidField] frontière 0 / +1 : %d groupes coupés par la bande, %d vus des deux tranches%n", cut, shared);
		assertTrue(cut > 10, "groupes coupés par la bande de frontière : " + cut);
	}

	// --- Frontières et hauteurs --------------------------------------------------------------------------------------

	/** Groupes des 15 tranches sur 24 km × 24 km autour de l'origine. */
	private static List<Group> allSlices() {
		List<Group> found = new ArrayList<>();
		for (int slice = -7; slice <= 7; slice++) {
			found.addAll(area(field(slice), -12_000, -12_000, 24_000));
		}
		return found;
	}

	/**
	 * Aucun bloc naturel à moins de M_b + 48 = 304 blocs d'une frontière, dans les 15 tranches : boîtes englobantes de tous
	 * les astéroïdes (contrôle en coordonnées globales), puis blocs réels des bandes de frontière sous et sur les astéroïdes les
	 * plus proches du fond et du plafond (aucun), qui eux ont bien des blocs près de la limite.
	 */
	@Test
	void noBlockNearSliceFrontiers() {
		assertEquals(304, FRONTIER_CLEARANCE, "M_b + 48");
		List<Group> groups = allSlices();
		List<Asteroid> asteroids = new ArrayList<>();
		List<Integer> slices = new ArrayList<>();
		for (Group group : groups) {
			int slice = group.slice();
			double frontierBelow = (double) SpaceSlices.PITCH * slice - SpaceSlices.HALF_PITCH;
			double frontierAbove = (double) SpaceSlices.PITCH * slice + SpaceSlices.HALF_PITCH;
			for (Asteroid member : group.members()) {
				assertTrue(member.minY() >= LOWEST_BLOCK && member.maxY() <= HIGHEST_BLOCK, "bloc dans une bande de frontière : " + group);
				assertTrue(SpaceSlices.toGlobalY(slice, member.minY()) - frontierBelow >= FRONTIER_CLEARANCE, "trop près de la frontière basse");
				assertTrue(frontierAbove - SpaceSlices.toGlobalY(slice, member.maxY() + 1) >= FRONTIER_CLEARANCE, "trop près de la frontière haute");
				asteroids.add(member);
				slices.add(slice);
			}
		}
		assertTrue(groups.size() > 1500, "échantillon : " + groups.size());
		for (Asteroid fixed : field(0).startAsteroids()) {
			assertTrue(fixed.minY() >= LOWEST_BLOCK && fixed.maxY() <= HIGHEST_BLOCK, "astéroïde fixe dans une bande");
		}
		List<Integer> order = new ArrayList<>();
		for (int i = 0; i < asteroids.size(); i++) {
			order.add(i);
		}
		order.sort(Comparator.comparingInt(i -> asteroids.get(i).minY()));
		int nearest = Integer.MAX_VALUE;
		for (int i = 0; i < 4; i++) {
			nearest = Math.min(nearest, checkBands(asteroids.get(order.get(i)), slices.get(order.get(i))));
			int top = order.get(order.size() - 1 - i);
			nearest = Math.min(nearest, checkBands(asteroids.get(top), slices.get(top)));
		}
		System.out.printf(Locale.ROOT, "[AsteroidField] %d groupes, %d astéroïdes dans les 15 tranches ; bloc réel le plus proche d'une bande : %d blocs%n",
			groups.size(), asteroids.size(), nearest);
		assertTrue(nearest < 40, "les astéroïdes extrêmes doivent approcher la limite : " + nearest);
	}

	/** Aucun bloc dans les bandes de frontière sur l'emprise de l'astéroïde ; renvoie l'écart entre son bloc réel extrême et la bande. */
	private static int checkBands(Asteroid asteroid, int slice) {
		AsteroidField field = field(slice);
		long[] inBands = new long[1];
		field.fill(asteroid.minX(), asteroid.minZ(), asteroid.maxX(), asteroid.maxZ(), MIN_Y, LOWEST_BLOCK - 1, (x, y, z, material) -> inBands[0]++);
		field.fill(asteroid.minX(), asteroid.minZ(), asteroid.maxX(), asteroid.maxZ(), HIGHEST_BLOCK + 1, MAX_Y, (x, y, z, material) -> inBands[0]++);
		assertEquals(0, inBands[0], "blocs dans les bandes de frontière, tranche " + slice);
		int[] extremes = {Integer.MAX_VALUE, Integer.MIN_VALUE};
		for (int x = asteroid.minX(); x <= asteroid.maxX(); x++) {
			for (int y = asteroid.minY(); y <= asteroid.maxY(); y++) {
				for (int z = asteroid.minZ(); z <= asteroid.maxZ(); z++) {
					if (asteroid.material(x, y, z) != AsteroidMaterial.EMPTY) {
						extremes[0] = Math.min(extremes[0], y);
						extremes[1] = Math.max(extremes[1], y);
					}
				}
			}
		}
		return Math.min(extremes[0] - LOWEST_BLOCK, HIGHEST_BLOCK - extremes[1]);
	}

	/**
	 * Hauteurs : les centres des astéroïdes couvrent uniformément la hauteur permise (quartiles de la position relative ≈ ¼,
	 * ½, ¾ ; centres de groupes uniformes en Y global), et des blocs approchent les deux limites (y local de −1 728 à 1 727).
	 */
	@Test
	void heightsCoverTheAllowedRange() {
		List<Group> groups = allSlices();
		List<Double> relative = new ArrayList<>();
		int lowest = Integer.MAX_VALUE;
		int highest = Integer.MIN_VALUE;
		for (Group group : groups) {
			for (Asteroid member : group.members()) {
				relative.add((member.centerY() - LOWEST_BLOCK) / (HIGHEST_BLOCK + 1 - LOWEST_BLOCK));
				lowest = Math.min(lowest, member.minY());
				highest = Math.max(highest, member.maxY());
			}
		}
		double[] sorted = relative.stream().mapToDouble(Double::doubleValue).sorted().toArray();
		double q1 = AsteroidStats.quantile(sorted, 0.25);
		double q2 = AsteroidStats.quantile(sorted, 0.5);
		double q3 = AsteroidStats.quantile(sorted, 0.75);
		System.out.printf(Locale.ROOT, "[AsteroidField] y des astéroïdes : quartiles relatifs %.3f / %.3f / %.3f ; blocs de %d à %d%n", q1, q2, q3, lowest, highest);
		assertEquals(0.25, q1, 0.05, "premier quartile");
		assertEquals(0.5, q2, 0.05, "médiane");
		assertEquals(0.75, q3, 0.05, "troisième quartile");
		assertTrue(lowest - LOWEST_BLOCK < 60 && HIGHEST_BLOCK - highest < 60, "hauteur couverte : " + lowest + " à " + highest);
	}

	// --- Marges de la Terre et du départ, alentours de l'arrivée -----------------------------------------------------

	/**
	 * Règle des marges en coordonnées globales (2 048 → 256 le 2026-10-15, avec le masque de profondeur de la Terre) : le même
	 * point global donne la même réponse depuis n'importe quelle tranche ; les blocs des tranches ±1 sont hors de la marge de la
	 * Terre même pour la plus grande portée d'un groupe ; marge du départ.
	 */
	@Test
	void marginsAreGlobal() {
		assertEquals(256.0, EarthLayout.ASTEROID_CLEARANCE, 0.0, "marge de la Terre");
		double earthTop = EarthLayout.CENTER_Y + EarthLayout.HALF_SIZE;
		double earthBottom = EarthLayout.CENTER_Y - EarthLayout.HALF_SIZE;
		double cx = EarthLayout.CENTER_X;
		double cz = EarthLayout.CENTER_Z;
		assertFalse(AsteroidField.clearOfEarthAndStart(0, cx, EarthLayout.CENTER_Y, cz, 50), "dans la Terre");
		assertTrue(AsteroidField.clearOfEarthAndStart(0, cx, earthTop + EarthLayout.ASTEROID_CLEARANCE + 101, cz, 100), "juste hors de la marge");
		assertFalse(AsteroidField.clearOfEarthAndStart(0, cx, earthTop + EarthLayout.ASTEROID_CLEARANCE + 99, cz, 100), "juste dans la marge");
		assertFalse(AsteroidField.clearOfEarthAndStart(0, EarthLayout.CENTER_X + EarthLayout.HALF_SIZE + EarthLayout.ASTEROID_CLEARANCE + 9, 0, cz, 10),
			"devant la face est, dans la marge");
		// Même Y global exprimé dans le repère de la tranche +1 : même réponse ; même y local en tranche +2 : libre.
		double globalInside = earthTop + EarthLayout.ASTEROID_CLEARANCE + 90;
		assertFalse(AsteroidField.clearOfEarthAndStart(1, cx, SpaceSlices.toLocalY(1, globalInside), cz, 100), "règle en coordonnées globales");
		assertTrue(AsteroidField.clearOfEarthAndStart(2, cx, SpaceSlices.toLocalY(1, globalInside), cz, 100), "tranche +2 libre");
		// Tranches ±1 : leurs blocs les plus proches de la Terre en sont loin, même avec la plus grande portée.
		double reach = AsteroidField.MAX_GROUP_REACH;
		assertTrue(AsteroidField.clearOfEarthAndStart(1, cx, LOWEST_BLOCK + reach, cz, reach), "bas de la tranche +1 au-dessus de la Terre");
		assertTrue(AsteroidField.clearOfEarthAndStart(-1, cx, HIGHEST_BLOCK - reach, cz, reach), "haut de la tranche −1 sous la Terre");
		assertTrue(SpaceSlices.toGlobalY(-1, HIGHEST_BLOCK) < earthBottom - EarthLayout.ASTEROID_CLEARANCE - reach, "tranche −1");
		// Départ : START_CLEARANCE + portée autour de (0,5 ; 1100,5 ; 0,5), du côté opposé à la Terre (hors de sa marge).
		double startY = AsteroidField.START_CENTER_Y + 0.5;
		double d = (AsteroidField.START_CLEARANCE + 10) / Math.sqrt(2);
		assertTrue(AsteroidField.clearOfEarthAndStart(0, 0.5 + 3000, startY, 0.5 + 3000, 10), "loin du départ et de la Terre");
		assertTrue(AsteroidField.clearOfEarthAndStart(0, 0.5 + d + 2, startY, 0.5 + d + 2, 10), "juste hors de la marge du départ");
		assertFalse(AsteroidField.clearOfEarthAndStart(0, 0.5 + d - 2, startY, 0.5 + d - 2, 10), "marge du départ");
		assertFalse(AsteroidField.clearOfEarthAndStart(0, 0.5, startY + AsteroidField.START_CLEARANCE + 9, 0.5, 10), "marge du départ, au-dessus");
		assertFalse(AsteroidField.clearOfEarthAndStart(1, 0.5, SpaceSlices.toLocalY(1, startY + AsteroidField.START_CLEARANCE + 9), 0.5, 10),
			"marge du départ exprimée depuis la tranche +1");
	}

	/**
	 * Sur 150 graines, autour de la Terre et du départ dans les tranches −2 à +2 : aucun astéroïde gardé dans la marge de la Terre
	 * (distance signée à la surface recalculée ici) ni dans celle du départ ; des astéroïdes ont bien été rejetés par chacune des
	 * deux marges en tranche 0 ; aucun rejet dans les tranches ±1 et ±2 ; un rejet ne change pas les autres astéroïdes du groupe.
	 */
	@Test
	void noAsteroidInsideEarthOrStartMargins() {
		int kept = 0;
		int earthRejected = 0;
		int startRejected = 0;
		int otherRejected = 0;
		for (long seed = 0; seed < 150; seed++) {
			for (int slice = -2; slice <= 2; slice++) {
				AsteroidField field = new AsteroidField(seed, slice, MIN_Y, MAX_Y);
				int[] cellsY = cellRangeY(slice);
				for (int cellX = -6; cellX <= 2; cellX++) {
					for (int cellY = cellsY[0]; cellY <= cellsY[1]; cellY++) {
						for (int cellZ = -6; cellZ <= 2; cellZ++) {
							List<Group> candidates = field.candidates(cellX, cellY, cellZ);
							List<Group> groups = field.groups(cellX, cellY, cellZ);
							for (Group group : groups) {
								for (Asteroid member : group.members()) {
									kept++;
									double globalY = SpaceSlices.toGlobalY(slice, member.centerY());
									double extent = extent(member, member.centerX(), member.centerY(), member.centerZ());
									assertTrue(earthDistance(member.centerX(), globalY, member.centerZ()) >= EarthLayout.ASTEROID_CLEARANCE + extent - 1,
										"astéroïde dans la marge de la Terre : " + group);
									assertTrue(startDistance(member.centerX(), globalY, member.centerZ()) >= AsteroidField.START_CLEARANCE + extent - 1,
										"astéroïde dans la marge du départ : " + group);
								}
								assertTrue(candidates.stream().anyMatch(candidate -> candidate.index() == group.index()
									&& candidate.members().stream().map(AsteroidFieldTest::signature).toList()
									.containsAll(group.members().stream().map(AsteroidFieldTest::signature).toList())), "rejet après les tirages");
							}
							List<String> keptSignatures = groups.stream().flatMap(group -> group.members().stream()).map(AsteroidFieldTest::signature).toList();
							for (Group candidate : candidates) {
								for (Asteroid member : candidate.members()) {
									if (keptSignatures.contains(signature(member))) {
										continue;
									}
									if (slice != 0) {
										otherRejected++;
									} else if (earthDistance(member.centerX(), member.centerY(), member.centerZ()) < EarthLayout.ASTEROID_CLEARANCE + 300) {
										earthRejected++;
									} else {
										startRejected++;
									}
								}
							}
						}
					}
				}
			}
		}
		System.out.printf(Locale.ROOT, "[AsteroidField] autour de la Terre et du départ, 150 graines : %d astéroïdes gardés, %d rejetés par la marge de la"
			+ " Terre, %d par celle du départ (tranche 0)%n", kept, earthRejected, startRejected);
		assertTrue(earthRejected >= 100, "la marge de la Terre doit rejeter des astéroïdes : " + earthRejected);
		assertTrue(startRejected >= 20, "la marge du départ doit rejeter des astéroïdes : " + startRejected);
		assertEquals(0, otherRejected, "aucun rejet hors de la tranche 0");
	}

	/** Distance d'un point (global) au centre de départ. */
	private static double startDistance(double x, double y, double z) {
		double dx = x - AsteroidField.START_X;
		double dy = y - AsteroidField.START_Y;
		double dz = z - AsteroidField.START_Z;
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** Distance signée d'un point (global) à la surface du cube de la Terre, recalculée indépendamment. */
	private static double earthDistance(double x, double y, double z) {
		double h = EarthLayout.HALF_SIZE;
		double qx = Math.abs(x - EarthLayout.CENTER_X) - h;
		double qy = Math.abs(y - EarthLayout.CENTER_Y) - h;
		double qz = Math.abs(z - EarthLayout.CENTER_Z) - h;
		double outside = Math.sqrt(Math.pow(Math.max(qx, 0), 2) + Math.pow(Math.max(qy, 0), 2) + Math.pow(Math.max(qz, 0), 2));
		return outside + Math.min(Math.max(qx, Math.max(qy, qz)), 0);
	}

	/**
	 * Alentours des arrivées de la montée (centre et quatre coins du dessus de la Terre) et du départ, sur 20 graines (tranche
	 * 0) : en général un groupe à moins de 1,5 km (médiane de la distance au groupe le plus proche ≤ 1,5 km, au moins 60 % des
	 * arrivées), avec la densité de tout l'espace (sans halo depuis le 2026-10-15) ; aucun astéroïde dans la marge (centre à plus de 200 blocs de l'arrivée, qui est à 48
	 * blocs de la face) ; rien à moins de {@value AsteroidField#START_CLEARANCE} blocs du départ (hors fixes).
	 */
	@Test
	void arrivalAndStartSurroundings() {
		double[] radii = {1000, 2000, 3000};
		int[] totals = new int[radii.length];
		int seeds = 20;
		List<Double> nearestGroups = new ArrayList<>();
		double nearestAsteroid = Double.MAX_VALUE;
		double nearestStart = Double.MAX_VALUE;
		for (long seed = 0; seed < seeds; seed++) {
			AsteroidField field = new AsteroidField(seed * 7_919, 0, MIN_Y, MAX_Y);
			for (double[] arrival : AsteroidMapsTest.ARRIVALS) {
				int[] counts = AsteroidStats.counts(field, arrival[0], arrival[1], arrival[2], radii);
				for (int i = 0; i < radii.length; i++) {
					totals[i] += counts[i];
				}
				double group = AsteroidStats.nearestGroup(field, arrival[0], arrival[1], arrival[2], 6000);
				nearestGroups.add(Double.isNaN(group) ? 6000 : group);
				double asteroid = AsteroidStats.nearestAsteroid(field, arrival[0], arrival[1], arrival[2], 6000);
				if (!Double.isNaN(asteroid)) {
					nearestAsteroid = Math.min(nearestAsteroid, asteroid);
				}
			}
			double start = AsteroidStats.nearestAsteroid(field, AsteroidField.START_X, AsteroidField.START_Y, AsteroidField.START_Z, 6000);
			if (!Double.isNaN(start)) {
				nearestStart = Math.min(nearestStart, start);
			}
		}
		double[] sorted = nearestGroups.stream().mapToDouble(Double::doubleValue).sorted().toArray();
		double median = AsteroidStats.quantile(sorted, 0.5);
		double within = Arrays.stream(sorted).filter(d -> d <= 1500).count() / (double) sorted.length;
		int arrivals = seeds * AsteroidMapsTest.ARRIVALS.length;
		System.out.printf(Locale.ROOT, "[AsteroidField] %d arrivées de la montée (%d graines × centre et coins) : groupe le plus proche Q1 %.0f, médiane %.0f,"
				+ " Q3 %.0f blocs, %.0f %% à moins de 1,5 km ; en moyenne %.1f / %.1f / %.1f astéroïdes à moins de 1 / 2 / 3 km ; astéroïde le plus proche"
				+ " d'une arrivée : %.0f blocs ; du départ : %.0f blocs%n", arrivals, seeds, AsteroidStats.quantile(sorted, 0.25), median,
			AsteroidStats.quantile(sorted, 0.75), 100 * within, totals[0] / (double) arrivals, totals[1] / (double) arrivals, totals[2] / (double) arrivals,
			nearestAsteroid, nearestStart);
		assertTrue(median <= 1500, "médiane du groupe le plus proche d'une arrivée : " + median);
		assertTrue(within >= 0.6, "arrivées avec un groupe à moins de 1,5 km : " + within);
		assertTrue(nearestAsteroid > 200, "astéroïde dans la marge de la Terre près d'une arrivée : " + nearestAsteroid);
		assertTrue(nearestStart >= AsteroidField.START_CLEARANCE, "astéroïde dans la marge du départ : " + nearestStart);
	}

	/**
	 * Densité sans surplus local (halo de la Terre retiré le 2026-10-15) : la moyenne d'une cellule est exactement μ·f, f restant
	 * dans ses bornes jusque contre la Terre ; la densité de groupes mesurée loin de la Terre (≈ 0,17 groupe par km³, celle des
	 * abords de la Terre avant) est la même dans plusieurs tranches, à 15 % près.
	 */
	@Test
	void densityIsTheSameEverywhere() {
		AsteroidField field = field(0);
		for (int cellX = -4; cellX <= 0; cellX++) {
			for (int cellY = -2; cellY <= 1; cellY++) {
				for (int cellZ = -4; cellZ <= 0; cellZ++) {
					double half = AsteroidField.CELL_SIZE / 2.0;
					double f = field.density(cellX * (double) AsteroidField.CELL_SIZE + half, cellY * (double) AsteroidField.CELL_SIZE + half,
						cellZ * (double) AsteroidField.CELL_SIZE + half);
					assertTrue(f >= AsteroidField.DENSITY_MIN - 1e-12 && f <= AsteroidField.DENSITY_MAX + 1e-12, "f près de la Terre : " + f);
					assertEquals(AsteroidField.GROUPS_PER_CELL * f, field.meanGroups(cellX, cellY, cellZ), 1e-12, "μ·f sans surplus");
				}
			}
		}
		double sum = 0;
		int[] slices = {-5, -1, 3, 6};
		for (int slice : slices) {
			double density = AsteroidStats.farDensity(field(slice), 20_000, 20_000, 60_000);
			System.out.printf(Locale.ROOT, "[AsteroidField] tranche %d : %.3f groupe par km³%n", slice, density);
			assertEquals(0.17, density, 0.17 * 0.15, "densité de groupes en tranche " + slice);
			sum += density;
		}
		System.out.printf(Locale.ROOT, "[AsteroidField] densité moyenne loin de la Terre : %.3f groupe par km³%n", sum / slices.length);
	}

	/**
	 * Trajets droits de 8 km (1 000 par graine, trois graines, cinq tranches, hauteur quelconque hors bandes de frontière,
	 * horizontaux) : avec la distance de vue vanilla de 32 chunks (cylindre de 512 blocs, toute la hauteur), en moyenne au moins 5
	 * groupes en vue, au moins 2 pour 95 % des trajets, aucun pour moins de 2 % ; au sens strict (astéroïde à moins de 512 blocs du
	 * segment), en moyenne plus d'un groupe. Plus long tronçon sans rien en vue : médiane sous 3 km.
	 */
	@Test
	void straightPathsOf8KmMeetGroups() {
		for (long seed : SEEDS) {
			AsteroidStats.Paths paths = AsteroidStats.paths(seed, new int[] {-6, -3, 0, 2, 5}, 1000, 8000, 512, 60_000, new SplittableRandom(seed + 1));
			double visibleMean = Arrays.stream(paths.visible()).average().orElseThrow();
			double strictMean = Arrays.stream(paths.groups()).average().orElseThrow();
			double none = Arrays.stream(paths.visible()).filter(v -> v == 0).count() / (double) paths.visible().length;
			System.out.printf(Locale.ROOT, "[AsteroidField] graine %d, trajets de 8 km : en vue à 32 chunks %s, plus long tronçon sans P50 %.0f P95 %.0f max %.0f ;"
					+ " à ≤ 512 blocs (3D) %s, plus long tronçon sans P50 %.0f%n", seed, AsteroidStats.summary(paths.visible()),
				AsteroidStats.quantile(paths.visibleGaps(), 0.5), AsteroidStats.quantile(paths.visibleGaps(), 0.95),
				paths.visibleGaps()[paths.visibleGaps().length - 1], AsteroidStats.summary(paths.groups()), AsteroidStats.quantile(paths.gaps(), 0.5));
			assertTrue(visibleMean >= 5, "groupes en vue sur 8 km : " + visibleMean);
			assertTrue(AsteroidStats.quantile(paths.visible(), 0.05) >= 2, "5e centile des groupes en vue");
			assertTrue(none < 0.02, "trajets sans aucun groupe en vue : " + none);
			assertTrue(strictMean > 1.0, "groupes à moins de 512 blocs du trajet : " + strictMean);
			assertTrue(AsteroidStats.quantile(paths.visibleGaps(), 0.5) < 3000, "plus long tronçon sans rien en vue (médiane)");
		}
	}

	// --- Départ -----------------------------------------------------------------------------------------------------

	/** Astéroïdes fixes en tranche 0 seulement, aux coordonnées du départ ; la zone de départ est vide ailleurs. */
	@Test
	void startAsteroidsOnlyInSliceZero() {
		List<Asteroid> fixed = field(0).startAsteroids();
		assertEquals(2, fixed.size(), "astéroïde de départ et compagnon");
		assertEquals(0.5, fixed.get(0).centerX(), 0.0);
		assertEquals(1100.5, fixed.get(0).centerY(), 0.0);
		assertEquals(0.5, fixed.get(0).centerZ(), 0.0);
		assertEquals(AsteroidKind.STONE, fixed.get(0).kind());
		assertEquals(38.5, fixed.get(1).centerX(), 0.0);
		assertEquals(1122.5, fixed.get(1).centerY(), 0.0);
		assertEquals(-25.5, fixed.get(1).centerZ(), 0.0);
		assertEquals(AsteroidKind.ICE, fixed.get(1).kind());
		for (int slice : new int[] {-7, -1, 1, 3, 7}) {
			AsteroidField field = field(slice);
			assertTrue(field.startAsteroids().isEmpty(), "astéroïdes fixes en tranche " + slice);
			long[] blocks = new long[1];
			field.fill(-40, -50, 60, 40, AsteroidField.START_CENTER_Y - 40, AsteroidField.START_CENTER_Y + 60, (x, y, z, material) -> blocks[0]++);
			assertEquals(0, blocks[0], "zone de départ vide en tranche " + slice);
		}
	}

	/**
	 * Zone de départ (tranche 0) : un sol sous (0, {@value AsteroidField#START_CENTER_Y} + 15, 0), quelle que soit la graine ; des
	 * minerais du mod affleurent (bloc de minerai au sommet de sa colonne) ; de la glace dans le voisinage immédiat.
	 */
	@Test
	void startAsteroidIsGuaranteed() {
		int minX = -25;
		int maxX = 50;
		int minZ = -35;
		int maxZ = 25;
		int bottom = AsteroidField.START_CENTER_Y - 30;
		int top = AsteroidField.ARRIVAL_SCAN_TOP;
		int sizeY = top - bottom + 1;
		int sizeZ = maxZ - minZ + 1;
		for (long seed : new long[] {SEED, 0L, -1L, 123_456_789L}) {
			AsteroidField field = new AsteroidField(seed, 0, MIN_Y, MAX_Y);
			int[] box = new int[(maxX - minX + 1) * sizeZ * sizeY];
			field.fill(minX, minZ, maxX, maxZ, bottom, top, (x, y, z, material) ->
				box[((x - minX) * sizeZ + (z - minZ)) * sizeY + (y - bottom)] = material);

			int arrival = Integer.MIN_VALUE;
			Set<OreType> exposed = EnumSet.noneOf(OreType.class);
			boolean ice = false;
			for (int x = minX; x <= maxX; x++) {
				for (int z = minZ; z <= maxZ; z++) {
					int column = ((x - minX) * sizeZ + (z - minZ)) * sizeY;
					for (int y = sizeY - 1; y >= 0; y--) {
						int material = box[column + y];
						if (material == AsteroidMaterial.EMPTY) {
							continue;
						}
						if (x == 0 && z == 0) {
							arrival = bottom + y;
							for (int below = y; below > y - 10; below--) {
								assertFalse(box[column + below] == AsteroidMaterial.EMPTY, "pas de trou sous l'arrivée, y=" + (bottom + below));
							}
						}
						if (AsteroidMaterial.isOre(material) && AsteroidMaterial.ore(material).modOre() != null) {
							exposed.add(AsteroidMaterial.ore(material).modOre());
						}
						ice |= AsteroidMaterial.isIce(material);
						break;
					}
				}
			}
			assertTrue(arrival >= AsteroidField.START_CENTER_Y + 10 && arrival <= AsteroidField.START_CENTER_Y + 18, "sommet de l'astéroïde de départ : " + arrival);
			assertEquals(arrival, field.topSolidY(0, 0), "sommet de la colonne d'arrivée");
			assertTrue(exposed.contains(OreType.NICKEL) && exposed.contains(OreType.SILICON), "minerais en surface : " + exposed);
			assertTrue(ice, "glace près du départ");
		}
	}

	// --- Contenu ----------------------------------------------------------------------------------------------------

	/**
	 * Composition (échantillonnage de la boîte englobante de chaque astéroïde) : premier astéroïde rocheux avec minerai (sauf un
	 * astéroïde seul de glace), de la glace dans une part notable des groupes, tous les minerais présents, part de minerai
	 * raisonnable dans la roche.
	 */
	@Test
	void oresAndIcePresent() {
		Set<Ore> ores = EnumSet.noneOf(Ore.class);
		SplittableRandom random = new SplittableRandom(7);
		int groups = 0;
		int withIce = 0;
		int rockyFirsts = 0;
		int firstsWithOre = 0;
		long rockSamples = 0;
		long oreSamples = 0;
		for (int slice : new int[] {-5, 0, 5}) {
			for (Group group : groups(field(slice), 40)) {
				groups++;
				boolean ice = false;
				Asteroid first = group.members().getFirst();
				for (Asteroid member : group.members()) {
					long[] counts = sample(member, random, member == first ? 30_000 : 4_000, ores);
					if (member.kind() == AsteroidKind.ICE) {
						ice = true;
						assertEquals(0, counts[1], "pas de minerai dans la glace");
						assertTrue(counts[2] > 0, "un astéroïde de glace est fait de glace");
						continue;
					}
					rockSamples += counts[0];
					oreSamples += counts[1];
					if (member == first) {
						rockyFirsts++;
						firstsWithOre += counts[1] > 0 ? 1 : 0;
					}
				}
				withIce += ice ? 1 : 0;
			}
		}
		double oreShare = (double) oreSamples / Math.max(1, rockSamples);
		System.out.printf(Locale.ROOT, "[AsteroidField] %d groupes : %d avec de la glace, %d premiers rocheux dont %d avec minerai ; minerai %.2f %% ;"
			+ " minerais vus %s%n", groups, withIce, rockyFirsts, firstsWithOre, 100 * oreShare, ores);
		assertTrue(withIce > groups * 0.25 && withIce < groups * 0.9, "groupes avec de la glace : " + withIce + "/" + groups);
		assertTrue(rockyFirsts > groups * 0.75, "premiers rocheux : " + rockyFirsts + "/" + groups);
		assertTrue(firstsWithOre > rockyFirsts * 0.9, "premiers rocheux avec minerai : " + firstsWithOre + "/" + rockyFirsts);
		assertTrue(oreShare > 0.01 && oreShare < 0.12, "part de minerai " + oreShare);
		assertEquals(EnumSet.allOf(Ore.class), ores, "tous les minerais doivent apparaître");
	}

	/** [blocs pleins, minerai, glace] parmi {@code samples} points tirés dans la boîte englobante ; minerais vus ajoutés. */
	private static long[] sample(Asteroid asteroid, SplittableRandom random, int samples, Set<Ore> ores) {
		long[] counts = new long[3];
		for (int i = 0; i < samples; i++) {
			int x = random.nextInt(asteroid.minX(), asteroid.maxX() + 1);
			int y = random.nextInt(asteroid.minY(), asteroid.maxY() + 1);
			int z = random.nextInt(asteroid.minZ(), asteroid.maxZ() + 1);
			int material = asteroid.material(x, y, z);
			if (material == AsteroidMaterial.EMPTY) {
				continue;
			}
			counts[0]++;
			if (AsteroidMaterial.isOre(material)) {
				counts[1]++;
				ores.add(AsteroidMaterial.ore(material));
			}
			counts[2] += AsteroidMaterial.isIce(material) ? 1 : 0;
		}
		return counts;
	}

	/** Pas de débris d'un seul bloc : presque aucun bloc plein sans voisin plein, petits astéroïdes et débris compris. */
	@Test
	void noFloatingDebris() {
		AsteroidField field = field(1);
		long solid = 0;
		long isolated = 0;
		for (Group group : groups(field, 40)) {
			for (Asteroid member : group.members()) {
				for (int x = member.minX() + 1; x < member.maxX(); x++) {
					for (int y = member.minY() + 1; y < member.maxY(); y++) {
						for (int z = member.minZ() + 1; z < member.maxZ(); z++) {
							if (member.material(x, y, z) == AsteroidMaterial.EMPTY) {
								continue;
							}
							solid++;
							boolean alone = member.material(x + 1, y, z) == AsteroidMaterial.EMPTY && member.material(x - 1, y, z) == AsteroidMaterial.EMPTY
								&& member.material(x, y + 1, z) == AsteroidMaterial.EMPTY && member.material(x, y - 1, z) == AsteroidMaterial.EMPTY
								&& member.material(x, y, z + 1) == AsteroidMaterial.EMPTY && member.material(x, y, z - 1) == AsteroidMaterial.EMPTY;
							isolated += alone ? 1 : 0;
						}
					}
				}
			}
		}
		System.out.printf(Locale.ROOT, "[AsteroidField] blocs isolés : %d sur %d%n", isolated, solid);
		assertTrue(solid > 10_000, "échantillon : " + solid);
		assertTrue(isolated <= solid / 1000, "débris flottants : " + isolated + " sur " + solid);
	}

	// --- Fils et coût -----------------------------------------------------------------------------------------------

	/** Plusieurs fils remplissent les mêmes chunks en même temps (champ partagé ou neuf) : aucune erreur, aucun écart. */
	@Test
	void concurrentFillsMatchSequential() throws Exception {
		AsteroidField field = field(-2);
		List<Window> windows = new ArrayList<>();
		List<int[]> expected = new ArrayList<>();
		for (Group group : groups(field, 12)) {
			Window window = Window.through(field, group);
			windows.add(window);
			expected.add(window.fill());
		}
		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			List<Future<Boolean>> results = new ArrayList<>();
			for (int round = 0; round < 4; round++) {
				for (int i = 0; i < windows.size(); i++) {
					Window window = windows.get(i);
					int[] reference = expected.get(i);
					AsteroidField used = round % 2 == 0 ? field : new AsteroidField(SEED, -2, MIN_Y, MAX_Y);
					Window copy = new Window(used, window.chunkX(), window.chunkZ(), window.y0(), window.y1());
					results.add(pool.submit(() -> Arrays.equals(reference, copy.fill())));
				}
			}
			for (Future<Boolean> result : results) {
				assertTrue(result.get(), "remplissage concurrent divergent");
			}
		} finally {
			pool.shutdownNow();
		}
	}

	/**
	 * Coût du remplissage d'un chunk sur toute la hauteur D1b : au plus 24 cellules consultées (2 × 2 × 6) ; 3 000 chunks au
	 * hasard (vides pour la plupart) en médiane sous 0,05 ms ; le chunk le plus plein (au cœur du plus gros astéroïde parmi 400
	 * groupes, géants compris) en moins de 60 ms. Mesures (médiane, centiles, maximum) écrites dans la sortie.
	 */
	@Test
	void fillCostPerChunk() {
		long[] solid = new long[1];
		AsteroidField.VoxelSink counter = (x, y, z, material) -> solid[0]++;
		SplittableRandom random = new SplittableRandom(99);
		AsteroidField field = field(0);
		int maxCells = 0;
		for (int i = 0; i < 4000; i++) {
			int chunkX = random.nextInt(-20_000, 20_000);
			int chunkZ = random.nextInt(-20_000, 20_000);
			field.fill(chunkX * 16, chunkZ * 16, chunkX * 16 + 15, chunkZ * 16 + 15, MIN_Y, MAX_Y, counter);
			maxCells = Math.max(maxCells, field.cellsConsulted(chunkX * 16, MIN_Y, chunkZ * 16, chunkX * 16 + 15, MAX_Y, chunkZ * 16 + 15));
			maxCells = Math.max(maxCells, field.cellsConsulted(chunkX * 16 + 7, MIN_Y, chunkZ * 16 + 7, chunkX * 16 + 7, MAX_Y, chunkZ * 16 + 7));
		}
		double[] times = new double[3000];
		int nonEmpty = 0;
		for (int i = 0; i < times.length; i++) {
			int chunkX = random.nextInt(-20_000, 20_000);
			int chunkZ = random.nextInt(-20_000, 20_000);
			solid[0] = 0;
			long start = System.nanoTime();
			field.fill(chunkX * 16, chunkZ * 16, chunkX * 16 + 15, chunkZ * 16 + 15, MIN_Y, MAX_Y, counter);
			times[i] = (System.nanoTime() - start) / 1.0e6;
			nonEmpty += solid[0] > 0 ? 1 : 0;
		}
		Arrays.sort(times);

		List<Group> sample = new ArrayList<>();
		for (int slice : new int[] {-6, -1, 4}) {
			sample.addAll(area(field(slice), 20_000, 20_000, 30_000));
		}
		Group biggest = sample.stream().max(Comparator.comparingDouble(group -> group.largest().radius())).orElseThrow();
		AsteroidField biggestField = field(biggest.slice());
		Asteroid core = biggest.largest();
		int bestX = 0;
		int bestZ = 0;
		long bestSolid = -1;
		int centerChunkX = Math.floorDiv((int) core.centerX(), 16);
		int centerChunkZ = Math.floorDiv((int) core.centerZ(), 16);
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				solid[0] = 0;
				int x0 = (centerChunkX + dx) * 16;
				int z0 = (centerChunkZ + dz) * 16;
				biggestField.fill(x0, z0, x0 + 15, z0 + 15, MIN_Y, MAX_Y, counter);
				if (solid[0] > bestSolid) {
					bestSolid = solid[0];
					bestX = x0;
					bestZ = z0;
				}
			}
		}
		double fullMs = Double.MAX_VALUE;
		for (int run = 0; run < 7; run++) {
			long start = System.nanoTime();
			biggestField.fill(bestX, bestZ, bestX + 15, bestZ + 15, MIN_Y, MAX_Y, counter);
			fullMs = Math.min(fullMs, (System.nanoTime() - start) / 1.0e6);
		}
		System.out.printf(Locale.ROOT, "[AsteroidField] %d chunks au hasard (%d non vides) : médiane %.4f ms, P90 %.4f, P99 %.4f, max %.3f ms ;"
				+ " %d cellules consultées au plus ; chunk le plus plein (%s de rayon %.1f, %d groupes examinés) : %d blocs, %.2f ms%n", times.length, nonEmpty,
			AsteroidStats.quantile(times, 0.5), AsteroidStats.quantile(times, 0.9), AsteroidStats.quantile(times, 0.99), times[times.length - 1], maxCells,
			biggest.kind(), core.radius(), sample.size(), bestSolid, fullMs);
		assertTrue(maxCells <= 24, "cellules consultées : " + maxCells);
		assertTrue(AsteroidStats.quantile(times, 0.5) < 0.05, "chunk médian trop lent : " + AsteroidStats.quantile(times, 0.5) + " ms");
		assertTrue(bestSolid > 40_000, "chunk plein : " + bestSolid + " blocs");
		assertTrue(fullMs < 60.0, "chunk le plus plein trop lent : " + fullMs + " ms");
	}

	@Test
	void cellOfFollowsFloor() {
		assertEquals(0, AsteroidField.cellOf(0));
		assertEquals(0, AsteroidField.cellOf(AsteroidField.CELL_SIZE - 1));
		assertEquals(1, AsteroidField.cellOf(AsteroidField.CELL_SIZE));
		assertEquals(-1, AsteroidField.cellOf(-1));
		assertEquals(-1, AsteroidField.cellOf(-AsteroidField.CELL_SIZE));
		assertEquals(-2, AsteroidField.cellOf(-AsteroidField.CELL_SIZE - 1));
		assertEquals(-1, AsteroidField.cellOf(-0.5));
		assertEquals(0, AsteroidField.cellOf(AsteroidField.CELL_SIZE - 0.5));
		assertEquals(2, AsteroidField.cellOf(SpaceSlices.toGlobalY(1, -1000)), "Y global 3 064");
	}

	/** Le champ et les astéroïdes ne citent aucune classe Minecraft (générateur pur, sûr entre fils). */
	@Test
	void fieldIsPureJava() {
		assertEquals(Set.of(), ClassReferences.minecraftClasses(AsteroidField.class, Asteroid.class, AsteroidNoise.class, AsteroidKind.class));
	}
}
