package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.OreType;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * Génération des minerais. Les features elles-mêmes sont des JSON de data/spacecraft/worldgen,
 * produits par le datagen ; ici on ne fait que les ajouter aux biomes de l'overworld.
 */
public final class ModWorldgen {
	private ModWorldgen() {
	}

	public static void initialize() {
		for (OreType ore : OreType.values()) {
			BiomeModifications.addFeature(BiomeSelectors.foundInOverworld(), GenerationStep.Decoration.UNDERGROUND_ORES, placedOre(ore));
		}
	}

	public static ResourceKey<ConfiguredFeature<?, ?>> configuredOre(OreType ore) {
		return ResourceKey.create(Registries.CONFIGURED_FEATURE, oreFeatureId(ore));
	}

	public static ResourceKey<PlacedFeature> placedOre(OreType ore) {
		return ResourceKey.create(Registries.PLACED_FEATURE, oreFeatureId(ore));
	}

	private static Identifier oreFeatureId(OreType ore) {
		return SpaceCraft.id("ore_" + ore.material());
	}
}
