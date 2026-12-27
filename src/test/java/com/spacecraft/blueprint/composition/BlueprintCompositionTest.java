package com.spacecraft.blueprint.composition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Composition d'un plan ({@link BlueprintComposition}, P9_DESIGN §9.9) avec des blocs Minecraft (registres amorcés) : comptage par
 * bloc et non par état, blocs de deux cases (porte, grande plante, lit) comptés une fois, tri par rôle puis nombre puis
 * identifiant, totaux et icônes des rôles. Les blocs de plusieurs cases du mod (empreintes, porte coulissante) se vérifient en
 * GameTest ({@code BlueprintCompositionGameTests}) : leurs registres ne s'amorcent pas ici.
 */
class BlueprintCompositionTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static Block redBed() {
		return Blocks.BED.pick(DyeColor.RED);
	}

	private static BlueprintData capture(ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), "Composition", UUID.randomUUID(), "Testeur", 0L, storage, state -> false);
	}

	private static void door(ShipBlockStorage storage, BlockPos lower) {
		BlockState door = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH);
		storage.setBlockState(lower, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		storage.setBlockState(lower.above(), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
	}

	private static void bed(ShipBlockStorage storage, BlockPos foot, Direction facing) {
		BlockState bed = redBed().defaultBlockState().setValue(BedBlock.FACING, facing);
		storage.setBlockState(foot, bed.setValue(BedBlock.PART, BedPart.FOOT));
		storage.setBlockState(foot.relative(facing), bed.setValue(BedBlock.PART, BedPart.HEAD));
	}

	@Test
	void countsBlocksNotStates() {
		ShipBlockStorage storage = new ShipBlockStorage();
		Direction[] facings = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
		for (int i = 0; i < 8; i++) {
			storage.setBlockState(new BlockPos(i, 0, 0), Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, facings[i % 4]));
		}
		for (int i = 0; i < 5; i++) {
			storage.setBlockState(new BlockPos(i, 1, 0), Blocks.IRON_BLOCK.defaultBlockState());
		}
		BlueprintComposition composition = BlueprintComposition.of(capture(storage));
		assertEquals(8, composition.count(Blocks.OAK_STAIRS), "quatre orientations, un seul bloc");
		assertEquals(5, composition.count(Blocks.IRON_BLOCK));
		assertEquals(2, composition.entries().size());
		assertEquals(13, composition.total());
		assertEquals(List.of(new BlueprintComposition.RoleTotal(BlockRole.OTHER, 13, Blocks.OAK_STAIRS)), composition.roles());
	}

	@Test
	void twoCellBlocksCountOnce() {
		ShipBlockStorage storage = new ShipBlockStorage();
		door(storage, new BlockPos(0, 0, 0));
		door(storage, new BlockPos(1, 0, 0));
		door(storage, new BlockPos(2, 0, 0));
		// Deux portes empilées : quatre moitiés, deux portes (la moitié basse du haut est posée sur une moitié haute).
		door(storage, new BlockPos(4, 0, 0));
		door(storage, new BlockPos(4, 2, 0));
		bed(storage, new BlockPos(0, 0, 3), Direction.EAST);
		bed(storage, new BlockPos(0, 0, 5), Direction.SOUTH);
		storage.setBlockState(new BlockPos(6, 0, 0), Blocks.SUNFLOWER.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER));
		storage.setBlockState(new BlockPos(6, 1, 0), Blocks.SUNFLOWER.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
		BlueprintData plan = capture(storage);
		BlueprintComposition composition = BlueprintComposition.of(plan);
		assertEquals(5, composition.count(Blocks.IRON_DOOR), "une porte par paire de moitiés");
		assertEquals(2, composition.count(redBed()), "un lit par paire tête-pied");
		assertEquals(1, composition.count(Blocks.SUNFLOWER), "grande plante");
		assertEquals(16, plan.blockCount(), "toutes les cases sont dans le plan");
		assertEquals(8, composition.total());
	}

	@Test
	void orphanHalvesCountAsBlocks() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState door = Blocks.IRON_DOOR.defaultBlockState();
		// Moitié haute seule, puis moitié haute sur une moitié haute d'une autre porte : chacune compte (rien ne la rattache).
		storage.setBlockState(new BlockPos(0, 0, 0), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
		storage.setBlockState(new BlockPos(2, 0, 0), Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		storage.setBlockState(new BlockPos(2, 1, 0), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
		// Tête de lit sans pied.
		storage.setBlockState(new BlockPos(4, 0, 0), redBed().defaultBlockState().setValue(BedBlock.PART, BedPart.HEAD));
		BlueprintComposition composition = BlueprintComposition.of(capture(storage));
		assertEquals(2, composition.count(Blocks.IRON_DOOR));
		assertEquals(1, composition.count(Blocks.OAK_DOOR));
		assertEquals(1, composition.count(redBed()));
	}

	@Test
	void sortsByRoleThenCountThenId() {
		Map<Block, int[]> counts = new IdentityHashMap<>();
		counts.put(Blocks.STONE, new int[] {4, 0});
		counts.put(Blocks.DIRT, new int[] {9, 0});
		counts.put(Blocks.GLASS, new int[] {4, 0});
		counts.put(Blocks.IRON_BLOCK, new int[] {2, 0});
		counts.put(Blocks.GOLD_BLOCK, new int[] {7, 0});
		counts.put(Blocks.TNT, new int[] {1, 0});
		counts.put(Blocks.SAND, new int[] {0, 0});
		Map<Block, BlockRole> roles = Map.of(Blocks.IRON_BLOCK, BlockRole.ARMOR, Blocks.GOLD_BLOCK, BlockRole.ARMOR, Blocks.TNT, BlockRole.WEAPONS);
		BlueprintComposition composition = BlueprintComposition.from(counts, block -> roles.getOrDefault(block, BlockRole.OTHER),
			block -> BuiltInRegistries.BLOCK.getKey(block).toString(), block -> true);
		assertEquals(List.of(Blocks.TNT, Blocks.GOLD_BLOCK, Blocks.IRON_BLOCK, Blocks.DIRT, Blocks.GLASS, Blocks.STONE),
			composition.entries().stream().map(BlueprintComposition.Entry::block).toList(),
			"armes, blindage, autres ; nombre décroissant ; à égalité, identifiant (glass avant stone) ; zéro absent");
		assertEquals(List.of(new BlueprintComposition.RoleTotal(BlockRole.WEAPONS, 1, Blocks.TNT),
			new BlueprintComposition.RoleTotal(BlockRole.ARMOR, 9, Blocks.GOLD_BLOCK),
			new BlueprintComposition.RoleTotal(BlockRole.OTHER, 17, Blocks.DIRT)), composition.roles());
		assertEquals(27, composition.total());
		assertEquals(9, composition.count(BlockRole.ARMOR));
		assertEquals(0, composition.count(BlockRole.PROPULSION));
		assertEquals(0, composition.count(Blocks.SAND));
	}

	@Test
	void roleIconPrefersABlockWithAnItem() {
		Map<Block, int[]> counts = new IdentityHashMap<>();
		counts.put(Blocks.WATER, new int[] {50, 0});
		counts.put(Blocks.FIRE, new int[] {20, 0});
		counts.put(Blocks.STONE, new int[] {3, 0});
		BlueprintComposition composition = BlueprintComposition.from(counts, block -> BlockRole.OTHER,
			block -> BuiltInRegistries.BLOCK.getKey(block).toString(), block -> block.asItem() != Items.AIR);
		assertSame(Blocks.WATER, composition.entries().getFirst().block(), "le plus nombreux en tête de la grille");
		assertSame(Blocks.STONE, composition.roles().getFirst().representative(), "l'eau et le feu n'ont pas d'objet");

		counts.remove(Blocks.STONE);
		composition = BlueprintComposition.from(counts, block -> BlockRole.OTHER, block -> BuiltInRegistries.BLOCK.getKey(block).toString(),
			block -> block.asItem() != Items.AIR);
		assertSame(Blocks.WATER, composition.roles().getFirst().representative(), "aucun objet : le plus nombreux");
	}
}
