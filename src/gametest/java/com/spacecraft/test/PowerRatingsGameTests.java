package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.power.PowerProducer;
import com.spacecraft.grid.power.PowerRatings;
import com.spacecraft.grid.power.PowerStorage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.physics.BlockMass;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Valeurs montrées par la palette de construction (touche G) : puissance maximale fournie ({@link PowerRatings}) et poids du bloc entier
 * ({@link BlockMass#whole}).
 */
public class PowerRatingsGameTests {
	/** Un bloc du mod a une puissance maximale affichée si, et seulement si, sa block entity fournit de l'électricité au réseau. */
	@GameTest
	public void everyProducerHasARating(GameTestHelper helper) {
		int producers = 0;
		for (Block block : BuiltInRegistries.BLOCK) {
			if (!SpaceCraft.MOD_ID.equals(BuiltInRegistries.BLOCK.getKey(block).getNamespace())) {
				continue;
			}
			BlockState state = block.defaultBlockState();
			boolean produces = block instanceof EntityBlock entityBlock && entityBlock.newBlockEntity(BlockPos.ZERO, state) instanceof SEBlockEntity entity
				&& (entity instanceof PowerProducer || entity instanceof PowerStorage);
			double rating = PowerRatings.maxOutputMW(block);
			helper.assertTrue(produces == rating > 0.0, block + " : fournit de l'électricité " + produces + ", puissance affichée " + rating);
			producers += produces ? 1 : 0;
		}
		// Panneaux et moteur agrandis : la puissance de l'ancien bloc d'une case, sans valeur nouvelle.
		Map<Block, Double> expected = Map.ofEntries(
			Map.entry(ModBlocks.SOLAR_PANEL, BlockDefinitions.SOLAR_PANEL.maxOutputMW()),
			Map.entry(ModBlocks.SOLAR_PANEL_4X2X1, BlockDefinitions.SOLAR_PANEL.maxOutputMW()),
			Map.entry(ModBlocks.ADVANCED_SOLAR_PANEL, BlockDefinitions.ADVANCED_SOLAR_PANEL.maxOutputMW()),
			Map.entry(ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1, BlockDefinitions.ADVANCED_SOLAR_PANEL.maxOutputMW()),
			Map.entry(ModBlocks.SMALL_REACTOR, BlockDefinitions.SMALL_REACTOR.maxOutputMW()),
			Map.entry(ModBlocks.LARGE_REACTOR, BlockDefinitions.LARGE_REACTOR.maxOutputMW()),
			Map.entry(ModBlocks.HYDROGEN_ENGINE, BlockDefinitions.HYDROGEN_ENGINE.maxOutputMW()),
			Map.entry(ModBlocks.HYDROGEN_ENGINE_1X1X2, BlockDefinitions.HYDROGEN_ENGINE.maxOutputMW()),
			Map.entry(ModBlocks.BATTERY, BlockDefinitions.BATTERY.maxOutputMW()),
			Map.entry(ModBlocks.ADVANCED_BATTERY, BlockDefinitions.ADVANCED_BATTERY.maxOutputMW()));
		helper.assertValueEqual(producers, expected.size(), "blocs qui fournissent de l'électricité");
		expected.forEach((block, output) -> helper.assertValueEqual(PowerRatings.maxOutputMW(block), output, "puissance maximale de " + block));
		helper.succeed();
	}

	/** Le poids affiché est celui du bloc entier, toutes ses cases comprises : ce qu'il ajoute à un vaisseau. */
	@GameTest
	public void weightCoversEveryCell(GameTestHelper helper) {
		helper.assertValueEqual(BlockMass.whole(ModBlocks.LIGHT_ARMOR_BLOCK), 500.0, "armure légère, une case");
		BlockState refinery = ModBlocks.REFINERY.defaultBlockState();
		helper.assertTrue(MultiCellBlock.cells(refinery) > 1, "raffinerie de plusieurs cases");
		helper.assertTrue(Math.abs(BlockMass.whole(ModBlocks.REFINERY) - MultiCellBlock.cells(refinery) * BlockMass.of(refinery)) < 1.0e-6,
			"raffinerie : " + BlockMass.whole(ModBlocks.REFINERY));
		helper.assertTrue(Math.abs(BlockMass.whole(ModBlocks.LARGE_REACTOR) - BlockDefinitions.LARGE_REACTOR.massKg()) < 1.0e-6,
			"grand réacteur : " + BlockMass.whole(ModBlocks.LARGE_REACTOR));
		helper.assertValueEqual(BlockMass.whole(ModBlocks.PISTON), BlockDefinitions.PISTON.massKg() + BlockDefinitions.JOINT_HEAD_MASS_KG,
			"piston, tête comprise");
		helper.succeed();
	}
}
