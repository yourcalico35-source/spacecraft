package com.spacecraft.content.block.armor.shape;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Échantillons de coque des formes d'armure (ARMOR_SHAPES_DESIGN, décision 4) : la forme qui touche est échantillonnée sur
 * ses <b>polygones exacts</b>, pas sur son cube englobant ni sur ses marches de voxels. Un parallélogramme (face de cube,
 * dessus incliné d'une pente) reçoit une grille régulière de pas ≤ {@value #SPACING} (la même que {@code HullSampler} pour
 * une face de cube) ; un autre polygone, une grille barycentrique par triangle de l'éventail, n = ⌈arête la plus longue /
 * {@value #SPACING}⌉. Les faces posées sur le cube gardent leur côté et leur profil : {@code HullSampler} saute celles que le
 * voisin recouvre.
 */
public final class ShapeSampling {
	/** Écart maximal visé entre deux échantillons (blocs), celui de {@code HullSampler}. */
	public static final double SPACING = 0.5;

	/** Échantillons d'une face : côté du cube ({@code null} : face inclinée ou intérieure), profil, points (x, y, z à la suite). */
	public record FaceSamples(@Nullable Direction boundary, int profile, double[] points) {
		public int count() {
			return points.length / 3;
		}
	}

	private ShapeSampling() {
	}

	/** Échantillons de la forme orientée, face par face (coordonnées relatives au bloc). */
	public static FaceSamples[] samples(ArmorShape shape, ShapeOrientation orientation) {
		return Tables.SAMPLES[shape.ordinal()][orientation.ordinal()];
	}

	/** Points d'un polygone convexe : grille régulière pour un parallélogramme, barycentrique par triangle sinon. */
	public static double[] sample(double[][] polygon) {
		Map<Long, double[]> points = new LinkedHashMap<>();
		if (polygon.length == 4 && parallelogram(polygon)) {
			double[] o = polygon[0];
			double[] eu = ShapeGeometry.sub(polygon[1], o);
			double[] ev = ShapeGeometry.sub(polygon[3], o);
			int nu = Math.max(1, (int) Math.ceil(ShapeGeometry.length(eu) / SPACING - 1.0e-9));
			int nv = Math.max(1, (int) Math.ceil(ShapeGeometry.length(ev) / SPACING - 1.0e-9));
			for (int i = 0; i <= nu; i++) {
				for (int j = 0; j <= nv; j++) {
					add(points, new double[] {
						o[0] + eu[0] * i / nu + ev[0] * j / nv,
						o[1] + eu[1] * i / nu + ev[1] * j / nv,
						o[2] + eu[2] * i / nu + ev[2] * j / nv});
				}
			}
		} else {
			for (int t = 1; t + 1 < polygon.length; t++) {
				double[] a = polygon[0];
				double[] b = polygon[t];
				double[] c = polygon[t + 1];
				double longest = Math.max(ShapeGeometry.length(ShapeGeometry.sub(b, a)),
					Math.max(ShapeGeometry.length(ShapeGeometry.sub(c, b)), ShapeGeometry.length(ShapeGeometry.sub(a, c))));
				int n = Math.max(1, (int) Math.ceil(longest / SPACING - 1.0e-9));
				for (int i = 0; i <= n; i++) {
					for (int j = 0; i + j <= n; j++) {
						int k = n - i - j;
						add(points, new double[] {
							(a[0] * i + b[0] * j + c[0] * k) / n,
							(a[1] * i + b[1] * j + c[1] * k) / n,
							(a[2] * i + b[2] * j + c[2] * k) / n});
					}
				}
			}
		}
		double[] flat = new double[points.size() * 3];
		int index = 0;
		for (double[] p : points.values()) {
			flat[index++] = p[0];
			flat[index++] = p[1];
			flat[index++] = p[2];
		}
		return flat;
	}

	private static void add(Map<Long, double[]> points, double[] p) {
		points.putIfAbsent(ShapeGeometry.key(p), p);
	}

	private static boolean parallelogram(double[][] q) {
		// a + c = b + d.
		for (int axis = 0; axis < 3; axis++) {
			if (Math.abs(q[0][axis] + q[2][axis] - q[1][axis] - q[3][axis]) > 1.0e-9) {
				return false;
			}
		}
		return true;
	}

	/** Tables calculées au premier accès. */
	private static final class Tables {
		static final FaceSamples[][][] SAMPLES = new FaceSamples[ArmorShape.values().length][ShapeOrientation.values().length][];

		static {
			for (ArmorShape shape : ArmorShape.values()) {
				for (ShapeOrientation orientation : ShapeOrientation.values()) {
					List<FaceSamples> faces = new ArrayList<>();
					for (ShapeGeometry.Face face : shape.geometry(orientation).faces()) {
						int profile = face.boundary() == null ? ShapeProfiles.NONE : ShapeProfiles.profile(shape, orientation, face.boundary());
						faces.add(new FaceSamples(face.boundary(), profile, sample(face.vertices())));
					}
					SAMPLES[shape.ordinal()][orientation.ordinal()] = faces.toArray(new FaceSamples[0]);
				}
			}
		}
	}
}
