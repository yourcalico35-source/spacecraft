package com.spacecraft.space.sky;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.ClassReferences;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Générateur de la Voie lactée (P6C_DESIGN, « Voie lactée (2026-10-15) ») : pureté, déterminisme (indépendant du nombre de
 * fils), raccord des faces du cubemap, temps de génération borné, statistiques du catalogue d'étoiles, dynamique contenue,
 * orientation (plan galactique incliné de 60°).
 */
class GalaxySkyTest {
	private static final GalaxyModel MODEL = new GalaxyModel(GalaxyPalette.CLASSIQUE);

	@Test
	void generatorIsPureJava() {
		Set<String> found = ClassReferences.minecraftClasses(GalaxyModel.class, GalaxyCubemap.class, GalaxyStars.class, GalaxyNoise.class,
			GalaxyPalette.class);
		assertTrue(found.isEmpty(), "le générateur ne doit citer aucune classe Minecraft : " + found);
	}

	@Test
	void cubemapIsDeterministicWhateverTheThreads() {
		GalaxyCubemap one = GalaxyCubemap.generate(MODEL, 96, 1, () -> false);
		GalaxyCubemap four = GalaxyCubemap.generate(new GalaxyModel(GalaxyPalette.CLASSIQUE), 96, 4, () -> false);
		assertArrayEquals(one.pixels(), four.pixels(), "même graine, même fond, quel que soit le nombre de fils");
		GalaxyCubemap other = GalaxyCubemap.generate(new GalaxyModel(GalaxyPalette.BRAISE), 96, 2, () -> false);
		int differing = 0;
		for (int i = 0; i < one.pixels().length; i++) {
			differing += one.pixels()[i] != other.pixels()[i] ? 1 : 0;
		}
		assertTrue(differing > one.pixels().length / 10, "une autre palette change les couleurs : " + differing);
	}

	@Test
	void generationCanBeCancelled() {
		AtomicInteger polls = new AtomicInteger();
		assertNull(GalaxyCubemap.generate(MODEL, 128, 2, () -> polls.incrementAndGet() > 3), "génération abandonnée : pas de résultat");
	}

	@Test
	void starsAreDeterministic() {
		GalaxyStars a = GalaxyStars.generate(MODEL, 2000);
		GalaxyStars b = GalaxyStars.generate(new GalaxyModel(GalaxyPalette.NEBULEUSE), 2000);
		for (int i = 0; i < a.count(); i++) {
			assertEquals(a.x(i), b.x(i));
			assertEquals(a.y(i), b.y(i));
			assertEquals(a.z(i), b.z(i));
			assertEquals(a.magnitude(i), b.magnitude(i));
			assertEquals(a.rgb(i), b.rgb(i));
		}
	}

