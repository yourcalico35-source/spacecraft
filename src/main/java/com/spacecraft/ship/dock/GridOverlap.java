package com.spacecraft.ship.dock;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Blocs d'une grille entrés dans ceux d'une autre, à des poses quelconques (vaisseau ou monde) : les volumes eux-mêmes sont comparés, par
 * morceaux convexes ({@link BlockSolid}). Les échantillons de coque ({@link com.spacecraft.ship.collision.HullSamples}), tous posés sur
 * les faces, ne voient pas un bloc tombé pile dans la case d'un autre : leur profondeur y est nulle.
 *
 * <p>Profondeur de deux morceaux : le plus petit déplacement qui les sépare (axes séparateurs). Nulle pour deux faces qui se touchent, elle
 * vaut l'épaisseur d'une vitre ou d'une porte prise dans un cube. Au moins égale à celle de tout point de l'un dans l'autre. Deux pentes qui
 * se complètent dans la même case se touchent sans se recouvrir.
 */
final class GridOverlap {
	/** Carré de la longueur sous lequel deux arêtes sont parallèles : leur axe n'apporte rien de plus que ceux des faces. */
	private static final double PARALLEL = 1.0e-9;
	/** Marge des bornes : l'arrondi d'une case au bord n'en écarte aucune à tort. */
	private static final double ROUNDING = 1.0e-6;
	/** Coût de deux morceaux comparés sommet par sommet, compté comme autant de cases. */
	private static final int PART_CELLS = 10;

	/** États des blocs de la grille cible ; null : pas chargé, ou hors du monde. */
	interface States {
		@Nullable BlockState at(int x, int y, int z);
	}

	private final double tolerance;
	private final States target;
	/** Bornes des blocs de la cible. */
	private final double[] low = new double[3];
	private final double[] high = new double[3];
	/** Axe {@code j} de la grille source dans le repère de la cible, coordonnée {@code i} : {@code axes[3 * i + j]}. */
	private final double[] axes;
	private final double[] size = new double[9];
	/** Origine de la grille source dans le repère de la cible. */
	private final Vector3d origin;
	/** Demi-côtés, dans le repère de la cible, d'un bloc de la source. */
	private final double[] reach = new double[3];
	/** Axes des deux grilles confondus, à un quart de tour près. */
	private final boolean aligned;
	private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
	private long examined;
	private int hitX;
	private int hitY;
	private int hitZ;

	/**
	 * Blocs d'une grille en {@code source} contre ceux de {@code target}, grille en {@code targetPose} (monde : l'identité), tous dans
	 * {@code bounds} (null : partout).
	 */
	GridOverlap(ShipTransform source, ShipTransform targetPose, States target, @Nullable BoundingBox bounds, double tolerance) {
		this.tolerance = tolerance;
		this.target = target;
		for (int i = 0; i < 3; i++) {
			low[i] = bounds == null ? Double.NEGATIVE_INFINITY : i == 0 ? bounds.minX() : i == 1 ? bounds.minY() : bounds.minZ();
			high[i] = bounds == null ? Double.POSITIVE_INFINITY : 1.0 + (i == 0 ? bounds.maxX() : i == 1 ? bounds.maxY() : bounds.maxZ());
		}
		Matrix3d rotation = targetPose.rotation().get(new Matrix3d()).transpose().mul(source.rotation().get(new Matrix3d()));
		axes = new double[] {rotation.m00, rotation.m10, rotation.m20, rotation.m01, rotation.m11, rotation.m21, rotation.m02, rotation.m12, rotation.m22};
		boolean straight = true;
		for (int k = 0; k < 9; k++) {
			size[k] = Math.abs(axes[k]);
			reach[k / 3] += 0.5 * size[k];
			straight &= size[k] < PARALLEL || size[k] > 1.0 - PARALLEL;
		}
		aligned = straight;
		origin = targetPose.worldToLocal(source.localToWorld(0.0, 0.0, 0.0, new Vector3d()), new Vector3d());
	}

