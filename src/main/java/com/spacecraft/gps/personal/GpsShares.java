package com.spacecraft.gps.personal;

import com.spacecraft.core.RateLimiter;
import com.spacecraft.group.Group;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.network.payload.GpsShareAnswerPayload;
import com.spacecraft.network.payload.GpsShareSendPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Partage des points GPS personnels (docs/SOCIAL_DESIGN.md §3) : à tout son groupe ou à un membre précis, validé à l'envoi ;
 * hors groupe, rien ne passe par le réseau (« Copier » puis le chat). Le client n'envoie que l'identifiant du point, la copie
 * est faite ici ({@link GpsShareSendPayload}). Le destinataire reçoit le partage dans sa boîte ({@link PendingShare}, 7 jours),
 * un message cliquable « [Garder] [Refuser] » ({@code /spacecraft gps accept|decline}, niveau 0) et la pastille de l'onglet ;
 * hors ligne, un avis à la connexion. « Garder » ajoute une copie (auteur d'origine conservé, affichée au HUD) si la limite de
 * 128 points le permet ({@link GpsShareAnswerPayload}).
 *
 * <p>Anti-abus : au plus {@value #SENDS_PER_MINUTE} envois par minute et par expéditeur (un envoi au groupe compte pour un), au
 * plus {@value #MAX_FROM_ONE_SENDER} partages en attente d'un même expéditeur chez un même destinataire ; boîte pleine : refus
 * annoncé à l'expéditeur. Fil du serveur.
 */
public final class GpsShares {
	public static final int SENDS_PER_MINUTE = 10;
	public static final int MAX_FROM_ONE_SENDER = 8;
	private static final int EXPIRE_INTERVAL = 100;
	private static final RateLimiter SENDS = new RateLimiter(RateLimiter.Window.perMinute(SENDS_PER_MINUTE));
	private static final RateLimiter ANSWERS = new RateLimiter(RateLimiter.Window.perSecond(8), RateLimiter.Window.perMinute(240));

	private GpsShares() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(GpsShareSendPayload.TYPE, (payload, context) -> send(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(GpsShareAnswerPayload.TYPE, (payload, context) -> answer(context.player(), payload));
		ServerPlayerEvents.JOIN.register(GpsShares::onJoin);
		// Débits gardés à la déconnexion (oubliés une fois échus) : se reconnecter ne les remet pas à zéro.
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (server.getTickCount() % 1_200 == 0) {
				SENDS.purgeExpired(server.getTickCount());
				ANSWERS.purgeExpired(server.getTickCount());
			}
			if (server.getTickCount() % EXPIRE_INTERVAL == 0) {
				for (UUID player : PersonalGpsData.get(server).expire(PersonalGpsService.now())) {
					PersonalGpsService.queue(player);
				}
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			SENDS.clear();
			ANSWERS.clear();
		});
	}

	/** Remet à zéro les débits d'un joueur (GameTests). */
	public static void resetLimits(UUID player) {
		SENDS.forget(player::equals);
		ANSWERS.forget(player::equals);
	}

	/** Partage d'un point (public pour les GameTests : même chemin que le réseau). */
	public static void send(ServerPlayer sender, GpsShareSendPayload payload) {
		MinecraftServer server = sender.level().getServer();
		// Débit avant toute validation : une demande refusée compte aussi (revue de sécurité).
		if (!SENDS.tryAcquire(sender.getUUID(), server.getTickCount())) {
			PersonalGpsService.refuse(sender, "too_fast");
			return;
		}
		PersonalGpsData data = PersonalGpsData.get(server);
		PersonalGps point = data.of(sender.getUUID()).point(payload.gpsId());
		if (point == null) {
			PersonalGpsService.refuse(sender, "unknown_point");
			return;
		}
		GroupRegistry registry = GroupRegistry.get(server);
		Group group = registry.book().groupOf(sender.getUUID());
		if (group == null) {
			PersonalGpsService.refuse(sender, "no_group");
			return;
		}
		List<UUID> recipients = new ArrayList<>();
		if (payload.recipient().isPresent()) {
			UUID recipient = payload.recipient().get();
			if (recipient.equals(sender.getUUID()) || !group.isMember(recipient)) {
				PersonalGpsService.refuse(sender, "not_member");
				return;
			}
			recipients.add(recipient);
		} else {
			for (Group.Member member : group.members()) {
				if (!member.id().equals(sender.getUUID())) {
					recipients.add(member.id());
				}
			}
			if (recipients.isEmpty()) {
				PersonalGpsService.refuse(sender, "alone");
				return;
			}
		}
		long now = PersonalGpsService.now();
		int delivered = 0;
		List<String> full = new ArrayList<>();
		for (UUID recipient : recipients) {
			PersonalGpsData.Book inbox = data.of(recipient);
			long fromSender = inbox.inbox().stream().filter(share -> share.sender().equals(sender.getUUID()) && !share.expired(now)).count();
			String recipientName = nameOf(server, group, recipient);
			if (fromSender >= MAX_FROM_ONE_SENDER) {
				full.add(recipientName);
				continue;
			}
			PendingShare share = new PendingShare(UUID.randomUUID(), sender.getUUID(), sender.getScoreboardName(), point, now, now + PendingShare.TTL_MS);
			if (!data.deliver(recipient, share)) {
				full.add(recipientName);
				continue;
			}
			delivered++;
			ServerPlayer online = server.getPlayerList().getPlayer(recipient);
			if (online != null) {
				online.sendSystemMessage(shareLine(share));
			}
			PersonalGpsService.queue(recipient);
		}
		// Avis bornés (revue de sécurité) : jamais la liste entière des refusés, deux pseudos au plus et « +N ».
		if (delivered > 0 && full.isEmpty()) {
			PersonalGpsService.notice(server, sender.getUUID(), "message.spacecraft.gps.shared", List.of(point.name(), String.valueOf(delivered)), false);
		} else if (delivered > 0) {
			PersonalGpsService.notice(server, sender.getUUID(), "message.spacecraft.gps.shared_full", List.of(String.valueOf(delivered), summary(full)),
				true);
		} else {
			PersonalGpsService.notice(server, sender.getUUID(), "message.spacecraft.gps.refused.inbox_full", List.of(summary(full)), true);
		}
	}

	/** Deux pseudos au plus, puis « +N » pour les autres. */
	static String summary(List<String> names) {
		if (names.size() <= 2) {
			return String.join(", ", names);
		}
		return names.get(0) + ", " + names.get(1) + " +" + (names.size() - 2);
	}

	private static String nameOf(MinecraftServer server, Group group, UUID player) {
		ServerPlayer online = server.getPlayerList().getPlayer(player);
		if (online != null) {
			return online.getScoreboardName();
		}
		Group.Member member = group.member(player);
		return member != null ? member.name() : player.toString().substring(0, 8);
	}

	/** Réponse à un partage reçu (public pour les GameTests). */
	public static void answer(ServerPlayer player, GpsShareAnswerPayload payload) {
		MinecraftServer server = player.level().getServer();
		if (!ANSWERS.tryAcquire(player.getUUID(), server.getTickCount())) {
			PersonalGpsService.refuse(player, "too_fast");
			return;
		}
		PersonalGpsData data = PersonalGpsData.get(server);
		PendingShare share = data.of(player.getUUID()).share(payload.shareId());
		if (share == null || share.expired(PersonalGpsService.now())) {
			if (share != null) {
				data.take(player.getUUID(), share.id());
			}
			PersonalGpsService.refuse(player, "unknown_share");
			return;
		}
		if (payload.keep()) {
			if (data.of(player.getUUID()).size() >= PersonalGpsData.MAX_POINTS) {
				PersonalGpsService.refuse(player, "full");
				return;
			}
			data.take(player.getUUID(), share.id());
			PersonalGps copy = share.point().copyFor(UUID.randomUUID(), share.sender(), share.senderName(), PersonalGpsService.now());
			data.add(player.getUUID(), copy);
			PersonalGpsService.notice(server, player.getUUID(), "message.spacecraft.gps.kept", List.of(copy.name()), false);
		} else {
			data.take(player.getUUID(), share.id());
			PersonalGpsService.notice(server, player.getUUID(), "message.spacecraft.gps.declined", List.of(share.point().name()), false);
		}
		PersonalGpsService.changed(player);
	}

	/** Commande {@code /spacecraft gps accept|decline <partage>} (lien cliquable). */
	public static boolean answerByCommand(ServerPlayer player, UUID shareId, boolean keep) {
		PersonalGpsData data = PersonalGpsData.get(player.level().getServer());
		boolean present = data.of(player.getUUID()).share(shareId) != null;
		answer(player, new GpsShareAnswerPayload(shareId, keep));
		return present && data.of(player.getUUID()).share(shareId) == null;
	}

	/** Avis à la connexion : points reçus hors ligne, avec leurs liens. */
	private static void onJoin(ServerPlayer player) {
		PersonalGpsData data = PersonalGpsData.get(player.level().getServer());
		long now = PersonalGpsService.now();
		List<PendingShare> waiting = data.of(player.getUUID()).inbox().stream().filter(share -> !share.expired(now)).toList();
		if (waiting.isEmpty()) {
			return;
		}
		player.sendSystemMessage(Component.translatable("message.spacecraft.gps.pending_header", waiting.size()).withStyle(ChatFormatting.GOLD));
		for (PendingShare share : waiting.subList(0, Math.min(8, waiting.size()))) {
			player.sendSystemMessage(shareLine(share));
		}
	}

	/** Ligne d'un partage reçu : texte et boutons cliquables « [Garder] » « [Refuser] » (commandes de niveau 0). */
	static Component shareLine(PendingShare share) {
		MutableComponent keep = Component.translatable("message.spacecraft.gps.keep_button").withStyle(style -> style
			.withColor(ChatFormatting.GREEN).withBold(true)
			.withClickEvent(new ClickEvent.RunCommand("/spacecraft gps accept " + share.id()))
			.withHoverEvent(new HoverEvent.ShowText(Component.translatable("message.spacecraft.gps.keep_hover", share.point().name()))));
		MutableComponent decline = Component.translatable("message.spacecraft.gps.decline_button").withStyle(style -> style
			.withColor(ChatFormatting.RED).withBold(true)
			.withClickEvent(new ClickEvent.RunCommand("/spacecraft gps decline " + share.id()))
			.withHoverEvent(new HoverEvent.ShowText(Component.translatable("message.spacecraft.gps.decline_hover"))));
		return Component.translatable("message.spacecraft.gps.received", share.senderName(), share.point().name()).withStyle(ChatFormatting.AQUA)
			.append(" ").append(keep).append(" ").append(decline);
	}
}
