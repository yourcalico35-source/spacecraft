package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Placement d'un plan dans une grille (P9_DESIGN §9.4) : réciproque exacte sur les 24 rotations, ancre posée sur l'origine,
 * alignement de l'orientation du projecteur d'ancre, boîte de grille, auto-projection exacte (réparation).
 */
class BlueprintTransformTest {
	@Test
	void toPlanIsTheExactInverseForAllRotations() {
		Random random = new Random(3);
		for (AxisRotation rotation : AxisRotation.ALL) {
			BlockPos origin = new BlockPos(random.nextInt(2000) - 1000, random.nextInt(300) - 64, random.nextInt(2000) - 1000);
			BlockPos anchor = new BlockPos(random.nextInt(20), random.nextInt(20) - 1, random.nextInt(20));
			BlueprintTransform transform = new BlueprintTransform(origin, rotation, anchor);
			assertEquals(origin, transform.toGrid(anchor), "l'ancre va sur l'origine");
			for (int i = 0; i < 50; i++) {
				BlockPos plan = new BlockPos(random.nextInt(40) - 5, random.nextInt(40) - 5, random.nextInt(40) - 5);
				BlockPos grid = transform.toGrid(plan);
				assertEquals(plan, transform.toPlan(grid), "aller-retour par " + rotation);
				// Distances conservées (rotation axiale).
				assertEquals(plan.distManhattan(anchor), grid.distManhattan(origin));
			}
		}
	}

	@Test
	void gridBoundsContainEveryTransformedCell() {
		BoundingBox plan = new BoundingBox(0, 0, 0, 6, 2, 4);
		for (AxisRotation rotation : AxisRotation.ALL) {
			BlueprintTransform transform = new BlueprintTransform(new BlockPos(10, 70, -3), rotation, new BlockPos(3, -1, 2));
			BoundingBox grid = transform.toGrid(plan);
			assertEquals(plan.getXSpan() * plan.getYSpan() * plan.getZSpan(), grid.getXSpan() * grid.getYSpan() * grid.getZSpan(), "même volume");
			for (BlockPos cell : BlockPos.betweenClosed(0, 0, 0, 6, 2, 4)) {
				assertTrue(grid.isInside(transform.toGrid(cell)), "case " + cell + " par " + rotation);
			}
		}
	}

	@Test
	void alignmentMapsAnchorFacingOntoProjectorFacing() {
		for (Direction from : Direction.values()) {
			for (Direction to : Direction.values()) {
				AxisRotation rotation = BlueprintTransform.align(from, to);
				assertEquals(to, rotation.apply(from), from + " → " + to);
				if (from == to) {
					assertEquals(AxisRotation.IDENTITY, rotation, "même orientation : identité");
				}
			}
		}
		// Plan d'un projecteur tourné vers le nord, projeté par un projecteur tourné vers l'est : un quart de tour autour de Y.
		AxisRotation quarter = BlueprintTransform.align(Direction.NORTH, Direction.EAST);
		assertEquals(Direction.UP, quarter.apply(Direction.UP), "rotation horizontale");
	}

	@Test
	void selfProjectionIsExact() {
		// Vaisseau capturé : projecteur au plan en (4, 1, 2), tourné vers le sud ; repère local du vaisseau = plan + (−7, 3, 11).
		BlockPos shift = new BlockPos(-7, 3, 11);
		BlockPos planProjector = new BlockPos(4, 1, 2);
		BlueprintTransform transform = BlueprintTransform.of(planProjector.offset(shift), Direction.SOUTH, planProjector, Direction.SOUTH, BlockPos.ZERO,
			AxisRotation.IDENTITY);
		for (BlockPos cell : BlockPos.betweenClosed(0, 0, 0, 8, 3, 5)) {
			assertEquals(cell.offset(shift), transform.toGrid(cell), "chaque bloc retombe sur lui-même");
		}
		// Décalage et rotation du joueur : appliqués autour du projecteur (ancre), décalage non tourné.
		AxisRotation turn = BlueprintTransform.align(Direction.NORTH, Direction.EAST);
		BlueprintTransform shifted = BlueprintTransform.of(planProjector.offset(shift), Direction.SOUTH, planProjector, Direction.SOUTH,
			new BlockPos(0, 5, 0), turn);
		assertEquals(planProjector.offset(shift).above(5), shifted.toGrid(planProjector));
		assertEquals(turn, shifted.rotation());
	}

	/**
	 * Grille tournée (désassemblage, fusion) : avec le décalage tourné et {@link BlueprintTransform#turnedUserRotation}, chaque case projetée
	 * va exactement où va la grille, pour toutes les rotations de grille, faces du projecteur et du plan, et rotations du joueur.
	 */
	@Test
	void turningTheGridTurnsTheWholeProjection() {
		BlockPos projector = new BlockPos(5, -2, 9);
		BlockPos offset = new BlockPos(3, -7, 1);
		BlockPos anchor = new BlockPos(2, 1, 4);
		List<BlockPos> cells = List.of(anchor, anchor.east(), anchor.above(2), anchor.south(3));
		List<@Nullable Direction> anchorFacings = new ArrayList<>(List.of(Direction.values()));
		anchorFacings.add(null);
		for (AxisRotation grid : AxisRotation.ALL) {
			for (Direction facing : Direction.values()) {
				for (Direction anchorFacing : anchorFacings) {
					for (AxisRotation user : AxisRotation.ALL) {
						BlueprintTransform before = BlueprintTransform.of(projector, facing, anchor, anchorFacing, offset, user);
						BlueprintTransform after = BlueprintTransform.of(turn(grid, projector), grid.apply(facing), anchor, anchorFacing, turn(grid, offset),
							BlueprintTransform.turnedUserRotation(facing, anchorFacing, user, grid));
						for (BlockPos cell : cells) {
							assertEquals(turn(grid, before.toGrid(cell)), after.toGrid(cell),
								() -> "grille " + grid.index() + ", projecteur " + facing + ", plan " + anchorFacing + ", joueur " + user.index());
						}
					}
				}
			}
		}
	}

	private static BlockPos turn(AxisRotation rotation, BlockPos pos) {
		return rotation.apply(pos.getX(), pos.getY(), pos.getZ());
	}

	/** Ancre extrême (plan forgé) : aucun débordement, positions ramenées aux bornes d'un int ; volume saturé (revue, S1). */
	@Test
	void extremeValuesDoNotOverflow() {
		BlueprintTransform transform = new BlueprintTransform(new BlockPos(29_999_000, 0, -29_999_000), AxisRotation.IDENTITY,
			new BlockPos(-2_147_483_647, 0, 2_147_483_647));
		BlockPos grid = transform.toGrid(new BlockPos(1, 0, 0));
		assertEquals(Integer.MAX_VALUE, grid.getX(), "x ramené au plus grand int");
		assertEquals(Integer.MIN_VALUE, grid.getZ(), "z ramené au plus petit int");
		assertEquals(Long.MAX_VALUE, BlueprintTransform.volume(new BoundingBox(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE,
			Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE)), "volume saturé");
		assertEquals(Long.MAX_VALUE, BlueprintTransform.volume(new BoundingBox(0, 0, 0, (1 << 28), (1 << 28), (1 << 28))), "volume saturé");
		assertEquals(24L, BlueprintTransform.volume(new BoundingBox(-1, 0, 5, 0, 2, 8)), "volume exact");
	}
}
