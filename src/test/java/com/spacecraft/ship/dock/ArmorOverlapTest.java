package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Formes d'armure entrées l'une dans l'autre, jugées sur leur géométrie exacte, sans rien emprunter à {@link BlockSolid} : profondeurs
 * connues, puis volumes communs mesurés d'après les plans de {@link ShapeGeometry}.
 */
class ArmorOverlapTest {
	private static final double TOLERANCE = 0.1;
	private static final BlockPos CELL = new BlockPos(3_000_001, 64, -5_000_007);
	private static final double[][] CUBE = {{-1, 0, 0, 0}, {1, 0, 0, 1}, {0, -1, 0, 0}, {0, 1, 0, 1}, {0, 0, -1, 0}, {0, 0, 1, 1}};

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Forme orientée. */
	private record Shape(ArmorShape shape, ShapeOrientation orientation) {
		boolean contains(Vector3d point, double tolerance) {
			return shape.geometry(orientation).contains(point.x, point.y, point.z, tolerance);
		}

		/** Parties convexes, chacune par ses plans, cube compris. La noue est l'union de deux pentes entières (voir {@link #valleyIsTwoSlopes}). */
		List<double[][]> parts() {
			List<ShapeGeometry> convex = shape != ArmorShape.INV_SLOPED_CORNER ? List.of(shape.geometry(orientation))
				: List.of(ShapeGeometry.of(new double[][] {{1, 1, 0, 1}}).rotated(orientation.rotation()),
					ShapeGeometry.of(new double[][] {{0, 1, 1, 1}}).rotated(orientation.rotation()));
			List<double[][]> parts = new ArrayList<>();
			for (ShapeGeometry geometry : convex) {
				List<double[]> planes = new ArrayList<>(List.of(CUBE));
				planes.addAll(List.of(geometry.parts()[0]));
				parts.add(planes.toArray(new double[0][]));
			}
			return parts;
		}
	}

	/** Pose d'une forme par rapport à l'autre : décalage de son centre, et rotation autour de lui. */
	private record Pose(Vector3d offset, Quaterniond rotation) {
		Pose shifted(Vector3d by) {
			return new Pose(new Vector3d(offset).add(by), rotation);
		}
	}

	private static boolean hits(Shape moved, Pose pose, Shape fixed) {
		Vector3d center = new Vector3d(0.5, 0.5, 0.5);
		ShipTransform source = new ShipTransform(new Vector3d(CELL.getX(), CELL.getY(), CELL.getZ()).add(center).add(pose.offset()), pose.rotation(), center);
		GridOverlap overlap = new GridOverlap(source, ShipTransform.IDENTITY, (x, y, z) -> null, null, TOLERANCE);
		boolean found = overlap.overlap(BlockSolid.of(moved.shape(), moved.orientation()), 0, 0, 0,
			BlockSolid.of(fixed.shape(), fixed.orientation()), CELL.getX(), CELL.getY(), CELL.getZ());
		GridOverlap reverse = new GridOverlap(ShipTransform.IDENTITY, source, (x, y, z) -> null, null, TOLERANCE);
		assertEquals(found, reverse.overlap(BlockSolid.of(fixed.shape(), fixed.orientation()), CELL.getX(), CELL.getY(), CELL.getZ(),
			BlockSolid.of(moved.shape(), moved.orientation()), 0, 0, 0), "dans l'autre sens : " + moved + ", " + pose + ", " + fixed);
		return found;
	}

	/**
	 * Rayon de la plus grande boule contenue à la fois dans les deux formes, négatif si elles sont disjointes. Deux volumes convexes qui la
	 * partagent ne se séparent pas à moins de son diamètre.
	 */
	private static double commonRadius(Shape moved, Pose pose, Shape fixed) {
		double best = Double.NEGATIVE_INFINITY;
		for (double[][] a : moved.parts()) {
			for (double[][] b : fixed.parts()) {
				List<double[]> planes = new ArrayList<>();
				for (double[] h : a) {
					Vector3d normal = new Vector3d(h[0], h[1], h[2]);
					double fromCenter = h[3] - 0.5 * (h[0] + h[1] + h[2]);
					pose.rotation().transform(normal);
					planes.add(new double[] {normal.x, normal.y, normal.z, fromCenter + normal.dot(new Vector3d(pose.offset()).add(0.5, 0.5, 0.5))});
				}
				planes.addAll(List.of(b));
				best = Math.max(best, largestBall(planes));
			}
		}
		return best;
	}

