package com.spacecraft.client.render.space;

import com.spacecraft.space.earth.EarthMapping;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Mesures et compteurs du ciel de l'espace (P6C_DESIGN §H), thread de rendu : lus par les tests client et la mise au point.
 * Coût CPU de chaque dessin depuis la dernière remise à zéro (moyenne, médiane et 95ᵉ centile sur les {@value #SAMPLES}
 * dernières images, maximum), nombre d'images dessinées, faces de la Terre, des nuages et de l'atmosphère tournées vers l'œil à
 * la dernière image (comptées sur le CPU ; chaque objet est dessiné en entier et le pipeline élimine les autres), Soleil dessiné,
 * dernier imposteur (décalage, demi-arête, rapport, faces visibles) et texture affichée (carte ou repli), durées de peinture (fil
 * de fond) et d'envoi au GPU de l'atlas de la carte et de la texture du Soleil.
 */
public final class SpaceSkyStats {
	/** Images gardées pour la médiane et le centile. */
	private static final int SAMPLES = 1024;

	private static long frames;
	private static long totalNanos;
	private static long maxNanos;
	private static final long[] SAMPLE_NANOS = new long[SAMPLES];
	private static int earthFaces;
	private static boolean sunShown;
	private static int cloudFaces;
	private static int atmosphereFaces;
	private static boolean showsMap;
	private static int lastSlice;
	private static EarthMapping.@Nullable Imposter imposter;
	private static volatile long mapBuildNanos = -1L;
	private static long mapUploadNanos = -1L;
	private static volatile long sunBuildNanos = -1L;
	private static long sunUploadNanos = -1L;

	private SpaceSkyStats() {
	}

	/**
	 * Instantané pour les tests.
	 *
	 * @param medianMillis    médiane du coût par image (robuste aux à-coups d'une machine chargée)
	 * @param p95Millis       95ᵉ centile du coût par image
	 * @param earthFaces      faces de la Terre (imposteur) tournées vers l'œil ; 0 sans imposteur
	 * @param sunShown        le Soleil dessiné est affiché (sa texture est prête ; sinon, le cube uni)
	 * @param cloudFaces      faces de la coque des nuages tournées vers l'œil ; 0 si l'œil est dedans ou si elle est effacée
	 * @param atmosphereFaces faces tournées vers l'œil, en tout, des trois couches d'atmosphère ; 0 si l'œil est dans toutes ou si
	 *                        elles sont effacées
	 */
	public record Snapshot(long frames, double averageMillis, double medianMillis, double p95Millis, double maxMillis, int earthFaces,
		boolean sunShown, int cloudFaces, int atmosphereFaces, boolean showsMap, int slice, EarthMapping.@Nullable Imposter imposter,
		double mapBuildMillis, double mapUploadMillis, double sunBuildMillis, double sunUploadMillis) {
	}

	public static void reset() {
		frames = 0;
		totalNanos = 0;
		maxNanos = 0;
	}

	static void frame(long nanos, int slice, EarthMapping.@Nullable Imposter shown, int earth, boolean sun, int clouds, int atmosphere,
		boolean map) {
		SAMPLE_NANOS[(int) (frames % SAMPLES)] = nanos;
		frames++;
		totalNanos += nanos;
		maxNanos = Math.max(maxNanos, nanos);
		lastSlice = slice;
		imposter = shown;
		earthFaces = earth;
		sunShown = sun;
		cloudFaces = clouds;
		atmosphereFaces = atmosphere;
		showsMap = map;
	}

	/** Peinture de l'atlas de la carte (fil de fond). */
	static void mapBuilt(long nanos) {
		mapBuildNanos = nanos;
	}

	/** Envoi de l'atlas au GPU (thread de rendu). */
	static void mapUploaded(long nanos) {
		mapUploadNanos = nanos;
	}

	/** Dessin de la texture du Soleil, tous niveaux compris (fil de fond). */
	static void sunBuilt(long nanos) {
		sunBuildNanos = nanos;
	}

	/** Envoi de la texture du Soleil au GPU (thread de rendu). */
	static void sunUploaded(long nanos) {
		sunUploadNanos = nanos;
	}

	public static Snapshot snapshot() {
		int count = (int) Math.min(frames, SAMPLES);
		long[] sorted = Arrays.copyOf(SAMPLE_NANOS, count);
		Arrays.sort(sorted);
		double median = count == 0 ? 0.0 : sorted[count / 2] / 1.0e6;
		double p95 = count == 0 ? 0.0 : sorted[Math.min(count - 1, (int) Math.ceil(count * 0.95) - 1)] / 1.0e6;
		return new Snapshot(frames, frames == 0 ? 0.0 : totalNanos / 1.0e6 / frames, median, p95, maxNanos / 1.0e6, earthFaces, sunShown,
			cloudFaces, atmosphereFaces, showsMap, lastSlice, imposter, mapBuildNanos / 1.0e6, mapUploadNanos / 1.0e6, sunBuildNanos / 1.0e6,
			sunUploadNanos / 1.0e6);
	}
}
