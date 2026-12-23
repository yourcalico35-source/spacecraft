package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.remote.RemoteView;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vue déportée, lot 3B (REMOTE_CONTROL_DESIGN ; {@link RemoteView}) : les sons positionnés et les événements de niveau
 * ({@code PlayerList#broadcast} avec position et portée : {@code ServerLevel#playSeededSound}, {@code levelEvent}…) sont reçus par le
 * joueur s'ils sont à portée de l'œil de sa vue, et non plus de son corps : le pilote distant entend les sons autour du drone. Les
 * trois coordonnées du joueur ({@code getX}, {@code getY}, {@code getZ}, un appel chacune) sont remplacées ensemble.
 * Garde : {@link RemoteView#ACTIVE} (aucune vue ouverte : une lecture de champ statique).
 */
@Mixin(PlayerList.class)
abstract class PlayerListRemoteViewMixin {
	@ModifyExpressionValue(method = "broadcast", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getX()D"))
	private double spacecraft$hearX(double original, @Local ServerPlayer player) {
		return RemoteView.ACTIVE ? RemoteView.hearing(player, 0, original) : original;
	}

	@ModifyExpressionValue(method = "broadcast", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getY()D"))
	private double spacecraft$hearY(double original, @Local ServerPlayer player) {
		return RemoteView.ACTIVE ? RemoteView.hearing(player, 1, original) : original;
	}

	@ModifyExpressionValue(method = "broadcast", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getZ()D"))
	private double spacecraft$hearZ(double original, @Local ServerPlayer player) {
		return RemoteView.ACTIVE ? RemoteView.hearing(player, 2, original) : original;
	}
}
