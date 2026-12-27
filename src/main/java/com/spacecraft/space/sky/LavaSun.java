package com.spacecraft.space.sky;

import java.util.SplittableRandom;

/**
 * Dessin du Soleil de l'espace (P6C_DESIGN §H) : un cube de lave vu de trois quarts et sa couronne de flammes, calculés une fois
 * dans une texture carrée ({@link #paint}) que le jeu pose sur un seul quad. Le Soleil est fixe et à l'infini : l'œil le voit
 * toujours sous le même angle, l'image peut donc être cuite. Elle est en perspective, vue de l'œil sur le plan du quad
 * (perpendiculaire à la direction du Soleil, à {@value #DISTANCE} unités) : l'aspect est exact quels que soient le regard, le champ
 * de vision et le roulis.
 *
 * <ul>
 *   <li><b>Surface</b> : {@value #CELLS}² gros pixels par face, comme un bloc ; granulation, filaments et taches de lave (bruit
 *       sur les points du cube, sans couture entre les faces), arêtes incandescentes, le dessus un peu plus clair.</li>
 *   <li><b>Couronne</b> : décroît avec la distance à la silhouette du cube, donc à sa forme, en langues de feu ; opacité ramenée à
 *       zéro avant le bord du quad, dont on ne voit donc ni le bord ni les coins.</li>
 *   <li><b>Bords lisses</b> : {@value #SAMPLES}×{@value #SAMPLES} échantillons par texel sur le cube et sa silhouette, un seul
 *       dans la couronne, qui varie lentement ; opacité tramée contre les paliers de 8 bits.</li>
 * </ul>
 *
 * Le même cube, uni, sans texture ({@link #plainCorner}, {@link #plainColor}), remplace le dessin tant qu'il n'est pas prêt.
 *
 * <p>Tout est calculé (rien n'est copié), déterministe et sans Minecraft : fil de fond et tests.
 */
public final class LavaSun {
	/** Côté de la texture (texels), divisible par 4 : trois niveaux. */
	public static final int SIZE = 512;
	/** Distance du plan du quad et du centre du cube à l'œil. */
	public static final double DISTANCE = 100.0;
	/** Demi-côté du quad à {@link #DISTANCE} : 15° de part et d'autre du centre du Soleil. */
	public static final double HALF_SIZE = DISTANCE * Math.tan(Math.toRadians(15.0));
	/** Demi-arête du cube à {@link #DISTANCE}. */
	private static final double CUBE = 6.8;
	/** Orientation du cube : tour autour de la verticale de l'image, puis bascule vers l'œil (degrés). */
	private static final double TURN = -33.0;
	private static final double TILT = 27.0;
	/** Gros pixels par arête. */
	private static final int CELLS = 16;
	/** Échantillons par côté de texel sur le cube et sa silhouette. */
	private static final int SAMPLES = 4;
	/** Distance à la silhouette (degrés) en deçà de laquelle un texel peut toucher le cube (sa diagonale fait 0,09°). */
	private static final double EDGE = 0.1;
	private static final double DEGREES = 180.0 / Math.PI;
	/** De la lave la plus froide à la plus chaude. */
	private static final int[] TONES = {0xE8590F, 0xF9791A, 0xFF9A24, 0xFFB833, 0xFFD152, 0xFFE584, 0xFFF6C4, 0xFFFFF0};
	/** Faces tournées vers l'œil, par axe (est, dessus, sud : +x, +y, +z du cube), dans l'ordre de {@link GalaxyCubemap}. */
	private static final int[] FACES = {1, 0, 3};
	/** Éclat ajouté à ces faces : le dessus, puis la face la plus tournée vers l'œil, puis l'autre. */
	private static final double[] FACE_GLOW = {-0.40, 0.95, 0.25};
	/** Faces visibles du cube uni, de la couleur moyenne de chaque face dessinée ({@code LavaSunTest}). */
	public static final int PLAIN_FACES = FACES.length;
	private static final int[] PLAIN_COLORS = {0xFFFEBE4F, 0xFFFFDF87, 0xFFFFD471};
	/** Silhouette du cube : ses sommets, dans l'ordre (tous sauf le plus proche et le plus lointain). */
	private static final int[][] OUTLINE = {{1, -1, -1}, {1, 1, -1}, {-1, 1, -1}, {-1, 1, 1}, {-1, -1, 1}, {1, -1, 1}};

