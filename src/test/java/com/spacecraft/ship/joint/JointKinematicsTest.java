package com.spacecraft.ship.joint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.math.AxisRotation;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Cinématique pure des articulations (P9_DESIGN §5.2, étape L1.1) : adjacence exacte à θ = 0 pour les trois types et les
 * six orientations, composition {@code J(θ1) ∘ J(θ2) = J(θ1 + θ2)}, vitesses de point par différences finies, réindexation
 * de la base et de la tête par les 24 rotations axiales, et lecture de θ d'une pose observée (rattachement).
 */
class JointKinematicsTest {
	private static final double EPS = 1.0e-12;

	private static double distance(LocalTransform a, LocalTransform b) {
		return a.maxDeviation(b, new Vector3d(-3.0), new Vector3d(3.0));
	}

	@Test
	void zeroIsExactAdjacencyForAllKindsAndFacings() {
		BlockPos base = new BlockPos(5, -2, 7);
		for (JointKind kind : JointKind.values()) {
			for (Direction facing : Direction.values()) {
				JointAxis axis = JointAxis.spawn(kind, base, facing);
				BlockPos headCell = base.relative(facing);
				LocalTransform zero = JointKinematics.spawnZero(headCell, BlockPos.ZERO);
				LocalTransform t0 = JointKinematics.headToBase(axis, zero, 0.0);
				// Le bloc de tête (local 0,0,0) occupe exactement la case B + f.
				Vector3d corner = t0.apply(0.0, 0.0, 0.0, new Vector3d());
				assertEquals(0.0, corner.distance(headCell.getX(), headCell.getY(), headCell.getZ()), EPS, kind + " " + facing);
				assertEquals(0.0, distance(t0, zero), EPS, "J(0) = identité : " + kind + " " + facing);
				// Centre de la face arrière de la tête = centre de la face avant de la base.
				Vector3d backFace = t0.apply(0.5 - 0.5 * facing.getStepX(), 0.5 - 0.5 * facing.getStepY(), 0.5 - 0.5 * facing.getStepZ(),
					new Vector3d());
				Vector3d frontFace = new Vector3d(base.getX() + 0.5 + 0.5 * facing.getStepX(), base.getY() + 0.5 + 0.5 * facing.getStepY(),
					base.getZ() + 0.5 + 0.5 * facing.getStepZ());
				assertEquals(0.0, backFace.distance(frontFace), EPS);
				if (kind == JointKind.HINGE) {
					// La charnière tourne autour du centre de la case de la tête, perpendiculairement à la face avant.
					assertEquals(0.0, axis.axis().dot(facing.getStepX(), facing.getStepY(), facing.getStepZ()), EPS);
					Vector3d center = JointKinematics.headToBase(axis, zero, 1.1).apply(0.5, 0.5, 0.5, new Vector3d());
					assertEquals(0.0, center.distance(headCell.getX() + 0.5, headCell.getY() + 0.5, headCell.getZ() + 0.5), EPS);
				} else {
					assertEquals(1.0, axis.axis().dot(facing.getStepX(), facing.getStepY(), facing.getStepZ()), EPS);
				}
			}
		}
	}

	@Test
	void hingeAxisIsFixedByFacing() {
		assertEquals(Direction.EAST, JointAxis.hingeAxis(Direction.NORTH));
		assertEquals(Direction.EAST, JointAxis.hingeAxis(Direction.SOUTH));
		assertEquals(Direction.EAST, JointAxis.hingeAxis(Direction.UP));
		assertEquals(Direction.EAST, JointAxis.hingeAxis(Direction.DOWN));
		assertEquals(Direction.SOUTH, JointAxis.hingeAxis(Direction.EAST));
		assertEquals(Direction.SOUTH, JointAxis.hingeAxis(Direction.WEST));
	}

