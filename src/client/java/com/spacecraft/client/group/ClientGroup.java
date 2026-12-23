package com.spacecraft.client.group;

import com.spacecraft.group.GroupSettings;
import com.spacecraft.network.payload.GroupActionPayload;
import com.spacecraft.client.gps.ClientPersonalGps;
import com.spacecraft.network.payload.GroupStatePayload;
import com.spacecraft.network.payload.SocialNoticePayload;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * État du groupe reçu du serveur ({@link GroupStatePayload}, docs/SOCIAL_DESIGN.md §2), thread client : dernier instantané,
 * avis de la dernière action (montré quelques secondes par l'écran), pastille de l'onglet (invitations reçues). Rien n'est
 * appliqué localement : chaque action part au serveur ({@link #send}), qui renvoie l'état frais.
 */
public final class ClientGroup {
	/** Durée d'affichage d'un avis (ms). */
	private static final long NOTICE_MILLIS = 8_000L;
	private static final GroupStatePayload EMPTY = new GroupStatePayload(Optional.empty(), List.of(), Optional.empty(),
		GroupSettings.MAX_MEMBERS.defaultValue());

	private static GroupStatePayload state = EMPTY;
	private static boolean received;
	private static int revision;
	private static @Nullable Component notice;
	private static boolean noticeRefusal;
	private static long noticeAt;

	private ClientGroup() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(GroupStatePayload.TYPE, (payload, context) -> accept(payload));
		// Avis des deux onglets (petit paquet à part : un refus n'entraîne pas d'instantané).
		ClientPlayNetworking.registerGlobalReceiver(SocialNoticePayload.TYPE, (payload, context) -> {
			Component text = Component.translatable(payload.key(), payload.args().toArray());
			if (payload.channel() == SocialNoticePayload.Channel.GROUP) {
				notice(text, payload.refusal());
			} else {
				ClientPersonalGps.notice(text, payload.refusal());
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientGroup::clear));
	}

	private static void accept(GroupStatePayload payload) {
		state = payload;
		received = true;
		revision++;
	}

	/** Avis de la dernière action (serveur). */
	public static void notice(Component text, boolean refusal) {
		notice = text;
		noticeRefusal = refusal;
		noticeAt = Util.getMillis();
	}

	private static void clear() {
		state = EMPTY;
		received = false;
		revision++;
		notice = null;
	}

	public static GroupStatePayload state() {
		return state;
	}

	/** Un état a-t-il été reçu depuis la connexion ? */
	public static boolean received() {
		return received;
	}

	/** Numéro de l'état (change à chaque réception) : l'écran rebâtit ses listes quand il change. */
	public static int revision() {
		return revision;
	}

	/** Pastille de l'onglet « Groupe » : invitations reçues. */
	public static int badge() {
		return state.received().size();
	}

	/** Avis récent (moins de 8 s), ou null. */
	public static @Nullable Component notice() {
		return notice != null && Util.getMillis() - noticeAt < NOTICE_MILLIS ? notice : null;
	}

	public static boolean noticeRefusal() {
		return noticeRefusal;
	}

	/** Le joueur local est-il le chef de son groupe ? */
	public static boolean leader() {
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.player != null && state.group().map(group -> group.leader().equals(minecraft.player.getUUID())).orElse(false);
	}

	public static void send(GroupActionPayload.Action action) {
		send(GroupActionPayload.of(action));
	}

	public static void send(GroupActionPayload.Action action, UUID target) {
		send(GroupActionPayload.of(action, target));
	}

	public static void send(GroupActionPayload.Action action, String text) {
		send(GroupActionPayload.of(action, text));
	}

	private static void send(GroupActionPayload payload) {
		if (ClientPlayNetworking.canSend(GroupActionPayload.TYPE)) {
			ClientPlayNetworking.send(payload);
		}
	}
}
