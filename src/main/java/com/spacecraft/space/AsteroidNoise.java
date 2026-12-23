package com.spacecraft.space;

/**
 * Bruit de gradient 3D (Perlin) et hachage entier, entièrement dérivés d'une graine : aucune table de
 * permutation, aucun état. Toutes les méthodes sont pures, donc sûres depuis n'importe quel thread
 * (les LOD de Distant Horizons sont générés hors du thread serveur).
 */
public final class AsteroidNoise {
	/** Les 12 directions d'arêtes du cube de Perlin, plus 4 doublons pour indexer sur 4 bits. */
	private static final int[] GRADIENTS = {
		1, 1, 0, -1, 1, 0, 1, -1, 0, -1, -1, 0,
		1, 0, 1, -1, 0, 1, 1, 0, -1, -1, 0, -1,
		0, 1, 1, 0, -1, 1, 0, 1, -1, 0, -1, -1,
		1, 1, 0, -1, 1, 0, 0, -1, 1, 0, -1, -1
	};

	private AsteroidNoise() {
	}

	/** Hachage 64 bits d'un point entier (mélange de splitmix64). */
	public static long hash(long seed, int x, int y, int z) {
		return mix(seed + x * 0x9E3779B97F4A7C15L + y * 0xC2B2AE3D27D4EB4FL + z * 0x165667B19E3779F9L);
	}

	/** Finaliseur de splitmix64 : chaque bit de sortie dépend de tous les bits d'entrée. */
	public static long mix(long value) {
		long z = value;
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	/** Réel uniforme dans [0, 1) tiré des 53 bits de poids fort d'un hachage. */
	public static double unit(long hash) {
		return (hash >>> 11) * 0x1.0p-53;
	}

	/** Bruit de gradient lisse, à peu près dans [-1, 1] (en pratique rarement au-delà de ±0,9). */
	public static double gradient(long seed, double x, double y, double z) {
		int x0 = floor(x);
		int y0 = floor(y);
		int z0 = floor(z);
		double fx = x - x0;
		double fy = y - y0;
		double fz = z - z0;
		double u = fade(fx);
		double v = fade(fy);
		double w = fade(fz);

		double n000 = corner(seed, x0, y0, z0, fx, fy, fz);
		double n100 = corner(seed, x0 + 1, y0, z0, fx - 1, fy, fz);
		double n010 = corner(seed, x0, y0 + 1, z0, fx, fy - 1, fz);
		double n110 = corner(seed, x0 + 1, y0 + 1, z0, fx - 1, fy - 1, fz);
		double n001 = corner(seed, x0, y0, z0 + 1, fx, fy, fz - 1);
		double n101 = corner(seed, x0 + 1, y0, z0 + 1, fx - 1, fy, fz - 1);
		double n011 = corner(seed, x0, y0 + 1, z0 + 1, fx, fy - 1, fz - 1);
		double n111 = corner(seed, x0 + 1, y0 + 1, z0 + 1, fx - 1, fy - 1, fz - 1);

		double nx00 = lerp(u, n000, n100);
		double nx10 = lerp(u, n010, n110);
		double nx01 = lerp(u, n001, n101);
		double nx11 = lerp(u, n011, n111);
		return lerp(w, lerp(v, nx00, nx10), lerp(v, nx01, nx11));
	}

	private static double corner(long seed, int x, int y, int z, double dx, double dy, double dz) {
		int index = (int) (hash(seed, x, y, z) >>> 60) * 3;
		return GRADIENTS[index] * dx + GRADIENTS[index + 1] * dy + GRADIENTS[index + 2] * dz;
	}

	private static int floor(double value) {
		int truncated = (int) value;
		return value < truncated ? truncated - 1 : truncated;
	}

	/** Courbe 6t⁵ − 15t⁴ + 10t³ : dérivées première et seconde nulles aux nœuds (pas de facettes). */
	private static double fade(double t) {
		return t * t * t * (t * (t * 6 - 15) + 10);
	}

	private static double lerp(double t, double a, double b) {
		return a + t * (b - a);
	}
}
