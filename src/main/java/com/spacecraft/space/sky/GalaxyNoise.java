package com.spacecraft.space.sky;

import java.util.SplittableRandom;

/**
 * Bruit simplexe 3D (Gustavson) à table de permutation tirée d'une graine, et ses sommes fractales (fBm, bruit « ridgé »).
 * Évalué sur des directions 3D (points de la sphère unité agrandis) : aucune couture entre les faces d'un cubemap. Sans état
 * après construction : sûr depuis plusieurs fils.
 */
final class GalaxyNoise {
	/** Les 12 directions d'arêtes du cube. */
	private static final int[] GRADIENTS = {1, 1, 0, -1, 1, 0, 1, -1, 0, -1, -1, 0, 1, 0, 1, -1, 0, 1, 1, 0, -1, -1, 0, -1, 0, 1, 1, 0, -1, 1, 0, 1,
		-1, 0, -1, -1};
	private static final double F3 = 1.0 / 3.0;
	private static final double G3 = 1.0 / 6.0;

	private final int[] perm = new int[512];
	private final int[] gradientIndex = new int[512];

	GalaxyNoise(long seed) {
		int[] p = new int[256];
		for (int i = 0; i < 256; i++) {
			p[i] = i;
		}
		SplittableRandom random = new SplittableRandom(seed);
		for (int i = 255; i > 0; i--) {
			int j = random.nextInt(i + 1);
			int swap = p[i];
			p[i] = p[j];
			p[j] = swap;
		}
		for (int i = 0; i < 512; i++) {
			perm[i] = p[i & 255];
			gradientIndex[i] = (perm[i] % 12) * 3;
		}
	}

	/** Bruit lisse, à peu près dans [−1 ; 1]. */
	double noise(double x, double y, double z) {
		double s = (x + y + z) * F3;
		int i = floor(x + s);
		int j = floor(y + s);
		int k = floor(z + s);
		double t = (i + j + k) * G3;
		double x0 = x - (i - t);
		double y0 = y - (j - t);
		double z0 = z - (k - t);
		int i1;
		int j1;
		int k1;
		int i2;
		int j2;
		int k2;
		if (x0 >= y0) {
			if (y0 >= z0) {
				i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 1; k2 = 0;
			} else if (x0 >= z0) {
				i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 0; k2 = 1;
			} else {
				i1 = 0; j1 = 0; k1 = 1; i2 = 1; j2 = 0; k2 = 1;
			}
		} else {
			if (y0 < z0) {
				i1 = 0; j1 = 0; k1 = 1; i2 = 0; j2 = 1; k2 = 1;
			} else if (x0 < z0) {
				i1 = 0; j1 = 1; k1 = 0; i2 = 0; j2 = 1; k2 = 1;
			} else {
				i1 = 0; j1 = 1; k1 = 0; i2 = 1; j2 = 1; k2 = 0;
			}
		}
		double x1 = x0 - i1 + G3;
		double y1 = y0 - j1 + G3;
		double z1 = z0 - k1 + G3;
		double x2 = x0 - i2 + 2.0 * G3;
		double y2 = y0 - j2 + 2.0 * G3;
		double z2 = z0 - k2 + 2.0 * G3;
		double x3 = x0 - 1.0 + 3.0 * G3;
		double y3 = y0 - 1.0 + 3.0 * G3;
		double z3 = z0 - 1.0 + 3.0 * G3;
		int ii = i & 255;
		int jj = j & 255;
		int kk = k & 255;
		double n = 0.0;
		double t0 = 0.6 - x0 * x0 - y0 * y0 - z0 * z0;
		if (t0 > 0.0) {
			int g = gradientIndex[ii + perm[jj + perm[kk]]];
			t0 *= t0;
			n += t0 * t0 * (GRADIENTS[g] * x0 + GRADIENTS[g + 1] * y0 + GRADIENTS[g + 2] * z0);
		}
		double t1 = 0.6 - x1 * x1 - y1 * y1 - z1 * z1;
		if (t1 > 0.0) {
			int g = gradientIndex[ii + i1 + perm[jj + j1 + perm[kk + k1]]];
			t1 *= t1;
			n += t1 * t1 * (GRADIENTS[g] * x1 + GRADIENTS[g + 1] * y1 + GRADIENTS[g + 2] * z1);
		}
		double t2 = 0.6 - x2 * x2 - y2 * y2 - z2 * z2;
		if (t2 > 0.0) {
			int g = gradientIndex[ii + i2 + perm[jj + j2 + perm[kk + k2]]];
			t2 *= t2;
			n += t2 * t2 * (GRADIENTS[g] * x2 + GRADIENTS[g + 1] * y2 + GRADIENTS[g + 2] * z2);
		}
		double t3 = 0.6 - x3 * x3 - y3 * y3 - z3 * z3;
		if (t3 > 0.0) {
			int g = gradientIndex[ii + 1 + perm[jj + 1 + perm[kk + 1]]];
			t3 *= t3;
			n += t3 * t3 * (GRADIENTS[g] * x3 + GRADIENTS[g + 1] * y3 + GRADIENTS[g + 2] * z3);
		}
		return 32.0 * n;
	}

	/**
	 * Somme fractale (fBm) de {@code octaves} octaves à partir de la fréquence {@code frequency} : fréquence ×2,02 et
	 * amplitude ×{@code gain} par octave, normalisée (à peu près dans [−1 ; 1]).
	 */
	double fbm(double x, double y, double z, double frequency, int octaves, double gain) {
		double sum = 0.0;
		double amplitude = 1.0;
		double norm = 0.0;
		double f = frequency;
		for (int o = 0; o < octaves; o++) {
			// Décalage par octave : les octaves ne partagent pas leur origine (pas d'artefact au point 0).
			sum += amplitude * noise(x * f + o * 19.19, y * f - o * 7.31, z * f + o * 3.77);
			norm += amplitude;
			amplitude *= gain;
			f *= 2.02;
		}
		return sum / norm;
	}

	/**
	 * Bruit « ridgé » multifractal (Musgrave) dans [0 ; 1] : crêtes fines là où le bruit s'annule ({@code 1 − |n|}, à la
	 * puissance {@code sharpness}), chaque octave pondérée par la précédente : filaments nets qui se ramifient.
	 */
	double ridged(double x, double y, double z, double frequency, int octaves, int sharpness) {
		double sum = 0.0;
		double norm = 0.0;
		double weight = 1.0;
		double amplitude = 1.0;
		double f = frequency;
		for (int o = 0; o < octaves; o++) {
			double base = 1.0 - Math.abs(noise(x * f - o * 11.3, y * f + o * 5.9, z * f + o * 13.7));
			double r = base;
			for (int s = 1; s < sharpness; s++) {
				r *= base;
			}
			r *= weight;
			weight = Math.clamp(r * 1.6, 0.0, 1.0);
			sum += r * amplitude;
			norm += amplitude;
			amplitude *= 0.55;
			f *= 2.03;
		}
		return sum / norm;
	}

	private static int floor(double v) {
		int i = (int) v;
		return v < i ? i - 1 : i;
	}
}
