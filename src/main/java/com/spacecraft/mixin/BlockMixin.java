package com.spacecraft.mixin;

import com.spacecraft.content.BlockExperience;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C14 (2026-10-28, expérience des minerais) : {@code Block#popExperience} (HEAD, annulable), seul point par lequel passent les
 * orbes d'expérience d'une casse de bloc (minerais vanilla et du mod, redstone, sculk…) : pendant une capture de
 * {@link BlockExperience} (foreuse de vaisseau, armes), l'expérience est retenue au lieu de devenir des orbes au bloc. Aucun
 * événement Fabric ne la donne, et le montant n'est pas lisible ailleurs (tirage privé de chaque bloc). Garde : capture en cours
 * sur le thread ; hors capture, vanilla inchangé.
 */
@Mixin(Block.class)
abstract class BlockMixin {
	@Inject(method = "popExperience", at = @At("HEAD"), cancellable = true)
	private void spacecraft$captureExperience(ServerLevel level, BlockPos pos, int amount, CallbackInfo ci) {
		if (BlockExperience.intercept(amount)) {
			ci.cancel();
		}
	}
}
