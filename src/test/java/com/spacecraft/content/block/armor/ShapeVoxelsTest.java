package com.spacecraft.content.block.armor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import com.spacecraft.content.block.armor.shape.ShapeVoxels;
import com.spacecraft.ship.math.AxisRotation;
import java.util.BitSet;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Formes voxel (ARMOR_SHAPES_DESIGN, décisions 3 et 4, §9) : l'occlusion est incluse dans la forme exacte, une face pleine
 * donne une tranche pleine et une face partielle jamais ; la collision a le volume exact à ±0,07 près et peu de boîtes
 * (pente : 8, demi-bloc : 1) ; les formes tournées sont les rotations exactes des cellules canoniques.
 */
class ShapeVoxelsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void occlusionIsInsideTheExactShape() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ShapeGeometry geometry = shape.geometry(orientation);
				ShapeVoxels.occlusion(shape, orientation).forAllBoxes((x1, y1, z1, x2, y2, z2) -> {
					for (double x : new double[] {x1, x2}) {
						for (double y : new double[] {y1, y2}) {
							for (double z : new double[] {z1, z2}) {
								assertTrue(geometry.contains(x, y, z, 1.0e-9), shape + " " + orientation + " : coin d'occlusion hors forme " + x + "," + y + "," + z);
							}
						}
					}
				});
			}
		}
	}

	@Test
	void fullFacesOccludeAsAFullBlockAndPartialFacesNever() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				VoxelShape occlusion = ShapeVoxels.occlusion(shape, orientation);
				for (Direction direction : Direction.values()) {
					boolean full = ShapeProfiles.profile(shape, orientation, direction) == ShapeProfiles.FULL;
					// Tranche imposée : le singleton plein pour une face pleine, vide pour une face partielle (jamais masquée à tort).
					assertSame(full ? Shapes.block() : Shapes.empty(), occlusion.getFaceShape(direction), shape + " " + orientation + " " + direction);
					assertEquals(full, Block.isFaceFull(occlusion, direction), shape + " " + orientation + " " + direction + " : face pleine");
				}
			}
		}
	}

	@Test
	void collisionVolumeAndBoxCount() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				VoxelShape collision = ShapeVoxels.collision(shape, orientation);
				double[] volume = {0.0};
				int[] boxes = {0};
				collision.forAllBoxes((x1, y1, z1, x2, y2, z2) -> {
					volume[0] += (x2 - x1) * (y2 - y1) * (z2 - z1);
					boxes[0]++;
				});
				assertEquals(shape.expectedVolume(), volume[0], 0.07, shape + " " + orientation + " : volume de collision");
				assertTrue(boxes[0] <= 40, shape + " " + orientation + " : " + boxes[0] + " boîtes");
				if (shape == ArmorShape.SLOPE_1X1) {
					assertEquals(8, boxes[0], "pente : boîtes");
				}
				if (shape == ArmorShape.HALF_BLOCK) {
					assertEquals(1, boxes[0], "demi-bloc : boîte exacte");
					assertEquals(0.5, volume[0], 1.0e-12);
				}
			}
		}
	}

	/** Cellules tournées = cellules de la forme tournée recalculées (voxelisation équivariante) ; partage entre orientations équivalentes. */
	@Test
	void rotatedCellsAreTheCellsOfTheRotatedShape() {
		for (ArmorShape shape : ArmorShape.values()) {
			BitSet center = ShapeVoxels.centerCells(shape);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ShapeGeometry geometry = shape.geometry(orientation);
				BitSet rotated = ShapeVoxels.rotate(center, orientation.rotation());
				int r = ShapeVoxels.RESOLUTION;
				for (int x = 0; x < r; x++) {
					for (int y = 0; y < r; y++) {
						for (int z = 0; z < r; z++) {
							boolean inside = geometry.contains((x + 0.5) / r, (y + 0.5) / r, (z + 0.5) / r, 1.0e-9);
							assertEquals(inside, rotated.get(ShapeVoxels.index(x, y, z)), shape + " " + orientation + " cellule " + x + "," + y + "," + z);
						}
					}
				}
				assertSame(ShapeVoxels.collision(shape, shape.canonical(orientation)), ShapeVoxels.collision(shape, orientation));
			}
			assertEquals(center, ShapeVoxels.rotate(center, AxisRotation.IDENTITY));
		}
	}
}
