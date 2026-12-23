package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.composition.BlockRole;
import com.spacecraft.blueprint.composition.BlockRoles;
import com.spacecraft.blueprint.composition.BlueprintComposition;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Composition d'un plan (P9_DESIGN §9.9, composition) avec les blocs du mod : un bloc de plusieurs cases (raffinerie de 16 cases,
 * grand propulseur, porte coulissante) compte une fois, pas une fois par case ; chaque bloc enregistré du mod a un rôle, sauf
 * les minerais, les blocs de minerai brut et le bloc d'essai des empreintes. Le reste (tri, blocs Minecraft) : {@code BlueprintCompositionTest} (JUnit).
 */
public class BlueprintCompositionGameTests {
	@GameTest(maxTicks = 20)
	public void multiCellBlocksCountOnce(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < 3; i++) {
			Footprints.put(storage, ModBlocks.REFINERY, Footprints.mainAt(ModBlocks.REFINERY, new BlockPos(i * 10, 0, 0), ShapeOrientation.SOUTH_UP),
				ShapeOrientation.SOUTH_UP);
		}
		for (int i = 0; i < 2; i++) {
			Footprints.put(storage, ModBlocks.LARGE_HYDROGEN_THRUSTER,
				Footprints.mainAt(ModBlocks.LARGE_HYDROGEN_THRUSTER, new BlockPos(i * 10, 0, 12), ShapeOrientation.EAST_UP), ShapeOrientation.EAST_UP);
		}
		// Porte coulissante de 2 blocs : moitié basse (case principale) ; l'état par défaut est l'ancienne porte d'une case.
		BlockState door = ModBlocks.SLIDING_DOOR.defaultBlockState().setValue(SlidingDoorBlock.HALF, DoorHalf.LOWER);
		for (int i = 0; i < 4; i++) {
			BlockPos main = new BlockPos(i * 4, 0, 30);
			List<MultiCellBlock.Cell> cells = MultiCellBlock.secondaries(door, main);
			helper.assertFalse(cells.isEmpty(), "porte coulissante : la moitié basse déclare sa moitié haute");
			storage.setBlockState(main, door);
			for (MultiCellBlock.Cell cell : cells) {
				storage.setBlockState(cell.pos(), cell.state());
			}
		}
		for (int i = 0; i < 5; i++) {
			storage.setBlockState(new BlockPos(i, 20, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Composition", UUID.randomUUID(), "Testeur", 0L, storage, state -> false);
		int refineryCells = Footprints.cells(ModBlocks.REFINERY, BlockPos.ZERO, ShapeOrientation.SOUTH_UP).size();
		int thrusterCells = Footprints.cells(ModBlocks.LARGE_HYDROGEN_THRUSTER, BlockPos.ZERO, ShapeOrientation.EAST_UP).size();
		helper.assertValueEqual(refineryCells, 16, "cases d'une raffinerie");
		helper.assertTrue(thrusterCells > 1, "grand propulseur de plusieurs cases");
		int doorCells = 1 + MultiCellBlock.secondaries(door, BlockPos.ZERO).size();
		helper.assertValueEqual(plan.blockCount(), 3 * refineryCells + 2 * thrusterCells + 4 * doorCells + 5, "toutes les cases sont dans le plan");

		BlueprintComposition composition = BlueprintComposition.of(plan);
		helper.assertValueEqual(composition.count(ModBlocks.REFINERY), 3, "raffineries");
		helper.assertValueEqual(composition.count(ModBlocks.LARGE_HYDROGEN_THRUSTER), 2, "grands propulseurs");
		helper.assertValueEqual(composition.count(ModBlocks.SLIDING_DOOR), 4, "portes coulissantes");
		helper.assertValueEqual(composition.count(ModBlocks.LIGHT_ARMOR_BLOCK), 5, "blindage");
		helper.assertValueEqual(composition.total(), 14, "total");
		helper.assertValueEqual(composition.roles().stream().map(BlueprintComposition.RoleTotal::role).toList(),
			List.of(BlockRole.PROPULSION, BlockRole.ARMOR, BlockRole.INDUSTRY, BlockRole.DOORS), "rôles dans l'ordre d'affichage");
		helper.assertValueEqual(composition.count(BlockRole.INDUSTRY), 3, "industrie");
		helper.succeed();
	}

	@GameTest(maxTicks = 20)
	public void everyModBlockHasARole(GameTestHelper helper) {
		List<String> unclassified = new ArrayList<>();
		List<String> wronglyClassified = new ArrayList<>();
		Set<String> rawBlocks = Arrays.stream(OreType.values()).map(OreType::rawBlockId).collect(Collectors.toSet());
		for (Block block : BuiltInRegistries.BLOCK) {
			Identifier id = BuiltInRegistries.BLOCK.getKey(block);
			if (!SpaceCraft.MOD_ID.equals(id.getNamespace())) {
				continue;
			}
			boolean exempt = id.getPath().endsWith("_ore") || rawBlocks.contains(id.getPath()) || id.getPath().equals("test_footprint");
			BlockRole role = BlockRoles.of(id);
			if (!exempt && role == BlockRole.OTHER) {
				unclassified.add(id.getPath());
			} else if (exempt && role != BlockRole.OTHER) {
				wronglyClassified.add(id.getPath());
			}
		}
		helper.assertTrue(unclassified.isEmpty(), "blocs du mod sans rôle : " + unclassified);
		helper.assertTrue(wronglyClassified.isEmpty(), "minerais, blocs de minerai brut ou bloc d'essai classés : " + wronglyClassified);
		helper.succeed();
	}
}
