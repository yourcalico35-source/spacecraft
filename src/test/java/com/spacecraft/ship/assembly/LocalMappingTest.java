package com.spacecraft.ship.assembly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Application entière entre repères locaux (P8, lot 0) : blocs, points continus et directions cohérents. */
class LocalMappingTest {
	@Test
	void identityLeavesEverythingInPlace() {
		assertTrue(LocalMapping.IDENTITY.isIdentity());
		BlockPos pos = new BlockPos(3, -7, 12);
		assertEquals(pos, LocalMapping.IDENTITY.apply(pos));
		assertEquals(new Vec3(3.25, -6.5, 12.75), LocalMapping.IDENTITY.apply(new Vec3(3.25, -6.5, 12.75)));
	}

	@Test
	void pointsFollowTheirBlocksForEveryAxisRotation() {
		BlockPos offset = new BlockPos(5, -2, 9);
		for (AxisRotation rotation : AxisRotation.ALL) {
			LocalMapping mapping = new LocalMapping(rotation, offset);
			assertEquals(rotation == AxisRotation.IDENTITY && offset.equals(BlockPos.ZERO), mapping.isIdentity());
			for (BlockPos pos : new BlockPos[] {BlockPos.ZERO, new BlockPos(1, 2, 3), new BlockPos(-4, 0, 7)}) {
				BlockPos mapped = mapping.apply(pos);
				// Le centre d'un bloc va au centre de son image.
				Vec3 center = mapping.apply(Vec3.atCenterOf(pos));
				assertTrue(center.distanceTo(Vec3.atCenterOf(mapped)) < 1.0e-12, rotation + " " + pos + " : " + center + " / " + mapped);
				// Un point dans le bloc reste dans l'image du bloc.
				Vec3 inside = mapping.apply(new Vec3(pos.getX() + 0.1, pos.getY() + 0.8, pos.getZ() + 0.3));
				assertEquals(mapped, BlockPos.containing(inside), rotation + " " + pos);
				// Voisins et directions concordent.
				for (Direction direction : Direction.values()) {
					assertEquals(mapped.relative(mapping.apply(direction)), mapping.apply(pos.relative(direction)), rotation + " " + direction);
					Vec3 step = mapping.applyDirection(new Vec3(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
					Direction image = mapping.apply(direction);
					assertTrue(step.distanceTo(new Vec3(image.getStepX(), image.getStepY(), image.getStepZ())) < 1.0e-12, rotation + " " + direction);
				}
			}
		}
		assertFalse(new LocalMapping(AxisRotation.IDENTITY, offset).isIdentity());
	}

	/** Lot C : inverse et composition (chaînes de relocalisations), pour les 24 × 24 rotations. */
	@Test
	void inverseAndCompositionAreExact() {
		BlockPos[] samples = {BlockPos.ZERO, new BlockPos(1, 2, 3), new BlockPos(-4, 0, 7), new BlockPos(9, -5, -2)};
		for (AxisRotation first : AxisRotation.ALL) {
			LocalMapping a = new LocalMapping(first, new BlockPos(3, -1, 4));
			LocalMapping back = a.inverse();
			for (BlockPos pos : samples) {
				assertEquals(pos, back.apply(a.apply(pos)), "inverse de " + first);
				Vec3 point = new Vec3(pos.getX() + 0.3, pos.getY() + 0.9, pos.getZ() + 0.1);
				assertTrue(back.apply(a.apply(point)).distanceTo(point) < 1.0e-12, "point, inverse de " + first);
			}
			assertTrue(a.then(back).isIdentity(), "a puis a⁻¹ = identité");
			for (AxisRotation second : AxisRotation.ALL) {
				LocalMapping b = new LocalMapping(second, new BlockPos(-2, 6, 1));
				LocalMapping composed = a.then(b);
				for (BlockPos pos : samples) {
					assertEquals(b.apply(a.apply(pos)), composed.apply(pos), first + " puis " + second);
				}
			}
		}
	}

	/** Lot C : application d'une fusion, le bloc de fusion de l'absorbé arrive devant celui du survivant. */
	@Test
	void mergeMappingPlacesTheMergeBlockInFront() {
		BlockPos survivorBlock = new BlockPos(4, 1, -2);
		BlockPos absorbedBlock = new BlockPos(-3, 0, 5);
		for (AxisRotation rotation : AxisRotation.ALL) {
			for (Direction facing : Direction.values()) {
				LocalMapping mapping = LocalMapping.merge(rotation, absorbedBlock, survivorBlock, facing);
				assertEquals(survivorBlock.relative(facing), mapping.apply(absorbedBlock), rotation + " " + facing);
				assertEquals(rotation, mapping.rotation());
			}
		}
	}
}
