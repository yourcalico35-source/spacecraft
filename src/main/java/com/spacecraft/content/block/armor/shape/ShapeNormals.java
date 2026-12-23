package com.spacecraft.content.block.armor.shape;

import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Normales inclinées du catalogue (ARMOR_SHAPES_DESIGN, décision 3, « maillage des vaisseaux ») : toutes les normales des
 * faces qui ne sont pas perpendiculaires à un axe, pour toutes les formes et les 24 rotations, dans un ordre fixe. Le
 * maillage des vaisseaux range un quad incliné sous l'indice d'ombrage {@code 7 + index} ; la table étant fermée par les
 * rotations, la fusion de deux vaisseaux tourne ces indices ({@link #rotatedIndex}). Elle doit tenir dans un {@code byte}
 * (indice d'ombrage ≤ 127).
 */
public final class ShapeNormals {
	private static final double MATCH = 0.9999;

	private ShapeNormals() {
	}

	/** Nombre de normales inclinées. */
	public static int count() {
		return Tables.NORMALS.size();
	}

	/** Normale unitaire d'indice {@code index} (copie). */
	public static double[] normal(int index) {
		return Tables.NORMALS.get(index).clone();
	}

	/** Composantes de la normale {@code index}, sans copie (lues à chaque image par l'ombrage des vaisseaux). */
	public static double x(int index) {
		return Tables.FLAT[index * 3];
	}

	public static double y(int index) {
		return Tables.FLAT[index * 3 + 1];
	}

	public static double z(int index) {
		return Tables.FLAT[index * 3 + 2];
	}

	/** Indice de la normale (unitaire ou non) la plus proche à {@value #MATCH} près du cosinus, ou −1. */
	public static int index(double x, double y, double z) {
		double length = Math.sqrt(x * x + y * y + z * z);
		if (length < 1.0e-12) {
			return -1;
		}
		List<double[]> normals = Tables.NORMALS;
		for (int i = 0; i < normals.size(); i++) {
			double[] n = normals.get(i);
			if ((n[0] * x + n[1] * y + n[2] * z) / length > MATCH) {
				return i;
			}
		}
		return -1;
	}

	/** Indice de la normale {@code index} tournée par {@code rotation}. */
	public static int rotatedIndex(int index, AxisRotation rotation) {
		return Tables.ROTATED[index][rotation.index()];
	}

	/** Tables calculées au premier accès. */
	private static final class Tables {
		static final List<double[]> NORMALS = new ArrayList<>();
		static final int[][] ROTATED;
		/** Composantes à la suite (x, y, z par normale). */
		static final double[] FLAT;

		static {
			for (ArmorShape shape : ArmorShape.values()) {
				for (ShapeGeometry.Face face : shape.geometry().faces()) {
					if (face.axisAligned()) {
						continue;
					}
					for (AxisRotation rotation : AxisRotation.ALL) {
						double[] n = ShapeGeometry.rotate(rotation, face.normal()[0], face.normal()[1], face.normal()[2]);
						boolean known = false;
						for (double[] m : NORMALS) {
							if (ShapeGeometry.dot(m, n) > MATCH) {
								known = true;
								break;
							}
						}
						if (!known) {
							NORMALS.add(n);
						}
					}
				}
			}
			// Ordre fixe, indépendant de l'ordre de découverte.
			NORMALS.sort(Comparator.<double[]>comparingDouble(n -> -n[1]).thenComparingDouble(n -> n[0]).thenComparingDouble(n -> n[2]));
			ROTATED = new int[NORMALS.size()][AxisRotation.ALL.size()];
			for (int i = 0; i < NORMALS.size(); i++) {
				double[] n = NORMALS.get(i);
				for (AxisRotation rotation : AxisRotation.ALL) {
					double[] r = ShapeGeometry.rotate(rotation, n[0], n[1], n[2]);
					int j = index(r[0], r[1], r[2]);
					if (j < 0) {
						throw new IllegalStateException("table des normales non fermée par les rotations");
					}
					ROTATED[i][rotation.index()] = j;
				}
			}
			FLAT = new double[NORMALS.size() * 3];
			for (int i = 0; i < NORMALS.size(); i++) {
				System.arraycopy(NORMALS.get(i), 0, FLAT, i * 3, 3);
			}
			if (7 + NORMALS.size() > 127) {
				throw new IllegalStateException("trop de normales inclinées pour un indice d'ombrage sur un octet : " + NORMALS.size());
			}
		}
	}
}
