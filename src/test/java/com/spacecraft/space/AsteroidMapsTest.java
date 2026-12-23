package com.spacecraft.space;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.AsteroidField.Group;
import com.spacecraft.space.AsteroidField.GroupKind;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.slice.SpaceSlices;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/**
 * Validation visuelle de la répartition des astéroïdes (P6C_DESIGN, « Répartition des astéroïdes v2 ») : cartes PNG et
 * statistiques écrites dans {@code build/asteroid_maps/} (propriété {@code spacecraft.buildDir} posée par Gradle ; sinon
 * {@code ../asteroid_maps} depuis le répertoire de travail des tests, {@code build/junit}).
 *
 * <ul>
 *   <li>{@code dessus_tranche0_24km.png} : vue de dessus de 24 km × 24 km de la tranche 0 centrée sur la Terre, projection de
 *   toute la hauteur, couleur selon l'altitude (glace en blanc), facteur de densité en fond à y = 0, Terre et sa marge, départ,
 *   arrivées de la montée (centre du dessus, avec des cercles de 1, 2 et 3 km, et coins du dessus) ;</li>
 *   <li>{@code cote_3tranches.png} : vue de côté (x × Y global) des tranches −1, 0 et +1, tranche de 4 km d'épaisseur en z
 *   autour de la Terre, bandes de frontière ;</li>
 *   <li>{@code gros_plan_4km.png} : vue de dessus de 4 km × 4 km sur la fenêtre la plus peuplée de la tranche 0, astéroïdes à
 *   l'échelle (boîte englobante), couleur selon la famille ;</li>
 *   <li>{@code dessus_graine_*.png} : la même vue de dessus pour d'autres graines ;</li>
 *   <li>{@code statistiques.txt} : histogramme des types et tailles de groupe, rayons, distance au plus proche voisin entre
 *   groupes d'une même tranche (médiane, quartiles, moyenne), astéroïdes à moins de 1, 2, 3 km des cinq arrivées de la montée et du
 *   départ, répartition du facteur de densité, pour plusieurs graines.</li>
 * </ul>
 * Rapide (quelques secondes) : les astéroïdes sont dessinés d'après leur boîte englobante, sans voxels.
 */
class AsteroidMapsTest {
	private static final int MIN_Y = SpaceSlices.BLOCK_MIN_Y;
	private static final int MAX_Y = SpaceSlices.BLOCK_MAX_Y;
	private static final long[] SEEDS = {8_675_309L, 20_261_015L, -7_777L, 42L, 123_456_789L};
	/** Arrivée de la montée au-dessus du centre du dessus de la Terre (ancre à l'origine) : 48 blocs au-dessus de la face. */
	static final double ARRIVAL_X = EarthLayout.CENTER_X;
	static final double ARRIVAL_Y = EarthLayout.CENTER_Y + EarthLayout.HALF_SIZE + EarthLayout.spaceArrivalGap;
	static final double ARRIVAL_Z = EarthLayout.CENTER_Z;
	/** Retrait (blocs) des arrivées de coin par rapport aux arêtes du dessus. */
	static final double CORNER_INSET = 24;
	/** Arrivées de la montée au-dessus du dessus de la Terre : centre, puis les quatre coins (nord-ouest, nord-est, sud-ouest, sud-est). */
	static final double[][] ARRIVALS = arrivals();
	static final String[] ARRIVAL_NAMES = {"centre", "coin nord-ouest", "coin nord-est", "coin sud-ouest", "coin sud-est"};

	private static double[][] arrivals() {
		double d = EarthLayout.HALF_SIZE - CORNER_INSET;
		return new double[][] {{ARRIVAL_X, ARRIVAL_Y, ARRIVAL_Z}, {ARRIVAL_X - d, ARRIVAL_Y, ARRIVAL_Z - d}, {ARRIVAL_X + d, ARRIVAL_Y, ARRIVAL_Z - d},
			{ARRIVAL_X - d, ARRIVAL_Y, ARRIVAL_Z + d}, {ARRIVAL_X + d, ARRIVAL_Y, ARRIVAL_Z + d}};
	}
	private static final double HALF_VIEW = 12_000;
	private static final Color BACKGROUND = new Color(5, 7, 13);

