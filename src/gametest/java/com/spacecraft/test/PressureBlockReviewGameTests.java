package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.door.HangarShutterCurtainBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.pressure.AirtightProfile;
import com.spacecraft.pressure.Airtightness;
import com.spacecraft.registry.ModBlocks;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;

/**
 * Revue de l'étanchéité de tous les blocs (P7_DESIGN §3.7) : chaque état de chaque bloc du mod ferme ses six faces une fois soudé,
 * sauf les blocs de {@link #OPEN}, dont le modèle laisse voir un passage ; aucun ne ferme rien en construction. Un nouveau bloc
 * qui laisse passer l'air fait échouer ce test : l'ajouter à la liste et à la documentation, ou lui donner une forme pleine.
 */
public class PressureBlockReviewGameTests {
	private static final String WIDE = TopologyTests.WIDE;

	/** Blocs qui, soudés, ne ferment pas leurs six faces dans au moins un de leurs états. */
	private static final Set<Block> OPEN = open();

	private static Set<Block> open() {
		// Formes d'armure et de vitre, ancienne pente : faces pleines, et demi-faces (PressureHullGameTests).
		Set<Block> open = new LinkedHashSet<>(ModBlocks.ARMOR_SHAPES);
		open.add(ModBlocks.LIGHT_ARMOR_SLOPE);
		// Portes et rideau : parois fermés, ouverts dès qu'ils bougent.
		open.addAll(List.of(ModBlocks.SLIDING_DOOR, ModBlocks.HANGAR_DOOR, ModBlocks.HANGAR_SHUTTER_CURTAIN));
		// Modèles qui n'occupent qu'une partie de leur case.
		open.addAll(List.of(ModBlocks.CONVEYOR_TUBE, ModBlocks.MAGNETIC_PLATE, ModBlocks.PILOT_SEAT, ModBlocks.PASSENGER_SEAT, ModBlocks.CAMERA,
			ModBlocks.SOLAR_PANEL_4X2X1, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1, ModBlocks.MEDICAL_ROOM_2X1X2, ModBlocks.ANTENNA_1X6X2,
			ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET_3X3X3, ModBlocks.SCREEN_1X1, ModBlocks.SCREEN_2X1, ModBlocks.SCREEN_3X2));
		return open;
	}

