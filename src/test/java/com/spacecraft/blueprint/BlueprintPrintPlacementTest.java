package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.AxisRotation;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

/**
 * Placement d'un plan imprimé ({@code /spacecraft blueprint print}, P9_DESIGN §9.10), fonctions pures de {@link BlueprintPrinter} :
 * rotation vanilla → rotation axiale en lacet, boîte posée sur une case d'appui (centrée), boîte devant les pieds du joueur (écart
 * de 2 blocs, ni les pieds ni la tête dedans), images des cases d'un plan en L pour les 4 rotations.
 */
class BlueprintPrintPlacementTest {
	private static final List<Direction> HORIZONTAL = List.of(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST);
	private static final List<Vec3i> SIZES = List.of(new Vec3i(1, 1, 1), new Vec3i(3, 2, 3), new Vec3i(4, 1, 2), new Vec3i(5, 3, 6),
		new Vec3i(2, 7, 9));

	@Test
	void eachVanillaRotationIsOneYawOnlyAxisRotation() {
		for (Rotation rotation : Rotation.values()) {
			AxisRotation yaw = BlueprintPrinter.yaw(rotation);
			assertTrue(yaw.isYawOnly(), rotation + " : lacet seul");
			assertEquals(rotation, yaw.asYawRotation(), rotation + " : même rotation vanilla");
			assertEquals(1L, AxisRotation.ALL.stream().filter(candidate -> candidate.asYawRotation() == rotation).count(),
				rotation + " : une seule rotation axiale");
		}
		assertEquals(AxisRotation.IDENTITY, BlueprintPrinter.yaw(Rotation.NONE), "sans rotation : identité");
		assertEquals(Direction.EAST, BlueprintPrinter.yaw(Rotation.CLOCKWISE_90).apply(Direction.NORTH), "quart de tour horaire vu d'en haut");
		assertEquals(Direction.SOUTH, BlueprintPrinter.yaw(Rotation.CLOCKWISE_180).apply(Direction.NORTH), "demi-tour");
		assertEquals(Direction.WEST, BlueprintPrinter.yaw(Rotation.COUNTERCLOCKWISE_90).apply(Direction.NORTH), "quart de tour antihoraire");
	}

	@Test
	void rotatedSizeSwapsHorizontalSpansOnQuarterTurns() {
		BoundingBox plan = new BoundingBox(0, 0, 0, 4, 1, 1);
		assertEquals(new Vec3i(5, 2, 2), BlueprintPrinter.rotatedSize(plan, BlueprintPrinter.yaw(Rotation.NONE)));
		assertEquals(new Vec3i(5, 2, 2), BlueprintPrinter.rotatedSize(plan, BlueprintPrinter.yaw(Rotation.CLOCKWISE_180)));
		assertEquals(new Vec3i(2, 2, 5), BlueprintPrinter.rotatedSize(plan, BlueprintPrinter.yaw(Rotation.CLOCKWISE_90)));
		assertEquals(new Vec3i(2, 2, 5), BlueprintPrinter.rotatedSize(plan, BlueprintPrinter.yaw(Rotation.COUNTERCLOCKWISE_90)));
	}

	@Test
	void minAboveCentresTheBoxOnTheSupportCell() {
		BlockPos support = new BlockPos(10, 64, -20);
		// Taille impaire : centrée exactement ; paire : la case du milieu côté négatif est sur l'appui.
		assertEquals(new BlockPos(9, 65, -21), BlueprintPrinter.minAbove(support, new Vec3i(3, 2, 3)));
		assertEquals(new BlockPos(9, 65, -20), BlueprintPrinter.minAbove(support, new Vec3i(4, 1, 2)));
		assertEquals(new BlockPos(10, 65, -20), BlueprintPrinter.minAbove(support, new Vec3i(1, 1, 1)));
		for (Vec3i size : SIZES) {
			BlockPos min = BlueprintPrinter.minAbove(support, size);
			assertEquals(support.getY() + 1, min.getY(), size + " : couche du bas juste au-dessus de l'appui");
			assertTrue(min.getX() <= support.getX() && support.getX() <= min.getX() + size.getX() - 1, size + " : appui sous la boîte en x");
			assertTrue(min.getZ() <= support.getZ() && support.getZ() <= min.getZ() + size.getZ() - 1, size + " : appui sous la boîte en z");
			int left = support.getX() - min.getX();
			int right = min.getX() + size.getX() - 1 - support.getX();
			assertTrue(right - left == 0 || right - left == 1, size + " : centrée en x (" + left + ", " + right + ")");
		}
	}