	/** Plus grande boule sous tous les plans : elle en touche quatre, essayés tous. */
	private static double largestBall(List<double[]> planes) {
		int count = planes.size();
		double[][] unit = new double[count][];
		for (int i = 0; i < count; i++) {
			double[] h = planes.get(i);
			double length = Math.sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2]);
			unit[i] = new double[] {h[0] / length, h[1] / length, h[2] / length, h[3] / length};
		}
		double best = Double.NEGATIVE_INFINITY;
		Vector3d[] rows = {new Vector3d(), new Vector3d(), new Vector3d()};
		for (int i = 0; i < count; i++) {
			for (int j = i + 1; j < count; j++) {
				for (int k = j + 1; k < count; k++) {
					for (int l = k + 1; l < count; l++) {
						int[] others = {j, k, l};
						double[] right = new double[3];
						for (int row = 0; row < 3; row++) {
							double[] h = unit[others[row]];
							rows[row].set(h[0] - unit[i][0], h[1] - unit[i][1], h[2] - unit[i][2]);
							right[row] = h[3] - unit[i][3];
						}
						Vector3d jk = rows[1].cross(rows[2], new Vector3d());
						double determinant = rows[0].dot(jk);
						if (Math.abs(determinant) < 1.0e-9) {
							continue;
						}
						Vector3d center = jk.mul(right[0]).add(rows[2].cross(rows[0], new Vector3d()).mul(right[1]))
							.add(rows[0].cross(rows[1], new Vector3d()).mul(right[2])).div(determinant);
						double radius = unit[i][3] - unit[i][0] * center.x - unit[i][1] * center.y - unit[i][2] * center.z;
						if (radius > best && slack(unit, center) > radius - 1.0e-7) {
							best = radius;
						}
					}
				}
			}
		}
		return best;
	}

	/** Distance d'un point au plus proche des plans, négative dehors. */
	private static double slack(double[][] planes, Vector3d point) {
		double least = Double.POSITIVE_INFINITY;
		for (double[] h : planes) {
			least = Math.min(least, (h[3] - h[0] * point.x - h[1] * point.y - h[2] * point.z) / Math.sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2]));
		}
		return least;
	}

	private static Vector3d direction(Random random) {
		return new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalize();
	}

	private static Shape any(Random random) {
		return new Shape(ArmorShape.values()[random.nextInt(ArmorShape.values().length)], ShapeOrientation.byOrdinal(random.nextInt(24)));
	}

	/** La noue de la référence, deux pentes entières, est bien la forme du catalogue. */
	@Test
	void valleyIsTwoSlopes() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Shape valley = new Shape(ArmorShape.INV_SLOPED_CORNER, orientation);
			for (int i = 0; i < 8_000; i++) {
				Vector3d point = new Vector3d((i % 20 + 0.47) / 20.0, (i / 20 % 20 + 0.51) / 20.0, (i / 400 + 0.56) / 20.0);
				boolean inside = valley.parts().stream().anyMatch(part -> slack(part, point) > 0.0);
				assertEquals(valley.contains(point, 0.0), inside, orientation + " " + point);
			}
		}
	}

	/** Deux pentes de même orientation, décalées à la verticale : (1 − décalage) / √2 les sépare, et elles sont refusées au-delà de 0,1. */
	@Test
	void sameSlopeShiftedUp() {
		Shape slope = new Shape(ArmorShape.SLOPE_1X1, ShapeOrientation.NORTH_UP);
		for (int step = 0; step <= 100; step++) {
			double up = step / 100.0;
			boolean deep = (1.0 - up) / Math.sqrt(2.0) > TOLERANCE;
			assertEquals(deep, hits(slope, new Pose(new Vector3d(0.0, up, 0.0), new Quaterniond()), slope), "décalage " + up);
			assertEquals(deep, hits(slope, new Pose(new Vector3d(0.0, -up, 0.0), new Quaterniond()), slope), "décalage " + -up);
		}
	}

	/** Chaque forme contre elle-même, décalée de 0,05 et plus le long de chaque axe, axes parallèles puis un peu tournés. */
	@Test
	void everyFamilyAgainstItself() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : shape.canonicalOrientations()) {
				Shape block = new Shape(shape, orientation);
				for (double tilt : new double[] {0.0, 0.3}) {
					Quaterniond rotation = new Quaterniond().rotateXYZ(tilt, 0.7 * tilt, -0.4 * tilt);
					for (int axis = 0; axis < 3; axis++) {
						for (double shift : new double[] {0.05, 0.1, 0.2, 0.3}) {
							Pose pose = new Pose(new Vector3d(axis == 0 ? shift : 0.0, axis == 1 ? shift : 0.0, axis == 2 ? shift : 0.0), rotation);
							boolean found = hits(block, pose, block);
							if (shift == 0.05 || 2.0 * commonRadius(block, pose, block) > TOLERANCE + 1.0e-3) {
								assertTrue(found, block + ", " + pose);
							}
						}
					}
				}
			}
		}
	}

	/**
	 * Formes et poses au hasard. Une boule commune de plus de 0,1 de diamètre : toujours refusé. Refusé : aucun déplacement de 0,1, dans des
	 * directions au hasard et le long des plans des deux formes, ne les sépare.
	 */
	@Test
	void randomPairsMatchTheExactShapes() {
		Random random = new Random(41);
		int deep = 0;
		int refused = 0;
		int free = 0;
		for (int i = 0; i < 4_000; i++) {
			Shape moved = any(random);
			Shape fixed = any(random);
			Quaterniond rotation = random.nextInt(3) == 0 ? new Quaterniond()
				: new Quaterniond().rotateAxis(random.nextDouble() * (random.nextBoolean() ? 0.1 : 3.0), direction(random));
			Pose pose = new Pose(direction(random).mul(random.nextDouble()), rotation);
			boolean found = hits(moved, pose, fixed);
			double radius = commonRadius(moved, pose, fixed);
			if (2.0 * radius > TOLERANCE + 1.0e-3) {
				assertTrue(found, moved + ", " + pose + ", " + fixed + " : boule de rayon " + radius);
				deep++;
			}
			if (!found) {
				free++;
				continue;
			}
			refused++;
			assertTrue(radius > 0.0, "refusés mais disjoints : " + moved + ", " + pose + ", " + fixed);
			if (refused % 8 == 0) {
				List<Vector3d> directions = new ArrayList<>();
				for (int d = 0; d < 12; d++) {
					directions.add(direction(random));
				}
				for (ShapeGeometry.Face face : fixed.shape().geometry(fixed.orientation()).faces()) {
					directions.add(new Vector3d(face.normal()));
				}
				for (ShapeGeometry.Face face : moved.shape().geometry(moved.orientation()).faces()) {
					directions.add(rotation.transform(new Vector3d(face.normal())).negate());
				}
				for (Vector3d by : directions) {
					assertTrue(commonRadius(moved, pose.shifted(by.mul(TOLERANCE - 1.0e-3)), fixed) > 0.0,
						"refusés, mais séparés par " + by + " : " + moved + ", " + pose + ", " + fixed);
				}
			}
		}
		assertTrue(deep > 500 && free > 500, deep + " profonds, " + refused + " refusés, " + free + " acceptés");
	}

	/** Formes qui se complètent dans la même case : acceptées, y compris à 0,08 bloc et 0,3° près. */
	@Test
	void matchingShapesShareACell() {
		Random random = new Random(12);
		int matching = 0;
		for (ArmorShape shape : ArmorShape.values()) {
			for (ArmorShape other : ArmorShape.values()) {
				if (shape.geometry().volume() + other.geometry().volume() > 1.0 + 1.0e-9) {
					continue;
				}
				for (ShapeOrientation orientation : other.canonicalOrientations()) {
					Shape moved = new Shape(shape, shape.canonicalOrientations().getFirst());
					Shape fixed = new Shape(other, orientation);
					boolean apart = true;
					for (int i = 0; i < 3_375 && apart; i++) {
						Vector3d point = new Vector3d((i % 15 + 0.46) / 15.0, (i / 15 % 15 + 0.49) / 15.0, (i / 225 + 0.54) / 15.0);
						apart = !(moved.contains(point, 0.0) && fixed.contains(point, 0.0));
					}
					if (!apart || commonRadius(moved, new Pose(new Vector3d(), new Quaterniond()), fixed) > 1.0e-6) {
						continue;
					}
					matching++;
					assertFalse(hits(moved, new Pose(new Vector3d(), new Quaterniond()), fixed), moved + " et " + fixed);
					for (int i = 0; i < 20; i++) {
						Pose near = new Pose(direction(random).mul(0.08), new Quaterniond().rotateAxis(0.005, direction(random)));
						assertFalse(hits(moved, near, fixed), moved + " et " + fixed + ", " + near);
					}
				}
			}
		}
		assertTrue(matching > 30, matching + " couples complémentaires");
	}
}