	/** Axes du cube dans le repère de l'image (droite, haut, vers l'œil). */
	private static final double[][] AXES = axes(Math.toRadians(TURN), Math.toRadians(TILT));

	private final Noise mass = new Noise(0x501E1);
	private final Noise ridges = new Noise(0x501E2);
	/** Œil dans le repère du cube. */
	private final double[] eye = new double[3];
	/** Couleur des gros pixels, par axe de la face. */
	private final int[][] cells = new int[3][CELLS * CELLS];
	/** Silhouette en degrés autour du centre. */
	private final double[] outlineX = new double[OUTLINE.length];
	private final double[] outlineY = new double[OUTLINE.length];

	private LavaSun() {
		for (int axis = 0; axis < 3; axis++) {
			eye[axis] = DISTANCE * AXES[axis][2];
			for (int cell = 0; cell < CELLS * CELLS; cell++) {
				cells[axis][cell] = surface(axis, cell % CELLS, cell / CELLS);
			}
		}
		for (int k = 0; k < OUTLINE.length; k++) {
			double[] v = vertex(OUTLINE[k]);
			outlineX[k] = v[0] / (DISTANCE - v[2]) * DEGREES;
			outlineY[k] = v[1] / (DISTANCE - v[2]) * DEGREES;
		}
	}

	private static double[][] axes(double a, double p) {
		return new double[][] {{Math.cos(a), Math.sin(p) * Math.sin(a), -Math.cos(p) * Math.sin(a)}, {0.0, Math.cos(p), Math.sin(p)},
			{Math.sin(a), -Math.sin(p) * Math.cos(a), Math.cos(p) * Math.cos(a)}};
	}

	/** Sommet du cube ({@code signs} : ±1 par axe) dans le repère de l'image (droite, haut, vers l'œil), depuis le centre du Soleil. */
	private static double[] vertex(int[] signs) {
		double[] v = new double[3];
		for (int i = 0; i < 3; i++) {
			for (int axis = 0; axis < 3; axis++) {
				v[i] += CUBE * signs[axis] * AXES[axis][i];
			}
		}
		return v;
	}

	/**
	 * Cube uni : coin {@code corner} (0 à 3, sens direct vu de l'œil) de la face visible {@code face} (0 à {@link #PLAIN_FACES} − 1),
	 * dans le repère de l'image (droite, haut, vers l'œil), depuis le centre du Soleil à {@value #DISTANCE} unités de l'œil.
	 */
	public static double[] plainCorner(int face, int corner) {
		int[] signs = new int[3];
		signs[face] = 1;
		signs[(face + 1) % 3] = corner == 1 || corner == 2 ? 1 : -1;
		signs[(face + 2) % 3] = corner >= 2 ? 1 : -1;
		return vertex(signs);
	}

	/** Cube uni : couleur (ARGB opaque) de la face visible {@code face}. */
	public static int plainColor(int face) {
		return PLAIN_COLORS[face];
	}

	/** Pixels ARGB (alpha non prémultiplié, {@value #SIZE}² texels), rangée par rangée depuis le haut de l'image. */
	public static int[] paint() {
		LavaSun sun = new LavaSun();
		int[] pixels = new int[SIZE * SIZE];
		double[] sum = new double[4];
		for (int j = 0; j < SIZE; j++) {
			for (int i = 0; i < SIZE; i++) {
				pixels[j * SIZE + i] = sun.texel(i, j, sum);
			}
		}
		return pixels;
	}

	private int texel(int i, int j, double[] sum) {
		sum[0] = sum[1] = sum[2] = sum[3] = 0.0;
		double cx = plane(i + 0.5);
		double cy = -plane(j + 0.5);
		// Loin du cube, la couronne varie lentement : un échantillon suffit.
		boolean fine = hit(cx, cy) != 0 || outlineDistance(cx * DEGREES, cy * DEGREES, null) < EDGE;
		int n = fine ? SAMPLES : 1;
		for (int k = 0; k < n * n; k++) {
			sample(plane(i + (k % n + 0.5) / n), -plane(j + (k / n + 0.5) / n), sum);
		}
		double alpha = sum[3] / (n * n);
		if (alpha <= 0.0) {
			// Rien à voir, mais la teinte de la couronne continue : pas de liseré au filtrage.
			double d = outlineDistance(cx * DEGREES, cy * DEGREES, null);
			return channel(green(d)) << 8 | channel(blue(d)) | 0xFF0000;
		}
		double w = 255.0 * alpha;
		int a = w >= 254.9 ? 255 : Math.clamp((int) Math.floor(w + 0.5 + (hash(i, j, 1) + hash(i, j, 2) - 1.0) * Math.min(1.0, w)), 0, 255);
		return a << 24 | channel(sum[0] / sum[3]) << 16 | channel(sum[1] / sum[3]) << 8 | channel(sum[2] / sum[3]);
	}

