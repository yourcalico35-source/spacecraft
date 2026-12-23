package com.spacecraft.space;

import java.util.List;
import java.util.Optional;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * Emballage des conteneurs de section pour la sauvegarde des chunks (mixin M15 sur {@code PalettedContainer#pack}, micro-saccades,
 * P6C_DESIGN « Micro-saccades (2026-10-17) ») : chemin court des conteneurs à valeur unique, les sections vides qui font presque
 * toute la hauteur des tranches de l'espace.
 */
public final class ChunkPacking {
	/** Propriété système de mesure : {@code -Dspacecraft.vanillaChunkPacking=true} rend le chemin vanilla (comparaisons avant/après). */
	public static final String VANILLA_PROPERTY = "spacecraft.vanillaChunkPacking";
	/** Raccourci M15 actif (vrai sauf si {@value #VANILLA_PROPERTY} vaut {@code true}, lu au chargement de la classe). */
	public static final boolean ENABLED = !Boolean.getBoolean(VANILLA_PROPERTY);

	private ChunkPacking() {
	}

	/**
	 * Données emballées d'un conteneur à valeur unique (stockage de 0 bit, palette d'une seule valeur), identiques à celles de
	 * {@code PalettedContainer#pack} : palette d'une seule entrée, la valeur ; pas de tableau de données ; 0 bit par entrée (la
	 * configuration d'une palette d'une entrée, {@code Strategy#getConfigurationForPaletteSize(1)}, est de 0 bit pour les blocs
	 * comme pour les biomes). Vérifié contre le chemin vanilla par {@code ChunkPackingTest}.
	 */
	public static <T> PalettedContainerRO.PackedData<T> singleValue(Palette<T> palette) {
		return new PalettedContainerRO.PackedData<>(List.of(palette.valueFor(0)), Optional.empty(), 0);
	}
}
