package com.spacecraft.pressure;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Partie pleine d'une face de case qui ne la ferme pas à elle seule : tranche d'une dalle, flanc d'une pente, montant d'un
 * bloc réduit (P7_DESIGN §3.3). C'est une réunion de polygones convexes, dans les coordonnées du plan partagé avec la case
 * voisine (axe X : (y, z) ; Y : (x, z) ; Z : (x, y)) : deux faces qui se touchent se comparent sans conversion.
 *
 * <p>{@link #closesWith} est exact : le carré de la face est découpé par les polygones des deux côtés et il ne doit rien en
 * rester. Nos formes donnent leurs vrais polygones (un flanc de pente est un triangle, pas l'escalier de sa collision) ; les
 * autres blocs, les rectangles de leur forme de collision, avec la même réponse que {@code Shapes#faceShapeOccludes}.
 *
 * <p>Immuable et internée par contenu : la tranche d'un demi-bloc d'armure et celle d'une dalle de pierre sont la même
 * instance, donc remplacer l'un par l'autre ne recalcule aucune pièce.
 */
public final class AirtightFace {
	/** Aire (en faces) sous laquelle un reste n'est pas un trou : l'arrondi des calculs, comme la tolérance de vanilla. */
	private static final double TOLERANCE = 1.0e-7;
	/** Aire sous laquelle un morceau de découpe est oublié. */
	private static final double SLIVER = 1.0e-12;
	private static final double[][] SQUARE = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
	private static final Map<String, AirtightFace> INTERNED = new ConcurrentHashMap<>();

	private final double[][][] parts;
	/** Somme des aires des polygones : au moins l'aire couverte. */
	private final double area;

	private AirtightFace(double[][][] parts) {
		this.parts = parts;
		double sum = 0.0;
		for (double[][] part : parts) {
			sum += area(part);
		}
		this.area = sum;
	}

	/** Face faite de ces polygones convexes (sommets dans un sens ou dans l'autre), ou null s'ils ne couvrent rien. */
	public static @Nullable AirtightFace of(double[][]... polygons) {
		List<double[][]> parts = new ArrayList<>(polygons.length);
		for (double[][] polygon : polygons) {
			double area = polygon.length < 3 ? 0.0 : area(polygon);
			if (Math.abs(area) > SLIVER) {
				parts.add(area > 0.0 ? polygon : reversed(polygon));
			}
		}
		if (parts.isEmpty()) {
			return null;
		}
		return INTERNED.computeIfAbsent(key(parts), key -> new AirtightFace(parts.toArray(double[][][]::new)));
	}

	/** Face d'une forme de collision ({@code VoxelShape#getFaceShape}) vue le long de l'axe {@code axis}, ou null si elle est vide. */
	public static @Nullable AirtightFace of(VoxelShape face, Direction.Axis axis) {
		Direction.Axis u = axis == Direction.Axis.X ? Direction.Axis.Y : Direction.Axis.X;
		Direction.Axis v = axis == Direction.Axis.Z ? Direction.Axis.Y : Direction.Axis.Z;
		List<double[][]> rectangles = new ArrayList<>();
		for (AABB box : face.toAabbs()) {
			double u0 = Math.max(0.0, box.min(u));
			double u1 = Math.min(1.0, box.max(u));
			double v0 = Math.max(0.0, box.min(v));
			double v1 = Math.min(1.0, box.max(v));
			if (u1 > u0 && v1 > v0) {
				rectangles.add(new double[][] {{u0, v0}, {u1, v0}, {u1, v1}, {u0, v1}});
			}
		}
		return of(rectangles.toArray(double[][][]::new));
	}

	/** Les parties pleines des deux faces, réunies, couvrent-elles toute la face ? */
	public boolean closesWith(AirtightFace other) {
		if (!mayCloseWith(other)) {
			return false;
		}
		List<double[][]> rest = Collections.singletonList(SQUARE);
		for (double[][][] side : List.of(parts, other.parts)) {
			for (double[][] part : side) {
				List<double[][]> next = new ArrayList<>();
				for (double[][] piece : rest) {
					subtract(piece, part, next);
				}
				rest = next;
			}
		}
		double hole = 0.0;
		for (double[][] piece : rest) {
			hole += area(piece);
		}
		return hole <= TOLERANCE;
	}

	/**
	 * Rejet immédiat de la plupart des couples : trop peu de matière à elles deux, ou la même face des deux côtés, qui ne couvre
	 * alors tout que si elle le fait seule (collision d'un autre mod qui dépasse sa case).
	 */
	boolean mayCloseWith(AirtightFace other) {
		return (this == other ? area : area + other.area) >= 1.0 - TOLERANCE;
	}

	/** Ajoute à {@code out} les morceaux convexes de {@code piece} hors du polygone convexe {@code part}. */
	private static void subtract(double[][] piece, double[][] part, List<double[][]> out) {
		double[][] inside = piece;
		for (int i = 0; i < part.length; i++) {
			double[] a = part[i];
			double[] b = part[(i + 1) % part.length];
			double[][] outside = clip(inside, b, a);
			if (area(outside) > SLIVER) {
				out.add(outside);
			}
			inside = clip(inside, a, b);
			if (area(inside) <= SLIVER) {
				return;
			}
		}
	}

	/** Partie du polygone convexe à gauche de la droite {@code a → b}. */
	private static double[][] clip(double[][] polygon, double[] a, double[] b) {
		List<double[]> kept = new ArrayList<>(polygon.length + 1);
		for (int i = 0; i < polygon.length; i++) {
			double[] p = polygon[i];
			double[] q = polygon[(i + 1) % polygon.length];
			double sideP = side(a, b, p);
			double sideQ = side(a, b, q);
			if (sideP >= 0.0) {
				kept.add(p);
			}
			if (sideP > 0.0 && sideQ < 0.0 || sideP < 0.0 && sideQ > 0.0) {
				double t = sideP / (sideP - sideQ);
				kept.add(new double[] {p[0] + t * (q[0] - p[0]), p[1] + t * (q[1] - p[1])});
			}
		}
		return kept.toArray(double[][]::new);
	}

	private static double side(double[] a, double[] b, double[] p) {
		return (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0]);
	}

	/** Aire signée, positive pour des sommets antihoraires. */
	private static double area(double[][] polygon) {
		double twice = 0.0;
		for (int i = 0; i < polygon.length; i++) {
			double[] a = polygon[i];
			double[] b = polygon[(i + 1) % polygon.length];
			twice += a[0] * b[1] - b[0] * a[1];
		}
		return twice / 2.0;
	}

	private static double[][] reversed(double[][] polygon) {
		double[][] reversed = new double[polygon.length][];
		for (int i = 0; i < polygon.length; i++) {
			reversed[i] = polygon[polygon.length - 1 - i];
		}
		return reversed;
	}

	/** Clé d'internement : un polygone convexe est déterminé par ses sommets, une face par ses polygones, dans n'importe quel ordre. */
	private static String key(List<double[][]> parts) {
		String[] keys = new String[parts.size()];
		for (int i = 0; i < keys.length; i++) {
			double[][] part = parts.get(i);
			long[] vertices = new long[part.length];
			for (int j = 0; j < vertices.length; j++) {
				vertices[j] = quantize(part[j][0]) << 32 | quantize(part[j][1]);
			}
			Arrays.sort(vertices);
			keys[i] = Arrays.toString(vertices);
		}
		Arrays.sort(keys);
		return String.join(";", keys);
	}

	/** Coordonnée au 2⁻²⁴ (sous la tolérance de vanilla, 1e-7). */
	private static long quantize(double coordinate) {
		return Math.round(coordinate * (1 << 24));
	}

	@Override
	public String toString() {
		return "AirtightFace" + Arrays.deepToString(parts);
	}
}
