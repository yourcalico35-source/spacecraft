package com.spacecraft.content.block.armor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeQuads;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Géométrie des formes d'armure (ARMOR_SHAPES_DESIGN §9) : variété fermée, normales sortantes, sommets dans les
 * demi-espaces, faces posées sur leur plan, volume par le flux = volume déclaré, et quads de rendu dont les sommets occupent
 * les coins de leur rectangle englobant dans l'ordre {@code FaceInfo}, pour toutes les orientations.
 */
class ShapeGeometryTest {
	private static final double EPS = 1.0e-9;

	@Test
	void declaredVolumesAndVertexCounts() {
		for (ArmorShape shape : ArmorShape.values()) {
			ShapeGeometry geometry = shape.geometry();
			assertEquals(shape.expectedVolume(), geometry.volume(), EPS, shape + " : volume");
			assertEquals(shape.expectedVertices(), geometry.vertices().length, shape + " : sommets");
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				assertEquals(shape.expectedVolume(), shape.geometry(orientation).volume(), EPS, shape + " " + orientation + " : volume");
			}
		}
	}

	/** Chaque arête orientée a exactement une inverse (variété fermée, orientation cohérente). */
	@Test
	void closedManifold() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				Map<String, Integer> edges = new HashMap<>();
				for (ShapeGeometry.Face face : shape.geometry(orientation).faces()) {
					double[][] v = face.vertices();
					for (int i = 0; i < v.length; i++) {
						String edge = key(v[i]) + ">" + key(v[(i + 1) % v.length]);
						edges.merge(edge, 1, Integer::sum);
					}
				}
				for (Map.Entry<String, Integer> entry : edges.entrySet()) {
					assertEquals(1, entry.getValue(), shape + " " + orientation + " : arête répétée " + entry.getKey());
					String[] ends = entry.getKey().split(">");
					assertEquals(1, edges.getOrDefault(ends[1] + ">" + ends[0], 0), shape + " " + orientation + " : arête sans inverse " + entry.getKey());
				}
			}
		}
	}

	/** Normale déclarée = normale de Newell, et elle sort : un point juste devant la face est dehors, juste derrière dedans. */
	@Test
	void outwardNormals() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ShapeGeometry geometry = shape.geometry(orientation);
				for (ShapeGeometry.Face face : geometry.faces()) {
					double[] n = ShapeGeometry.newell(face.vertices());
					double length = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
					double[] normal = face.normal();
					assertEquals(1.0, (n[0] * normal[0] + n[1] * normal[1] + n[2] * normal[2]) / length, 1.0e-9, shape + " : normale de Newell");
					double[] c = centroid(face.vertices());
					double step = 1.0e-4;
					assertFalse(geometry.contains(c[0] + normal[0] * step, c[1] + normal[1] * step, c[2] + normal[2] * step, 0.0),
						shape + " " + orientation + " : devant la face, dedans");
					assertTrue(geometry.contains(c[0] - normal[0] * step, c[1] - normal[1] * step, c[2] - normal[2] * step, 0.0),
						shape + " " + orientation + " : derrière la face, dehors");
				}
			}
		}
	}

	@Test
	void verticesInHalfSpacesAndBoundaryFacesOnTheirPlane() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ShapeGeometry geometry = shape.geometry(orientation);
				for (double[] v : geometry.vertices()) {
					assertTrue(geometry.contains(v[0], v[1], v[2], EPS), shape + " : sommet hors de la forme");
				}
				int[] perDirection = new int[6];
				for (ShapeGeometry.Face face : geometry.faces()) {
					assertTrue(face.size() >= 3, shape + " : face dégénérée");
					assertTrue(face.area() > 1.0e-6, shape + " : face d'aire nulle");
					Direction boundary = face.boundary();
					if (boundary == null) {
						continue;
					}
					perDirection[boundary.ordinal()]++;
					int axis = boundary.getAxis().ordinal();
					double plane = boundary.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1.0 : 0.0;
					for (double[] v : face.vertices()) {
						assertEquals(plane, v[axis], EPS, shape + " : face posée hors de son plan");
					}
				}
				for (Direction direction : Direction.values()) {
					assertTrue(perDirection[direction.ordinal()] <= 1, shape + " " + orientation + " : deux faces posées sur " + direction);
				}
			}
		}
	}

	/** Faces pleines et inclinées attendues de la forme canonique (tableau du § 4). */
	@Test
	void canonicalFacesMatchTheCatalogue() {
		assertFull(ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.NORTH);
		assertFull(ArmorShape.CORNER);
		assertFull(ArmorShape.INV_CORNER, Direction.DOWN, Direction.SOUTH, Direction.EAST);
		assertFull(ArmorShape.HALF_BLOCK, Direction.DOWN);
		assertFull(ArmorShape.SLOPE_2X1_BASE, Direction.DOWN, Direction.NORTH);
		assertFull(ArmorShape.SLOPE_2X1_TIP, Direction.DOWN);
		assertFull(ArmorShape.CORNER_2X1_BASE);
		assertFull(ArmorShape.CORNER_2X1_TIP);
		assertFull(ArmorShape.INV_CORNER_2X1_BASE, Direction.DOWN, Direction.NORTH, Direction.EAST);
		assertFull(ArmorShape.INV_CORNER_2X1_TIP, Direction.DOWN, Direction.EAST);
		assertFull(ArmorShape.SLOPED_CORNER, Direction.DOWN);
		assertFull(ArmorShape.INV_SLOPED_CORNER, Direction.DOWN, Direction.WEST, Direction.NORTH);
		// Noue : deux parties convexes, la face commune x = z supprimée, le dessous fusionné en un carré.
		assertEquals(2, ArmorShape.INV_SLOPED_CORNER.geometry().parts().length);
		assertEquals(7, ArmorShape.INV_SLOPED_CORNER.geometry().faces().size());
		assertEquals(5, ArmorShape.SLOPED_CORNER.geometry().faces().size());
		assertEquals(5, ArmorShape.SLOPE_1X1.geometry().faces().size());
		assertEquals(4, ArmorShape.CORNER.geometry().faces().size());
		assertEquals(7, ArmorShape.INV_CORNER.geometry().faces().size());
		assertEquals(6, ArmorShape.HALF_BLOCK.geometry().faces().size());
		assertNotNull(ArmorShape.HALF_BLOCK.geometry().faces().stream().filter(f -> f.boundary() == null && f.normal()[1] > 0.99).findAny().orElse(null),
			"dessus intérieur du demi-bloc");
	}

	private static void assertFull(ArmorShape shape, Direction... full) {
		List<Direction> expected = List.of(full);
		for (Direction direction : Direction.values()) {
			ShapeGeometry.Face face = shape.geometry().boundaryFace(direction);
			boolean isFull = face != null && Math.abs(face.area() - 1.0) < EPS;
			assertEquals(expected.contains(direction), isFull, shape + " : face pleine " + direction);
		}
	}

	/**
	 * Quads de rendu : leur aire totale est celle de la face, ils regardent du même côté, et chaque sommet est au coin
	 * {@code FaceInfo} de son rectangle englobant (projeté sur le plan de la direction).
	 */
	@Test
	void renderQuadsSitOnTheirBoundingRectangleCorners() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				for (ShapeGeometry.Face face : shape.geometry(orientation).faces()) {
					Direction direction = face.nearestDirection();
					List<double[][]> quads = ShapeQuads.quads(face.vertices(), direction);
					double area = 0.0;
					int axis = direction.getAxis().ordinal();
					for (double[][] quad : quads) {
						double[] n = ShapeGeometry.newell(quad);
						double quadArea = 0.5 * Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
						area += quadArea;
						double[] normal = face.normal();
						assertTrue(n[0] * normal[0] + n[1] * normal[1] + n[2] * normal[2] > 0, shape + " " + orientation + " : quad retourné");
						double[] min = {9, 9, 9};
						double[] max = {-9, -9, -9};
						for (double[] v : quad) {
							for (int i = 0; i < 3; i++) {
								min[i] = Math.min(min[i], v[i]);
								max[i] = Math.max(max[i], v[i]);
							}
							assertTrue(onFacePlane(face, v), shape + " : sommet de quad hors du plan de la face");
						}
						int duplicates = 0;
						for (int corner = 0; corner < 4; corner++) {
							double[] v = quad[corner];
							boolean atCorner = true;
							for (int i = 0; i < 3; i++) {
								if (i == axis) {
									continue;
								}
								double expected = ShapeQuads.faceInfoMax(direction, corner, i) ? max[i] : min[i];
								atCorner &= Math.abs(v[i] - expected) < EPS;
							}
							if (!atCorner) {
								duplicates++;
								double[] previous = quad[(corner + 3) % 4];
								assertTrue(same(v, previous), shape + " " + orientation + " : sommet " + corner + " hors coin et non dupliqué");
							}
						}
						assertTrue(duplicates <= 1, shape + " " + orientation + " : quad à plusieurs sommets dupliqués");
					}
					assertEquals(face.area(), area, 1.0e-9, shape + " " + orientation + " : aire des quads");
				}
			}
		}
	}

	/** Composantes des normales lues sans copie (ombrage des vaisseaux à chaque image) = normales copiées. */
	@Test
	void flatNormalAccessors() {
		for (int i = 0; i < com.spacecraft.content.block.armor.shape.ShapeNormals.count(); i++) {
			double[] n = com.spacecraft.content.block.armor.shape.ShapeNormals.normal(i);
			assertEquals(n[0], com.spacecraft.content.block.armor.shape.ShapeNormals.x(i));
			assertEquals(n[1], com.spacecraft.content.block.armor.shape.ShapeNormals.y(i));
			assertEquals(n[2], com.spacecraft.content.block.armor.shape.ShapeNormals.z(i));
		}
	}

	private static boolean onFacePlane(ShapeGeometry.Face face, double[] v) {
		double[] n = face.normal();
		double[] p = face.vertices()[0];
		return Math.abs(n[0] * (v[0] - p[0]) + n[1] * (v[1] - p[1]) + n[2] * (v[2] - p[2])) < EPS;
	}

	private static boolean same(double[] a, double[] b) {
		return Math.abs(a[0] - b[0]) < EPS && Math.abs(a[1] - b[1]) < EPS && Math.abs(a[2] - b[2]) < EPS;
	}

	private static double[] centroid(double[][] polygon) {
		double[] c = new double[3];
		for (double[] v : polygon) {
			c[0] += v[0] / polygon.length;
			c[1] += v[1] / polygon.length;
			c[2] += v[2] / polygon.length;
		}
		return c;
	}

	private static String key(double[] v) {
		return Math.round(v[0] * 1024) + "," + Math.round(v[1] * 1024) + "," + Math.round(v[2] * 1024);
	}
}
