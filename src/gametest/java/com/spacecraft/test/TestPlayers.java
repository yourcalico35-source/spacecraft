package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.ship.attach.ServerShipAttachments;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Joueurs de test des GameTests (extraits d'{@code OwnershipGameTests}, 2026-10-22) : un vrai {@link ServerPlayer} placé par
 * {@code PlayerList#placeNewPlayer} (événements de connexion de Fabric compris) sur une connexion factice, qui garde ses
 * messages de barre d'action ({@link Probe#overlays}) et ses messages système ({@link Probe#messages}), opérateur au besoin
 * (droits de maître du jeu). {@link #reconnect} le déconnecte puis le reconnecte avec le même profil (même UUID, données de
 * joueur relues) : invitations et partages reçus hors ligne.
 */
public final class TestPlayers {
	private TestPlayers() {
	}

	/** Joueur de test qui garde ses messages ; opérateur au besoin. */
	public static final class Probe extends ServerPlayer {
		/** Mode de jeu (changé par {@link #switchMode}). */
		GameType mode;
		/** Endormi même de jour : vanilla ne le réveille pas (les dégâts, si). */
		boolean soundAsleep;
		final boolean operator;
		final List<Component> overlays = new ArrayList<>();
		/** Messages système (chat) reçus, hors barre d'action. */
		final List<Component> messages = new ArrayList<>();
		/** Connexion factice : les paquets envoyés au client s'y accumulent ({@link #sentPackets}). */
		@Nullable EmbeddedChannel channel;

		Probe(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation information, GameType mode, boolean operator) {
			super(server, level, profile, information);
			this.mode = mode;
			this.operator = operator;
		}

		@Override
		public GameType gameMode() {
			return mode;
		}

		/** Passe dans le mode {@code next} (capacités comprises, comme {@code /gamemode}). */
		void switchMode(GameType next) {
			mode = next;
			setGameMode(next);
		}

		@Override
		public void stopSleepInBed(boolean forcefulWakeUp, boolean updateLevelList) {
			if (!soundAsleep) {
				super.stopSleepInBed(forcefulWakeUp, updateLevelList);
			}
		}

		@Override
		public PermissionSet permissions() {
			return operator ? LevelBasedPermissionSet.GAMEMASTER : super.permissions();
		}

		@Override
		public void sendSystemMessage(Component message, boolean overlay) {
			(overlay ? overlays : messages).add(message);
			super.sendSystemMessage(message, overlay);
		}

		/** Un refus de clé {@code key} nommant {@code owner} a-t-il été annoncé dans la barre d'action ? */
		boolean denied(String key, String owner) {
			for (Component message : overlays) {
				if (message.getContents() instanceof TranslatableContents contents && contents.getKey().equals(key) && contents.getArgs().length > 0
					&& contents.getArgs()[0] instanceof Component name && name.getString().equals(owner)) {
					return true;
				}
			}
			return false;
		}

		/** Un message de clé {@code key} a-t-il été affiché dans la barre d'action ? */
		boolean shown(String key) {
			return overlays.stream().anyMatch(message -> hasKey(message, key));
		}

		/** Un message système (chat) de clé {@code key} a-t-il été reçu (clé du message ou d'un de ses enfants) ? */
		boolean told(String key) {
			return messages.stream().anyMatch(message -> hasKey(message, key));
		}

		/** Un message système ou de barre d'action de clé {@code key} a-t-il été reçu ? */
		boolean heard(String key) {
			return told(key) || shown(key);
		}

		/** Oublie les messages reçus. */
		void clearMessages() {
			overlays.clear();
			messages.clear();
		}

		/**
		 * Paquets envoyés au client depuis la lecture précédente (paquets groupés dépliés), écritures en attente comprises (vanilla
		 * suspend le vidage de la connexion pendant le tick du serveur). Les lire les oublie.
		 */
		List<Packet<?>> sentPackets() {
			List<Packet<?>> packets = new ArrayList<>();
			if (channel == null) {
				return packets;
			}
			channel.flushOutbound();
			Object message;
			while ((message = channel.readOutbound()) != null) {
				if (message instanceof ClientboundBundlePacket bundle) {
					for (Packet<?> packet : bundle.subPackets()) {
						packets.add(packet);
					}
				} else if (message instanceof Packet<?> packet) {
					packets.add(packet);
				}
			}
			return packets;
		}
	}

	/** Le message ou l'un de ses enfants (et arguments) est-il traduit par la clé {@code key} ? */
	static boolean hasKey(Component message, String key) {
		if (message.getContents() instanceof TranslatableContents contents) {
			if (contents.getKey().equals(key)) {
				return true;
			}
			for (Object argument : contents.getArgs()) {
				if (argument instanceof Component child && hasKey(child, key)) {
					return true;
				}
			}
		}
		for (Component sibling : message.getSiblings()) {
			if (hasKey(sibling, key)) {
				return true;
			}
		}
		return false;
	}

	/** Nom unique de joueur de test (au plus 16 caractères pour un préfixe de 9 au plus). */
	static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	/** Pseudo valide de Minecraft ({@code [A-Za-z0-9_]}, au plus 16 caractères) et unique : préfixe d'au plus 9 lettres. */
	static String validName(String prefix) {
		return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 6);
	}

	/** Joueur de test placé aux pieds {@code feet} (relatifs au test), comme {@code ConstructionTests#player}. */
	static Probe probe(GameTestHelper helper, GameType mode, BlockPos feet, String name, boolean operator) {
		return probe(helper, mode, feet, new GameProfile(UUID.randomUUID(), name), operator);
	}

	/** Joueur de test d'un profil donné (même UUID qu'un joueur déjà connu : reconnexion). */
	static Probe probe(GameTestHelper helper, GameType mode, BlockPos feet, GameProfile profile, boolean operator) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
		ServerLevel level = helper.getLevel();
		Probe player = new Probe(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation(), mode, operator);
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		player.channel = new EmbeddedChannel(connection);
		level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(mode);
		player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(ServerShipAttachments.session(player).teleports));
		Vec3 at = Vec3.atBottomCenterOf(helper.absolutePos(feet));
		player.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		return player;
	}

	/**
	 * Joueur factice d'un vrai serveur (tests client sur serveur dédié : « Alice » en ligne face au joueur réel), placé en
	 * {@code at} du niveau {@code level}, non opérateur. Fil du serveur.
	 */
	public static Probe online(MinecraftServer server, ServerLevel level, Vec3 at, GameProfile profile, GameType mode) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
		Probe player = new Probe(server, level, cookie.gameProfile(), cookie.clientInformation(), mode, false);
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		player.channel = new EmbeddedChannel(connection);
		server.getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(mode);
		player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(ServerShipAttachments.session(player).teleports));
		player.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		return player;
	}

	/** Déconnecte le joueur de test (événements de départ de Fabric compris). */
	static void disconnect(GameTestHelper helper, ServerPlayer player) {
		if (helper.getLevel().getServer().getPlayerList().getPlayer(player.getUUID()) == player) {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
	}

	/** Déconnecte puis reconnecte le joueur avec le même profil : nouveau joueur, mêmes UUID et nom, messages vierges. */
	static Probe reconnect(GameTestHelper helper, Probe player, BlockPos feet) {
		disconnect(helper, player);
		return probe(helper, player.mode, feet, player.getGameProfile(), player.operator);
	}
}
