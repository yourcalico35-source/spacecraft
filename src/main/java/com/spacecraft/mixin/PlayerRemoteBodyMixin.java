package com.spacecraft.mixin;

import com.spacecraft.remote.RemoteBodyGuard;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Revue du lot 4, I-6 : le corps d'un pilote distant n'est pas emporté par un courant ({@code Player#isPushedByFluid}, HEAD,
 * annulable), des deux côtés ({@link RemoteBodyGuard#unpushable}). Garde : aucune vue ni session ({@link RemoteBodyGuard#anyFrozen}).
 */
@Mixin(Player.class)
abstract class PlayerRemoteBodyMixin {
	@Inject(method = "isPushedByFluid", at = @At("HEAD"), cancellable = true)
	private void spacecraft$frozenBodyNotCarried(CallbackInfoReturnable<Boolean> cir) {
		if (RemoteBodyGuard.anyFrozen() && RemoteBodyGuard.unpushable((Player) (Object) this)) {
			cir.setReturnValue(false);
		}
	}
}
