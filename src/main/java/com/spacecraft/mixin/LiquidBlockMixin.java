package com.spacecraft.mixin;

import com.spacecraft.space.SpaceRules;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * C19 — pas de mélange de fluides dans l'espace : {@code LiquidBlock#shouldSpreadLiquid} (privée, HEAD, annulable) renvoie
 * {@code false}. Elle seule transforme la lave au contact de l'eau (obsidienne, pierre) ou de la glace bleue sur de la terre
 * des âmes (basalte), à la pose ({@code onPlace}) et au changement d'un voisin ({@code neighborChanged}) ; son {@code true}
 * ne fait que planifier un tic de fluide, de toute façon annulé par C18a. Garde : la clé de dimension est une tranche.
 */
@Mixin(LiquidBlock.class)
abstract class LiquidBlockMixin {
	@Inject(method = "shouldSpreadLiquid", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noMixingInSpace(Level level, BlockPos pos, BlockState state, CallbackInfoReturnable<Boolean> cir) {
		if (SpaceRules.fluidsFrozen(level)) {
			cir.setReturnValue(false);
		}
	}
}