	/** Coordonnée dans le plan de l'image (tangente de l'angle) pour une position en texels. */
	private static double plane(double texel) {
		return (2.0 * texel / SIZE - 1.0) * (HALF_SIZE / DISTANCE);
	}

	/** Ajoute à {@code sum} la couleur (pondérée par l'opacité) et l'opacité vues dans la direction (x, y) du plan de l'image. */
	private void sample(double x, double y, double[] sum) {
		int color = hit(x, y);
		if (color != 0) {
			sum[0] += ((color >> 16) & 0xFF) / 255.0;
			sum[1] += ((color >> 8) & 0xFF) / 255.0;
			sum[2] += (color & 0xFF) / 255.0;
			sum[3] += 1.0;
			return;
		}
		double fade = 1.0 - smooth(0.55, 1.0, Math.hypot(x, y) * DISTANCE / HALF_SIZE);
		if (fade <= 0.0) {
			return;
		}
		double[] near = new double[2];
		double d = outlineDistance(x * DEGREES, y * DEGREES, near);
		double length = d + 1.0e-9;
		double alpha = fade * corona(d, near[0], near[1], (x * DEGREES - near[0]) / length, (y * DEGREES - near[1]) / length);
		sum[0] += alpha;
		sum[1] += alpha * green(d);
		sum[2] += alpha * blue(d);
		sum[3] += alpha;
	}

	// --- Cube ------------------------------------------------------------------------------------------------------------

	/** Couleur du gros pixel vu dans la direction (x, y) du plan de l'image, ou 0 à côté du cube. */
	private int hit(double x, double y) {
		double t = Double.NEGATIVE_INFINITY;
		int axis = 0;
		double[] d = new double[3];
		for (int i = 0; i < 3; i++) {
			d[i] = x * AXES[i][0] + y * AXES[i][1] - AXES[i][2];
			// Entrée par la face du côté de l'œil : la dernière des trois traversées.
			double entry = (CUBE - eye[i]) / d[i];
			if (d[i] < 0.0 && entry > t) {
				t = entry;
				axis = i;
			}
		}
		int face = FACES[axis];
		double a = 0.0;
		double b = 0.0;
		for (int i = 0; i < 3; i++) {
			double p = (eye[i] + t * d[i]) / CUBE;
			if (i != axis && Math.abs(p) > 1.0) {
				return 0;
			}
			a += p * GalaxyCubemap.TANGENTS_U[face][i];
			b += p * GalaxyCubemap.TANGENTS_V[face][i];
		}
		return cells[axis][cell(b) * CELLS + cell(a)];
	}

	private static int cell(double t) {
		return Math.clamp((int) Math.floor((t + 1.0) * 0.5 * CELLS), 0, CELLS - 1);
	}

	/** Couleur du gros pixel (i, j) de la face de l'axe {@code axis}. */
	private int surface(int axis, int i, int j) {
		int face = FACES[axis];
		double a = (i + 0.5) * 2.0 / CELLS - 1.0;
		double b = (j + 0.5) * 2.0 / CELLS - 1.0;
		double[] p = new double[3];
		for (int k = 0; k < 3; k++) {
			p[k] = GalaxyCubemap.NORMALS[face][k] + a * GalaxyCubemap.TANGENTS_U[face][k] + b * GalaxyCubemap.TANGENTS_V[face][k];
		}
		double spots = smooth(0.34, 0.55, mass.fbm(p[0] + 7.0, p[1], p[2], 1.5, 2, 0.5));
		double heat = 3.75 + 3.0 * mass.fbm(p[0], p[1], p[2], 1.15, 4, 0.60) + 3.4 * (ridges.ridged(p[0], p[1], p[2], 1.5, 3, 0.6, 1.5) - 0.42)
			+ 0.75 * (hash(i, j, 31 + face) - 0.5) - 2.4 * spots + FACE_GLOW[axis];
		// Arêtes : le dernier rang de gros pixels est le plus chaud, les deux suivants un peu moins.
		int rim = Math.min(Math.min(i, CELLS - 1 - i), Math.min(j, CELLS - 1 - j));
		heat += rim == 0 ? 2.3 : rim == 1 ? 0.9 : rim == 2 ? 0.3 : 0.0;
		return 0xFF000000 | TONES[Math.clamp((int) Math.round(heat), 0, TONES.length - 1)];
	}

