package com.spacecraft.mixin;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur en écriture de {@code LevelChunkSection#biomes} (sans comportement) : biomes à valeur unique des chunks de l'espace
 * ({@code SpaceBiomes}, micro-saccades, P6C_DESIGN « Micro-saccades (2026-10-17) »).
 */
@Mixin(LevelChunkSection.class)
public interface LevelChunkSectionAccessor {
	@Accessor("biomes")
	void spacecraft$setBiomes(PalettedContainerRO<Holder<Biome>> biomes);
}
