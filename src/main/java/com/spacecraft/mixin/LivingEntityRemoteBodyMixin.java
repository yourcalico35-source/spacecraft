package com.spacecraft.mixin;

import com.spacecraft.remote.RemoteBodyGuard;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Revue du lot 4, I-6 : le corps d'un pilote distant n'est pas poussé par les entités ({@code LivingEntity#isPushable}, HEAD,
 * annulable : que {@code Player} ne redéfinit pas). Ni un mob, ni un ami, ni un vaisseau qui le frôle ne l'écartent de sa position
 * de départ ; poussé quand même (piston, choc), la règle du déplacement soutenu met fin à la session. Des deux côtés
 * ({@link RemoteBodyGuard#unpushable}). Garde : aucune vue ni session ({@link RemoteBodyGuard#anyFrozen}, deux lectures), puis
 * {@code instanceof Player}.
 */
@Mixin(LivingEntity.class)
abstract class LivingEntityRemoteBodyMixin {
	@Inject(method = "isPushable", at = @At("HEAD"), cancellable = true)
	private void spacecraft$frozenBodyNotPushed(CallbackInfoReturnable<Boolean> cir) {
		if (RemoteBodyGuard.anyFrozen() && (Object) this instanceof Player player && RemoteBodyGuard.unpushable(player)) {
			cir.setReturnValue(false);
		}
	}
}
