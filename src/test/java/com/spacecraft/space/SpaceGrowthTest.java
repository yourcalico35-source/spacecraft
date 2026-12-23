package com.spacecraft.space;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.SpaceGrowth.AirSource;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Cultures de l'espace ({@link SpaceGrowth}) : quelles plantes poussent, et où elles prennent leur air. Sans monde ni
 * pièce : la règle de la pièce est vérifiée par les GameTests ({@code SpaceCropGameTests}).
 */
class SpaceGrowthTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void plantsThatGrowAreGrowthBlocks() {
		List<Block> plants = List.of(Blocks.WHEAT, Blocks.CARROTS, Blocks.POTATOES, Blocks.BEETROOTS, Blocks.TORCHFLOWER_CROP, Blocks.PITCHER_CROP,
			Blocks.MELON_STEM, Blocks.PUMPKIN_STEM, Blocks.OAK_SAPLING, Blocks.MANGROVE_PROPAGULE, Blocks.SUGAR_CANE, Blocks.CACTUS, Blocks.BAMBOO,
			Blocks.BAMBOO_SAPLING, Blocks.SWEET_BERRY_BUSH, Blocks.COCOA, Blocks.NETHER_WART, Blocks.BROWN_MUSHROOM, Blocks.KELP, Blocks.CAVE_VINES,
			Blocks.WEEPING_VINES, Blocks.TWISTING_VINES, Blocks.VINE, Blocks.CHORUS_FLOWER);
		for (Block plant : plants) {
			assertTrue(SpaceGrowth.isGrowthBlock(plant), plant + " devrait être une plante qui pousse");
		}
	}

	/** Herbe et nylium qui se propagent, feuilles qui dépérissent, et tout ce qui évolue sans être une plante : vanilla. */
	@Test
	void spreadingDecayingAndNonPlantBlocksAreNotGrowthBlocks() {
		List<Block> others = List.of(Blocks.GRASS_BLOCK, Blocks.MYCELIUM, Blocks.CRIMSON_NYLIUM, Blocks.OAK_LEAVES, Blocks.MANGROVE_LEAVES, Blocks.ICE,
			Blocks.FARMLAND, Blocks.COPPER_BLOCK.weathering().unaffected(), Blocks.BUDDING_AMETHYST, Blocks.POINTED_DRIPSTONE, Blocks.TURTLE_EGG,
			Blocks.OPEN_EYEBLOSSOM, Blocks.CLOSED_EYEBLOSSOM, Blocks.SNOW);
		for (Block block : others) {
			assertFalse(SpaceGrowth.isGrowthBlock(block), block + " ne devrait pas être une plante qui pousse");
		}
	}

	@Test
	void airSourceIsThePlantCellTheCellsAboveAndBelowAWallOrNoneUnderWater() {
		assertEquals(AirSource.OWN_CELL, SpaceGrowth.airSource(Blocks.WHEAT.defaultBlockState()), "blé : sa propre case");
		assertEquals(AirSource.OWN_CELL, SpaceGrowth.airSource(Blocks.SUGAR_CANE.defaultBlockState()), "canne à sucre : sa propre case");
		assertEquals(AirSource.OWN_CELL, SpaceGrowth.airSource(Blocks.CACTUS.defaultBlockState()), "cactus (forme partielle) : sa propre case");
		// Parois : l'air du dessus (pousse vers le haut) ou du dessous (pousse vers le bas), l'une des deux suffit.
		assertEquals(AirSource.ABOVE_OR_BELOW, SpaceGrowth.airSource(Blocks.GRASS_BLOCK.defaultBlockState()), "herbe (paroi)");
		assertEquals(AirSource.ABOVE_OR_BELOW, SpaceGrowth.airSource(Blocks.CHORUS_FLOWER.defaultBlockState()), "fleur de chorus (paroi)");
		assertEquals(AirSource.ABOVE_OR_BELOW, SpaceGrowth.airSource(Blocks.ROOTED_DIRT.defaultBlockState()), "terre racinée (paroi, racines dessous)");
		assertEquals(AirSource.ABOVE_OR_BELOW, SpaceGrowth.airSource(Blocks.MOSS_BLOCK.defaultBlockState()), "bloc de mousse (paroi)");
		assertEquals(AirSource.NONE, SpaceGrowth.airSource(Blocks.KELP.defaultBlockState()), "algue : sous l'eau");
		BlockState waterlogged = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
			.setValue(BlockStateProperties.WATERLOGGED, true);
		assertEquals(AirSource.NONE, SpaceGrowth.airSource(waterlogged), "dalle gorgée d'eau");
		BlockState drownedPropagule = Blocks.MANGROVE_PROPAGULE.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
		assertEquals(AirSource.NONE, SpaceGrowth.airSource(drownedPropagule), "propagule noyée");
	}
}
