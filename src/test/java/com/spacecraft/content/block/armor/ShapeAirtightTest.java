package com.spacecraft.content.block.armor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Étanchéité des formes (ARMOR_SHAPES_DESIGN, décision 4) : faces étanches à elles seules, les faces pleines ; le masque suit
 * l'orientation. Les autres faces ferment avec ce qui les complète : {@code AirtightFaceTest}.
 */
class ShapeAirtightTest {
	private static int bit(Direction direction) {
		return 1 << direction.get3DDataValue();
	}

	@Test
	void canonicalMasks() {
		assertEquals(bit(Direction.DOWN) | bit(Direction.NORTH), ShapeProfiles.fullFaceMask(ArmorShape.SLOPE_1X1, ShapeOrientation.NORTH_UP));
		assertEquals(0, ShapeProfiles.fullFaceMask(ArmorShape.CORNER, ShapeOrientation.NORTH_UP));
		assertEquals(bit(Direction.DOWN) | bit(Direction.SOUTH) | bit(Direction.EAST), ShapeProfiles.fullFaceMask(ArmorShape.INV_CORNER, ShapeOrientation.NORTH_UP));
		assertEquals(bit(Direction.DOWN), ShapeProfiles.fullFaceMask(ArmorShape.HALF_BLOCK, ShapeOrientation.NORTH_UP));
		assertEquals(bit(Direction.DOWN) | bit(Direction.NORTH), ShapeProfiles.fullFaceMask(ArmorShape.SLOPE_2X1_BASE, ShapeOrientation.NORTH_UP));
		assertEquals(bit(Direction.DOWN), ShapeProfiles.fullFaceMask(ArmorShape.SLOPE_2X1_TIP, ShapeOrientation.NORTH_UP));
		assertEquals(0, ShapeProfiles.fullFaceMask(ArmorShape.CORNER_2X1_BASE, ShapeOrientation.NORTH_UP));
		assertEquals(0, ShapeProfiles.fullFaceMask(ArmorShape.CORNER_2X1_TIP, ShapeOrientation.NORTH_UP));
		assertEquals(bit(Direction.DOWN) | bit(Direction.NORTH) | bit(Direction.EAST),
			ShapeProfiles.fullFaceMask(ArmorShape.INV_CORNER_2X1_BASE, ShapeOrientation.NORTH_UP));
		assertEquals(bit(Direction.DOWN) | bit(Direction.EAST), ShapeProfiles.fullFaceMask(ArmorShape.INV_CORNER_2X1_TIP, ShapeOrientation.NORTH_UP));
		assertEquals(bit(Direction.DOWN), ShapeProfiles.fullFaceMask(ArmorShape.SLOPED_CORNER, ShapeOrientation.NORTH_UP));
		assertEquals(bit(Direction.DOWN) | bit(Direction.WEST) | bit(Direction.NORTH),
			ShapeProfiles.fullFaceMask(ArmorShape.INV_SLOPED_CORNER, ShapeOrientation.NORTH_UP));
	}

	@Test
	void masksFollowTheOrientation() {
		for (ArmorShape shape : ArmorShape.values()) {
			int canonical = ShapeProfiles.fullFaceMask(shape, ShapeOrientation.NORTH_UP);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				int expected = 0;
				for (Direction direction : Direction.values()) {
					if ((canonical & bit(direction)) != 0) {
						expected |= bit(orientation.rotation().apply(direction));
					}
				}
				assertEquals(expected, ShapeProfiles.fullFaceMask(shape, orientation), shape + " " + orientation);
			}
		}
		// Pente posée le dos à l'est, base au sud : étanche à l'est et au sud.
		ShapeOrientation sideways = ShapeOrientation.fromBaseAndBack(Direction.SOUTH, Direction.EAST);
		assertEquals(bit(Direction.SOUTH) | bit(Direction.EAST), ShapeProfiles.fullFaceMask(ArmorShape.SLOPE_1X1, sideways));
	}
}
