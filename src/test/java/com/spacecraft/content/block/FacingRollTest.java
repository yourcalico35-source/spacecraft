package com.spacecraft.content.block;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.mojang.math.Quadrant;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FacingRotation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.EnumSet;
import java.util.Set;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Face et roulis (FACING_ROLL_DESIGN) : le roulis 0 est exactement le rendu d'avant ({@link FacingRotation}, référence
 * indépendante tirée des quadrants du dispatch {@code FACING}) ; (face, roulis) couvre les 24 orientations une seule fois ; le
 * roulis tourne autour de la face ; une rotation de bloc garde la face sur l'image de la face ; règle de pose « droit dans la
 * vue » (un joueur tourné vers le sud retrouve l'état d'avant) ; directions héritées inchangées au roulis 0.
 */
class FacingRollTest {
	@Test
	void rollZeroIsTheLegacyDispatch() {
		for (Direction facing : Direction.values()) {
			ShapeOrientation orientation = FacingRoll.orientation(facing, 0);
			assertEquals(FacingRotation.of(facing), orientation.rotation(), "rotation du roulis 0, face " + facing);
			Quadrant[] legacy = FacingRotation.quadrants(facing);
			assertArrayEquals(new Quadrant[] {legacy[0], legacy[1], Quadrant.R0}, orientation.modelRotation(),
				"quadrants du roulis 0 (sans z), face " + facing);
			assertEquals(facing, orientation.north(), "face avant, " + facing);
			assertEquals(FacingRoll.legacyUp(facing), orientation.up(), "haut du modèle au roulis 0, " + facing);
		}
		assertEquals(ShapeOrientation.NORTH_UP, FacingRoll.orientation(Direction.NORTH, 0));
		assertEquals(ShapeOrientation.SOUTH_UP, FacingRoll.orientation(Direction.SOUTH, 0));
		assertEquals(ShapeOrientation.WEST_UP, FacingRoll.orientation(Direction.WEST, 0));
		assertEquals(ShapeOrientation.EAST_UP, FacingRoll.orientation(Direction.EAST, 0));
		assertEquals(ShapeOrientation.DOWN_NORTH, FacingRoll.orientation(Direction.DOWN, 0));
		assertEquals(ShapeOrientation.UP_SOUTH, FacingRoll.orientation(Direction.UP, 0));
	}

