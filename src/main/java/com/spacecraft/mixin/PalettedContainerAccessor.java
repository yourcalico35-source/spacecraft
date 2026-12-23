package com.spacecraft.mixin;

import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur de {@code PalettedContainer#strategy} (sans comportement) : biomes à valeur unique des chunks de l'espace
 * ({@code SpaceBiomes}, micro-saccades, P6C_DESIGN « Micro-saccades (2026-10-17) »).
 */
@Mixin(PalettedContainer.class)
public interface PalettedContainerAccessor<T> {
	@Accessor("strategy")
	Strategy<T> spacecraft$strategy();
}
