package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

/**
 * Géométrie de la face avant (P9_DESIGN §6.3) : repère « droite / haut » vu par un joueur qui regarde le bloc, boîte du
 * capteur relative à son orientation. Les boutons du panneau suivent leur modèle : {@code ButtonPanelLayoutTest}.
 *
 * <p>Roulis (FACING_ROLL_DESIGN) : repère du modèle tourné par la face et le roulis, pour les 24 orientations ; au roulis 0, c'est
 * le repère d'avant le roulis (codé en dur ici) sauf face vers le haut (demi-tour autour de la face) ; les étendues d'un capteur
 * sauvegardé avant le roulis, converties ({@link SensorBox#fromLegacy}), donnent la même boîte pour les six faces.
 */
class SensorGeometryTest {
	@Test
	void frameIsRightHandedForTheViewer() {
		for (Direction facing : Direction.values()) {
			Direction right = FaceFrame.right(facing);
			Direction up = FaceFrame.up(facing);
			assertTrue(right.getAxis() != facing.getAxis() && up.getAxis() != facing.getAxis() && right.getAxis() != up.getAxis(),
				"axes distincts pour " + facing);
			// Le joueur regarde vers −facing : droite × haut = vers lui (+facing).
			var cross = right.getUnitVec3().cross(up.getUnitVec3());
			assertTrue(cross.distanceTo(facing.getUnitVec3()) < 1.0e-9, "repère direct vu de face pour " + facing + " : " + cross);
		}
		assertEquals(Direction.WEST, FaceFrame.right(Direction.NORTH), "face au nord : la droite du joueur est à l'ouest");
	}

	@Test
	void sensorBoxFollowsFacing() {
		int[] extents = {5, 1, 2, 3, 4, 6};
		AABB box = SensorBox.localBox(BlockPos.ZERO, Direction.NORTH, extents);
		// Devant = nord (−Z) : 5 ; derrière : 1 ; gauche = est (+X) : 2 ; droite = ouest (−X) : 3 ; haut : 4 ; bas : 6.
		assertEquals(new AABB(-3, -6, -5, 1 + 2, 1 + 4, 1 + 1), box);
		AABB up = SensorBox.localBox(new BlockPos(10, 20, 30), Direction.UP, new int[] {1, 1, 1, 1, 1, 1});
		assertEquals(new AABB(9, 19, 29, 12, 22, 32), up);
		assertTrue(SensorBox.contains(box, 0.5, 0.5, -4.9));
		assertFalse(SensorBox.contains(box, 0.5, 0.5, -5.1));
	}

	/** Repère du capteur d'avant le roulis (FaceFrame d'origine). */
	private static Direction legacyRight(Direction facing) {
		return switch (facing) {
			case UP -> Direction.EAST;
			case DOWN -> Direction.WEST;
			default -> facing.getCounterClockWise();
		};
	}

	private static Direction legacyUp(Direction facing) {
		return facing.getAxis() == Direction.Axis.Y ? Direction.NORTH : Direction.UP;
	}

	/** Boîte d'avant le roulis, recalculée avec le repère d'origine. */
	private static AABB legacyBox(BlockPos pos, Direction facing, int[] extents) {
		Direction[] directions = {facing, facing.getOpposite(), legacyRight(facing).getOpposite(), legacyRight(facing), legacyUp(facing),
			legacyUp(facing).getOpposite()};
		double[] min = {pos.getX(), pos.getY(), pos.getZ()};
		double[] max = {pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0};
		for (int i = 0; i < SensorBox.COUNT; i++) {
			int axis = directions[i].getAxis().ordinal();
			if (directions[i].getAxisDirection() == Direction.AxisDirection.POSITIVE) {
				max[axis] += extents[i];
			} else {
				min[axis] -= extents[i];
			}
		}
		return new AABB(min[0], min[1], min[2], max[0], max[1], max[2]);
	}

	@Test
	void rollZeroKeepsTheLegacyFrameExceptFacingUp() {
		for (Direction facing : Direction.values()) {
			if (facing == Direction.UP) {
				assertEquals(legacyRight(facing).getOpposite(), FaceFrame.right(facing), "face vers le haut : droite retournée");
				assertEquals(legacyUp(facing).getOpposite(), FaceFrame.up(facing), "face vers le haut : haut retourné");
			} else {
				assertEquals(legacyRight(facing), FaceFrame.right(facing), "droite d'avant le roulis, " + facing);
				assertEquals(legacyUp(facing), FaceFrame.up(facing), "haut d'avant le roulis, " + facing);
			}
		}
		assertEquals(Direction.WEST, FaceFrame.right(Direction.UP));
		assertEquals(Direction.SOUTH, FaceFrame.up(Direction.UP));
	}

	@Test
	void legacyExtentsKeepTheirBox() {
		int[] extents = {5, 1, 2, 3, 4, 6};
		BlockPos pos = new BlockPos(10, 20, 30);
		for (Direction facing : Direction.values()) {
			int[] converted = SensorBox.fromLegacy(facing, extents);
			assertEquals(legacyBox(pos, facing, extents), SensorBox.localBox(pos, facing, converted), "même boîte après conversion, " + facing);
			if (facing != Direction.UP) {
				assertArrayEquals(extents, converted, "seule la face vers le haut change de repère : " + facing);
			}
		}
		assertArrayEquals(new int[] {5, 1, 3, 2, 6, 4}, SensorBox.fromLegacy(Direction.UP, extents), "gauche ↔ droite, haut ↔ bas");
		assertArrayEquals(new int[] {5, 1, 2, 3, 4, 6}, extents, "l'original n'est pas modifié");
	}

	@Test
	void frameFollowsTheTwentyFourOrientations() {
		int[] extents = {5, 1, 2, 3, 4, 6};
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Direction facing = orientation.north();
			Direction right = FaceFrame.right(orientation);
			Direction up = FaceFrame.up(orientation);
			assertTrue(right.getUnitVec3().cross(up.getUnitVec3()).distanceTo(facing.getUnitVec3()) < 1.0e-9, "repère direct vu de face, " + orientation);
			assertEquals(orientation.up(), up, "haut = image du haut du modèle, " + orientation);
			Set<Direction> seen = new HashSet<>();
			for (int i = 0; i < SensorBox.COUNT; i++) {
				seen.add(SensorBox.direction(orientation, i));
			}
			assertEquals(6, seen.size(), "une étendue par direction, " + orientation);
			// Le roulis tourne la boîte autour de la face : roulis + 1 = quart de tour de chaque direction.
			int roll = FacingRoll.roll(orientation);
			ShapeOrientation next = FacingRoll.orientation(facing, roll + 1);
			AxisRotation turn = AxisRotation.quarterTurn(facing);
			for (int i = 0; i < SensorBox.COUNT; i++) {
				assertEquals(turn.apply(SensorBox.direction(orientation, i)), SensorBox.direction(next, i), orientation + ", étendue " + i);
			}
			if (roll == 0) {
				assertEquals(SensorBox.localBox(BlockPos.ZERO, facing, extents), SensorBox.localBox(BlockPos.ZERO, orientation, extents),
					"surcharge par face = roulis 0, " + facing);
			}
		}
	}

	@Test
	void sixExtentsCoverSixDirections() {
		for (Direction facing : Direction.values()) {
			Set<Direction> seen = new HashSet<>();
			for (int i = 0; i < SensorBox.COUNT; i++) {
				seen.add(SensorBox.direction(facing, i));
			}
			assertEquals(6, seen.size(), "une étendue par direction pour " + facing);
		}
	}
}