	@Test
	void facingAndRollCoverTheTwentyFourOrientationsOnce() {
		Set<ShapeOrientation> seen = EnumSet.noneOf(ShapeOrientation.class);
		for (Direction facing : Direction.values()) {
			for (int roll = 0; roll < FacingRoll.ROLLS; roll++) {
				ShapeOrientation orientation = FacingRoll.orientation(facing, roll);
				seen.add(orientation);
				assertEquals(facing, orientation.north(), "face de " + orientation);
				assertEquals(roll, FacingRoll.roll(orientation), "roulis de " + orientation);
			}
		}
		assertEquals(24, seen.size(), "bijection 6 × 4 ↔ 24");
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			assertEquals(orientation, FacingRoll.orientation(orientation.north(), FacingRoll.roll(orientation)), "aller-retour de " + orientation);
		}
		assertEquals(FacingRoll.orientation(Direction.UP, 1), FacingRoll.orientation(Direction.UP, 5), "roulis modulo 4");
		assertEquals(FacingRoll.orientation(Direction.UP, 3), FacingRoll.orientation(Direction.UP, -1), "roulis modulo 4");
	}

	@Test
	void rollTurnsAroundTheFacing() {
		for (Direction facing : Direction.values()) {
			AxisRotation turn = AxisRotation.quarterTurn(facing);
			for (int roll = 0; roll < FacingRoll.ROLLS; roll++) {
				assertEquals(FacingRoll.orientation(facing, roll + 1), FacingRoll.orientation(facing, roll).then(turn),
					"roulis " + roll + " + 1, face " + facing);
			}
			assertNotEquals(FacingRoll.orientation(facing, 0).up(), FacingRoll.orientation(facing, 1).up(), "le roulis change le haut");
		}
		// Face au nord, vue de face (depuis le nord) : un quart de tour antihoraire envoie le haut à gauche du joueur, l'est.
		assertEquals(Direction.EAST, FacingRoll.orientation(Direction.NORTH, 1).up(), "face nord, roulis 1 : haut vers l'est");
	}

	@Test
	void rotatingABlockKeepsItsFrontOnTheImageOfItsFront() {
		for (Direction facing : Direction.values()) {
			for (int roll = 0; roll < FacingRoll.ROLLS; roll++) {
				ShapeOrientation orientation = FacingRoll.orientation(facing, roll);
				for (AxisRotation rotation : AxisRotation.ALL) {
					ShapeOrientation turned = orientation.then(rotation);
					assertEquals(rotation.apply(facing), turned.north(), orientation + " par " + rotation);
					assertEquals(rotation.apply(orientation.up()), turned.up(), "haut de " + orientation + " par " + rotation);
				}
			}
		}
	}

	@Test
	void placementIsUprightInThePlayersView() {
		for (Direction horizontal : Direction.Plane.HORIZONTAL) {
			for (Direction front : Direction.Plane.HORIZONTAL) {
				assertEquals(FacingRoll.orientation(front, 0), FacingRoll.placement(front, horizontal), "face horizontale : roulis 0");
			}
			ShapeOrientation floor = FacingRoll.placement(Direction.UP, horizontal);
			assertEquals(Direction.UP, floor.north());
			assertEquals(horizontal, floor.up(), "au sol, vu de dessus : haut du modèle vers le regard");
			ShapeOrientation ceiling = FacingRoll.placement(Direction.DOWN, horizontal);
			assertEquals(Direction.DOWN, ceiling.north());
			assertEquals(horizontal.getOpposite(), ceiling.up(), "au plafond, vu de dessous : haut du modèle vers le joueur");
		}
		// Tourné vers le sud : exactement l'état d'avant le roulis.
		assertEquals(FacingRoll.orientation(Direction.UP, 0), FacingRoll.placement(Direction.UP, Direction.SOUTH));
		assertEquals(FacingRoll.orientation(Direction.DOWN, 0), FacingRoll.placement(Direction.DOWN, Direction.SOUTH));
		// Regard vers le bas, tourné vers le nord (capteur posé au sol) : face vers le haut, haut du modèle au nord.
		assertEquals(ShapeOrientation.UP_NORTH, FacingRoll.placement(Direction.UP, Direction.NORTH));
		assertEquals(2, FacingRoll.roll(ShapeOrientation.UP_NORTH));
	}

	@Test
	void legacyDirectionsAreUnchangedAtRollZeroAndTurnWithTheRoll() {
		for (Direction facing : Direction.values()) {
			for (Direction legacy : Direction.values()) {
				assertEquals(legacy, FacingRoll.rolled(facing, 0, legacy), "roulis 0 : " + facing + ", " + legacy);
				if (legacy.getAxis() == facing.getAxis()) {
					continue;
				}
				AxisRotation turn = AxisRotation.quarterTurn(facing);
				for (int roll = 0; roll < FacingRoll.ROLLS; roll++) {
					Direction rolled = FacingRoll.rolled(facing, roll, legacy);
					assertEquals(turn.apply(rolled), FacingRoll.rolled(facing, roll + 1, legacy), "roulis " + roll + " + 1");
					// Même position dans le repère du modèle : la direction suit le bloc.
					ShapeOrientation zero = FacingRoll.orientation(facing, 0);
					ShapeOrientation turned = FacingRoll.orientation(facing, roll);
					Direction model = zero.rotation().inverse().apply(legacy);
					assertEquals(turned.rotation().apply(model), rolled, "direction du modèle " + model + " au roulis " + roll);
				}
				assertNotEquals(legacy, FacingRoll.rolled(facing, 1, legacy), "un roulis tourne une direction perpendiculaire");
			}
		}
	}
}