	// --- Couronne --------------------------------------------------------------------------------------------------------

	/** Distance (degrés) à la silhouette d'un point hors du cube ; {@code nearest} reçoit le point le plus proche, s'il est donné. */
	private double outlineDistance(double x, double y, double[] nearest) {
		double best = Double.POSITIVE_INFINITY;
		for (int k = 0; k < outlineX.length; k++) {
			int next = (k + 1) % outlineX.length;
			double ex = outlineX[next] - outlineX[k];
			double ey = outlineY[next] - outlineY[k];
			double t = Math.clamp(((x - outlineX[k]) * ex + (y - outlineY[k]) * ey) / (ex * ex + ey * ey), 0.0, 1.0);
			double qx = outlineX[k] + t * ex;
			double qy = outlineY[k] + t * ey;
			double d = Math.hypot(x - qx, y - qy);
			if (d < best) {
				best = d;
				if (nearest != null) {
					nearest[0] = qx;
					nearest[1] = qy;
				}
			}
		}
		return best;
	}

	/**
	 * Opacité de la couronne à {@code d} degrés de la silhouette : liseré vif, langues de feu, lueur large. Le bruit est lu autour du
	 * point de la silhouette le plus proche (qx, qy) et de la direction (nx, ny) qui en part : les langues suivent la forme du cube.
	 */
	private double corona(double d, double qx, double qy, double nx, double ny) {
		double flame = mass.fbm(qx * 0.20 + 0.55 * nx, qy * 0.20 + 0.55 * ny, 0.10 * d, 1.9, 3, 0.55);
		double streaks = ridges.ridged(qx * 0.20 + 0.35 * nx + 4.0, qy * 0.20 + 0.35 * ny, 0.07 * d, 2.3, 2, 0.55, 1.6);
		return Math.min(0.92, 0.60 * Math.exp(-d / 0.30) + 0.44 * Math.exp(-d / (1.35 * (1.0 + 0.95 * flame))) * (0.74 + 0.55 * streaks)
			+ 0.13 * Math.exp(-d / (3.0 * (1.0 + 0.5 * flame))));
	}

	/** Teinte de la couronne : or près du cube, braise au loin (rouge au plus fort partout). */
	private static double green(double d) {
		return 0.70 - 0.34 * smooth(0.0, 2.6, d);
	}

	private static double blue(double d) {
		return 0.26 - 0.17 * smooth(0.0, 2.6, d);
	}

	private static double smooth(double from, double to, double x) {
		double t = Math.clamp((x - from) / (to - from), 0.0, 1.0);
		return t * t * (3.0 - 2.0 * t);
	}

	private static int channel(double value) {
		return Math.clamp((int) (255.0 * value + 0.5), 0, 255);
	}

	/** Hachage déterministe dans [0 ; 1[. */
	private static double hash(int a, int b, int c) {
		long h = (a * 0x9E3779B97F4A7C15L) ^ (b * 0xC2B2AE3D27D4EB4FL) ^ (c * 0x165667B19E3779F9L);
		h ^= h >>> 31;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 29;
		return ((h >>> 11) & 0xFFFFF) / (double) 0x100000;
	}

	/**
	 * Bruit simplexe 3D à graine. Comme {@link GalaxyNoise}, mais à gradients répartis sur toute la sphère (pas de direction
	 * privilégiée sur les faces du cube) et à crêtes de finesse réglable : l'aspect choisi en dépend au pixel près.
	 */
	private static final class Noise {
		private static final double G3 = 1.0 / 6.0;
		private final double[] gradients = new double[3 * 256];
		private final int[] perm = new int[512];

