package com.spacecraft.content.block.armor.shape;

import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Géométrie exacte d'une forme d'armure (ARMOR_SHAPES_DESIGN §5.1), mathématiques pures, dans le repère du bloc
 * (x = est, y = haut, z = sud, cube [0,1]³). C'est la seule source du modèle client, des formes voxel, des profils de
 * masquage, de la coque physique, des contours et de l'étanchéité.
 *
 * <p>Une forme est l'union de parties convexes ; chaque partie est le cube coupé par des demi-espaces {@code a·x + b·y + c·z
 * ≤ d} écrits à la main dans {@link ArmorShape}. Les faces (polygones convexes, sommets dans le sens antihoraire vu de
 * l'extérieur) en sont déduites par découpage : une face par plan porteur, les faces communes à deux parties (intérieures)
 * supprimées et les faces coplanaires voisines fusionnées quand leur union reste convexe. La cohérence (variété fermée,
 * normales sortantes, volume) est prouvée par {@code ShapeGeometryTest}.
 */
public final class ShapeGeometry {
	/** Tolérance des calculs (coordonnées de l'ordre de 1). */
	public static final double EPS = 1.0e-9;
	/** Les sommets proches d'un multiple de 1/64 y sont ramenés exactement (les formes du catalogue sont sur la grille 1/2). */
	private static final double SNAP = 64.0;
	private static final double[][] CUBE = {
		{-1, 0, 0, 0}, {1, 0, 0, 1}, {0, -1, 0, 0}, {0, 1, 0, 1}, {0, 0, -1, 0}, {0, 0, 1, 1}};

	/**
	 * Face de la forme : polygone convexe (sommets antihoraires vus de l'extérieur), normale sortante unitaire, et face du
	 * cube sur laquelle elle est posée ({@code null} : face inclinée ou intérieure au cube).
	 */
	public record Face(double[][] vertices, double[] normal, @Nullable Direction boundary) {
		public int size() {
			return vertices.length;
		}

		public double area() {
			double[] n = newell(vertices);
			return 0.5 * Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
		}

		/** Direction la plus proche de la normale (départage DOWN, UP, NORTH, SOUTH, WEST, EAST, comme {@code FaceBakery}). */
		public Direction nearestDirection() {
			return ShapeGeometry.nearestDirection(normal);
		}

		/** Vrai si la face est perpendiculaire à un axe (posée sur le cube ou dans un plan d'axe, comme le dessus du demi-bloc). */
		public boolean axisAligned() {
			int zeros = 0;
			for (double c : normal) {
				if (Math.abs(c) < 1.0e-7) {
					zeros++;
				}
			}
			return zeros == 2;
		}
	}

	private final double[][][] parts;
	private final double[][] vertices;
	private final List<Face> faces;
	private final double volume;

	private ShapeGeometry(double[][][] parts, List<Face> faces) {
		this.parts = parts;
		this.faces = List.copyOf(faces);
		Map<Long, double[]> unique = new LinkedHashMap<>();
		for (Face face : faces) {
			for (double[] v : face.vertices()) {
				unique.putIfAbsent(key(v), v);
			}
		}
		this.vertices = unique.values().toArray(new double[0][]);
		double total = 0.0;
		for (Face face : faces) {
			double[][] p = face.vertices();
			for (int i = 1; i + 1 < p.length; i++) {
				total += dot(p[0], cross(p[i], p[i + 1])) / 6.0;
			}
		}
		this.volume = total;
	}

	/**
	 * Forme union des parties convexes données ; chaque partie est une liste de demi-espaces {@code {a, b, c, d}} (le cube
	 * unité est ajouté d'office).
	 */
	public static ShapeGeometry of(double[][]... parts) {
		List<Face> all = new ArrayList<>();
		List<Integer> owner = new ArrayList<>();
		for (int p = 0; p < parts.length; p++) {
			for (Face face : convexFaces(parts[p])) {
				all.add(face);
				owner.add(p);
			}
		}
		// Faces intérieures : même polygone, normales opposées, dans deux parties différentes.
		boolean[] removed = new boolean[all.size()];
		for (int i = 0; i < all.size(); i++) {
			for (int j = i + 1; j < all.size() && !removed[i]; j++) {
				if (!removed[j] && !owner.get(i).equals(owner.get(j)) && dot(all.get(i).normal(), all.get(j).normal()) < -1.0 + 1.0e-9
					&& sameVertexSet(all.get(i).vertices(), all.get(j).vertices())) {
					removed[i] = true;
					removed[j] = true;
				}
			}
		}
		List<Face> faces = new ArrayList<>();
		for (int i = 0; i < all.size(); i++) {
			if (!removed[i]) {
				faces.add(all.get(i));
			}
		}
		return new ShapeGeometry(parts, mergeCoplanar(faces));
	}

	/** Demi-espaces de chaque partie convexe (cube non compris). */
	public double[][][] parts() {
		return parts;
	}

	/** Sommets distincts. */
	public double[][] vertices() {
		return vertices;
	}

	public List<Face> faces() {
		return faces;
	}

	/** Volume (fraction du cube), par le théorème de flux. */
	public double volume() {
		return volume;
	}

	/** Le point est-il dans la forme (au sens large, à {@code tolerance} près) ? */
	public boolean contains(double x, double y, double z, double tolerance) {
		if (x < -tolerance || y < -tolerance || z < -tolerance || x > 1 + tolerance || y > 1 + tolerance || z > 1 + tolerance) {
			return false;
		}
		for (double[][] part : parts) {
			boolean inside = true;
			for (double[] h : part) {
				double norm = Math.sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2]);
				if (h[0] * x + h[1] * y + h[2] * z - h[3] > tolerance * norm) {
					inside = false;
					break;
				}
			}
			if (inside) {
				return true;
			}
		}
		return false;
	}

	/** Face posée sur la face {@code direction} du cube, ou null (au plus une par direction, vérifié en JUnit). */
	public @Nullable Face boundaryFace(Direction direction) {
		for (Face face : faces) {
			if (face.boundary() == direction) {
				return face;
			}
		}
		return null;
	}

	/**
	 * Même forme tournée autour du centre du cube par {@code rotation} : sommets, normales et faces du cube tournés. Les
	 * coordonnées du catalogue (multiples de 1/2) restent exactes.
	 */
	public ShapeGeometry rotated(AxisRotation rotation) {
		if (rotation == AxisRotation.IDENTITY) {
			return this;
		}
		double[][][] rotatedParts = new double[parts.length][][];
		for (int p = 0; p < parts.length; p++) {
			rotatedParts[p] = new double[parts[p].length][];
			for (int k = 0; k < parts[p].length; k++) {
				double[] h = parts[p][k];
				// n·(x) ≤ d avec x = R(x' − ½) + ½ … réécrit pour x' : (R n)·x' ≤ d − n·½ + (R n)·½.
				double[] n = rotate(rotation, h[0], h[1], h[2]);
				double d = h[3] - 0.5 * (h[0] + h[1] + h[2]) + 0.5 * (n[0] + n[1] + n[2]);
				rotatedParts[p][k] = new double[] {n[0], n[1], n[2], d};
			}
		}
		List<Face> rotatedFaces = new ArrayList<>(faces.size());
		for (Face face : faces) {
			double[][] v = new double[face.size()][];
			for (int i = 0; i < v.length; i++) {
				v[i] = rotatePoint(rotation, face.vertices()[i]);
			}
			double[] n = rotate(rotation, face.normal()[0], face.normal()[1], face.normal()[2]);
			rotatedFaces.add(new Face(v, n, face.boundary() == null ? null : rotation.apply(face.boundary())));
		}
		return new ShapeGeometry(rotatedParts, rotatedFaces);
	}

	/** Point tourné autour du centre du cube. */
	public static double[] rotatePoint(AxisRotation rotation, double[] p) {
		double[] r = rotate(rotation, p[0] - 0.5, p[1] - 0.5, p[2] - 0.5);
		return new double[] {r[0] + 0.5, r[1] + 0.5, r[2] + 0.5};
	}

	/** Vecteur tourné. */
	public static double[] rotate(AxisRotation rotation, double x, double y, double z) {
		double[] r = new double[3];
		for (int i = 0; i < 3; i++) {
			r[i] = rotation.get(i, 0) * x + rotation.get(i, 1) * y + rotation.get(i, 2) * z;
		}
		return r;
	}

	// --- Construction des faces -------------------------------------------------------------------

	/** Faces d'une partie convexe : une par plan porteur (cube et demi-espaces), polygone = plan ∩ autres demi-espaces. */
	private static List<Face> convexFaces(double[][] part) {
		List<double[]> planes = new ArrayList<>(Arrays.asList(CUBE));
		planes.addAll(Arrays.asList(part));
		List<Face> faces = new ArrayList<>();
		for (int k = 0; k < planes.size(); k++) {
			double[] h = planes.get(k);
			if (duplicatePlane(planes, k)) {
				continue;
			}
			double norm = Math.sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2]);
			double[] n = {h[0] / norm, h[1] / norm, h[2] / norm};
			double offset = h[3] / norm;
			List<double[]> polygon = planeSquare(n, offset);
			for (int j = 0; j < planes.size() && !polygon.isEmpty(); j++) {
				if (j != k) {
					polygon = clip(polygon, planes.get(j));
				}
			}
			polygon = clean(polygon);
			if (polygon.size() < 3) {
				continue;
			}
			double[][] vertices = polygon.toArray(new double[0][]);
			if (0.5 * length(newell(vertices)) < 1.0e-7) {
				continue;
			}
			faces.add(new Face(vertices, n, boundary(n, offset)));
		}
		return faces;
	}

	private static boolean duplicatePlane(List<double[]> planes, int k) {
		double[] a = normalized(planes.get(k));
		for (int j = 0; j < k; j++) {
			double[] b = normalized(planes.get(j));
			if (Math.abs(a[0] - b[0]) < EPS && Math.abs(a[1] - b[1]) < EPS && Math.abs(a[2] - b[2]) < EPS && Math.abs(a[3] - b[3]) < EPS) {
				return true;
			}
		}
		return false;
	}

	private static double[] normalized(double[] h) {
		double norm = Math.sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2]);
		return new double[] {h[0] / norm, h[1] / norm, h[2] / norm, h[3] / norm};
	}

	/** Grand carré du plan {@code n·x = offset}, antihoraire vu du côté de {@code n}. */
	private static List<double[]> planeSquare(double[] n, double offset) {
		double[] origin = {n[0] * offset, n[1] * offset, n[2] * offset};
		// Axe de référence le moins aligné sur la normale.
		int smallest = 0;
		for (int i = 1; i < 3; i++) {
			if (Math.abs(n[i]) < Math.abs(n[smallest])) {
				smallest = i;
			}
		}
		double[] e = new double[3];
		e[smallest] = 1.0;
		double[] t1 = cross(e, n);
		double l1 = length(t1);
		t1 = new double[] {t1[0] / l1, t1[1] / l1, t1[2] / l1};
		double[] t2 = cross(n, t1);
		double s = 8.0;
		List<double[]> square = new ArrayList<>(4);
		double[][] signs = {{1, 1}, {-1, 1}, {-1, -1}, {1, -1}};
		for (double[] sign : signs) {
			square.add(new double[] {
				origin[0] + s * (sign[0] * t1[0] + sign[1] * t2[0]),
				origin[1] + s * (sign[0] * t1[1] + sign[1] * t2[1]),
				origin[2] + s * (sign[0] * t1[2] + sign[1] * t2[2])});
		}
		return square;
	}

	/** Découpage de Sutherland-Hodgman par le demi-espace {@code a·x ≤ d}. */
	private static List<double[]> clip(List<double[]> polygon, double[] h) {
		List<double[]> out = new ArrayList<>(polygon.size() + 2);
		double norm = Math.sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2]);
		int n = polygon.size();
		for (int i = 0; i < n; i++) {
			double[] cur = polygon.get(i);
			double[] next = polygon.get((i + 1) % n);
			double sc = (h[0] * cur[0] + h[1] * cur[1] + h[2] * cur[2] - h[3]) / norm;
			double sn = (h[0] * next[0] + h[1] * next[1] + h[2] * next[2] - h[3]) / norm;
			boolean curIn = sc <= EPS;
			boolean nextIn = sn <= EPS;
			if (curIn) {
				out.add(cur);
			}
			if (curIn != nextIn) {
				double t = sc / (sc - sn);
				out.add(new double[] {cur[0] + (next[0] - cur[0]) * t, cur[1] + (next[1] - cur[1]) * t, cur[2] + (next[2] - cur[2]) * t});
			}
		}
		return out;
	}

	/** Sommets ramenés sur la grille, doublons consécutifs et sommets alignés retirés. */
	private static List<double[]> clean(List<double[]> polygon) {
		List<double[]> snapped = new ArrayList<>(polygon.size());
		for (double[] v : polygon) {
			double[] s = v.clone();
			for (int i = 0; i < 3; i++) {
				double q = Math.round(s[i] * SNAP) / SNAP;
				if (Math.abs(q - s[i]) < 1.0e-7) {
					s[i] = q == 0.0 ? 0.0 : q;
				}
			}
			if (snapped.isEmpty() || !samePoint(snapped.getLast(), s)) {
				snapped.add(s);
			}
		}
		while (snapped.size() > 1 && samePoint(snapped.getFirst(), snapped.getLast())) {
			snapped.removeLast();
		}
		return removeCollinear(snapped);
	}

	private static List<double[]> removeCollinear(List<double[]> polygon) {
		List<double[]> result = new ArrayList<>(polygon);
		boolean changed = true;
		while (changed && result.size() >= 3) {
			changed = false;
			for (int i = 0; i < result.size(); i++) {
				double[] prev = result.get((i + result.size() - 1) % result.size());
				double[] cur = result.get(i);
				double[] next = result.get((i + 1) % result.size());
				if (length(cross(sub(cur, prev), sub(next, cur))) < 1.0e-9) {
					result.remove(i);
					changed = true;
					break;
				}
			}
		}
		return result;
	}

	private static @Nullable Direction boundary(double[] n, double offset) {
		for (Direction direction : Direction.values()) {
			double dot = n[0] * direction.getStepX() + n[1] * direction.getStepY() + n[2] * direction.getStepZ();
			if (dot > 1.0 - 1.0e-9) {
				double plane = direction.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1.0 : 0.0;
				return Math.abs(offset - plane) < 1.0e-9 ? direction : null;
			}
		}
		return null;
	}

	/** Fusionne les faces coplanaires de même normale qui partagent une arête, si leur union reste convexe. */
	private static List<Face> mergeCoplanar(List<Face> faces) {
		List<Face> result = new ArrayList<>(faces);
		boolean merged = true;
		while (merged) {
			merged = false;
			search:
			for (int i = 0; i < result.size(); i++) {
				for (int j = i + 1; j < result.size(); j++) {
					Face a = result.get(i);
					Face b = result.get(j);
					if (dot(a.normal(), b.normal()) < 1.0 - 1.0e-9 || Math.abs(dot(a.normal(), a.vertices()[0]) - dot(b.normal(), b.vertices()[0])) > 1.0e-9) {
						continue;
					}
					double[][] union = mergeAlongEdge(a.vertices(), b.vertices());
					if (union != null && convex(union, a.normal())) {
						result.set(i, new Face(union, a.normal(), a.boundary()));
						result.remove(j);
						merged = true;
						break search;
					}
				}
			}
		}
		return result;
	}

	/** Union de deux polygones antihoraires qui partagent une arête (parcourue en sens inverse), ou null. */
	private static double @Nullable [][] mergeAlongEdge(double[][] a, double[][] b) {
		for (int i = 0; i < a.length; i++) {
			double[] u = a[i];
			double[] v = a[(i + 1) % a.length];
			for (int j = 0; j < b.length; j++) {
				if (samePoint(b[j], v) && samePoint(b[(j + 1) % b.length], u)) {
					List<double[]> loop = new ArrayList<>();
					// a de v jusqu'à u (en passant par ses autres sommets), puis b de u jusqu'à v.
					for (int k = 0; k < a.length; k++) {
						loop.add(a[(i + 1 + k) % a.length]);
					}
					for (int k = 2; k < b.length; k++) {
						loop.add(b[(j + k) % b.length]);
					}
					List<double[]> cleaned = removeCollinear(loop);
					return cleaned.toArray(new double[0][]);
				}
			}
		}
		return null;
	}

	private static boolean convex(double[][] polygon, double[] normal) {
		int n = polygon.length;
		for (int i = 0; i < n; i++) {
			double[] e1 = sub(polygon[(i + 1) % n], polygon[i]);
			double[] e2 = sub(polygon[(i + 2) % n], polygon[(i + 1) % n]);
			if (dot(cross(e1, e2), normal) < -1.0e-9) {
				return false;
			}
		}
		return true;
	}

	// --- Outils vectoriels --------------------------------------------------------------------------

	/** Normale de Newell (non normalisée, longueur = 2 × aire), robuste aux sommets dupliqués. */
	public static double[] newell(double[][] polygon) {
		double[] n = new double[3];
		for (int i = 0; i < polygon.length; i++) {
			double[] c = polygon[i];
			double[] d = polygon[(i + 1) % polygon.length];
			n[0] += (c[1] - d[1]) * (c[2] + d[2]);
			n[1] += (c[2] - d[2]) * (c[0] + d[0]);
			n[2] += (c[0] - d[0]) * (c[1] + d[1]);
		}
		return n;
	}

	/** Direction la plus proche d'un vecteur (départage dans l'ordre de {@link Direction#values()}, comme {@code FaceBakery}). */
	public static Direction nearestDirection(double[] v) {
		Direction best = Direction.UP;
		double bestDot = Double.NEGATIVE_INFINITY;
		for (Direction direction : Direction.values()) {
			double d = v[0] * direction.getStepX() + v[1] * direction.getStepY() + v[2] * direction.getStepZ();
			if (d > bestDot + 1.0e-9) {
				bestDot = d;
				best = direction;
			}
		}
		return best;
	}

	static double dot(double[] a, double[] b) {
		return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
	}

	static double[] cross(double[] a, double[] b) {
		return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
	}

	static double[] sub(double[] a, double[] b) {
		return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
	}

	static double length(double[] a) {
		return Math.sqrt(dot(a, a));
	}

	static boolean samePoint(double[] a, double[] b) {
		return Math.abs(a[0] - b[0]) < 1.0e-7 && Math.abs(a[1] - b[1]) < 1.0e-7 && Math.abs(a[2] - b[2]) < 1.0e-7;
	}

	/** Clé d'un point quantifié au 1/1024 (internement des sommets). */
	static long key(double[] p) {
		long qx = Math.round(p[0] * 1024.0) & 0x1FFFFF;
		long qy = Math.round(p[1] * 1024.0) & 0x1FFFFF;
		long qz = Math.round(p[2] * 1024.0) & 0x1FFFFF;
		return qx << 42 | qy << 21 | qz;
	}

	private static boolean sameVertexSet(double[][] a, double[][] b) {
		if (a.length != b.length) {
			return false;
		}
		for (double[] p : a) {
			boolean found = false;
			for (double[] q : b) {
				if (samePoint(p, q)) {
					found = true;
					break;
				}
			}
			if (!found) {
				return false;
			}
		}
		return true;
	}
}
