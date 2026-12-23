package com.spacecraft.client.datagen;

import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
import com.spacecraft.registry.ModDamageTypes;
import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.damagesource.DamageEffects;
import net.minecraft.world.damagesource.DamageScaling;
import net.minecraft.world.damagesource.DamageType;

/**
 * Point d'entrée du datagen (tâche runDatagen). Sortie : src/main/generated.
 * Côté client, car les générateurs de modèles vanilla n'existent que dans le jar client.
 */
public class SpaceCraftDataGenerator implements DataGeneratorEntrypoint {
	@Override
	public void onInitializeDataGenerator(FabricDataGenerator generator) {
		FabricDataGenerator.Pack pack = generator.createPack();
		pack.addProvider(ModModelProvider::new);
		pack.addProvider(ModBlockLootProvider::new);
		ModBlockTagProvider blockTags = pack.addProvider(ModBlockTagProvider::new);
		pack.addProvider((output, registries) -> new ModItemTagProvider(output, registries, blockTags));
		pack.addProvider((output, registries) -> new ModLanguageProvider(output, registries, ModLanguageProvider.Language.ENGLISH));
		pack.addProvider((output, registries) -> new ModLanguageProvider(output, registries, ModLanguageProvider.Language.FRENCH));
		pack.addProvider(ModRecipeProvider::new);
		pack.addProvider(ModWorldgenProvider::new);
		pack.addProvider(ModDamageTypeTagProvider::new);
		pack.addProvider(ModEntityTypeTagProvider::new);
		// Sons des propulseurs (THRUSTER_SOUNDS_DESIGN §4.1) : assets/spacecraft/sounds.json.
		pack.addProvider(ModSoundsProvider::new);
	}

	@Override
	public void buildRegistry(RegistrySetBuilder registryBuilder) {
		registryBuilder.add(Registries.CONFIGURED_FEATURE, ModWorldgenProvider::bootstrapConfiguredFeatures);
		registryBuilder.add(Registries.PLACED_FEATURE, ModWorldgenProvider::bootstrapPlacedFeatures);
		registryBuilder.add(Registries.DIMENSION_TYPE, SpaceDimensionData::bootstrapDimensionTypes);
		registryBuilder.add(Registries.BIOME, SpaceDimensionData::bootstrapBiomes);
		// Les 15 tranches de l'espace (P6c) : sérialisées dans data/spacecraft/dimension/ (registre « monde » DIMENSION_REGISTRIES).
		registryBuilder.add(Registries.LEVEL_STEM, SpaceDimensionData::bootstrapLevelStems);
		// Asphyxie (P5) : comme la noyade (effets de noyade, jamais d'épuisement), sans mise à l'échelle par la difficulté.
		// Armes (P9, lot 4) : balle et missile, sans mise à l'échelle par la difficulté.
		// Crash d'un vaisseau (dégâts de collision v2) et choc du personnage : comme une chute, sans mise à l'échelle ni épuisement.
		// Flamme de propulseur (THRUSTER_DAMAGE_DESIGN §3.4) : un feu (effets de brûlure, comme in_fire et lava), sans mise à l'échelle.
		registryBuilder.add(Registries.DAMAGE_TYPE, context -> {
			context.register(ModDamageTypes.ASPHYXIATION, new DamageType("spacecraft.asphyxiation", DamageScaling.NEVER, 0.0F, DamageEffects.DROWNING));
			context.register(ModDamageTypes.BULLET, new DamageType("spacecraft.bullet", DamageScaling.NEVER, 0.1F));
			context.register(ModDamageTypes.MISSILE, new DamageType("spacecraft.missile", DamageScaling.NEVER, 0.1F));
			context.register(ModDamageTypes.SHIP_CRASH, new DamageType("spacecraft.ship_crash", DamageScaling.NEVER, 0.0F));
			context.register(ModDamageTypes.IMPACT, new DamageType("spacecraft.impact", DamageScaling.NEVER, 0.0F));
			context.register(ModDamageTypes.THRUSTER_FLAME, new DamageType("spacecraft.thruster_flame", DamageScaling.NEVER, 0.1F,
				DamageEffects.BURNING));
		});
	}
}