	/** Chaque état soudé de chaque bloc du mod est une paroi, sauf ceux de la liste ; un chantier est toujours un trou. */
	@GameTest
	public void everyWeldedModBlockIsAWallUnlessListed(GameTestHelper helper) {
		List<String> wrong = new ArrayList<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			Identifier id = BuiltInRegistries.BLOCK.getKey(block);
			// test_footprint : bloc de développement, une de ses cases est une demi-dalle exprès.
			if (!id.getNamespace().equals(SpaceCraft.MOD_ID) || id.getPath().equals("test_footprint") || !hasShape(helper, block)) {
				continue;
			}
			boolean leaky = false;
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				AirtightProfile profile = Airtightness.profile(state);
				if (BuildStage.isConstructible(state) && !BuildStage.isOperational(state)) {
					if (profile != AirtightProfile.EMPTY) {
						wrong.add(state + " ferme en construction");
					}
				} else {
					leaky |= !profile.wall();
				}
			}
			if (leaky != OPEN.contains(block)) {
				wrong.add(block + (leaky ? " laisse passer l'air sans être dans la liste" : " est dans la liste mais ferme toujours"));
			}
		}
		helper.assertTrue(wrong.isEmpty(), wrong.size() + " écarts : " + wrong.stream().limit(12).toList());
		helper.succeed();
	}

	/** Pièces de rendu internes (tête de tourelle, tige de piston…) : jamais posées, sans collision. */
	private static boolean hasShape(GameTestHelper helper, Block block) {
		return block.getStateDefinition().getPossibleStates().stream()
			.anyMatch(state -> !state.getCollisionShape(helper.getLevel(), BlockPos.ZERO).isEmpty());
	}

	/** Côtés entièrement fermés par un bloc posé : toutes les cases de ce côté y sont étanches. */
	private static Set<Direction> sealedSides(GameTestHelper helper, Block block, ShapeOrientation orientation) {
		BlockPos main = Footprints.mainAt(block, new BlockPos(5, 2, 5), orientation);
		Footprints.place(helper, block, main, orientation);
		List<BlockPos> cells = Footprints.cells(block, main, orientation);
		Set<Direction> sealed = EnumSet.noneOf(Direction.class);
		for (Direction side : Direction.values()) {
			if (cells.stream().filter(cell -> !cells.contains(cell.relative(side))).allMatch(cell -> Airtightness.profile(helper.getBlockState(cell)).sealed(side))) {
				sealed.add(side);
			}
		}
		helper.setBlock(main, Blocks.AIR);
		return sealed;
	}

	/**
	 * Blocs minces à empreinte : le côté que leur modèle couvre en entier ferme (dos d'un écran, face d'un panneau solaire, dessous
	 * de l'antenne, des tourelles et de la salle médicale), les autres non ; la caméra ne ferme rien. Vrai dans toute orientation.
	 */
	@GameTest(structure = WIDE)
	public void thinBlocksSealTheSideTheirModelCovers(GameTestHelper helper) {
		for (ShapeOrientation orientation : List.of(ShapeOrientation.NORTH_UP, ShapeOrientation.WEST_UP, ShapeOrientation.UP_EAST)) {
			for (Block block : List.of(ModBlocks.SCREEN_1X1, ModBlocks.SCREEN_2X1, ModBlocks.SCREEN_3X2)) {
				assertSides(helper, block, orientation, Direction.SOUTH);
			}
			for (Block block : List.of(ModBlocks.SOLAR_PANEL_4X2X1, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1)) {
				assertSides(helper, block, orientation, Direction.NORTH);
			}
			for (Block block : List.of(ModBlocks.ANTENNA_1X6X2, ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET_3X3X3)) {
				assertSides(helper, block, orientation, Direction.DOWN);
			}
			assertSides(helper, ModBlocks.CAMERA, orientation);
			// Salle médicale : seules la façade, le dessus et le flanc est de la fosse sont ouverts.
			assertSides(helper, ModBlocks.MEDICAL_ROOM_2X1X2, orientation, Direction.DOWN, Direction.SOUTH, Direction.WEST);
		}
		helper.succeed();
	}

	private static void assertSides(GameTestHelper helper, Block block, ShapeOrientation orientation, Direction... modelSides) {
		Set<Direction> expected = EnumSet.noneOf(Direction.class);
		for (Direction side : modelSides) {
			expected.add(orientation.rotation().apply(side));
		}
		helper.assertValueEqual(sealedSides(helper, block, orientation), expected, block + " " + orientation.getSerializedName() + " : côtés étanches");
	}

	/** Plaque magnétique : son plateau couvre sa face avant ; portes et rideau : parois fermés, rien dès qu'ils s'entrouvrent. */
	@GameTest
	public void platesAndDoors(GameTestHelper helper) {
		for (BlockState state : ModBlocks.MAGNETIC_PLATE.getStateDefinition().getPossibleStates()) {
			if (BuildStage.isOperational(state)) {
				Direction front = state.getValue(SEBlock.FACING);
				helper.assertValueEqual(Airtightness.profile(state).sealedMask(), 1 << front.get3DDataValue(), "plaque magnétique " + state);
			}
		}
		for (Block door : List.of(ModBlocks.SLIDING_DOOR, ModBlocks.HANGAR_DOOR)) {
			for (BlockState state : door.getStateDefinition().getPossibleStates()) {
				boolean closed = BuildStage.isOperational(state) && state.getValue(SlidingDoorBlock.PHASE) == 0;
				helper.assertTrue(Airtightness.profile(state) == (closed ? AirtightProfile.WALL : AirtightProfile.EMPTY), "porte " + state);
			}
		}
		for (BlockState state : ModBlocks.HANGAR_SHUTTER_CURTAIN.getStateDefinition().getPossibleStates()) {
			boolean closed = BuildStage.isOperational(state) && state.getValue(HangarShutterCurtainBlock.EXTENT) == HangarShutterCurtainBlock.FULL;
			helper.assertTrue(Airtightness.profile(state) == (closed ? AirtightProfile.WALL : AirtightProfile.EMPTY), "rideau " + state);
		}
		helper.succeed();
	}

	/**
	 * Blocs vanilla de construction, tags chargés : vitres et verres, parois ; porte et trappe fermées, la face contre laquelle elles
	 * sont plaquées ; barreaux, barrières, portillons et murets laissent passer l'air (cloisons au milieu de la case, à régler par
	 * datapack : P7_DESIGN §18).
	 */
	@GameTest
	public void vanillaBuildingBlocks(GameTestHelper helper) {
		int panes = 0;
		for (Block block : BuiltInRegistries.BLOCK) {
			String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
			boolean pane = path.endsWith("glass_pane");
			if (pane || path.equals("glass") || path.endsWith("stained_glass") || path.equals("tinted_glass")) {
				for (BlockState state : block.getStateDefinition().getPossibleStates()) {
					helper.assertTrue(Airtightness.profile(state).wall(), "verre " + state);
				}
				panes += pane ? 1 : 0;
			}
		}
		helper.assertTrue(panes >= 17, "vitres : " + panes);
		each(BlockTags.DOORS, state -> {
			if (!state.getValue(DoorBlock.OPEN)) {
				helper.assertValueEqual(Airtightness.profile(state).sealedMask(), 1 << state.getValue(DoorBlock.FACING).getOpposite().get3DDataValue(),
					"porte fermée " + state);
			}
		});
		each(BlockTags.TRAPDOORS, state -> {
			if (!state.getValue(TrapDoorBlock.OPEN)) {
				Direction face = state.getValue(TrapDoorBlock.HALF) == Half.BOTTOM ? Direction.DOWN : Direction.UP;
				helper.assertValueEqual(Airtightness.profile(state).sealedMask(), 1 << face.get3DDataValue(), "trappe fermée " + state);
			}
		});
		for (TagKey<Block> tag : List.of(BlockTags.FENCES, BlockTags.FENCE_GATES, BlockTags.WALLS, BlockTags.BARS)) {
			each(tag, state -> {
				// Sans poteau ni côté (état qui n'existe pas en jeu) et noyé : c'est de l'eau.
				if (!state.getCollisionShape(helper.getLevel(), BlockPos.ZERO).isEmpty()) {
					helper.assertValueEqual(Airtightness.profile(state).sealedMask(), 0, "cloison au milieu de la case " + state);
				}
			});
		}
		helper.succeed();
	}

	private static void each(TagKey<Block> tag, Consumer<BlockState> check) {
		for (Block block : BuiltInRegistries.BLOCK) {
			if (block.defaultBlockState().is(tag)) {
				block.getStateDefinition().getPossibleStates().forEach(check);
			}
		}
	}
}
