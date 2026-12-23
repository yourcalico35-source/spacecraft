package com.spacecraft.client.datagen;

import com.spacecraft.space.AsteroidChunkGenerator;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.attribute.BackgroundMusic;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.MoonPhase;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;

/**
 * Type de dimension, biome et dimensions de l'espace ({@code data/spacecraft/dimension_type/space.json},
 * {@code data/spacecraft/worldgen/biome/space.json}, {@code data/spacecraft/dimension/space*.json}) : un seul type partagé par
 * les 15 tranches (P6C_DESIGN §E, D1b), et un {@code LevelStem} par tranche qui associe ce type au générateur d'astéroïdes
 * avec son indice de tranche.
 */
final class SpaceDimensionData {
	/** Soleil fixe à 50° au-dessus de l'horizon est (+X) : 0° = zénith, 270° = lever (cf. WorldGridContext). */
	static final float SUN_ANGLE = 320.0F;

	private SpaceDimensionData() {
	}

	/**
	 * Le ciel est entièrement piloté par les attributs (pas d'API de ciel en 26.1) : type de ciel « overworld »
	 * pour le soleil et les étoiles, fond et brouillard noirs, étoiles à pleine intensité en permanence,
	 * soleil fixe (aucune horloge ni chronologie), lune en phase de nouvelle lune (invisible, le mélange des
	 * astres est additif), ni nuages ni lever de soleil (couleurs par défaut transparentes).
	 * <p>Lumière : <em>pas</em> de lumière du ciel. Dans un monde de corps flottants, chaque astéroïde projette
	 * une colonne d'ombre jusqu'au fond du monde (y = −1984) que le moteur de lumière doit remplir : mesuré, la
	 * lumière coûtait à elle seule ≈ 14 ms par chunk (≈ 6 ms sans). La lumière du ciel vanilla est en outre
	 * toujours verticale, alors que le soleil est fixe à l'est. À la place : lumière ambiante chaude assez
	 * haute (≈ 85 % de la pleine lumière) et l'ombrage directionnel des faces (dessus clair, dessous sombre) ;
	 * les torches restent utiles à l'intérieur. Sans lumière du ciel, vanilla coupe aussi la météo
	 * ({@code canHaveWeather}). Les panneaux solaires ne produisent rien ici tant que le solaire spatial
	 * (lancer de rayons vers le soleil, P6b) n'existe pas.
	 * <p>Lit : on ne peut pas dormir (pas de nuit) mais il enregistre le point de réapparition, sans exploser ;
	 * l'ancre de réapparition fonctionne comme dans le Nether. Aucune explosion surprise.
	 */
	static void bootstrapDimensionTypes(BootstrapContext<DimensionType> context) {
		EnvironmentAttributeMap attributes = EnvironmentAttributeMap.builder()
			.set(EnvironmentAttributes.SKY_COLOR, 0xFF000000)
			.set(EnvironmentAttributes.FOG_COLOR, 0xFF000000)
			.set(EnvironmentAttributes.STAR_BRIGHTNESS, 1.0F)
			.set(EnvironmentAttributes.SUN_ANGLE, SUN_ANGLE)
			.set(EnvironmentAttributes.MOON_ANGLE, SUN_ANGLE - 180.0F)
			.set(EnvironmentAttributes.MOON_PHASE, MoonPhase.NEW_MOON)
			.set(EnvironmentAttributes.AMBIENT_LIGHT_COLOR, 0xFFB8B5AC)
			.set(EnvironmentAttributes.BACKGROUND_MUSIC, BackgroundMusic.OVERWORLD)
			.set(EnvironmentAttributes.BED_RULE, new BedRule(BedRule.Rule.NEVER, BedRule.Rule.ALWAYS, false,
				Optional.of(Component.translatable("message.spacecraft.space.no_sleep"))))
			.set(EnvironmentAttributes.RESPAWN_ANCHOR_WORKS, true)
			.set(EnvironmentAttributes.CAN_START_RAID, false)
			.build();
		context.register(SpaceDimensions.SPACE_TYPE, new DimensionType(
			true, // temps fixe
			false, // pas de lumière du ciel
			false, // pas de plafond
			false, // pas de dragon
			1.0,
			AsteroidChunkGenerator.MIN_Y,
			AsteroidChunkGenerator.HEIGHT,
			AsteroidChunkGenerator.HEIGHT,
			// 26.2 : un ensemble de blocs (le tag, résolu par la recherche de registre, comme vanilla) au lieu de la clé du tag.
			context.lookup(Registries.BLOCK).getOrThrow(BlockTags.INFINIBURN_OVERWORLD),
			0.5F, // ambient_light : ne sert plus qu'au vignettage et à l'IA ; modéré faute de lumière du ciel
			new DimensionType.MonsterSettings(ConstantInt.of(0), 0),
			DimensionType.Skybox.OVERWORLD,
			CardinalLighting.Type.DEFAULT,
			attributes,
			HolderSet.empty(),
			Optional.empty()
		));
	}

	/**
	 * Une dimension par tranche, de −{@value SpaceSlices#SLICES_PER_SIDE} à +{@value SpaceSlices#SLICES_PER_SIDE}
	 * ({@code spacecraft:space} = tranche 0, {@code space_up<n>}, {@code space_down<n>}) : type partagé, biome unique, générateur
	 * d'astéroïdes avec l'indice de la tranche. Les dimensions d'un pack de données s'ajoutent aux mondes existants
	 * ({@code WorldDimensions#bake}) ; changer le nombre de tranches = changer la constante et régénérer.
	 */
	static void bootstrapLevelStems(BootstrapContext<LevelStem> context) {
		Holder<DimensionType> type = context.lookup(Registries.DIMENSION_TYPE).getOrThrow(SpaceDimensions.SPACE_TYPE);
		Holder<Biome> biome = context.lookup(Registries.BIOME).getOrThrow(SpaceDimensions.SPACE_BIOME);
		for (int slice = SpaceSlices.DEFAULT_RANGE.lowest(); slice <= SpaceSlices.DEFAULT_RANGE.highest(); slice++) {
			context.register(SpaceSliceLevels.stemKey(slice), new LevelStem(type, new AsteroidChunkGenerator(new FixedBiomeSource(biome), slice)));
		}
	}

	/** Biome unique : ni créature, ni feature, ni précipitation ; couleurs de végétation et d'eau sombres. */
	static void bootstrapBiomes(BootstrapContext<Biome> context) {
		context.register(SpaceDimensions.SPACE_BIOME, new Biome.BiomeBuilder()
			.hasPrecipitation(false)
			.temperature(0.5F)
			.downfall(0.0F)
			.specialEffects(new BiomeSpecialEffects.Builder()
				.waterColor(0x1E2A4A)
				.grassColorOverride(0x3E4A3C)
				.foliageColorOverride(0x344032)
				.build())
			.mobSpawnSettings(MobSpawnSettings.EMPTY)
			.generationSettings(BiomeGenerationSettings.EMPTY)
			.build());
	}
}