	/** Les 24 orientations par les 24 rotations de grille, dans les deux sens : l'axe noté reste l'axe d'avant, tourné avec la grille. */
	@Test
	void hingeKeepsItsAxisWhenTheGridTurns() {
		int flipped = 0;
		for (Direction facing : Direction.values()) {
			for (int roll = 0; roll < FacingRoll.ROLLS; roll++) {
				for (AxisRotation rotation : AxisRotation.ALL) {
					ShapeOrientation turned = FacingRoll.orientation(facing, roll).then(rotation);
					for (boolean reversed : new boolean[] {false, true}) {
						boolean after = JointAxis.hingeReversedAfter(facing, roll, reversed, rotation);
						assertEquals(rotation.apply(side(JointAxis.hingeAxis(facing, roll), reversed)),
							side(JointAxis.hingeAxis(turned.north(), FacingRoll.roll(turned)), after), facing + ", roulis " + roll + ", " + rotation);
						flipped += after != reversed ? 1 : 0;
					}
				}
			}
		}
		assertTrue(flipped > 0, "certaines rotations inversent le sens par défaut");
	}

	private static Direction side(Direction axis, boolean reversed) {
		return reversed ? axis.getOpposite() : axis;
	}

	/**
	 * Roulis de la base (FACING_ROLL_DESIGN) : au roulis 0, axe et géométrie d'avant pour les six faces ; ensuite l'axe de la charnière
	 * tourne d'un quart de tour autour de la face par roulis (vrai degré de liberté), le rotor et le piston gardent l'axe de la face ;
	 * l'adjacence à θ = 0 tient pour les 24 orientations.
	 */
	@Test
	void hingeAxisTurnsWithTheRoll() {
		BlockPos base = new BlockPos(-3, 4, 1);
		for (Direction facing : Direction.values()) {
			assertEquals(JointAxis.hingeAxis(facing), JointAxis.hingeAxis(facing, 0), "roulis 0 : axe d'avant, " + facing);
			AxisRotation turn = AxisRotation.quarterTurn(facing);
			for (int roll = 0; roll < 4; roll++) {
				Direction hinge = JointAxis.hingeAxis(facing, roll);
				assertTrue(hinge.getAxis() != facing.getAxis(), "axe perpendiculaire à la face, " + facing + " roulis " + roll);
				assertEquals(turn.apply(hinge), JointAxis.hingeAxis(facing, roll + 1), "quart de tour par roulis, " + facing);
				for (JointKind kind : JointKind.values()) {
					JointAxis rolled = JointAxis.spawn(kind, base, facing, roll);
					JointAxis legacy = JointAxis.spawn(kind, base, facing);
					assertEquals(0.0, rolled.origin().distance(legacy.origin()), EPS, "même point d'axe, " + kind + " " + facing);
					Direction expected = kind == JointKind.HINGE ? hinge : facing;
					assertEquals(1.0, rolled.axis().dot(expected.getStepX(), expected.getStepY(), expected.getStepZ()), EPS, kind + " " + facing + " " + roll);
					if (roll == 0) {
						assertEquals(0.0, rolled.axis().distance(legacy.axis()), EPS, "roulis 0 = géométrie d'avant, " + kind + " " + facing);
					}
					BlockPos headCell = base.relative(facing);
					LocalTransform zero = JointKinematics.spawnZero(headCell, BlockPos.ZERO);
					Vector3d corner = JointKinematics.headToBase(rolled, zero, 0.0).apply(0.0, 0.0, 0.0, new Vector3d());
					assertEquals(0.0, corner.distance(headCell.getX(), headCell.getY(), headCell.getZ()), EPS, "adjacence, " + kind + " " + facing);
				}
			}
			assertTrue(JointAxis.hingeAxis(facing, 1) != JointAxis.hingeAxis(facing, 0), "le roulis change l'axe de la charnière, " + facing);
		}
	}

	@Test
	void rotorMotionComposesAdditively() {
		JointAxis axis = new JointAxis(JointKind.ROTOR, new Vector3d(1.3, -0.4, 2.5), new Vector3d(0.3, 1.0, -0.2));
		Random random = new Random(7);
		for (int i = 0; i < 200; i++) {
			double a = (random.nextDouble() - 0.5) * 20.0;
			double b = (random.nextDouble() - 0.5) * 20.0;
			LocalTransform composed = axis.motion(a).compose(axis.motion(b));
			assertTrue(distance(composed, axis.motion(a + b)) < 1.0e-11, "J(a)∘J(b) = J(a+b)");
		}
		JointAxis piston = new JointAxis(JointKind.PISTON, new Vector3d(0.5, 1.0, 0.5), new Vector3d(0.0, 1.0, 0.0));
		assertEquals(0.0, distance(piston.motion(1.5).compose(piston.motion(2.25)), piston.motion(3.75)), EPS);
		Vector3d moved = piston.motion(3.0).apply(0.0, 0.0, 0.0, new Vector3d());
		assertEquals(0.0, moved.distance(0.0, 3.0, 0.0), EPS, "piston : translation θ·a");
	}

