package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Étanchéité par face (P7_DESIGN §3, étape 1) sur des états vanilla réels. Les côtés exacts des portes, trappes et escaliers,
 * déduits des formes vanilla ({@code boxZ}, {@code rotateHorizontal}), sont figés ici.
 */
class AirtightnessTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static List<Direction> sealed(AirtightProfile profile) {
		List<Direction> faces = new ArrayList<>();
		for (Direction direction : Direction.values()) {
			if (profile.sealed(direction)) {
				faces.add(direction);
			}
		}
		return faces;
	}

	private static List<Direction> sealedHorizontal(AirtightProfile profile) {
		return sealed(profile).stream().filter(direction -> direction.getAxis().isHorizontal()).toList();
	}

	@Test
	void fullBlocksAreWallsAndAirIsEmpty() {
		assertSame(AirtightProfile.WALL, Airtightness.profile(Blocks.STONE.defaultBlockState()));
		assertSame(AirtightProfile.WALL, Airtightness.profile(Blocks.GLASS.defaultBlockState()));
		assertSame(AirtightProfile.EMPTY, Airtightness.profile(Blocks.AIR.defaultBlockState()));
		assertSame(AirtightProfile.EMPTY, Airtightness.profile(Blocks.TORCH.defaultBlockState()));
	}

	@Test
	void slabsSealOnlyTheirFullFace() {
		BlockState bottom = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
		BlockState top = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
		BlockState full = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE);
		assertEquals(List.of(Direction.DOWN), sealed(Airtightness.profile(bottom)));
		assertEquals(List.of(Direction.UP), sealed(Airtightness.profile(top)));
		assertSame(AirtightProfile.WALL, Airtightness.profile(full));
		// Faces latérales partielles, gardées pour le test d'union.
		assertNotNull(Airtightness.profile(bottom).partialFace(Direction.EAST));
	}

	/** Escalier droit bas tourné au nord : le dessous et le dos (nord, partie haute) sont étanches ; les autres faces partielles. */
	@Test
	void straightStairSealsItsBaseAndBack() {
		BlockState stair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH)
			.setValue(StairBlock.HALF, Half.BOTTOM).setValue(StairBlock.SHAPE, StairsShape.STRAIGHT);
		AirtightProfile profile = Airtightness.profile(stair);
		assertEquals(List.of(Direction.DOWN, Direction.NORTH), sealed(profile));
		assertNotNull(profile.partialFace(Direction.SOUTH));
		assertNotNull(profile.partialFace(Direction.UP));
		assertNotNull(profile.partialFace(Direction.EAST));
	}

	/** Porte en fer tournée au nord : fermée, sa face sud est étanche ; ouverte, une face perpendiculaire (le long du mur). */
	@Test
	void doorsSealOneFaceWhenClosedAndAnotherWhenOpen() {
		BlockState closed = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH).setValue(DoorBlock.OPEN, false)
			.setValue(DoorBlock.HINGE, DoorHingeSide.LEFT).setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
		BlockState open = closed.setValue(DoorBlock.OPEN, true);
		assertEquals(List.of(Direction.SOUTH), sealed(Airtightness.profile(closed)));
		List<Direction> openFaces = sealed(Airtightness.profile(open));
		assertEquals(1, openFaces.size(), "ouverte : " + openFaces);
		assertEquals(Direction.Axis.X, openFaces.getFirst().getAxis(), "la porte ouverte longe le mur");
	}

	@Test
	void trapdoorsSealTheirClosedFace() {
		BlockState bottom = Blocks.IRON_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.BOTTOM).setValue(TrapDoorBlock.OPEN, false);
		BlockState top = bottom.setValue(TrapDoorBlock.HALF, Half.TOP);
		BlockState open = bottom.setValue(TrapDoorBlock.OPEN, true).setValue(TrapDoorBlock.FACING, Direction.NORTH);
		assertEquals(List.of(Direction.DOWN), sealed(Airtightness.profile(bottom)));
		assertEquals(List.of(Direction.UP), sealed(Airtightness.profile(top)));
		List<Direction> openFaces = sealed(Airtightness.profile(open));
		assertEquals(1, openFaces.size(), "ouverte : " + openFaces);
		assertEquals(1, sealedHorizontal(Airtightness.profile(open)).size());
	}

	/** Eau, colonne de bulles : parois (poche d'air sous l'eau) ; un escalier noyé garde sa forme. */
	@Test
	void fluidsWithoutCollisionAreWalls() {
		assertSame(AirtightProfile.WALL, Airtightness.profile(Blocks.WATER.defaultBlockState()));
		assertSame(AirtightProfile.WALL, Airtightness.profile(Blocks.BUBBLE_COLUMN.defaultBlockState()));
		assertSame(AirtightProfile.WALL, Airtightness.profile(Blocks.LAVA.defaultBlockState()));
		BlockState stair = Blocks.STONE_STAIRS.defaultBlockState();
		assertSame(Airtightness.profile(stair), Airtightness.profile(stair.setValue(StairBlock.WATERLOGGED, true)));
	}

	/** Dérogations (tags, palier) : vitre paroi, tapis vide, bloc en construction vide. */
	@Test
	void overridesWinOverTheShape() {
		Airtightness.Overrides overrides = overrides(state -> state.is(Blocks.GLASS_PANE), state -> state.is(Blocks.CARPET.pick(DyeColor.WHITE)),
			state -> state.is(Blocks.IRON_BLOCK));
		assertSame(AirtightProfile.WALL, Airtightness.profile(Blocks.GLASS_PANE.defaultBlockState(), overrides));
		assertSame(AirtightProfile.EMPTY, Airtightness.profile(Blocks.CARPET.pick(DyeColor.WHITE).defaultBlockState(), overrides));
		assertSame(AirtightProfile.EMPTY, Airtightness.profile(Blocks.IRON_BLOCK.defaultBlockState(), overrides));
		// Sans dérogation : le tapis ferme sa face du bas, la vitre seule (montant) laisse passer.
		Airtightness.Overrides none = overrides(state -> false, state -> false, state -> false);
		assertEquals(List.of(Direction.DOWN), sealed(Airtightness.profile(Blocks.CARPET.pick(DyeColor.WHITE).defaultBlockState(), none)));
		assertTrue(sealed(Airtightness.profile(Blocks.GLASS_PANE.defaultBlockState(), none)).isEmpty());
	}

	/** Une dalle basse contre une dalle haute ferme le passage ; deux dalles basses le laissent ouvert. */
	@Test
	void halfFacesCloseTogetherWhenTheirUnionCoversTheFace() {
		AirtightProfile bottom = Airtightness.profile(Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
		AirtightProfile top = Airtightness.profile(Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
		assertTrue(Airtightness.passageClosed(bottom, Direction.EAST, top));
		assertTrue(Airtightness.passageClosed(top, Direction.WEST, bottom));
		assertFalse(Airtightness.passageClosed(bottom, Direction.EAST, bottom));
		assertFalse(Airtightness.passageClosed(bottom, Direction.EAST, AirtightProfile.EMPTY));
		assertTrue(Airtightness.passageClosed(bottom, Direction.DOWN, AirtightProfile.EMPTY));
	}

	/** Cache et internement : même instance pour deux appels, et pour deux états de même forme. */
	@Test
	void profilesAreCanonical() {
		BlockState stoneSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
		BlockState oakSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
		assertSame(Airtightness.profile(stoneSlab), Airtightness.profile(stoneSlab));
		assertSame(Airtightness.profile(stoneSlab), Airtightness.profile(oakSlab));
		assertSame(Airtightness.profile(stoneSlab), Airtightness.profile(stoneSlab, Airtightness.DEFAULT));
	}

	private static Airtightness.Overrides overrides(Predicate<BlockState> airtight, Predicate<BlockState> notAirtight,
		Predicate<BlockState> openStage) {
		return new Airtightness.Overrides() {
			@Override
			public boolean airtightTag(BlockState state) {
				return airtight.test(state);
			}

			@Override
			public boolean notAirtightTag(BlockState state) {
				return notAirtight.test(state);
			}

			@Override
			public boolean openStage(BlockState state) {
				return openStage.test(state);
			}
		};
	}
}