	@Test
	void writeMapsAndStatistics() throws IOException {
		System.setProperty("java.awt.headless", "true");
		Path dir = outputDir();
		Files.createDirectories(dir);
		StringBuilder report = new StringBuilder();
		report.append(String.format(Locale.ROOT, "Répartition des astéroïdes v2 : cellules de %d blocs, μ = %.3f groupe par cellule, f ∈ [%.2f ; %.2f],"
				+ " longueurs d'onde %.0f et %.0f blocs, R_max = %d, M_b = %d, marge Terre %.0f, marge départ %.0f%n%n", AsteroidField.CELL_SIZE,
			AsteroidField.GROUPS_PER_CELL, AsteroidField.DENSITY_MIN, AsteroidField.DENSITY_MAX, AsteroidField.DENSITY_WAVELENGTH,
			AsteroidField.DENSITY_DETAIL_WAVELENGTH, AsteroidField.MAX_GROUP_REACH, AsteroidField.SLICE_MARGIN, EarthLayout.ASTEROID_CLEARANCE,
			AsteroidField.START_CLEARANCE));
		for (long seed : SEEDS) {
			report.append(statistics(seed)).append('\n');
		}
		long seed = SEEDS[0];
		AsteroidField slice0 = new AsteroidField(seed, 0, MIN_Y, MAX_Y);
		List<Group> groups = AsteroidStats.groups(slice0, EarthLayout.CENTER_X - HALF_VIEW - 600, EarthLayout.CENTER_Z - HALF_VIEW - 600,
			EarthLayout.CENTER_X + HALF_VIEW + 600, EarthLayout.CENTER_Z + HALF_VIEW + 600);
		write(topView(slice0, groups, "Graine " + seed), dir.resolve("dessus_tranche0_24km.png"));
		write(sideView(seed), dir.resolve("cote_3tranches.png"));
		write(closeUp(slice0, groups), dir.resolve("gros_plan_4km.png"));
		for (int i = 1; i < 3; i++) {
			AsteroidField other = new AsteroidField(SEEDS[i], 0, MIN_Y, MAX_Y);
			List<Group> otherGroups = AsteroidStats.groups(other, EarthLayout.CENTER_X - HALF_VIEW - 600, EarthLayout.CENTER_Z - HALF_VIEW - 600,
				EarthLayout.CENTER_X + HALF_VIEW + 600, EarthLayout.CENTER_Z + HALF_VIEW + 600);
			write(topView(other, otherGroups, "Graine " + SEEDS[i]), dir.resolve("dessus_graine_" + SEEDS[i] + ".png"));
		}
		Files.writeString(dir.resolve("statistiques.txt"), report.toString(), StandardCharsets.UTF_8);
		System.out.print(report);
		System.out.println("[AsteroidMaps] cartes et statistiques dans " + dir.toAbsolutePath());
		assertTrue(Files.size(dir.resolve("dessus_tranche0_24km.png")) > 10_000, "carte de dessus écrite");
	}

	static Path outputDir() {
		String build = System.getProperty("spacecraft.buildDir");
		return build != null ? Path.of(build, "asteroid_maps") : Path.of("..", "asteroid_maps");
	}