		Noise(long seed) {
			int[] p = new int[256];
			SplittableRandom random = new SplittableRandom(seed);
			for (int i = 0; i < 256; i++) {
				p[i] = i;
			}
			for (int i = 255; i > 0; i--) {
				int j = random.nextInt(i + 1);
				int swap = p[i];
				p[i] = p[j];
				p[j] = swap;
			}
			for (int i = 0; i < 256; i++) {
				double z = 2.0 * random.nextDouble() - 1.0;
				double angle = 2.0 * Math.PI * random.nextDouble();
				double k = Math.sqrt(1.0 - z * z) * 1.42;
				gradients[3 * i] = k * Math.cos(angle);
				gradients[3 * i + 1] = k * Math.sin(angle);
				gradients[3 * i + 2] = z * 1.42;
			}
			for (int i = 0; i < 512; i++) {
				perm[i] = p[i & 255];
			}
		}

		private double noise(double x, double y, double z) {
			double s = (x + y + z) / 3.0;
			int i = (int) Math.floor(x + s);
			int j = (int) Math.floor(y + s);
			int k = (int) Math.floor(z + s);
			double t = (i + j + k) * G3;
			double x0 = x - (i - t);
			double y0 = y - (j - t);
			double z0 = z - (k - t);
			int i1 = x0 >= y0 && x0 >= z0 ? 1 : 0;
			int j1 = y0 > x0 && y0 >= z0 ? 1 : 0;
			int i2 = x0 >= y0 || x0 >= z0 ? 1 : 0;
			int j2 = y0 > x0 || y0 >= z0 ? 1 : 0;
			return 32.0 * (corner(i, j, k, 0, 0, 0, x0, y0, z0) + corner(i, j, k, i1, j1, 1 - i1 - j1, x0 + G3, y0 + G3, z0 + G3)
				+ corner(i, j, k, i2, j2, Math.min(1, 2 - i2 - j2), x0 + 2.0 * G3, y0 + 2.0 * G3, z0 + 2.0 * G3)
				+ corner(i, j, k, 1, 1, 1, x0 + 3.0 * G3, y0 + 3.0 * G3, z0 + 3.0 * G3));
		}

		/** Part du sommet (di, dj, dk) du simplexe, (x, y, z) étant le point depuis l'origine de la case, décalage de rang compris. */
		private double corner(int i, int j, int k, int di, int dj, int dk, double x, double y, double z) {
			double dx = x - di;
			double dy = y - dj;
			double dz = z - dk;
			double a = 0.6 - dx * dx - dy * dy - dz * dz;
			if (a <= 0.0) {
				return 0.0;
			}
			int g = 3 * perm[(i & 255) + di + perm[(j & 255) + dj + perm[(k & 255) + dk]]];
			a *= a;
			return a * a * (gradients[g] * dx + gradients[g + 1] * dy + gradients[g + 2] * dz);
		}

		/** Somme fractale normalisée, à peu près dans [−1 ; 1]. */
		double fbm(double x, double y, double z, double frequency, int octaves, double gain) {
			double sum = 0.0;
			double amplitude = 1.0;
			double norm = 0.0;
			double f = frequency;
			for (int o = 0; o < octaves; o++) {
				sum += amplitude * noise(x * f + o * 19.19, y * f - o * 7.31, z * f + o * 3.77);
				norm += amplitude;
				amplitude *= gain;
				f *= 2.03;
			}
			return sum / norm;
		}

		/** Bruit à crêtes dans [0 ; 1] : filaments fins qui se ramifient. */
		double ridged(double x, double y, double z, double frequency, int octaves, double gain, double sharpness) {
			double sum = 0.0;
			double norm = 0.0;
			double amplitude = 1.0;
			double weight = 1.0;
			double f = frequency;
			for (int o = 0; o < octaves; o++) {
				double base = 1.0 - Math.min(1.0, Math.abs(noise(x * f - o * 11.3, y * f + o * 5.9, z * f + o * 13.7)) * 1.6);
				double r = Math.pow(base, sharpness) * weight;
				weight = Math.min(1.0, r * 2.0 + 0.15);
				sum += amplitude * r;
				norm += amplitude;
				amplitude *= gain;
				f *= 2.07;
			}
			return sum / norm;
		}
	}
}
