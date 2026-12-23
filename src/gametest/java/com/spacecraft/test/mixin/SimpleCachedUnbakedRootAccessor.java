package com.spacecraft.test.mixin;

import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur des tests (sans changement de comportement) : contenu d'une racine vanilla d'état de bloc, pour retrouver la variante d'un
 * état cuit en vanilla ({@code L2Reference}, mode « avant » du levier L2, docs/MULTICELL_L2_DESIGN.md §7).
 */
@Mixin(BlockStateModel.SimpleCachedUnbakedRoot.class)
public interface SimpleCachedUnbakedRootAccessor {
	@Accessor("contents")
	BlockStateModel.Unbaked spacecrafttest$contents();
}
