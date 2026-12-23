package com.spacecraft.content.block.armor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import net.minecraft.core.Direction;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Rotation des modèles (ARMOR_SHAPES_DESIGN, décision 3, risque 4) : les quadrants {@code (x, y, z)} de chaque orientation,
 * passés à {@code Quadrant.fromXYZAngles} comme le fait une variante d'état de bloc, donnent la matrice de cuisson
 * ({@code OctahedralGroup#transformation}, appliquée aux sommets par la cuisson vanilla) qui envoie les six directions comme
 * la rotation axiale de l'orientation, donc comme la collision et la coque.
 */
class ShapeModelRotationTest {
	@Test
	void modelRotationMatchesTheAxisRotation() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Quadrant[] q = orientation.modelRotation();
			OctahedralGroup group = Quadrant.fromXYZAngles(q[0], q[1], q[2]);
			Matrix3f matrix = new Matrix3f(group.transformation());
			for (Direction direction : Direction.values()) {
				Vector3f image = matrix.transform(new Vector3f(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
				Direction expected = orientation.rotation().apply(direction);
				assertEquals(expected.getStepX(), Math.round(image.x), orientation + " " + direction);
				assertEquals(expected.getStepY(), Math.round(image.y), orientation + " " + direction);
				assertEquals(expected.getStepZ(), Math.round(image.z), orientation + " " + direction);
				assertEquals(expected, group.rotate(direction), orientation + " : OctahedralGroup.rotate " + direction);
			}
		}
	}

	/** Lacets seuls pour les poses debout : la variante ne porte qu'une rotation y. */
	@Test
	void uprightOrientationsUseYawOnly() {
		for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.SOUTH_UP,
			ShapeOrientation.WEST_UP}) {
			Quadrant[] q = orientation.modelRotation();
			assertEquals(Quadrant.R0, q[0], orientation + " : x");
			assertEquals(Quadrant.R0, q[2], orientation + " : z");
		}
	}
}
