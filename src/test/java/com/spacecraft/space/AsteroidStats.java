package com.spacecraft.space;

import com.spacecraft.space.AsteroidField.Group;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Outils de mesure de la répartition des astéroïdes (tests et cartes) : groupes d'une zone, plus proche voisin entre groupes
 * d'une même tranche (avec une bordure pour éviter l'effet de bord), comptes autour d'un point, distances des points au hasard
 * au groupe le plus proche. Java pur.
 */
final class AsteroidStats {
	private AsteroidStats() {
	}

	/** Groupes de la tranche du champ (au moins un astéroïde gardé) dont le centre est dans [x0 ; x1] × [z0 ; z1]. */
	static List<Group> groups(AsteroidField field, double x0, double z0, double x1, double z1) {
		double base = (double) SpaceSlices.PITCH * field.slice();
		int cellY0 = AsteroidField.cellOf(base + field.minY() + AsteroidField.SLICE_MARGIN - AsteroidField.MAX_GROUP_REACH);
		int cellY1 = AsteroidField.cellOf(base + field.maxY() - AsteroidField.SLICE_MARGIN + AsteroidField.MAX_GROUP_REACH);
		List<Group> result = new ArrayList<>();
		for (int cellX = AsteroidField.cellOf(x0); cellX <= AsteroidField.cellOf(x1); cellX++) {
			for (int cellY = cellY0; cellY <= cellY1; cellY++) {
				for (int cellZ = AsteroidField.cellOf(z0); cellZ <= AsteroidField.cellOf(z1); cellZ++) {
					for (Group group : field.groups(cellX, cellY, cellZ)) {
						if (group.centerX() >= x0 && group.centerX() <= x1 && group.centerZ() >= z0 && group.centerZ() <= z1) {
							result.add(group);
						}
					}
				}
			}
		}
		return result;
	}

	/** Groupes d'une zone et distance de chacun au plus proche voisin de sa tranche (cherché aussi dans une bordure). */
	record Sample(List<Group> inner, List<Double> nearest) {
	}

	static Sample sample(AsteroidField field, double x0, double z0, double x1, double z1, double border) {
		List<Group> inner = groups(field, x0, z0, x1, z1);
		List<Group> all = groups(field, x0 - border, z0 - border, x1 + border, z1 + border);
		List<Double> nearest = new ArrayList<>(inner.size());
		for (Group group : inner) {
			double best = Double.MAX_VALUE;
			for (Group other : all) {
				if (other.cellX() == group.cellX() && other.cellY() == group.cellY() && other.cellZ() == group.cellZ() && other.index() == group.index()) {
					continue;
				}
				best = Math.min(best, other.distanceTo(group.centerX(), group.centerY(), group.centerZ()));
			}
			if (best <= border) {
				nearest.add(best);
			}
		}
		return new Sample(inner, nearest);
	}

	/** Astéroïdes (hors fixes) dont le centre est à moins de chaque distance du point (repère local), en texte. */
	static String countsWithin(AsteroidField field, double x, double y, double z, double[] distances) {
		int[] counts = counts(field, x, y, z, distances);
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < distances.length; i++) {
			out.append(i == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%d à moins de %.0f km", counts[i], distances[i] / 1000));
		}
		return out.toString();
	}

	static int[] counts(AsteroidField field, double x, double y, double z, double[] distances) {
		double max = Arrays.stream(distances).max().orElse(0);
		int[] counts = new int[distances.length];
		for (Group group : field.groupsNear(x, y, z, max + AsteroidField.MAX_GROUP_REACH)) {
			for (Asteroid asteroid : group.members()) {
				double d = distance(asteroid, x, y, z);
				for (int i = 0; i < distances.length; i++) {
					counts[i] += d < distances[i] ? 1 : 0;
				}
			}
		}
		return counts;
	}

