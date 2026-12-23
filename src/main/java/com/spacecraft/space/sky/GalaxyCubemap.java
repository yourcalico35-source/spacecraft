package com.spacecraft.space.sky;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Fond nébuleux en cubemap (P6C_DESIGN, « Voie lactée ») : six faces de {@code N²} texels calculées depuis la direction de
 * chaque texel ({@link GalaxyModel#color}), rangées en atlas de {@value #COLUMNS}×{@value #ROWS} cases dans l'ordre et le
 * repère des faces de la Terre (dessus, est, ouest / sud, nord, dessous ; u le long de t_u, v le long de t_v). Chaque case
 * a une bordure de {@value #BORDER} texels calculée elle aussi depuis la direction (au-delà de l'arête, donc le contenu de la
 * face voisine) : le filtrage linéaire ne mélange jamais deux cases et les arêtes du cube ne se voient pas.
 *
 * <p>Correspondance texel → direction (cubemap standard) : texel {@code (i, j)} de la face f, {@code i, j ∈ [−B ; N + B)},
 * {@code a = 2(i + ½)/N − 1}, {@code b = 2(j + ½)/N − 1}, direction {@code n + a·t_u + b·t_v} normalisée. Un quad de face
 * aux coins {@code n ± t_u ± t_v}, d'UV {@link #u}/{@link #v}, montre donc exactement ces directions (interpolation en
 * perspective).
 *
 * <p>Génération en parallèle sur {@code threads} fils (rangées de texels distribuées par un compteur partagé) ; le résultat
 * ne dépend pas du nombre de fils. Mémoire : {@code 4·W·H} octets (≈ 25 Mo pour N = 1 024).
 */
public final class GalaxyCubemap {
	public static final int DEFAULT_RESOLUTION = 1024;
	public static final int BORDER = 2;
	public static final int COLUMNS = 3;
	public static final int ROWS = 2;
	/** Normales, t_u et t_v des faces, dans l'ordre d'{@code EarthFace} (t_u × t_v = −n). */
	static final int[][] NORMALS = {{0, 1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}};
	static final int[][] TANGENTS_U = {{1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {1, 0, 0}, {1, 0, 0}, {1, 0, 0}};
	static final int[][] TANGENTS_V = {{0, 0, 1}, {0, 0, 1}, {0, 0, 1}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}};
	public static final int FACES = 6;

	private final int resolution;
	private final int cell;
	private final int width;
	private final int height;
	private final int[] pixels;

	private GalaxyCubemap(int resolution, int[] pixels) {
		this.resolution = resolution;
		this.cell = resolution + 2 * BORDER;
		this.width = COLUMNS * cell;
		this.height = ROWS * cell;
		this.pixels = pixels;
	}

	/** Fond calculé sur {@code threads} fils (au moins 1), ou null si {@code cancelled} devient vrai en cours de route. */
	public static GalaxyCubemap generate(GalaxyModel model, int resolution, int threads, BooleanSupplier cancelled) {
		if (resolution < 8) {
			throw new IllegalArgumentException("résolution trop petite : " + resolution);
		}
		int cell = resolution + 2 * BORDER;
		int[] pixels = new int[COLUMNS * cell * ROWS * cell];
		int rows = FACES * cell;
		AtomicInteger next = new AtomicInteger();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		Runnable work = () -> {
			GalaxyModel.Sample scratch = new GalaxyModel.Sample();
			int row;
			while ((row = next.getAndIncrement()) < rows && failure.get() == null) {
				if ((row & 15) == 0 && cancelled.getAsBoolean()) {
					next.set(rows);
					return;
				}
				try {
					fillRow(model, resolution, cell, pixels, row / cell, row % cell - BORDER, scratch);
				} catch (Throwable t) {
					failure.compareAndSet(null, t);
				}
			}
		};
		List<Thread> helpers = new ArrayList<>();
		for (int t = 1; t < Math.max(1, threads); t++) {
			Thread thread = new Thread(work, "SpaceCraft galaxy " + t);
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			thread.start();
			helpers.add(thread);
		}
		work.run();
		for (Thread thread : helpers) {
			try {
				thread.join();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				next.set(rows);
				failure.compareAndSet(null, e);
			}
		}
		if (failure.get() != null) {
			throw new IllegalStateException("génération du fond galactique impossible", failure.get());
		}
		return cancelled.getAsBoolean() ? null : new GalaxyCubemap(resolution, pixels);
	}

	/** Rangée {@code j} (de −B à N + B − 1) de la face {@code face}, bordure comprise. */
	private static void fillRow(GalaxyModel model, int resolution, int cell, int[] pixels, int face, int j, GalaxyModel.Sample scratch) {
		int[] n = NORMALS[face];
		int[] tu = TANGENTS_U[face];
		int[] tv = TANGENTS_V[face];
		int width = COLUMNS * cell;
		int x0 = column(face) * cell + BORDER;
		int y = row(face) * cell + BORDER + j;
		double b = 2.0 * (j + 0.5) / resolution - 1.0;
		for (int i = -BORDER; i < resolution + BORDER; i++) {
			double a = 2.0 * (i + 0.5) / resolution - 1.0;
			double dx = n[0] + a * tu[0] + b * tv[0];
			double dy = n[1] + a * tu[1] + b * tv[1];
			double dz = n[2] + a * tu[2] + b * tv[2];
			double k = 1.0 / Math.sqrt(dx * dx + dy * dy + dz * dz);
			pixels[y * width + x0 + i] = model.color(dx * k, dy * k, dz * k, dither(face, i, j), scratch);
		}
	}

	/** Tramage triangulaire déterministe dans [−1 ; 1] (contre les marches de 8 bits dans le noir). */
	static double dither(int face, int i, int j) {
		long h = (face * 0x9E3779B97F4A7C15L) ^ (i * 0xC2B2AE3D27D4EB4FL) ^ (j * 0x165667B19E3779F9L);
		h ^= h >>> 31;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 29;
		double a = ((h >>> 11) & 0xFFFFF) / (double) 0x100000;
		double b = ((h >>> 33) & 0xFFFFF) / (double) 0x100000;
		return a + b - 1.0;
	}

	public static int column(int face) {
		return face % COLUMNS;
	}

	public static int row(int face) {
		return face / COLUMNS;
	}

	/** Normale de la face (entiers). */
	public static int[] normal(int face) {
		return NORMALS[face].clone();
	}

	public static int[] tangentU(int face) {
		return TANGENTS_U[face].clone();
	}

	public static int[] tangentV(int face) {
		return TANGENTS_V[face].clone();
	}

	/** Côté utile d'une face (texels, sans bordure). */
	public int resolution() {
		return resolution;
	}

	/** Côté d'une case de l'atlas (face et bordure). */
	public int cell() {
		return cell;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** Pixels ARGB de l'atlas, rangée par rangée (tableau partagé : ne pas modifier). */
	public int[] pixels() {
		return pixels;
	}

	/** U de l'atlas pour la coordonnée {@code a ∈ [−1 ; 1]} de la face (bordure exclue). */
	public double u(int face, double a) {
		return (column(face) * cell + BORDER + (a + 1.0) * 0.5 * resolution) / width;
	}

	/** V de l'atlas pour la coordonnée {@code b ∈ [−1 ; 1]} de la face. */
	public double v(int face, double b) {
		return (row(face) * cell + BORDER + (b + 1.0) * 0.5 * resolution) / height;
	}

	/** Face qui contient la direction (axe dominant). */
	public static int faceOf(double x, double y, double z) {
		double ax = Math.abs(x);
		double ay = Math.abs(y);
		double az = Math.abs(z);
		if (ay >= ax && ay >= az) {
			return y >= 0.0 ? 0 : 5;
		}
		if (ax >= az) {
			return x >= 0.0 ? 1 : 2;
		}
		return z >= 0.0 ? 3 : 4;
	}

	/** Couleur ARGB dans la direction donnée, interpolée comme le GPU (filtrage linéaire dans la case de la face). */
	public int sample(double x, double y, double z) {
		return sample(faceOf(x, y, z), x, y, z);
	}

	/**
	 * Couleur ARGB dans la direction donnée, lue dans la case de la face {@code face} (qui doit voir la direction de face :
	 * {@code d·n > 0}) ; au-delà de l'arête, dans la bordure (tests de raccord).
	 */
	public int sample(int face, double x, double y, double z) {
		int[] n = NORMALS[face];
		int[] tu = TANGENTS_U[face];
		int[] tv = TANGENTS_V[face];
		double dn = x * n[0] + y * n[1] + z * n[2];
		double a = (x * tu[0] + y * tu[1] + z * tu[2]) / dn;
		double b = (x * tv[0] + y * tv[1] + z * tv[2]) / dn;
		double px = Math.clamp(BORDER + (a + 1.0) * 0.5 * resolution - 0.5, 0.0, cell - 1.0);
		double py = Math.clamp(BORDER + (b + 1.0) * 0.5 * resolution - 0.5, 0.0, cell - 1.0);
		int ix = Math.min(cell - 2, (int) px);
		int iy = Math.min(cell - 2, (int) py);
		double fx = px - ix;
		double fy = py - iy;
		int base = (row(face) * cell + iy) * width + column(face) * cell + ix;
		int c00 = pixels[base];
		int c10 = pixels[base + 1];
		int c01 = pixels[base + width];
		int c11 = pixels[base + width + 1];
		int result = 0xFF000000;
		for (int shift = 0; shift <= 16; shift += 8) {
			double top = ((c00 >> shift) & 0xFF) * (1.0 - fx) + ((c10 >> shift) & 0xFF) * fx;
			double bottom = ((c01 >> shift) & 0xFF) * (1.0 - fx) + ((c11 >> shift) & 0xFF) * fx;
			result |= ((int) Math.round(top * (1.0 - fy) + bottom * fy) & 0xFF) << shift;
		}
		return result;
	}
}
