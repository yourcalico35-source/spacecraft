package com.spacecraft.mixin;

import com.spacecraft.remote.RemoteBodyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Revue du lot 2 (I-1) : le corps d'un pilote distant ne casse aucun bloc du monde ({@code destroyBlock} : casse vanilla, au clic
 * en créatif comme à la fin d'une casse en survie, ou d'une casse retardée). Refus en tête, avant {@code PlayerBlockBreakEvents} ;
 * {@code destroyAndAck} renvoie alors le bloc au client. Garde : aucune session sur le serveur ({@link RemoteBodyGuard#frozen}).
 */
@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerGameModeRemoteMixin {
	@Shadow
	@Final
	protected ServerPlayer player;

	@Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
	private void spacecraft$frozenBody(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		if (RemoteBodyGuard.frozen(player)) {
			cir.setReturnValue(false);
		}
	}
}