	/**
	 * Raccord des faces : sur chacune des 12 arêtes, la couleur lue à l'arête dans la case de chaque face (bordure comprise, comme
	 * le GPU) est la même, à la variation locale près (écart moyen au plus 1,5 fois celui de deux points distants d'un texel à
	 * l'intérieur d'une face, plus 1,5 niveau de tramage).
	 */
	@Test
	void cubemapFacesJoinWithoutSeam() {
		int resolution = 256;
		GalaxyCubemap cubemap = GalaxyCubemap.generate(MODEL, resolution, Math.max(1, Runtime.getRuntime().availableProcessors() - 1), () -> false);
		double edgeSum = 0.0;
		double insideSum = 0.0;
		int edgeMax = 0;
		int samples = 0;
		for (int faceA = 0; faceA < GalaxyCubemap.FACES; faceA++) {
			for (int faceB = faceA + 1; faceB < GalaxyCubemap.FACES; faceB++) {
				int[] na = GalaxyCubemap.normal(faceA);
				int[] nb = GalaxyCubemap.normal(faceB);
				if (na[0] * nb[0] + na[1] * nb[1] + na[2] * nb[2] != 0) {
					continue;
				}
				// Arête entre A et B : points na + nb + s·e, e = na × nb, s dans (−0,95 ; 0,95).
				int[] e = {na[1] * nb[2] - na[2] * nb[1], na[2] * nb[0] - na[0] * nb[2], na[0] * nb[1] - na[1] * nb[0]};
				for (int k = 0; k < 400; k++) {
					double s = -0.95 + 1.9 * (k + 0.5) / 400.0;
					double[] d = GalaxyModel.normalize(new double[] {na[0] + nb[0] + s * e[0], na[1] + nb[1] + s * e[1], na[2] + nb[2] + s * e[2]});
					int ca = cubemap.sample(faceA, d[0], d[1], d[2]);
					int cb = cubemap.sample(faceB, d[0], d[1], d[2]);
					int diff = maxChannelDiff(ca, cb);
					edgeSum += diff;
					edgeMax = Math.max(edgeMax, diff);
					// Référence : deux points d'une même face à un texel l'un de l'autre, près de l'arête, le long de l'arête.
					double step = 2.0 / resolution;
					double[] inside = GalaxyModel.normalize(new double[] {d[0] - 0.02 * nb[0], d[1] - 0.02 * nb[1], d[2] - 0.02 * nb[2]});
					double[] next = GalaxyModel.normalize(new double[] {inside[0] + step * e[0], inside[1] + step * e[1], inside[2] + step * e[2]});
					insideSum += maxChannelDiff(cubemap.sample(faceA, inside[0], inside[1], inside[2]), cubemap.sample(faceA, next[0], next[1], next[2]));
					samples++;
				}
			}
		}
		double edgeMean = edgeSum / samples;
		double insideMean = insideSum / samples;
		System.out.printf(Locale.ROOT, "[GalaxySkyTest] raccord des faces (%d points sur 12 arêtes) : écart moyen %.2f (max %d), variation d'un texel"
			+ " dans une face %.2f%n", samples, edgeMean, edgeMax, insideMean);
		assertEquals(12 * 400, samples);
		assertTrue(edgeMean <= 1.5 * insideMean + 1.5, String.format(Locale.ROOT, "couture : écart moyen %.2f contre %.2f", edgeMean, insideMean));
		assertTrue(edgeMax <= 64, "couture : écart maximal " + edgeMax);
	}