	/** Cases de la cible qu'un bloc de la source peut toucher, au plus. */
	int cellsPerBlock() {
		int cells = 1;
		for (double half : reach) {
			cells *= 1 + Mth.ceil(2.0 * (half - tolerance));
		}
		return aligned ? 1 : cells;
	}

	/** La section de la source d'origine {@code (x, y, z)} peut-elle toucher les bornes de la cible ? */
	boolean sectionInBounds(int x, int y, int z) {
		for (int i = 0; i < 3; i++) {
			double center = along(i, x + 8.0, y + 8.0, z + 8.0);
			if (center + 16.0 * reach[i] < low[i] || center - 16.0 * reach[i] > high[i]) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Parmi les {@code count} cases de la source qui suivent {@code (x, y, z)} vers z, celle-ci comprise, celles qui peuvent toucher les
	 * bornes de la cible : première et dernière, comptées depuis {@code z}, dans {@code range} ; faux s'il n'y en a pas.
	 */
	boolean rowInBounds(int x, int y, int z, int count, int[] range) {
		double first = 0.0;
		double last = count - 1.0;
		for (int i = 0; i < 3; i++) {
			double center = along(i, x + 0.5, y + 0.5, z + 0.5);
			double from = low[i] - (reach[i] - tolerance) - center - ROUNDING;
			double to = high[i] + (reach[i] - tolerance) - center + ROUNDING;
			double step = axes[3 * i + 2];
			if (Math.abs(step) < PARALLEL) {
				if (from > 0.0 || to < 0.0) {
					return false;
				}
			} else {
				first = Math.max(first, Math.min(from / step, to / step));
				last = Math.min(last, Math.max(from / step, to / step));
			}
		}
		range[0] = Mth.ceil(first);
		range[1] = Mth.floor(last);
		return range[0] <= range[1];
	}

	/** Le bloc {@code state} de la source, en {@code (x, y, z)}, entre-t-il dans un bloc de la cible de plus que la tolérance ? */
	boolean hits(BlockState state, int x, int y, int z) {
		examined++;
		double cx = along(0, x + 0.5, y + 0.5, z + 0.5);
		double cy = along(1, x + 0.5, y + 0.5, z + 0.5);
		double cz = along(2, x + 0.5, y + 0.5, z + 0.5);
		double rx = reach[0] - tolerance;
		double ry = reach[1] - tolerance;
		double rz = reach[2] - tolerance;
		if (cx + rx < low[0] || cx - rx > high[0] || cy + ry < low[1] || cy - ry > high[1] || cz + rz < low[2] || cz - rz > high[2]) {
			return false;
		}
		BlockSolid solid = BlockSolid.of(state, cursor.set(x, y, z));
		if (solid.boxes().isEmpty()) {
			return false;
		}
		for (int tx = Mth.floor(cx - rx); tx <= Mth.floor(cx + rx); tx++) {
			for (int ty = Mth.floor(cy - ry); ty <= Mth.floor(cy + ry); ty++) {
				for (int tz = Mth.floor(cz - rz); tz <= Mth.floor(cz + rz); tz++) {
					examined++;
					BlockState other = target.at(tx, ty, tz);
					if (other != null && !other.isAir() && overlap(solid, x, y, z, BlockSolid.of(other, cursor.set(tx, ty, tz)), tx, ty, tz)) {
						hitX = tx;
						hitY = ty;
						hitZ = tz;
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Case de la cible du dernier recouvrement trouvé par {@link #hits}. */
	BlockPos hit() {
		return new BlockPos(hitX, hitY, hitZ);
	}

	/** Blocs et cases lus depuis la création. */
	long examined() {
		return examined;
	}

	/** Coordonnée {@code i}, dans le repère de la cible, d'un point de la source. */
	private double along(int i, double x, double y, double z) {
		return axes[3 * i] * x + axes[3 * i + 1] * y + axes[3 * i + 2] * z + origin.get(i);
	}

	/** Le volume {@code solid}, en {@code (x, y, z)} dans la source, entre-t-il de plus que la tolérance dans {@code other}, dans la cible ? */
	boolean overlap(BlockSolid solid, int x, int y, int z, BlockSolid other, int tx, int ty, int tz) {
		BlockBoxes boxes = solid.boxes();
		BlockBoxes others = other.boxes();
		boolean exact = solid.isBoxes() && other.isBoxes();
		for (int a = 0; a < boxes.count(); a++) {
			double hx = 0.5 * (boxes.get(a, 3) - boxes.get(a, 0));
			double hy = 0.5 * (boxes.get(a, 4) - boxes.get(a, 1));
			double hz = 0.5 * (boxes.get(a, 5) - boxes.get(a, 2));
			double mx = x + boxes.get(a, 0) + hx;
			double my = y + boxes.get(a, 1) + hy;
			double mz = z + boxes.get(a, 2) + hz;
			double cx = along(0, mx, my, mz) - tx;
			double cy = along(1, mx, my, mz) - ty;
			double cz = along(2, mx, my, mz) - tz;
			for (int b = 0; b < others.count(); b++) {
				double gx = 0.5 * (others.get(b, 3) - others.get(b, 0));
				double gy = 0.5 * (others.get(b, 4) - others.get(b, 1));
				double gz = 0.5 * (others.get(b, 5) - others.get(b, 2));
				if (deep(hx, hy, hz, gx, gy, gz, cx - others.get(b, 0) - gx, cy - others.get(b, 1) - gy, cz - others.get(b, 2) - gz)
					&& (exact || deep(solid.part(a), x, y, z, other.part(b), tx, ty, tz))) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Deux boîtes se recouvrent-elles de plus que la tolérance sur chacun des axes séparateurs : trois faces de la cible, trois de la source,
	 * neuf paires d'arêtes ? Demi-côtés {@code h} (source, dans ses axes) et {@code g} (cible), {@code d} d'un centre à l'autre.
	 */
	private boolean deep(double hx, double hy, double hz, double gx, double gy, double gz, double dx, double dy, double dz) {
		if (gx + size[0] * hx + size[1] * hy + size[2] * hz - Math.abs(dx) <= tolerance
			|| gy + size[3] * hx + size[4] * hy + size[5] * hz - Math.abs(dy) <= tolerance
			|| gz + size[6] * hx + size[7] * hy + size[8] * hz - Math.abs(dz) <= tolerance) {
			return false;
		}
		if (aligned) {
			return true;
		}
		for (int j = 0; j < 3; j++) {
			double half = j == 0 ? hx : j == 1 ? hy : hz;
			if (half + size[j] * gx + size[3 + j] * gy + size[6 + j] * gz - Math.abs(axes[j] * dx + axes[3 + j] * dy + axes[6 + j] * dz) <= tolerance) {
				return false;
			}
		}
		for (int j = 0; j < 3; j++) {
			// Axe e_i × a_j, pour les trois arêtes i de la cible et l'arête j de la source.
			double ax = axes[j];
			double ay = axes[3 + j];
			double az = axes[6 + j];
			if (separated(0.0, -az, ay, hx, hy, hz, gx, gy, gz, dx, dy, dz) || separated(az, 0.0, -ax, hx, hy, hz, gx, gy, gz, dx, dy, dz)
				|| separated(-ay, ax, 0.0, hx, hy, hz, gx, gy, gz, dx, dy, dz)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Deux morceaux convexes se recouvrent-ils de plus que la tolérance ? Mêmes axes que pour deux boîtes : faces de l'un, faces de l'autre,
	 * paires d'arêtes.
	 */
	private boolean deep(BlockSolid.Part part, int x, int y, int z, BlockSolid.Part other, int tx, int ty, int tz) {
		examined += PART_CELLS;
		double[] vertices = new double[part.vertices().length];
		for (int v = 0; v < vertices.length; v += 3) {
			double vx = x + part.vertices()[v];
			double vy = y + part.vertices()[v + 1];
			double vz = z + part.vertices()[v + 2];
			vertices[v] = along(0, vx, vy, vz) - tx;
			vertices[v + 1] = along(1, vx, vy, vz) - ty;
			vertices[v + 2] = along(2, vx, vy, vz) - tz;
		}
		double[] normals = turned(part.normals());
		for (int n = 0; n < normals.length; n += 3) {
			if (separated(normals[n], normals[n + 1], normals[n + 2], vertices, other.vertices())) {
				return false;
			}
		}
		normals = other.normals();
		for (int n = 0; n < normals.length; n += 3) {
			if (separated(normals[n], normals[n + 1], normals[n + 2], vertices, other.vertices())) {
				return false;
			}
		}
		double[] edges = turned(part.edges());
		for (int e = 0; e < edges.length; e += 3) {
			for (int f = 0; f < other.edges().length; f += 3) {
				double nx = edges[e + 1] * other.edges()[f + 2] - edges[e + 2] * other.edges()[f + 1];
				double ny = edges[e + 2] * other.edges()[f] - edges[e] * other.edges()[f + 2];
				double nz = edges[e] * other.edges()[f + 1] - edges[e + 1] * other.edges()[f];
				double square = nx * nx + ny * ny + nz * nz;
				if (square >= PARALLEL) {
					double length = Math.sqrt(square);
					if (separated(nx / length, ny / length, nz / length, vertices, other.vertices())) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/** Directions de la source dans le repère de la cible. */
	private double[] turned(double[] directions) {
		double[] turned = new double[directions.length];
		for (int d = 0; d < directions.length; d += 3) {
			for (int i = 0; i < 3; i++) {
				turned[d + i] = axes[3 * i] * directions[d] + axes[3 * i + 1] * directions[d + 1] + axes[3 * i + 2] * directions[d + 2];
			}
		}
		return turned;
	}

	/** Recouvrement d'au plus la tolérance de deux nuages de sommets le long de {@code (nx, ny, nz)}, unitaire. */
	private boolean separated(double nx, double ny, double nz, double[] a, double[] b) {
		double minA = Double.POSITIVE_INFINITY;
		double maxA = Double.NEGATIVE_INFINITY;
		for (int v = 0; v < a.length; v += 3) {
			double on = nx * a[v] + ny * a[v + 1] + nz * a[v + 2];
			minA = Math.min(minA, on);
			maxA = Math.max(maxA, on);
		}
		double minB = Double.POSITIVE_INFINITY;
		double maxB = Double.NEGATIVE_INFINITY;
		for (int v = 0; v < b.length; v += 3) {
			double on = nx * b[v] + ny * b[v + 1] + nz * b[v + 2];
			minB = Math.min(minB, on);
			maxB = Math.max(maxB, on);
		}
		return Math.min(maxA - minB, maxB - minA) <= tolerance;
	}

	/** Recouvrement d'au plus la tolérance le long de {@code (nx, ny, nz)}, repère de la cible, pas forcément unitaire. */
	private boolean separated(double nx, double ny, double nz, double hx, double hy, double hz, double gx, double gy, double gz, double dx, double dy,
			double dz) {
		double square = nx * nx + ny * ny + nz * nz;
		if (square < PARALLEL) {
			return false;
		}
		double both = gx * Math.abs(nx) + gy * Math.abs(ny) + gz * Math.abs(nz)
			+ hx * Math.abs(axes[0] * nx + axes[3] * ny + axes[6] * nz)
			+ hy * Math.abs(axes[1] * nx + axes[4] * ny + axes[7] * nz)
			+ hz * Math.abs(axes[2] * nx + axes[5] * ny + axes[8] * nz);
		return both - Math.abs(dx * nx + dy * ny + dz * nz) <= tolerance * Math.sqrt(square);
	}
}
