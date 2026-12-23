package com.spacecraft.client.datagen;

import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModWorldgen;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricDynamicRegistryProvider;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.random.WeightedList;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.util.valueproviders.WeightedListInt;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;

/**
 * configured_feature et placed_feature des minerais (data/spacecraft/worldgen), sur le modèle
 * de OreFeatures/OrePlacements vanilla, plus le type de dimension, le biome et les 15 dimensions (tranches) de l'espace
 * ({@link SpaceDimensionData}) et le type de dégâts de l'asphyxie (P5). Les entrées sont construites dans
 * {@link SpaceCraftDataGenerator#buildRegistry} puis sérialisées ici.
 */
public class ModWorldgenProvider extends FabricDynamicRegistryProvider {
	public ModWorldgenProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
		super(output, registries);
	}

	@Override
	protected void configure(HolderLookup.Provider registries, Entries entries) {
		entries.addAll(registries.lookupOrThrow(Registries.CONFIGURED_FEATURE));
		entries.addAll(registries.lookupOrThrow(Registries.PLACED_FEATURE));
		entries.addAll(registries.lookupOrThrow(Registries.DIMENSION_TYPE));
		entries.addAll(registries.lookupOrThrow(Registries.BIOME));
		entries.addAll(registries.lookupOrThrow(Registries.LEVEL_STEM));
		entries.addAll(registries.lookupOrThrow(Registries.DAMAGE_TYPE));
	}

	@Override
	public String getName() {
		return "SpaceCraft Worldgen";
	}

	static void bootstrapConfiguredFeatures(BootstrapContext<ConfiguredFeature<?, ?>> context) {
		RuleTest stone = new TagMatchTest(BlockTags.STONE_ORE_REPLACEABLES);
		RuleTest deepslate = new TagMatchTest(BlockTags.DEEPSLATE_ORE_REPLACEABLES);
		for (OreType ore : OreType.values()) {
			Veins veins = Veins.of(ore.rarity());
			List<OreConfiguration.TargetBlockState> targets = List.of(
				OreConfiguration.target(stone, ModBlocks.ore(ore).defaultBlockState()),
				OreConfiguration.target(deepslate, ModBlocks.deepslateOre(ore).defaultBlockState())
			);
			context.register(ModWorldgen.configuredOre(ore),
				new ConfiguredFeature<>(Feature.ORE, new OreConfiguration(targets, veins.size(), veins.discardChanceOnAirExposure())));
		}
	}

	static void bootstrapPlacedFeatures(BootstrapContext<PlacedFeature> context) {
		HolderGetter<ConfiguredFeature<?, ?>> configuredFeatures = context.lookup(Registries.CONFIGURED_FEATURE);
		for (OreType ore : OreType.values()) {
			Veins veins = Veins.of(ore.rarity());
			context.register(ModWorldgen.placedOre(ore), new PlacedFeature(
				configuredFeatures.getOrThrow(ModWorldgen.configuredOre(ore)),
				List.of(CountPlacement.of(veins.perChunk()), InSquarePlacement.spread(), veins.height(), BiomeFilter.biome())
			));
		}
	}

	/** Taille et fréquence des filons selon la rareté. */
	private record Veins(int size, float discardChanceOnAirExposure, IntProvider perChunk, HeightRangePlacement height) {
		static Veins of(OreType.Rarity rarity) {
			return switch (rarity) {
				// Proche du fer vanilla (ore_iron_middle + ore_iron_small).
				case COMMON -> new Veins(9, 0.0F, ConstantInt.of(12),
					HeightRangePlacement.triangle(VerticalAnchor.absolute(-32), VerticalAnchor.absolute(72)));
				// Entre l'or et le fer.
				case MEDIUM -> new Veins(8, 0.0F, ConstantInt.of(6),
					HeightRangePlacement.triangle(VerticalAnchor.absolute(-64), VerticalAnchor.absolute(32)));
				// Proche du diamant, uniquement sous y=0 : quasi exclusivement en deepslate. Plage -64..0 (le monde commence
				// à -64) ; l'ancienne plage -80..0 perdait ≈ 10 % des tentatives sous le monde ou dans la bedrock : 3 ou 4
				// tentatives par chunk (moyenne 3,67 au lieu de 4) gardent la même quantité de minerai.
				case RARE -> new Veins(5, 0.5F, rarePerChunk(),
					HeightRangePlacement.triangle(VerticalAnchor.absolute(-64), VerticalAnchor.absolute(0)));
			};
		}

		private static IntProvider rarePerChunk() {
			return new WeightedListInt(WeightedList.<IntProvider>builder().add(ConstantInt.of(3), 1).add(ConstantInt.of(4), 2).build());
		}
	}
}
