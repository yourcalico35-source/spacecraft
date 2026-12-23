package com.spacecraft.content.block.armor.shape;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Direction;

/**
 * Profils exacts des faces posées sur le cube (ARMOR_SHAPES_DESIGN §5.1) : pour chaque forme orientée et chaque face du
 * cube, le polygone 2D de sa face dans les coordonnées du plan partagé avec le voisin (axe X : (y, z) ; Y : (x, z) ; Z :
 * (x, y)), pour que la face et celle d'en face se comparent directement. Les profils sont internés en identifiants
 * ({@link #NONE}, {@link #FULL}, partiels) et une table de couverture précalculée répond en temps constant au masquage
 * exact entre formes ({@code skipRendering}), à la coque et à l'étanchéité (faces pleines).
 */
public final class ShapeProfiles {
	/** Pas de face sur ce côté. */
	public static final int NONE = 0;
	/** Face pleine (carré unité). */
	public static final int FULL = 1;
	private static final double EPS = 1.0e-9;

	private ShapeProfiles() {
	}

	/** Profil de la face {@code direction} de la forme orientée. */
	public static int profile(ArmorShape shape, ShapeOrientation orientation, Direction direction) {
		return Tables.PROFILE[shape.ordinal()][orientation.ordinal()][direction.ordinal()];
	}

	/** Le profil {@code coverer} recouvre-t-il entièrement le profil {@code covered} (à ε près) ? */
	public static boolean covers(int coverer, int covered) {
		return Tables.COVERS[coverer][covered];
	}

	/** Masque des faces pleines (bit {@code 1 << Direction#get3DDataValue()}), celles qui sont étanches. */
	public static int fullFaceMask(ArmorShape shape, ShapeOrientation orientation) {
		int mask = 0;
		for (Direction direction : Direction.values()) {
			if (profile(shape, orientation, direction) == FULL) {
				mask |= 1 << direction.get3DDataValue();
			}
		}
		return mask;
	}

	/** Nombre de profils distincts (aucun et plein compris). */
	public static int count() {
		return Tables.POLYGONS.size();
	}

	/** Polygone 2D d'un profil (antihoraire dans ses coordonnées planes ; vide pour {@link #NONE}). */
	public static double[][] polygon(int profile) {
		return Tables.POLYGONS.get(profile);
	}

	/** Coordonnées planes d'un point 3D pour un axe ({@code (y, z)}, {@code (x, z)} ou {@code (x, y)}). */
	public static double[] planar(double[] p, Direction.Axis axis) {
		return switch (axis) {
			case X -> new double[] {p[1], p[2]};
			case Y -> new double[] {p[0], p[2]};
			case Z -> new double[] {p[0], p[1]};
		};
	}

	/** Point 2D dans le polygone convexe antihoraire (au sens large, à ε près) ? */
	public static boolean inside(double[][] polygon, double u, double v) {
		int n = polygon.length;
		if (n < 3) {
			return false;
		}
		for (int i = 0; i < n; i++) {
			double[] a = polygon[i];
			double[] b = polygon[(i + 1) % n];
			double cross = (b[0] - a[0]) * (v - a[1]) - (b[1] - a[1]) * (u - a[0]);
			if (cross < -EPS) {
				return false;
			}
		}
		return true;
	}

	private static double[][] counterClockwise(double[][] polygon) {
		double area = 0.0;
		for (int i = 0; i < polygon.length; i++) {
			double[] a = polygon[i];
			double[] b = polygon[(i + 1) % polygon.length];
			area += a[0] * b[1] - b[0] * a[1];
		}
		if (area >= 0) {
			return polygon;
		}
		double[][] reversed = new double[polygon.length][];
		for (int i = 0; i < polygon.length; i++) {
			reversed[i] = polygon[polygon.length - 1 - i];
		}
		return reversed;
	}

	/** Clé d'internement : sommets quantifiés au 1/1024 et triés (un polygone convexe est déterminé par ses sommets). */
	private static String key(double[][] polygon) {
		long[] keys = new long[polygon.length];
		for (int i = 0; i < polygon.length; i++) {
			keys[i] = Math.round(polygon[i][0] * 1024.0) << 20 | Math.round(polygon[i][1] * 1024.0) & 0xFFFFF;
		}
		Arrays.sort(keys);
		return Arrays.toString(keys);
	}

	/** Tables calculées au premier accès. */
	private static final class Tables {
		static final List<double[][]> POLYGONS = new ArrayList<>();
		static final int[][][] PROFILE = new int[ArmorShape.values().length][ShapeOrientation.values().length][Direction.values().length];
		static final boolean[][] COVERS;

		static {
			Map<String, Integer> ids = new HashMap<>();
			POLYGONS.add(new double[0][]);
			ids.put("NONE", NONE);
			double[][] full = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
			POLYGONS.add(full);
			ids.put(key(full), FULL);
			for (ArmorShape shape : ArmorShape.values()) {
				for (ShapeOrientation orientation : ShapeOrientation.values()) {
					ShapeGeometry geometry = shape.geometry(orientation);
					for (Direction direction : Direction.values()) {
						ShapeGeometry.Face face = geometry.boundaryFace(direction);
						if (face == null) {
							PROFILE[shape.ordinal()][orientation.ordinal()][direction.ordinal()] = NONE;
							continue;
						}
						double[][] polygon = new double[face.size()][];
						for (int i = 0; i < polygon.length; i++) {
							polygon[i] = planar(face.vertices()[i], direction.getAxis());
						}
						polygon = counterClockwise(polygon);
						String key = key(polygon);
						Integer id = ids.get(key);
						if (id == null) {
							id = POLYGONS.size();
							POLYGONS.add(polygon);
							ids.put(key, id);
						}
						PROFILE[shape.ordinal()][orientation.ordinal()][direction.ordinal()] = id;
					}
				}
			}
			int count = POLYGONS.size();
			COVERS = new boolean[count][count];
			for (int b = 0; b < count; b++) {
				for (int a = 0; a < count; a++) {
					COVERS[b][a] = coversExactly(POLYGONS.get(b), POLYGONS.get(a), b, a);
				}
			}
		}

		private static boolean coversExactly(double[][] coverer, double[][] covered, int b, int a) {
			if (a == NONE) {
				return true;
			}
			if (b == NONE) {
				return false;
			}
			if (b == FULL) {
				return true;
			}
			for (double[] p : covered) {
				if (!inside(coverer, p[0], p[1])) {
					return false;
				}
			}
			return true;
		}
	}
}
