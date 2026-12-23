package com.spacecraft.content.block.armor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeSampling;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Échantillons de coque des formes (ARMOR_SHAPES_DESIGN, décision 4, §9) : sur les faces (à moins de 1/64), rayon de
 * couverture ≤ 0,36 (tout point d'une face est à moins de 0,36 d'un échantillon de cette face), indépendants de
 * l'orientation à la rotation près ; une face inclinée de 1 × √2 en a 12, une face de cube 9.
 */
class ShapeSamplingTest {
	@Test
	void samplesLieOnTheirFaceAndCoverIt() {
		Random random = new Random(2026_10_29L);
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				List<ShapeGeometry.Face> faces = shape.geometry(orientation).faces();
				ShapeSampling.FaceSamples[] samples = ShapeSampling.samples(shape, orientation);
				assertEquals(faces.size(), samples.length);
				for (int f = 0; f < faces.size(); f++) {
					ShapeGeometry.Face face = faces.get(f);
					double[] points = samples[f].points();
					assertEquals(face.boundary(), samples[f].boundary());
					for (int i = 0; i < points.length; i += 3) {
						double[] n = face.normal();
						double[] p0 = face.vertices()[0];
						double distance = n[0] * (points[i] - p0[0]) + n[1] * (points[i + 1] - p0[1]) + n[2] * (points[i + 2] - p0[2]);
						assertTrue(Math.abs(distance) < 1.0 / 64, shape + " : échantillon hors du plan");
						assertTrue(shape.geometry(orientation).contains(points[i], points[i + 1], points[i + 2], 1.0e-9), shape + " : échantillon hors forme");
					}
					// Points aléatoires de la face : échantillon le plus proche à ≤ 0,36.
					double[][] v = face.vertices();
					for (int trial = 0; trial < 200; trial++) {
						int t = 1 + random.nextInt(v.length - 2);
						double a = random.nextDouble();
						double b = random.nextDouble();
						if (a + b > 1) {
							a = 1 - a;
							b = 1 - b;
						}
						double[] p = new double[3];
						for (int k = 0; k < 3; k++) {
							p[k] = v[0][k] + a * (v[t][k] - v[0][k]) + b * (v[t + 1][k] - v[0][k]);
						}
						double best = Double.POSITIVE_INFINITY;
						for (int i = 0; i < points.length; i += 3) {
							double dx = points[i] - p[0], dy = points[i + 1] - p[1], dz = points[i + 2] - p[2];
							best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz));
						}
						assertTrue(best <= 0.36, shape + " " + orientation + " : rayon de couverture " + best);
					}
				}
			}
		}
	}

	@Test
	void samplesFollowTheRotation() {
		for (ArmorShape shape : ArmorShape.values()) {
			ShapeSampling.FaceSamples[] canonical = ShapeSampling.samples(shape, ShapeOrientation.NORTH_UP);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ShapeSampling.FaceSamples[] rotated = ShapeSampling.samples(shape, orientation);
				for (int f = 0; f < canonical.length; f++) {
					double[] a = canonical[f].points();
					double[] b = rotated[f].points();
					assertEquals(a.length, b.length, shape + " " + orientation + " : nombre d'échantillons");
					for (int i = 0; i < a.length; i += 3) {
						double[] expected = ShapeGeometry.rotatePoint(orientation.rotation(), new double[] {a[i], a[i + 1], a[i + 2]});
						assertEquals(expected[0], b[i], 1.0e-9);
						assertEquals(expected[1], b[i + 1], 1.0e-9);
						assertEquals(expected[2], b[i + 2], 1.0e-9);
					}
				}
			}
		}
	}

	@Test
	void slopeCounts() {
		ShapeSampling.FaceSamples[] slope = ShapeSampling.samples(ArmorShape.SLOPE_1X1, ShapeOrientation.NORTH_UP);
		List<ShapeGeometry.Face> faces = ArmorShape.SLOPE_1X1.geometry().faces();
		for (int f = 0; f < faces.size(); f++) {
			if (faces.get(f).boundary() == null) {
				assertEquals(12, slope[f].count(), "face inclinée 1 × √2");
			} else if (Math.abs(faces.get(f).area() - 1.0) < 1.0e-9) {
				assertEquals(9, slope[f].count(), "face pleine");
			}
		}
	}
}