	/** Temps de génération du fond en pleine résolution, borné (ici sur les cœurs disponibles, 8 au plus). */
	@Test
	void fullResolutionGenerationTimeIsBounded() {
		int threads = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 1, 8);
		GalaxyCubemap.generate(MODEL, 64, threads, () -> false);
		long start = System.nanoTime();
		GalaxyCubemap cubemap = GalaxyCubemap.generate(MODEL, GalaxyCubemap.DEFAULT_RESOLUTION, threads, () -> false);
		double seconds = (System.nanoTime() - start) / 1.0e9;
		long startStars = System.nanoTime();
		GalaxyStars stars = GalaxyStars.generate(MODEL, GalaxyStars.DEFAULT_COUNT);
		double starsMillis = (System.nanoTime() - startStars) / 1.0e6;
		System.out.printf(Locale.ROOT, "[GalaxySkyTest] fond %d² par face (%d × %d) en %.2f s sur %d fils ; %d étoiles en %.0f ms%n", cubemap.resolution(),
			cubemap.width(), cubemap.height(), seconds, threads, stars.count(), starsMillis);
		assertEquals(3 * (GalaxyCubemap.DEFAULT_RESOLUTION + 2 * GalaxyCubemap.BORDER), cubemap.width());
		assertTrue(seconds < 60.0, "génération trop lente : " + seconds + " s");
		assertTrue(starsMillis < 2000.0, "catalogue trop lent : " + starsMillis + " ms");
	}

	/**
	 * Catalogue : loi de magnitudes (beaucoup de faibles, peu de brillantes, comme le ciel à l'œil nu), densité plus forte dans
	 * la bande pour les faibles, brillantes presque isotropes, couleurs variées, halos rares.
	 */
	@Test
	void starStatistics() {
		GalaxyStars stars = GalaxyStars.generate(MODEL, GalaxyStars.DEFAULT_COUNT);
		int brighterThan1 = 0;
		int brighterThan3 = 0;
		int fainterThan5 = 0;
		int faintInBand = 0;
		int faintHigh = 0;
		int brightInBand = 0;
		int brightHigh = 0;
		int blue = 0;
		int red = 0;
		for (int i = 0; i < stars.count(); i++) {
			double m = stars.magnitude(i);
			assertTrue(m >= GalaxyStars.BRIGHTEST && m <= GalaxyStars.FAINTEST, "magnitude hors bornes : " + m);
			assertEquals(1.0, stars.x(i) * stars.x(i) + stars.y(i) * stars.y(i) + stars.z(i) * stars.z(i), 1.0e-5);
			brighterThan1 += m < 1.0 ? 1 : 0;
			brighterThan3 += m < 3.0 ? 1 : 0;
			fainterThan5 += m > 5.0 ? 1 : 0;
			double b = Math.toDegrees(Math.asin(GalaxyModel.worldToGalactic(stars.x(i), stars.y(i), stars.z(i))[1]));
			boolean inBand = Math.abs(b) < 10.0;
			boolean high = Math.abs(b) > 30.0;
			if (m > 4.0) {
				faintInBand += inBand ? 1 : 0;
				faintHigh += high ? 1 : 0;
			} else if (m < 2.0) {
				brightInBand += inBand ? 1 : 0;
				brightHigh += high ? 1 : 0;
			}
			int rgb = stars.rgb(i);
			int r = (rgb >> 16) & 0xFF;
			int bl = rgb & 0xFF;
			blue += bl > r + 8 ? 1 : 0;
			red += r > bl + 40 ? 1 : 0;
		}
		// Angles solides : |b| < 10° → 4π·sin 10° ; |b| > 30° → 4π·(1 − sin 30°).
		double bandArea = Math.sin(Math.toRadians(10.0));
		double highArea = 1.0 - Math.sin(Math.toRadians(30.0));
		double faintContrast = (faintInBand / bandArea) / Math.max(1.0, faintHigh / highArea);
		double brightContrast = (brightInBand / bandArea) / Math.max(1.0, brightHigh / highArea);
		System.out.printf(Locale.ROOT, "[GalaxySkyTest] étoiles : %d ; m < 1 : %d ; m < 3 : %d ; m > 5 : %d ; halos : %d ; densité bande/hors bande :"
			+ " faibles ×%.1f, brillantes ×%.1f ; bleutées %d, orangées %d%n", stars.count(), brighterThan1, brighterThan3, fainterThan5, stars.haloCount(),
			faintContrast, brightContrast, blue, red);
		assertEquals(GalaxyStars.DEFAULT_COUNT, stars.count());
		assertTrue(brighterThan1 >= 10 && brighterThan1 <= 60, "étoiles plus brillantes que 1 : " + brighterThan1);
		assertTrue(brighterThan3 >= 120 && brighterThan3 <= 400, "étoiles plus brillantes que 3 : " + brighterThan3);
		assertTrue(fainterThan5 > stars.count() / 2, "les faibles dominent : " + fainterThan5);
		assertTrue(faintContrast > 3.0, "les faibles se serrent dans la bande : ×" + faintContrast);
		assertTrue(brightContrast < faintContrast && brightContrast < 2.5, "les brillantes sont presque isotropes : ×" + brightContrast);
		assertTrue(blue > stars.count() / 10 && red > stars.count() / 10, "couleurs variées : " + blue + " bleutées, " + red + " orangées");
		assertTrue(stars.haloCount() > 10 && stars.haloCount() < 150, "halos : " + stars.haloCount());
		assertTrue(GalaxyStars.intensity(GalaxyStars.FAINTEST) > 0.15 && GalaxyStars.intensity(0.0) == 1.0, "intensités");
		assertTrue(GalaxyStars.halfSize(GalaxyStars.BRIGHTEST) > 2.0 * GalaxyStars.halfSize(GalaxyStars.FAINTEST), "les brillantes grossissent");
	}

	/**
	 * Dynamique contenue : fond hors de la bande presque noir mais pas uni, bande nettement plus claire, cœur lumineux sans
	 * blanc brûlé (la Voie lactée n'écrase ni la Terre ni le Soleil).
	 */
	@Test
	void dynamicRangeIsContained() {
		GalaxyModel.Sample sample = new GalaxyModel.Sample();
		double highSum = 0.0;
		double highMin = 255.0;
		double highMax = 0.0;
		int highCount = 0;
		double bandSum = 0.0;
		int bandCount = 0;
		double peak = 0.0;
		for (int i = 0; i < 40_000; i++) {
			double l = -180.0 + 360.0 * ((i * 0.6180339887) % 1.0);
			double b = Math.toDegrees(Math.asin(-1.0 + 2.0 * ((i * 0.7548776662 + 0.5) % 1.0)));
			double[] d = GalaxyModel.galacticToWorld(l, b);
			double lum = luminance(MODEL.color(d[0], d[1], d[2], 0.0, sample));
			if (Math.abs(b) > 40.0) {
				highSum += lum;
				highMin = Math.min(highMin, lum);
				highMax = Math.max(highMax, lum);
				highCount++;
			} else if (Math.abs(b) < 6.0 && Math.abs(l) < 40.0) {
				bandSum += lum;
				bandCount++;
			}
			peak = Math.max(peak, lum);
		}
		for (double l = -6.0; l <= 6.0; l += 0.25) {
			for (double b = -6.0; b <= 6.0; b += 0.25) {
				double[] d = GalaxyModel.galacticToWorld(l, b);
				peak = Math.max(peak, luminance(MODEL.color(d[0], d[1], d[2], 0.0, sample)));
			}
		}
		double high = highSum / highCount;
		double band = bandSum / bandCount;
		System.out.printf(Locale.ROOT, "[GalaxySkyTest] luminance affichée : hors bande (|b| > 40°) moyenne %.1f (%.0f à %.0f), bande intérieure %.1f,"
			+ " pic %.0f%n", high, highMin, highMax, band, peak);
		assertTrue(high > 1.0 && high < 10.0, "fond presque noir, pas nul : " + high);
		assertTrue(highMax - highMin >= 2.0, "fond pas uni : " + highMin + " à " + highMax);
		assertTrue(band > 6.0 * high && band > 40.0, "bande nettement plus claire : " + band);
		assertTrue(peak < 250.0, "cœur sans blanc brûlé : " + peak);
	}

	/** Orientation : centre à l'azimut 290°, 35° au-dessus de l'horizon ; plan incliné de 60° ; repère orthonormé direct. */
	@Test
	void galacticFrameIsTilted() {
		double[] center = GalaxyModel.center();
		double[] north = GalaxyModel.north();
		assertEquals(Math.sin(Math.toRadians(GalaxyModel.CORE_ELEVATION_DEG)), center[1], 1.0e-12);
		assertEquals(Math.cos(Math.toRadians(GalaxyModel.PLANE_TILT_DEG)), north[1], 1.0e-12, "pôle à 60° du zénith");
		assertEquals(0.0, GalaxyModel.dot(center, north), 1.0e-12);
		double[] l90 = GalaxyModel.galacticToWorld(90.0, 0.0);
		assertArrayEquals(GalaxyModel.cross(north, center), l90, 1.0e-12);
		double[] back = GalaxyModel.worldToGalactic(center[0], center[1], center[2]);
		assertArrayEquals(new double[] {1.0, 0.0, 0.0}, back, 1.0e-12);
	}

	@Test
	void palettesByName() {
		assertSame(GalaxyPalette.BRAISE, GalaxyPalette.byId("Braise", GalaxyPalette.CLASSIQUE));
		assertSame(GalaxyPalette.NEBULEUSE, GalaxyPalette.byId(" nebuleuse ", GalaxyPalette.CLASSIQUE));
		assertSame(GalaxyPalette.CLASSIQUE, GalaxyPalette.byId(null, GalaxyPalette.CLASSIQUE));
		assertSame(GalaxyPalette.CLASSIQUE, GalaxyPalette.byId("inconnue", GalaxyPalette.CLASSIQUE));
	}

	private static int maxChannelDiff(int a, int b) {
		return Math.max(Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)), Math.max(Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)),
			Math.abs((a & 0xFF) - (b & 0xFF))));
	}

	private static double luminance(int argb) {
		return 0.2126 * ((argb >> 16) & 0xFF) + 0.7152 * ((argb >> 8) & 0xFF) + 0.0722 * (argb & 0xFF);
	}
}
