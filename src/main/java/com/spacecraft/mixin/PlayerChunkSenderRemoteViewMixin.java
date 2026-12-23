package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.remote.RemoteView;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vue déportée (REMOTE_CONTROL_DESIGN, D5 et lot 3, étape 4 ; {@link RemoteView}) dans l'envoi des chunks de vanilla
 * ({@code PlayerChunkSender#sendNextChunks}, fin de chaque tick serveur) :
 * <ul>
 *   <li>centre de l'ordre d'envoi ({@code ServerPlayer#chunkPosition}, seul appel de la méthode) : le chunk de l'œil de la vue, les
 *       plus proches partent d'abord ;</li>
 *   <li>lot de chunks envoyé ({@code collectChunksToSend}) : noté ({@link RemoteView#onChunksSent}), les entités de ces chunks seront
 *       suivies à la prochaine réévaluation.</li>
 * </ul>
 * Garde : {@link RemoteView#ACTIVE} (aucune vue ouverte : une lecture de champ statique).
 */
@Mixin(PlayerChunkSender.class)
abstract class PlayerChunkSenderRemoteViewMixin {
	@ModifyExpressionValue(method = "sendNextChunks", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerPlayer;chunkPosition()Lnet/minecraft/world/level/ChunkPos;"))
	private ChunkPos spacecraft$sendNearViewFirst(ChunkPos original, @Local(argsOnly = true) ServerPlayer player) {
		return RemoteView.ACTIVE ? RemoteView.viewChunkOr(player, original) : original;
	}

	@ModifyExpressionValue(method = "sendNextChunks", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/network/PlayerChunkSender;collectChunksToSend(Lnet/minecraft/server/level/ChunkMap;Lnet/minecraft/world/level/ChunkPos;)Ljava/util/List;"))
	private List<LevelChunk> spacecraft$noteSentChunks(List<LevelChunk> chunks, @Local(argsOnly = true) ServerPlayer player) {
		if (RemoteView.ACTIVE && !chunks.isEmpty()) {
			RemoteView.onChunksSent(player);
		}
		return chunks;
	}
}
