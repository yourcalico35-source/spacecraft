package com.spacecraft.space;

import com.spacecraft.SpaceCraft;
import com.spacecraft.space.slice.SpaceSliceLevels;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Dimensions de l'espace : vide, ciel noir étoilé, soleil fixe, champs d'astéroïdes, en 15 tranches empilées
 * (P6C_DESIGN §A, §E ; {@link com.spacecraft.space.slice.SpaceSlices}). {@link #SPACE} est la tranche 0 (Terre, astéroïde
 * de départ, transitions orbitales).
 * <p>Tout est produit par le datagen : le type de dimension partagé {@link #SPACE_TYPE}, le biome, et les 15
 * {@code LevelStem} ({@code data/spacecraft/dimension/space*.json}, générateur {@code spacecraft:asteroids} avec son indice de
 * tranche). Ici : les clés, le générateur, la découverte des tranches présentes et les attributs de chute des entités (la
 * gravité elle-même passe par le mixin M3, {@code EntityGravity}).
 */
public final class SpaceDimensions {
	/** Tranche 0 : clé historique, conservée (dossiers, registres, GPS et points de réapparition restent valides). */
	public static final ResourceKey<Level> SPACE = ResourceKey.create(Registries.DIMENSION, SpaceCraft.id("space"));
	public static final ResourceKey<DimensionType> SPACE_TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, SpaceCraft.id("space"));
	public static final ResourceKey<Biome> SPACE_BIOME = ResourceKey.create(Registries.BIOME, SpaceCraft.id("space"));

	private SpaceDimensions() {
	}

	public static void initialize() {
		Registry.register(BuiltInRegistries.CHUNK_GENERATOR, SpaceCraft.id("asteroids"), AsteroidChunkGenerator.CODEC);
		SpaceSliceLevels.initialize();
		SpaceGravity.initialize();
	}

	/**
	 * Le niveau est l'une des tranches de l'espace : alias de {@link SpaceRules#isSpaceLike(Level)}, gardé pour les appels
	 * existants (M13 {@code SkyRendererMixin}). Pour la seule tranche 0, comparer {@code level.dimension()} à {@link #SPACE}
	 * (les clés de ressource sont internées : la comparaison par identité est celle de vanilla).
	 */
	public static boolean isSpace(Level level) {
		return SpaceRules.isSpaceLike(level);
	}
}