	private static void write(BufferedImage image, Path file) {
		try {
			ImageIO.write(image, "png", file.toFile());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	// --- Statistiques -------------------------------------------------------------------------------------------------

	private static String statistics(long seed) {
		StringBuilder out = new StringBuilder();
		out.append("== Graine ").append(seed).append(" ==\n");
		// Groupes de quatre tranches sur 40 km × 40 km, loin de la Terre sauf la tranche 0.
		List<Group> all = new ArrayList<>();
		List<Double> nearest = new ArrayList<>();
		for (int slice : new int[] {0, -3, 2, 5}) {
			AsteroidField field = new AsteroidField(seed, slice, MIN_Y, MAX_Y);
			AsteroidStats.Sample sample = AsteroidStats.sample(field, -20_000, -20_000, 20_000, 20_000, 3_000);
			all.addAll(sample.inner());
			nearest.addAll(sample.nearest());
		}
		Map<GroupKind, Integer> kinds = new EnumMap<>(GroupKind.class);
		Map<Integer, Integer> sizes = new TreeMap<>();
		Map<String, Integer> radii = new TreeMap<>();
		int asteroids = 0;
		for (Group group : all) {
			kinds.merge(group.kind(), 1, Integer::sum);
			if (group.members().size() == group.drawn()) {
				sizes.merge(group.drawn(), 1, Integer::sum);
			}
			for (Asteroid asteroid : group.members()) {
				asteroids++;
				radii.merge(radiusBin(asteroid.radius()), 1, Integer::sum);
			}
		}
		out.append(String.format(Locale.ROOT, "%d groupes, %d astéroïdes (tranches 0, −3, +2, +5 ; 40 km × 40 km chacune)%n", all.size(), asteroids));
		out.append("Types : ");
		for (GroupKind kind : GroupKind.values()) {
			out.append(String.format(Locale.ROOT, "%s %.1f %%  ", kind, 100.0 * kinds.getOrDefault(kind, 0) / all.size()));
		}
		out.append("\nTaille des groupes complets (astéroïdes : groupes) : ").append(sizes).append('\n');
		out.append("Rayons des astéroïdes : ").append(radii).append('\n');
		double[] distances = nearest.stream().mapToDouble(Double::doubleValue).toArray();
		Arrays.sort(distances);
		out.append(String.format(Locale.ROOT, "Plus proche voisin entre groupes d'une même tranche (%d groupes) : Q1 %.0f, médiane %.0f, Q3 %.0f,"
				+ " moyenne %.0f, P10 %.0f, P90 %.0f blocs%n", distances.length, AsteroidStats.quantile(distances, 0.25),
			AsteroidStats.quantile(distances, 0.5), AsteroidStats.quantile(distances, 0.75), Arrays.stream(distances).average().orElse(0),
			AsteroidStats.quantile(distances, 0.1), AsteroidStats.quantile(distances, 0.9)));
		out.append(String.format(Locale.ROOT, "Voisins : %.0f %% à moins de 1 km, %.0f %% de 1 à 2,5 km, %.0f %% au-delà%n",
			100.0 * fraction(distances, 0, 1000), 100.0 * fraction(distances, 1000, 2500), 100.0 * fraction(distances, 2500, Double.MAX_VALUE)));

		AsteroidField slice0 = new AsteroidField(seed, 0, MIN_Y, MAX_Y);
		for (int i = 0; i < ARRIVALS.length; i++) {
			double[] a = ARRIVALS[i];
			out.append(String.format(Locale.ROOT, "Arrivée de la montée, %s (%.0f, %.0f, %.0f) : %s ; astéroïde le plus proche à %.0f blocs, groupe le plus"
					+ " proche à %.0f blocs%n", ARRIVAL_NAMES[i], a[0], a[1], a[2], AsteroidStats.countsWithin(slice0, a[0], a[1], a[2], new double[] {1000, 2000, 3000}),
				AsteroidStats.nearestAsteroid(slice0, a[0], a[1], a[2], 8000), AsteroidStats.nearestGroup(slice0, a[0], a[1], a[2], 8000)));
		}
		// Arrivées du dessus (grille de 128 blocs) d'où un astéroïde de rayon ≥ 8 est dans la distance de vue vanilla maximale :
		// cylindre de 32 chunks (464 blocs à l'horizontale, toute la hauteur).
		int arrivalsSeen = 0;
		int arrivalPoints = 0;
		for (double ax = EarthLayout.CENTER_X - EarthLayout.HALF_SIZE + 64; ax < EarthLayout.CENTER_X + EarthLayout.HALF_SIZE; ax += 128) {
			for (double az = EarthLayout.CENTER_Z - EarthLayout.HALF_SIZE + 64; az < EarthLayout.CENTER_Z + EarthLayout.HALF_SIZE; az += 128) {
				arrivalPoints++;
				boolean seen = false;
				for (Group group : slice0.groupsNear(ax, ARRIVAL_Y, az, 1700)) {
					for (Asteroid asteroid : group.members()) {
						seen |= asteroid.radius() >= 8 && Math.hypot(asteroid.centerX() - ax, asteroid.centerZ() - az) <= 464;
					}
				}
				arrivalsSeen += seen ? 1 : 0;
			}
		}
		out.append(String.format(Locale.ROOT, "Arrivées du dessus avec un astéroïde (rayon ≥ 8) dans la distance de vue vanilla (32 chunks) : %d sur %d (%.0f %%)%n",
			arrivalsSeen, arrivalPoints, 100.0 * arrivalsSeen / arrivalPoints));
		out.append(String.format(Locale.ROOT, "Départ (0,5 ; 1 100,5 ; 0,5) : %s ; plus proche (hors fixes) à %.0f blocs%n",
			AsteroidStats.countsWithin(slice0, AsteroidField.START_X, AsteroidField.START_Y, AsteroidField.START_Z, new double[] {1000, 2000, 3000}),
			AsteroidStats.nearestAsteroid(slice0, AsteroidField.START_X, AsteroidField.START_Y, AsteroidField.START_Z, 8000)));

		// Facteur de densité : points uniformes d'un grand volume ; distances aux groupes en tranche +2.
		SplittableRandom random = new SplittableRandom(seed);
		double[] factors = new double[20_000];
		for (int i = 0; i < factors.length; i++) {
			factors[i] = slice0.density(random.nextDouble(-50_000, 50_000), random.nextDouble(-30_000, 30_000), random.nextDouble(-50_000, 50_000));
		}
		Arrays.sort(factors);
		out.append(String.format(Locale.ROOT, "Facteur de densité : min %.2f, Q1 %.2f, médiane %.2f, Q3 %.2f, max %.2f, moyenne %.2f ; %.0f %% du volume"
				+ " à f ≤ 0,7, %.0f %% à f ≥ 1,4%n", factors[0], AsteroidStats.quantile(factors, 0.25), AsteroidStats.quantile(factors, 0.5),
			AsteroidStats.quantile(factors, 0.75), factors[factors.length - 1], Arrays.stream(factors).average().orElse(0),
			100.0 * fraction(factors, 0, 0.7), 100.0 * fraction(factors, 1.4, Double.MAX_VALUE)));
		double[] empty = AsteroidStats.emptyDistances(new AsteroidField(seed, 2, MIN_Y, MAX_Y), random, 400);
		out.append(String.format(Locale.ROOT, "Distance d'un point au hasard (tranche +2) au groupe le plus proche : médiane %.0f, P75 %.0f, P90 %.0f,"
				+ " max %.0f blocs ; %.0f %% des points à plus de 1,5 km de tout groupe (cœur d'un vide de 3 km ou plus)%n",
			AsteroidStats.quantile(empty, 0.5), AsteroidStats.quantile(empty, 0.75), AsteroidStats.quantile(empty, 0.9), empty[empty.length - 1],
			100.0 * fraction(empty, 1500, Double.MAX_VALUE)));
		out.append(String.format(Locale.ROOT, "Astéroïdes de groupes différents dont les boîtes englobantes se recoupent : %d paires%n",
			AsteroidStats.crossGroupOverlaps(all)));
		out.append(String.format(Locale.ROOT, "Densité de groupes (centre dans la hauteur permise) : %.3f par km³ en tranche +2 (60 km × 60 km)%n",
			AsteroidStats.farDensity(new AsteroidField(seed, 2, MIN_Y, MAX_Y), 20_000, 20_000, 60_000)));
		AsteroidStats.Paths paths = AsteroidStats.paths(seed, new int[] {-6, -3, 0, 2, 5}, 2000, 8000, 512, 60_000, new SplittableRandom(seed + 1));
		out.append(String.format(Locale.ROOT, "Trajets droits de 8 km (2 000, horizontaux, hauteur quelconque hors bandes de frontière) : groupes en vue à"
				+ " 32 chunks (cylindre de 512 blocs, toute la hauteur) : %s ; plus long tronçon sans rien en vue : P50 %.0f, P95 %.0f, max %.0f blocs%n",
			AsteroidStats.summary(paths.visible()), AsteroidStats.quantile(paths.visibleGaps(), 0.5), AsteroidStats.quantile(paths.visibleGaps(), 0.95),
			paths.visibleGaps()[paths.visibleGaps().length - 1]));
		out.append(String.format(Locale.ROOT, "  au sens strict (astéroïde à moins de 512 blocs du segment) : %s ; plus long tronçon sans : P50 %.0f, P95 %.0f blocs%n",
			AsteroidStats.summary(paths.groups()), AsteroidStats.quantile(paths.gaps(), 0.5), AsteroidStats.quantile(paths.gaps(), 0.95)));
		return out.toString();
	}

	private static String radiusBin(double radius) {
		int[] bounds = {5, 10, 20, 40, 70, 100};
		for (int bound : bounds) {
			if (radius < bound) {
				return String.format(Locale.ROOT, "<%03d", bound);
			}
		}
		return ">=100";
	}

	private static double fraction(double[] sorted, double from, double to) {
		int count = 0;
		for (double value : sorted) {
			count += value >= from && value < to ? 1 : 0;
		}
		return (double) count / sorted.length;
	}

	// --- Cartes -------------------------------------------------------------------------------------------------------

	/** Vue de dessus de 24 km × 24 km de la tranche, centrée sur la Terre ; 12 blocs par pixel. */
	private static BufferedImage topView(AsteroidField field, List<Group> groups, String title) {
		int size = 2000;
		double scale = 2 * HALF_VIEW / size;
		double x0 = EarthLayout.CENTER_X - HALF_VIEW;
		double z0 = EarthLayout.CENTER_Z - HALF_VIEW;
		BufferedImage image = new BufferedImage(size, size + 90, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = graphics(image);
		// Fond : facteur de densité à y = 0 (bleu nuit → bleu-violet).
		for (int py = 0; py < size; py += 4) {
			for (int px = 0; px < size; px += 4) {
				double f = field.density(x0 + (px + 2) * scale, 0, z0 + (py + 2) * scale);
				double t = (f - AsteroidField.DENSITY_MIN) / (AsteroidField.DENSITY_MAX - AsteroidField.DENSITY_MIN);
				g.setColor(new Color((int) (5 + 22 * t), (int) (7 + 18 * t), (int) (13 + 45 * t)));
				g.fillRect(px, py, 4, 4);
			}
		}
		// Grille de 1 km.
		g.setColor(new Color(255, 255, 255, 14));
		for (int km = -12; km <= 12; km++) {
			float p = (float) (km * 1000 / scale + size / 2.0);
			g.draw(new Line2D.Float(p, 0, p, size));
			g.draw(new Line2D.Float(0, p, size, p));
		}
		// Terre, et la projection de sa marge à hauteur de la Terre (carré arrondi).
		double earthMin = EarthLayout.CENTER_X - EarthLayout.HALF_SIZE;
		double margin = EarthLayout.ASTEROID_CLEARANCE;
		g.setColor(new Color(255, 120, 120, 70));
		g.setStroke(new BasicStroke(2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1f, new float[] {10f, 8f}, 0f));
		g.draw(new RoundRectangle2D.Double((earthMin - margin - x0) / scale, (EarthLayout.CENTER_Z - EarthLayout.HALF_SIZE - margin - z0) / scale,
			(2 * EarthLayout.HALF_SIZE + 2 * margin) / scale, (2 * EarthLayout.HALF_SIZE + 2 * margin) / scale, 2 * margin / scale, 2 * margin / scale));
		g.setStroke(new BasicStroke(1f));
		g.setColor(new Color(60, 110, 70));
		Rectangle2D earth = new Rectangle2D.Double((earthMin - x0) / scale, (EarthLayout.CENTER_Z - EarthLayout.HALF_SIZE - z0) / scale,
			2 * EarthLayout.HALF_SIZE / scale, 2 * EarthLayout.HALF_SIZE / scale);
		g.fill(earth);
		g.setColor(new Color(150, 210, 150));
		g.draw(earth);
		// Astéroïdes : du plus bas au plus haut (les hauts par-dessus), couleur selon l'altitude, glace en blanc.
		List<Asteroid> asteroids = new ArrayList<>();
		for (Group group : groups) {
			asteroids.addAll(group.members());
		}
		asteroids.sort((a, b) -> Double.compare(a.centerY(), b.centerY()));
		g.setClip(0, 0, size, size);
		for (Asteroid asteroid : asteroids) {
			double px = (asteroid.centerX() - x0) / scale;
			double py = (asteroid.centerZ() - z0) / scale;
			double rx = Math.max(1.6, (asteroid.maxX() - asteroid.minX() + 1) / 2.0 / scale);
			double rz = Math.max(1.6, (asteroid.maxZ() - asteroid.minZ() + 1) / 2.0 / scale);
			g.setColor(asteroid.kind() == AsteroidKind.ICE ? new Color(235, 250, 255) : altitudeColor(asteroid.centerY()));
			g.fill(new Ellipse2D.Double(px - rx, py - rz, 2 * rx, 2 * rz));
		}
		// Départ et arrivée de la montée, cercles de 1, 2 et 3 km autour de l'arrivée.
		marker(g, (AsteroidField.START_X - x0) / scale, (AsteroidField.START_Z - z0) / scale, new Color(255, 220, 60), "départ");
		double ax = (ARRIVAL_X - x0) / scale;
		double az = (ARRIVAL_Z - z0) / scale;
		g.setColor(new Color(255, 90, 90, 160));
		for (int km = 1; km <= 3; km++) {
			double r = km * 1000 / scale;
			g.draw(new Ellipse2D.Double(ax - r, az - r, 2 * r, 2 * r));
			g.drawString(km + " km", (float) (ax + r * 0.71 + 4), (float) (az - r * 0.71));
		}
		marker(g, ax, az, new Color(255, 90, 90), "arrivée de la montée");
		for (int i = 1; i < ARRIVALS.length; i++) {
			marker(g, (ARRIVALS[i][0] - x0) / scale, (ARRIVALS[i][2] - z0) / scale, new Color(255, 140, 140), "");
		}
		g.setClip(null);
		legend(g, size, title + " — tranche 0, vue de dessus 24 km × 24 km centrée sur la Terre (12 blocs/px), toute la hauteur ; fond : densité à y = 0 ;"
			+ " tirets : marge de la Terre (" + (int) EarthLayout.ASTEROID_CLEARANCE + ") ; croix : arrivées de la montée (centre et coins du dessus) ; "
			+ asteroids.size() + " astéroïdes, " + groups.size() + " groupes", scale);
		g.dispose();
		return image;
	}

	/** Astéroïde de la vue de côté et Y global de l'origine de sa tranche. */
	private record Placed(Asteroid asteroid, double base) {
	}

	/** Vue de côté (x × Y global) des tranches −1, 0 et +1 sur 24 km, z dans ±2 km autour du centre de la Terre ; 12 blocs par pixel. */
	private static BufferedImage sideView(long seed) {
		int width = 2000;
		double scale = 2 * HALF_VIEW / width;
		double x0 = EarthLayout.CENTER_X - HALF_VIEW;
		double yTop = SpaceSlices.PITCH * 1.5;
		int height = (int) Math.ceil(3 * SpaceSlices.PITCH / scale);
		BufferedImage image = new BufferedImage(width, height + 90, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = graphics(image);
		g.setColor(BACKGROUND);
		g.fillRect(0, 0, width, height);
		List<Placed> asteroids = new ArrayList<>();
		for (int slice = -1; slice <= 1; slice++) {
			AsteroidField field = new AsteroidField(seed, slice, MIN_Y, MAX_Y);
			double base = (double) SpaceSlices.PITCH * slice;
			// Bandes sans astéroïde de part et d'autre de chaque frontière (96 blocs sans bloc, plus M_b de chaque côté).
			double allowedLow = base + MIN_Y + AsteroidField.SLICE_MARGIN;
			double allowedHigh = base + MAX_Y + 1 - AsteroidField.SLICE_MARGIN;
			g.setColor(new Color(40, 20, 22));
			g.fill(new Rectangle2D.Double(0, (yTop - (base + SpaceSlices.HALF_PITCH)) / scale, width, (base + SpaceSlices.HALF_PITCH - allowedHigh) / scale));
			g.fill(new Rectangle2D.Double(0, (yTop - allowedLow) / scale, width, (allowedLow - (base - SpaceSlices.HALF_PITCH)) / scale));
			g.setColor(new Color(255, 80, 80, 130));
			float frontier = (float) ((yTop - (base + SpaceSlices.HALF_PITCH)) / scale);
			g.draw(new Line2D.Float(0, frontier, width, frontier));
			g.setColor(new Color(200, 200, 220));
			g.drawString("tranche " + (slice > 0 ? "+" : "") + slice, 8, (float) ((yTop - base) / scale));
			for (Group group : AsteroidStats.groups(field, x0 - 600, EarthLayout.CENTER_Z - 2600, x0 + 2 * HALF_VIEW + 600, EarthLayout.CENTER_Z + 2600)) {
				for (Asteroid asteroid : group.members()) {
					if (Math.abs(asteroid.centerZ() - EarthLayout.CENTER_Z) <= 2000) {
						asteroids.add(new Placed(asteroid, base));
					}
				}
			}
		}
		// Terre (tranche 0).
		g.setColor(new Color(60, 110, 70));
		g.fill(new Rectangle2D.Double((EarthLayout.CENTER_X - EarthLayout.HALF_SIZE - x0) / scale, (yTop - (EarthLayout.CENTER_Y + EarthLayout.HALF_SIZE)) / scale,
			2 * EarthLayout.HALF_SIZE / scale, 2 * EarthLayout.HALF_SIZE / scale));
		g.setClip(0, 0, width, height);
		for (Placed placed : asteroids) {
			Asteroid asteroid = placed.asteroid();
			double px = (asteroid.centerX() - x0) / scale;
			double py = (yTop - (asteroid.centerY() + placed.base())) / scale;
			double rx = Math.max(1.6, (asteroid.maxX() - asteroid.minX() + 1) / 2.0 / scale);
			double ry = Math.max(1.6, (asteroid.maxY() - asteroid.minY() + 1) / 2.0 / scale);
			g.setColor(asteroid.kind() == AsteroidKind.ICE ? new Color(235, 250, 255) : sizeColor(asteroid.radius()));
			g.fill(new Ellipse2D.Double(px - rx, py - ry, 2 * rx, 2 * ry));
		}
		marker(g, (ARRIVAL_X - x0) / scale, (yTop - ARRIVAL_Y) / scale, new Color(255, 90, 90), "arrivée");
		marker(g, (AsteroidField.START_X - x0) / scale, (yTop - AsteroidField.START_Y) / scale, new Color(255, 220, 60), "départ");
		g.setClip(null);
		legendSize(g, width, height, "Graine " + seed + " — vue de côté x × Y global, tranches −1, 0, +1, z à ±2 km du centre de la Terre (12 blocs/px) ;"
			+ " rouge sombre : bandes sans astéroïde autour de chaque frontière (M_b + 48 de chaque côté) ; " + asteroids.size() + " astéroïdes ; couleur : rayon",
			scale);
		g.dispose();
		return image;
	}

	/** Gros plan de 4 km × 4 km de la tranche 0 sur la fenêtre la plus peuplée (en groupes) ; 2 blocs par pixel. */
	private static BufferedImage closeUp(AsteroidField field, List<Group> groups) {
		int size = 2000;
		double span = 4000;
		double scale = span / size;
		// Fenêtre la plus peuplée parmi celles de la vue de dessus, au pas de 500 blocs.
		double bestX = 0;
		double bestZ = 0;
		int best = -1;
		for (double cx = EarthLayout.CENTER_X - HALF_VIEW + 2000; cx <= EarthLayout.CENTER_X + HALF_VIEW - 2000; cx += 500) {
			for (double cz = EarthLayout.CENTER_Z - HALF_VIEW + 2000; cz <= EarthLayout.CENTER_Z + HALF_VIEW - 2000; cz += 500) {
				int count = 0;
				for (Group group : groups) {
					count += Math.abs(group.centerX() - cx) < 1800 && Math.abs(group.centerZ() - cz) < 1800 ? 1 : 0;
				}
				if (count > best) {
					best = count;
					bestX = cx;
					bestZ = cz;
				}
			}
		}
		double x0 = bestX - span / 2;
		double z0 = bestZ - span / 2;
		BufferedImage image = new BufferedImage(size, size + 90, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = graphics(image);
		g.setColor(BACKGROUND);
		g.fillRect(0, 0, size, size);
		g.setColor(new Color(255, 255, 255, 18));
		for (int step = 0; step <= 8; step++) {
			float p = (float) (step * 500 / scale);
			g.draw(new Line2D.Float(p, 0, p, size));
			g.draw(new Line2D.Float(0, p, size, p));
		}
		List<Asteroid> asteroids = new ArrayList<>();
		for (Group group : groups) {
			asteroids.addAll(group.members());
		}
		asteroids.sort((a, b) -> Double.compare(a.centerY(), b.centerY()));
		g.setClip(0, 0, size, size);
		int shown = 0;
		for (Asteroid asteroid : asteroids) {
			double px = (asteroid.centerX() - x0) / scale;
			double py = (asteroid.centerZ() - z0) / scale;
			double rx = Math.max(1.5, (asteroid.maxX() - asteroid.minX() + 1) / 2.0 / scale);
			double rz = Math.max(1.5, (asteroid.maxZ() - asteroid.minZ() + 1) / 2.0 / scale);
			if (px + rx < 0 || py + rz < 0 || px - rx > size || py - rz > size) {
				continue;
			}
			shown++;
			Color base = familyColor(asteroid.kind());
			// Ombrage en disques concentriques : relief d'une sphère éclairée par le haut à gauche.
			for (int ring = 6; ring >= 1; ring--) {
				double k = ring / 6.0;
				double light = 0.45 + 0.55 * Math.sqrt(1 - k * k * 0.9);
				g.setColor(new Color((int) Math.min(255, base.getRed() * light), (int) Math.min(255, base.getGreen() * light),
					(int) Math.min(255, base.getBlue() * light)));
				double ox = (1 - k) * rx * -0.25;
				double oz = (1 - k) * rz * -0.25;
				g.fill(new Ellipse2D.Double(px - rx * k + ox, py - rz * k + oz, 2 * rx * k, 2 * rz * k));
			}
		}
		// Centres de groupes et étiquettes de type.
		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
		for (Group group : groups) {
			double px = (group.centerX() - x0) / scale;
			double py = (group.centerZ() - z0) / scale;
			if (px < 0 || py < 0 || px > size || py > size) {
				continue;
			}
			g.setColor(new Color(255, 255, 255, 150));
			g.drawString(String.format(Locale.ROOT, "%s ×%d  y %.0f", label(group.kind()), group.members().size(), group.centerY()),
				(float) px + 6, (float) py - 6);
		}
		g.setClip(null);
		legendFamilies(g, size, String.format(Locale.ROOT, "Gros plan 4 km × 4 km de la tranche 0 autour de (%.0f, %.0f) (2 blocs/px), toute la hauteur,"
			+ " astéroïdes à l'échelle (boîte englobante) ; %d astéroïdes ; étiquettes : type du groupe, astéroïdes, y local du centre ; quadrillage 500 m",
			bestX, bestZ, shown), scale);
		g.dispose();
		return image;
	}

	private static String label(GroupKind kind) {
		return switch (kind) {
			case SINGLE -> "seul";
			case CLUSTER -> "amas";
			case FIELD -> "champ";
			case GIANT -> "géant";
		};
	}

	private static Graphics2D graphics(BufferedImage image) {
		Graphics2D g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setColor(new Color(16, 18, 26));
		g.fillRect(0, 0, image.getWidth(), image.getHeight());
		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
		return g;
	}

	private static void marker(Graphics2D g, double x, double y, Color color, String text) {
		g.setColor(color);
		g.setStroke(new BasicStroke(2f));
		g.draw(new Line2D.Double(x - 9, y, x + 9, y));
		g.draw(new Line2D.Double(x, y - 9, x, y + 9));
		g.setStroke(new BasicStroke(1f));
		g.drawString(text, (float) x + 11, (float) y + 16);
	}

	/** Légende sous la carte : titre, barre d'échelle de 1 km, dégradé des altitudes (y local −1 728 à 1 727). */
	private static void legend(Graphics2D g, int width, String title, double scale) {
		int top = width;
		g.setColor(new Color(220, 220, 230));
		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
		drawWrapped(g, title, 12, top + 22, width - 24);
		float bar = (float) (1000 / scale);
		g.setStroke(new BasicStroke(3f));
		g.draw(new Line2D.Float(12, top + 70, 12 + bar, top + 70));
		g.setStroke(new BasicStroke(1f));
		g.drawString("1 km", 18 + bar, top + 75);
		int x = width - 520;
		g.drawString("altitude (y local)", x - 130, top + 75);
		for (int i = 0; i < 400; i++) {
			double y = -1728 + 3455 * i / 399.0;
			g.setColor(altitudeColor(y));
			g.fillRect(x + i, top + 62, 1, 14);
		}
		g.setColor(new Color(220, 220, 230));
		g.drawString("−1 728", x, top + 89);
		g.drawString("+1 727", x + 360, top + 89);
		g.setColor(new Color(235, 250, 255));
		g.fillOval(x + 420, top + 63, 12, 12);
		g.drawString("glace", x + 438, top + 75);
	}

	/** Légende du gros plan : titre, barre d'échelle de 1 km, couleurs des familles. */
	private static void legendFamilies(Graphics2D g, int width, String title, double scale) {
		int top = width;
		g.setColor(new Color(220, 220, 230));
		drawWrapped(g, title, 12, top + 22, width - 24);
		float bar = (float) (1000 / scale);
		g.setStroke(new BasicStroke(3f));
		g.draw(new Line2D.Float(12, top + 70, 12 + bar, top + 70));
		g.setStroke(new BasicStroke(1f));
		g.drawString("1 km", 18 + bar, top + 75);
		int x = width - 700;
		AsteroidKind[] kinds = AsteroidKind.values();
		String[] names = {"pierre", "dense", "métallique", "silicaté", "glace"};
		for (int i = 0; i < kinds.length; i++) {
			g.setColor(familyColor(kinds[i]));
			g.fillOval(x + i * 135, top + 62, 14, 14);
			g.setColor(new Color(220, 220, 230));
			g.drawString(names[i], x + i * 135 + 20, top + 75);
		}
	}

	private static void legendSize(Graphics2D g, int width, int height, String title, double scale) {
		g.setColor(new Color(220, 220, 230));
		drawWrapped(g, title, 12, height + 22, width - 24);
		float bar = (float) (1000 / scale);
		g.setStroke(new BasicStroke(3f));
		g.draw(new Line2D.Float(12, height + 70, 12 + bar, height + 70));
		g.setStroke(new BasicStroke(1f));
		g.drawString("1 km", 18 + bar, height + 75);
		int x = width - 640;
		double[] radii = {5, 15, 30, 50, 80, 130};
		for (int i = 0; i < radii.length; i++) {
			g.setColor(sizeColor(radii[i]));
			g.fillOval(x + i * 100, height + 62, 14, 14);
			g.setColor(new Color(220, 220, 230));
			g.drawString("r " + (int) radii[i], x + i * 100 + 18, height + 75);
		}
	}

	private static void drawWrapped(Graphics2D g, String text, int x, int y, int width) {
		StringBuilder line = new StringBuilder();
		int lineY = y;
		for (String word : text.split(" ")) {
			String candidate = line.isEmpty() ? word : line + " " + word;
			if (g.getFontMetrics().stringWidth(candidate) > width && !line.isEmpty()) {
				g.drawString(line.toString(), x, lineY);
				lineY += 19;
				line = new StringBuilder(word);
			} else {
				line = new StringBuilder(candidate);
			}
		}
		g.drawString(line.toString(), x, lineY);
	}

	/** Dégradé des altitudes : violet (bas) → bleu → vert → jaune (haut). */
	static Color altitudeColor(double localY) {
		double t = Math.clamp((localY + 1728) / 3455.0, 0.0, 1.0);
		float[][] stops = {{0.36f, 0.16f, 0.55f}, {0.20f, 0.42f, 0.95f}, {0.15f, 0.80f, 0.60f}, {0.98f, 0.88f, 0.25f}};
		double position = t * (stops.length - 1);
		int index = Math.min(stops.length - 2, (int) position);
		double f = position - index;
		return new Color((float) (stops[index][0] + (stops[index + 1][0] - stops[index][0]) * f),
			(float) (stops[index][1] + (stops[index + 1][1] - stops[index][1]) * f), (float) (stops[index][2] + (stops[index + 1][2] - stops[index][2]) * f));
	}

	/** Couleur selon le rayon : petits gris-bleu, moyens orange, gros rouges. */
	private static Color sizeColor(double radius) {
		double t = Math.clamp(Math.log(radius / 4.0) / Math.log(150 / 4.0), 0.0, 1.0);
		return new Color((float) (0.45 + 0.55 * t), (float) (0.6 - 0.35 * t * t), (float) (0.8 - 0.65 * t));
	}

	private static Color familyColor(AsteroidKind kind) {
		return switch (kind) {
			case STONE -> new Color(170, 170, 175);
			case DENSE -> new Color(130, 110, 95);
			case METALLIC -> new Color(95, 95, 110);
			case SILICATE -> new Color(200, 170, 120);
			case ICE -> new Color(225, 245, 255);
		};
	}
}