	/** Distance au centre de l'astéroïde (hors fixes) le plus proche à moins de {@code max} blocs, ou NaN. */
	static double nearestAsteroid(AsteroidField field, double x, double y, double z, double max) {
		double best = Double.NaN;
		for (Group group : field.groupsNear(x, y, z, max + AsteroidField.MAX_GROUP_REACH)) {
			for (Asteroid asteroid : group.members()) {
				double d = distance(asteroid, x, y, z);
				if (d <= max && !(d >= best)) {
					best = d;
				}
			}
		}
		return best;
	}

	/** Distance au centre du groupe le plus proche à moins de {@code max} blocs (au moins un astéroïde gardé), ou NaN. */
	static double nearestGroup(AsteroidField field, double x, double y, double z, double max) {
		List<Group> near = field.groupsNear(x, y, z, max);
		return near.isEmpty() ? Double.NaN : near.getFirst().distanceTo(x, y, z);
	}

	static double distance(Asteroid asteroid, double x, double y, double z) {
		double dx = asteroid.centerX() - x;
		double dy = asteroid.centerY() - y;
		double dz = asteroid.centerZ() - z;
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/**
	 * Distance de {@code count} points uniformes (hauteur permise de la tranche, carré de 60 km loin de la Terre) au centre du
	 * groupe le plus proche de la tranche, triées.
	 */
	static double[] emptyDistances(AsteroidField field, SplittableRandom random, int count) {
		double[] distances = new double[count];
		double low = field.minY() + AsteroidField.SLICE_MARGIN;
		double high = field.maxY() - AsteroidField.SLICE_MARGIN;
		for (int i = 0; i < count; i++) {
			double x = random.nextDouble(10_000, 70_000);
			double y = random.nextDouble(low, high);
			double z = random.nextDouble(10_000, 70_000);
			List<Group> near = field.groupsNear(x, y, z, 6_000);
			distances[i] = near.isEmpty() ? 6_000 : near.getFirst().distanceTo(x, y, z);
		}
		Arrays.sort(distances);
		return distances;
	}

	/** Paires d'astéroïdes de groupes différents dont les boîtes englobantes se recoupent. */
	static int crossGroupOverlaps(List<Group> groups) {
		int pairs = 0;
		for (int i = 0; i < groups.size(); i++) {
			Group a = groups.get(i);
			for (int j = i + 1; j < groups.size(); j++) {
				Group b = groups.get(j);
				if (a.slice() != b.slice() || a.distanceTo(b.centerX(), b.centerY(), b.centerZ()) > 2 * AsteroidField.MAX_GROUP_REACH) {
					continue;
				}
				for (Asteroid first : a.members()) {
					for (Asteroid second : b.members()) {
						pairs += first.intersects(second.minX(), second.minY(), second.minZ(), second.maxX(), second.maxY(), second.maxZ()) ? 1 : 0;
					}
				}
			}
		}
		return pairs;
	}

	/**
	 * Trajets droits horizontaux, pour chaque trajet : nombre de groupes dont un astéroïde (centre) est à moins de {@code radius}
	 * blocs du segment (distance 3D), nombre de groupes visibles avec la distance de vue vanilla de même rayon (cylindre : distance
	 * horizontale au segment, toute la hauteur de la tranche), et plus long tronçon parcouru sans astéroïde à moins de
	 * {@code radius} blocs (au sens 3D, puis au sens de la vue vanilla).
	 */
	record Paths(double[] groups, double[] visible, double[] gaps, double[] visibleGaps) {
	}

	/**
	 * {@code count} trajets de {@code length} blocs, horizontaux, dans une tranche tirée parmi {@code slices}, à une hauteur
	 * uniforme dans la hauteur permise (hors bandes de frontière), départ uniforme dans le carré de ±{@code extent} blocs (décalé de
	 * 30 km en tranche 0 : loin de la Terre), direction horizontale uniforme.
	 */
	static Paths paths(long seed, int[] slices, int count, double length, double radius, double extent, SplittableRandom random) {
		double[] groups = new double[count];
		double[] visible = new double[count];
		double[] gaps = new double[count];
		double[] visibleGaps = new double[count];
		AsteroidField[] fields = new AsteroidField[slices.length];
		for (int i = 0; i < slices.length; i++) {
			fields[i] = new AsteroidField(seed, slices[i], SpaceSlices.BLOCK_MIN_Y, SpaceSlices.BLOCK_MAX_Y);
		}
		double halfHeight = (SpaceSlices.BLOCK_HEIGHT - 2.0 * AsteroidField.SLICE_MARGIN) / 2.0;
		for (int path = 0; path < count; path++) {
			AsteroidField field = fields[random.nextInt(fields.length)];
			double offset = field.slice() == 0 ? 30_000 : 0;
			double x0 = offset + random.nextDouble(-extent, extent);
			double z0 = offset + random.nextDouble(-extent, extent);
			double y = random.nextDouble(field.minY() + AsteroidField.SLICE_MARGIN, field.maxY() - AsteroidField.SLICE_MARGIN);
			double angle = random.nextDouble(0, 2 * Math.PI);
			double ux = Math.cos(angle);
			double uz = Math.sin(angle);
			double midX = x0 + ux * length / 2;
			double midZ = z0 + uz * length / 2;
			List<double[]> intervals = new ArrayList<>();
			List<double[]> visibleIntervals = new ArrayList<>();
			int seen = 0;
			int seenVanilla = 0;
			// Recherche assez large pour toute la hauteur de la tranche (vue vanilla) autour du milieu du trajet.
			double search = Math.sqrt(Math.pow(length / 2 + radius, 2) + Math.pow(2 * halfHeight, 2)) + AsteroidField.MAX_GROUP_REACH;
			for (Group group : field.groupsNear(midX, y, midZ, search)) {
				boolean near = false;
				boolean vanilla = false;
				for (Asteroid asteroid : group.members()) {
					double dx = asteroid.centerX() - x0;
					double dy = asteroid.centerY() - y;
					double dz = asteroid.centerZ() - z0;
					double t = dx * ux + dz * uz;
					double horizontalSq = dx * dx + dz * dz - t * t;
					if (horizontalSq <= radius * radius) {
						double half = Math.sqrt(radius * radius - horizontalSq);
						if (t + half >= 0 && t - half <= length) {
							vanilla = true;
							visibleIntervals.add(new double[] {Math.max(0, t - half), Math.min(length, t + half)});
						}
					}
					double perpendicularSq = horizontalSq + dy * dy;
					if (perpendicularSq <= radius * radius) {
						double half = Math.sqrt(radius * radius - perpendicularSq);
						if (t + half >= 0 && t - half <= length) {
							near = true;
							intervals.add(new double[] {Math.max(0, t - half), Math.min(length, t + half)});
						}
					}
				}
				seen += near ? 1 : 0;
				seenVanilla += vanilla ? 1 : 0;
			}
			groups[path] = seen;
			visible[path] = seenVanilla;
			gaps[path] = longestGap(intervals, length);
			visibleGaps[path] = longestGap(visibleIntervals, length);
		}
		Arrays.sort(groups);
		Arrays.sort(visible);
		Arrays.sort(gaps);
		Arrays.sort(visibleGaps);
		return new Paths(groups, visible, gaps, visibleGaps);
	}

	/** Plus long tronçon de [0 ; length] non couvert par les intervalles. */
	private static double longestGap(List<double[]> intervals, double length) {
		intervals.sort((a, b) -> Double.compare(a[0], b[0]));
		double covered = 0;
		double gap = 0;
		for (double[] interval : intervals) {
			gap = Math.max(gap, interval[0] - covered);
			covered = Math.max(covered, interval[1]);
		}
		return Math.max(gap, length - covered);
	}

	/** Résumé d'une série triée de comptes : moyenne, P5, médiane, part de zéros. */
	static String summary(double[] sorted) {
		double mean = Arrays.stream(sorted).average().orElse(0);
		double zeros = Arrays.stream(sorted).filter(v -> v == 0).count() / (double) sorted.length;
		return String.format(java.util.Locale.ROOT, "moyenne %.2f, P5 %.0f, P25 %.0f, médiane %.0f, aucun : %.1f %%", mean, quantile(sorted, 0.05),
			quantile(sorted, 0.25), quantile(sorted, 0.5), 100 * zeros);
	}

	/**
	 * Densité de groupes (par km³) dans la coquille de {@code inner} à {@code outer} blocs de la surface de la Terre, dans la
	 * hauteur permise de la tranche 0, hors de la Terre : groupes de la tranche 0 (au moins un astéroïde gardé) dont le centre y est,
	 * divisés par le volume de la coquille (Monte-Carlo, {@code samples} points).
	 */
	static double[] shellDensity(AsteroidField slice0, double inner, double outer, int samples, SplittableRandom random) {
		double margin = outer + 200;
		double x0 = com.spacecraft.space.earth.EarthLayout.CENTER_X - com.spacecraft.space.earth.EarthLayout.HALF_SIZE - margin;
		double x1 = com.spacecraft.space.earth.EarthLayout.CENTER_X + com.spacecraft.space.earth.EarthLayout.HALF_SIZE + margin;
		double z0 = com.spacecraft.space.earth.EarthLayout.CENTER_Z - com.spacecraft.space.earth.EarthLayout.HALF_SIZE - margin;
		double z1 = com.spacecraft.space.earth.EarthLayout.CENTER_Z + com.spacecraft.space.earth.EarthLayout.HALF_SIZE + margin;
		double y0 = slice0.minY() + AsteroidField.SLICE_MARGIN;
		double y1 = slice0.maxY() + 1 - AsteroidField.SLICE_MARGIN;
		int inside = 0;
		for (int i = 0; i < samples; i++) {
			double d = com.spacecraft.space.earth.EarthMapping.distanceToSurface(com.spacecraft.space.earth.EarthLayout.DEFAULT, random.nextDouble(x0, x1),
				random.nextDouble(y0, y1), random.nextDouble(z0, z1));
			inside += d >= inner && d <= outer ? 1 : 0;
		}
		double volume = (x1 - x0) * (y1 - y0) * (z1 - z0) / 1.0e9 * inside / samples;
		int count = 0;
		for (Group group : groups(slice0, x0, z0, x1, z1)) {
			double d = com.spacecraft.space.earth.EarthMapping.distanceToSurface(com.spacecraft.space.earth.EarthLayout.DEFAULT, group.centerX(), group.globalY(),
				group.centerZ());
			if (d >= inner && d <= outer && group.centerY() >= y0 && group.centerY() < y1) {
				count++;
			}
		}
		return new double[] {count / volume, count, volume};
	}

	/** Densité de groupes (par km³) loin de la Terre : groupes de la tranche dont le centre est dans la hauteur permise, sur un carré. */
	static double farDensity(AsteroidField field, double x0, double z0, double size) {
		double y0 = field.minY() + AsteroidField.SLICE_MARGIN;
		double y1 = field.maxY() + 1 - AsteroidField.SLICE_MARGIN;
		int count = 0;
		for (Group group : groups(field, x0, z0, x0 + size, z0 + size)) {
			count += group.centerY() >= y0 && group.centerY() < y1 ? 1 : 0;
		}
		return count / (size * size * (y1 - y0) / 1.0e9);
	}

	/** Quantile d'un tableau trié (rang le plus proche). */
	static double quantile(double[] sorted, double q) {
		if (sorted.length == 0) {
			return Double.NaN;
		}
		return sorted[Math.min(sorted.length - 1, (int) Math.floor(q * sorted.length))];
	}
}