	@Test
	void minInFrontLeavesExactlyTheGapAndNeverContainsThePlayer() {
		BlockPos feet = new BlockPos(-3, 70, 41);
		for (Direction facing : HORIZONTAL) {
			for (Vec3i size : SIZES) {
				for (int gap = 0; gap <= 3; gap++) {
					BlockPos min = BlueprintPrinter.minInFront(feet, facing, size, gap);
					BoundingBox box = new BoundingBox(min.getX(), min.getY(), min.getZ(), min.getX() + size.getX() - 1, min.getY() + size.getY() - 1,
						min.getZ() + size.getZ() - 1);
					String what = facing + ", " + size + ", écart " + gap;
					assertFalse(box.isInside(feet), what + " : pieds dans la boîte");
					assertFalse(box.isInside(feet.above()), what + " : tête dans la boîte");
					assertEquals(feet.getY(), min.getY(), what + " : bas de la boîte au Y des pieds");
					int free = switch (facing) {
						case SOUTH -> box.minZ() - feet.getZ() - 1;
						case NORTH -> feet.getZ() - box.maxZ() - 1;
						case EAST -> box.minX() - feet.getX() - 1;
						case WEST -> feet.getX() - box.maxX() - 1;
						default -> throw new AssertionError(facing);
					};
					assertEquals(gap, free, what + " : cases libres entre les pieds et la face proche");
					// Centrée sur le côté : la colonne des pieds traverse la boîte.
					if (facing.getAxis() == Direction.Axis.Z) {
						assertTrue(box.minX() <= feet.getX() && feet.getX() <= box.maxX(), what + " : centrée en x");
					} else {
						assertTrue(box.minZ() <= feet.getZ() && feet.getZ() <= box.maxZ(), what + " : centrée en z");
					}
				}
			}
			assertEquals(BlueprintPrinter.DEFAULT_GAP, 2, "écart par défaut");
		}
		assertThrows(IllegalArgumentException.class, () -> BlueprintPrinter.minInFront(feet, Direction.UP, new Vec3i(1, 1, 1), 2), "face verticale");
	}

	/**
	 * Plan en L (5 cases touchant toutes les faces de sa boîte) : pour chacune des 4 rotations, toutes les images tombent dans
	 * {@code [min, min + taille)}, sans doublon, et remplissent les extrémités de la boîte ; les écarts entre cases tournent avec R.
	 */
	@Test
	void lShapedPlanStaysInItsBoxForEveryRotation() {
		List<BlockPos> cells = List.of(new BlockPos(0, 0, 0), new BlockPos(1, 0, 0), new BlockPos(2, 0, 0), new BlockPos(0, 0, 1),
			new BlockPos(0, 1, 1));
		BoundingBox plan = new BoundingBox(0, 0, 0, 2, 1, 1);
		BlockPos min = new BlockPos(100, 64, -7);
		for (Rotation rotation : Rotation.values()) {
			AxisRotation yaw = BlueprintPrinter.yaw(rotation);
			BlueprintPrinter.Placement placement = new BlueprintPrinter.Placement(min, yaw);
			Vec3i size = BlueprintPrinter.rotatedSize(plan, yaw);
			BoundingBox expected = new BoundingBox(min.getX(), min.getY(), min.getZ(), min.getX() + size.getX() - 1, min.getY() + size.getY() - 1,
				min.getZ() + size.getZ() - 1);
			assertEquals(expected, BlueprintPrinter.worldBox(plan, placement), rotation + " : boîte monde");
			Set<BlockPos> images = new HashSet<>();
			int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
			int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
			for (BlockPos cell : cells) {
				BlockPos world = BlueprintPrinter.toWorld(cell, plan, placement);
				assertTrue(expected.isInside(world), rotation + " : " + cell + " → " + world + " hors de " + expected);
				assertTrue(images.add(world), rotation + " : doublon " + world);
				minX = Math.min(minX, world.getX());
				minY = Math.min(minY, world.getY());
				minZ = Math.min(minZ, world.getZ());
				maxX = Math.max(maxX, world.getX());
				maxY = Math.max(maxY, world.getY());
				maxZ = Math.max(maxZ, world.getZ());
			}
			assertEquals(expected, new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ), rotation + " : les cases remplissent la boîte");
			BlockPos step = BlueprintPrinter.toWorld(new BlockPos(1, 0, 0), plan, placement).subtract(BlueprintPrinter.toWorld(BlockPos.ZERO, plan, placement));
			assertEquals(yaw.apply(1, 0, 0), step, rotation + " : l'écart entre deux cases tourne avec R");
		}
	}

	@Test
	void placementHelpersUseTheRotatedSize() {
		BoundingBox plan = new BoundingBox(0, 0, 0, 4, 0, 0);
		AxisRotation quarter = BlueprintPrinter.yaw(Rotation.CLOCKWISE_90);
		BlockPos support = new BlockPos(0, 10, 0);
		BlueprintPrinter.Placement above = BlueprintPrinter.Placement.above(support, plan, quarter);
		assertEquals(quarter, above.rotation());
		assertEquals(new BlockPos(0, 11, -2), above.min(), "plan de 5 × 1 × 1 tourné : 1 × 1 × 5, centré sur l'appui");
		BlueprintPrinter.Placement front = BlueprintPrinter.Placement.inFront(BlockPos.ZERO, Direction.EAST, plan, AxisRotation.IDENTITY,
			BlueprintPrinter.DEFAULT_GAP);
		assertEquals(new BlockPos(3, 0, 0), front.min(), "vers l'est : deux cases libres, puis le plan dans sa longueur");
	}
}