	@Test
	void pointVelocityMatchesFiniteDifferences() {
		LocalTransform zero = JointKinematics.spawnZero(new BlockPos(0, 1, 0), BlockPos.ZERO);
		double h = 1.0e-5;
		for (JointKind kind : JointKind.values()) {
			JointAxis axis = JointAxis.spawn(kind, BlockPos.ZERO, Direction.UP);
			Random random = new Random(kind.ordinal());
			for (int i = 0; i < 50; i++) {
				double theta = (random.nextDouble() - 0.5) * 4.0;
				Vector3d local = new Vector3d(random.nextDouble() * 6 - 3, random.nextDouble() * 6 - 3, random.nextDouble() * 6 - 3);
				Vector3d plus = JointKinematics.headToBase(axis, zero, theta + h).apply(local, new Vector3d());
				Vector3d minus = JointKinematics.headToBase(axis, zero, theta - h).apply(local, new Vector3d());
				Vector3d numeric = plus.sub(minus).div(2.0 * h);
				Vector3d point = JointKinematics.headToBase(axis, zero, theta).apply(local, new Vector3d());
				Vector3d analytic = JointKinematics.pointVelocity(axis, 1.0, point, new Vector3d());
				assertTrue(numeric.distance(analytic) < 1.0e-9, kind + " : " + numeric + " / " + analytic);
			}
		}
	}

	@Test
	void remappingBaseOrHeadByAxisRotationsKeepsTheJoint() {
		JointAxis axis = JointAxis.spawn(JointKind.HINGE, new BlockPos(2, 0, -1), Direction.EAST);
		LocalTransform zero = JointKinematics.spawnZero(new BlockPos(3, 0, -1), BlockPos.ZERO);
		double theta = 0.7;
		LocalTransform reference = JointKinematics.headToBase(axis, zero, theta);
		for (AxisRotation rotation : AxisRotation.ALL) {
			LocalTransform mapping = new LocalTransform(rotation.toQuaternion(), new Vector3d(4.0, -2.0, 1.0));
			// Base réindexée : axe transporté, zéro composé à gauche ; T' = m ∘ T.
			LocalTransform baseRemapped = JointKinematics.headToBase(axis.mapped(mapping), mapping.compose(zero), theta);
			assertTrue(distance(baseRemapped, mapping.compose(reference)) < 1.0e-11, "base : " + rotation);
			// Tête réindexée : zéro composé à droite par m⁻¹ ; T' = T ∘ m⁻¹.
			LocalTransform headRemapped = JointKinematics.headToBase(axis, zero.compose(mapping.inverse()), theta);
			assertTrue(distance(headRemapped, reference.compose(mapping.inverse())) < 1.0e-11, "tête : " + rotation);
		}
	}

	@Test
	void valueIsReadBackFromAnObservedPose() {
		LocalTransform zero = JointKinematics.spawnZero(new BlockPos(0, 0, 1), BlockPos.ZERO);
		for (JointKind kind : JointKind.values()) {
			JointAxis axis = JointAxis.spawn(kind, BlockPos.ZERO, Direction.SOUTH);
			for (double theta : new double[] {0.0, 0.3, -1.2, 2.9, -3.0}) {
				double expected = kind.rotates() ? JointKinematics.wrapAngle(theta) : theta;
				double read = JointKinematics.valueBetween(axis, zero, JointKinematics.headToBase(axis, zero, theta));
				assertEquals(expected, read, 1.0e-9, kind + " θ = " + theta);
			}
		}
		assertEquals(Math.PI, JointKinematics.wrapAngle(-Math.PI), EPS);
		assertEquals(0.5, JointKinematics.wrapAngle(0.5 + 4.0 * Math.PI), 1.0e-12);
	}
}
