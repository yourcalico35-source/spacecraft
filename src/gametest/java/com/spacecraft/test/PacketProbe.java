package com.spacecraft.test;

import io.netty.channel.ChannelFutureListener;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Joueur fictif connecté dont la connexion garde les paquets d'effets qu'il reçoit (fissures, événements de niveau,
 * particules, sons, lumière), le contenu des écrans ouverts, ses messages système (chat et barre d'action) et les paquets des mods (charges utiles : plans envoyés au
 * client, 2026-12-05), avec le tick de jeu de l'envoi : ce qu'un client verrait, sans client. Thread du serveur.
 */
final class PacketProbe {
	/** Paquet reçu au tick de jeu {@code tick}. */
	record Received(long tick, Packet<?> packet) {
	}

	/** Connexion qui enregistre les paquets d'effets avant de les transmettre comme une connexion fictive ordinaire. */
	private static final class RecordingConnection extends Connection {
		private final ServerLevel level;
		private final List<Received> received = new ArrayList<>();

		RecordingConnection(ServerLevel level) {
			super(PacketFlow.SERVERBOUND);
			this.level = level;
		}

		@Override
		public void send(Packet<?> packet, @Nullable ChannelFutureListener listener, boolean flush) {
			if (packet instanceof ClientboundBlockDestructionPacket || packet instanceof ClientboundLevelEventPacket
				|| packet instanceof ClientboundLevelParticlesPacket || packet instanceof ClientboundSoundPacket
				|| packet instanceof ClientboundSystemChatPacket || packet instanceof ClientboundCustomPayloadPacket
				|| packet instanceof ClientboundLightUpdatePacket || packet instanceof ClientboundContainerSetContentPacket
				|| packet instanceof ClientboundContainerSetSlotPacket) {
				synchronized (received) {
					received.add(new Received(level.getGameTime(), packet));
				}
			}
			super.send(packet, listener, flush);
		}
	}

	final ServerPlayer player;
	private final RecordingConnection connection;

	private PacketProbe(ServerPlayer player, RecordingConnection connection) {
		this.player = player;
		this.connection = connection;
	}

	/** Joueur sonde dans le mode donné, les pieds au centre du bloc relatif {@code feet}. */
	static PacketProbe spawn(GameTestHelper helper, GameType mode, BlockPos feet, String name) {
		RecordingConnection connection = new RecordingConnection(helper.getLevel());
		ServerPlayer player = ConstructionTests.player(helper, mode, feet, name, UUID.randomUUID(), connection);
		return new PacketProbe(player, connection);
	}

	void remove(GameTestHelper helper) {
		ConstructionTests.remove(helper, player);
	}

	/** Paquets reçus jusqu'ici (copie). */
	List<Received> received() {
		synchronized (connection.received) {
			return List.copyOf(connection.received);
		}
	}

	void reset() {
		synchronized (connection.received) {
			connection.received.clear();
		}
	}

	/** Paquets de fissure reçus pour un bloc qui satisfait {@code where}, dans l'ordre. */
	List<Received> cracks(Predicate<BlockPos> where) {
		return received().stream().filter(r -> r.packet() instanceof ClientboundBlockDestructionPacket crack && where.test(crack.getPos())).toList();
	}

	/** Événements de niveau {@code type} reçus pour un bloc qui satisfait {@code where}, dans l'ordre. */
	List<Received> levelEvents(int type, Predicate<BlockPos> where) {
		return received().stream().filter(r -> r.packet() instanceof ClientboundLevelEventPacket event && event.getType() == type
			&& where.test(event.getPos())).toList();
	}

	/** Particules de bloc ({@code minecraft:block}) reçues dans la boîte {@code box}, dans l'ordre. */
	List<Received> blockParticles(AABB box) {
		return received().stream().filter(r -> r.packet() instanceof ClientboundLevelParticlesPacket particles
			&& particles.getParticle() instanceof BlockParticleOption && box.contains(new Vec3(particles.getX(), particles.getY(), particles.getZ()))).toList();
	}

	/** Messages de barre d'action (au-dessus de la barre d'objets) de clé de traduction {@code key} reçus, dans l'ordre. */
	List<Received> overlayMessages(String key) {
		return received().stream().filter(r -> r.packet() instanceof ClientboundSystemChatPacket chat && chat.overlay()
			&& chat.content().getContents() instanceof TranslatableContents translatable && translatable.getKey().equals(key)).toList();
	}

	/** Messages du chat (hors barre d'action) de clé de traduction {@code key} reçus, dans l'ordre. */
	List<Received> chatMessages(String key) {
		return received().stream().filter(r -> r.packet() instanceof ClientboundSystemChatPacket chat && !chat.overlay()
			&& chat.content().getContents() instanceof TranslatableContents translatable && translatable.getKey().equals(key)).toList();
	}

	/** Paquets de lumière reçus pour un chunk qui satisfait {@code where}, dans l'ordre. */
	List<ClientboundLightUpdatePacket> lightUpdates(Predicate<ChunkPos> where) {
		return received().stream().filter(r -> r.packet() instanceof ClientboundLightUpdatePacket light && where.test(new ChunkPos(light.getX(), light.getZ())))
			.map(r -> (ClientboundLightUpdatePacket) r.packet()).toList();
	}

	/** Charges utiles de ce type reçues (paquets des mods), dans l'ordre. */
	<T extends CustomPacketPayload> List<T> payloads(Class<T> type) {
		return received().stream().filter(r -> r.packet() instanceof ClientboundCustomPayloadPacket custom && type.isInstance(custom.payload()))
			.map(r -> type.cast(((ClientboundCustomPayloadPacket) r.packet()).payload())).toList();
	}

	static ClientboundBlockDestructionPacket crack(Received received) {
		return (ClientboundBlockDestructionPacket) received.packet();
	}

	static ClientboundLevelEventPacket event(Received received) {
		return (ClientboundLevelEventPacket) received.packet();
	}

	static ClientboundLevelParticlesPacket particles(Received received) {
		return (ClientboundLevelParticlesPacket) received.packet();
	}
}
