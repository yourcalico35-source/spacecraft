package com.spacecraft.mixin;

import com.spacecraft.survival.drift.DriftGuard;
import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C32 — élan en apesanteur (P5_DESIGN §15, R2 ; audit de sécurité de la 0.3.0, fiche 50) : {@code send(Packet, ChannelFutureListener)}
 * (HEAD), où passent tous les paquets envoyés à un joueur, note ceux qui changent sa vitesse ({@link DriftGuard#onSend}) : recul,
 * explosion, téléportation, canne à pêche, poussée d'un autre mod. Le serveur n'a pas d'autre point commun : chaque source pose la vitesse
 * à sa façon, et Fabric n'a pas d'événement d'envoi. Lecture seule. Garde : une connexion en jeu, puis la classe du paquet.
 *
 * <p>{@code handlePong} (HEAD ; vide en vanilla, appelée sur le thread du réseau) : la réponse à un ping de ce contrôle passe sur le thread du
 * serveur, à sa place parmi les déplacements reçus ({@code PacketUtils#ensureRunningOnSameThread}, comme eux), et dit que le client a
 * appliqué tout ce qui était parti avant ({@link DriftGuard#onMark}). Garde : la plage de numéros du mod.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class ServerCommonPacketListenerImplMixin {
	@Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V", at = @At("HEAD"))
	private void spacecraft$noteMotion(Packet<?> packet, @Nullable ChannelFutureListener listener, CallbackInfo ci) {
		if ((Object) this instanceof ServerGamePacketListenerImpl game) {
			DriftGuard.onSend(game.player, packet);
		}
	}

	@Inject(method = "handlePong", at = @At("HEAD"))
	private void spacecraft$hearMark(ServerboundPongPacket packet, CallbackInfo ci) {
		if (DriftGuard.isMark(packet.getId()) && (Object) this instanceof ServerGamePacketListenerImpl game) {
			PacketUtils.ensureRunningOnSameThread(packet, game, game.player.level());
			DriftGuard.onMark(game.player, packet.getId());
		}
	}
}
