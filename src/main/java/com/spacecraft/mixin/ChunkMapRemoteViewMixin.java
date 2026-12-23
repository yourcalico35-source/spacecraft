package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.remote.RemoteView;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vue déportée (REMOTE_CONTROL_DESIGN, D5 et lot 3, étape 2 ; {@link RemoteView}) dans le suivi des chunks de vanilla :
 * <ul>
 *   <li>{@code updateChunkTracking} (appelé à chaque {@code tick()} pour chaque joueur, et quand le corps change de section) : le
 *       chunk du joueur ({@code ServerPlayer#chunkPosition}, seul appel de la méthode) devient celui de l'œil de sa vue. Vanilla
 *       recentre alors son suivi (paquet de centre du cache de chunks du client, chunks entrés et sortis) ; le ticket du joueur, posé
 *       ailleurs ({@code DistanceManager#addPlayer} sur sa section), reste au corps ;</li>
 *   <li>fin de {@code tick()} : entités réévaluées pour les vues qui ont changé de section ou reçu des chunks
 *       ({@link RemoteView#afterChunkMapTick}).</li>
 * </ul>
 * Garde : {@link RemoteView#ACTIVE} (aucune vue ouverte : une lecture de champ statique).
 */
@Mixin(ChunkMap.class)
abstract class ChunkMapRemoteViewMixin {
	@ModifyExpressionValue(method = "updateChunkTracking", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerPlayer;chunkPosition()Lnet/minecraft/world/level/ChunkPos;"))
	private ChunkPos spacecraft$trackAroundView(ChunkPos original, @Local(argsOnly = true) ServerPlayer player) {
		return RemoteView.ACTIVE ? RemoteView.viewChunkOr(player, original) : original;
	}

	@Inject(method = "tick()V", at = @At("TAIL"))
	private void spacecraft$reevaluateViews(CallbackInfo ci) {
		if (RemoteView.ACTIVE) {
			RemoteView.afterChunkMapTick((ChunkMap) (Object) this);
		}
	}
}
