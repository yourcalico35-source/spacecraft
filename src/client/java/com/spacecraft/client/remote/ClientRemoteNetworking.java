package com.spacecraft.client.remote;

import com.spacecraft.network.payload.RemoteListPayload;
import com.spacecraft.network.payload.RemoteRequestPayload;
import com.spacecraft.network.payload.RemoteViewPayload;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.jspecify.annotations.Nullable;

/**
 * Réseau client de la commande à distance (REMOTE_CONTROL_DESIGN, lot 4, étape 1) :
 * <ul>
 *   <li>{@link RemoteViewPayload} → {@link ClientRemoteView} (début, portée, fin) ;</li>
 *   <li>{@link RemoteListPayload} → dernière liste des drones joignables, montrée par {@link RemoteControlListScreen} ;</li>
 *   <li>demandes au serveur ({@link RemoteRequestPayload}) : liste, prise en main, liaison d'un drone hors zone, fin ;</li>
 *   <li>messages de la commande à distance reçus dans le chat ({@code message.spacecraft.remote.*} : refus traduits,
 *       « Liaison… », échec de la liaison) relayés à l'écran de liste ouvert, qui les affiche sous la liste.</li>
 * </ul>
 * Thread du client.
 */
public final class ClientRemoteNetworking {
	/** Préfixe des clés des messages de la commande à distance (refus, liaison, fins). */
	static final String MESSAGE_PREFIX = "message.spacecraft.remote.";
	/** Lot 6B : refus d'une vue de caméra, station hors zone indisponible. */
	static final String CAMERA_VIEW_PREFIX = "message.spacecraft.camera.view.";
	static final String CAMERA_JOIN_PREFIX = "message.spacecraft.camera.join.";

	private static @Nullable RemoteListPayload list;
	/** Listes reçues (tests). */
	public static int listsReceived;

	private ClientRemoteNetworking() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(RemoteViewPayload.TYPE, (payload, context) -> ClientRemoteView.accept(payload));
		ClientPlayNetworking.registerGlobalReceiver(RemoteListPayload.TYPE, (payload, context) -> {
			list = payload;
			listsReceived++;
			if (context.client().gui.screen() instanceof RemoteControlListScreen screen) {
				screen.onList(payload);
			}
		});
		ClientReceiveMessageEvents.GAME.register((Component message, boolean overlay) -> {
			// Messages du chantier dans le chat (revue du lot 6, B-1 : la barre d'action passait sous le panneau SHIP).
			if (!(message.getContents() instanceof TranslatableContents translatable) || !relayed(translatable.getKey())) {
				return;
			}
			String key = translatable.getKey();
			if (RemoteControlListScreen.isRefusal(key)) {
				ClientRemoteView.dropPendingName();
			}
			if (Minecraft.getInstance().gui.screen() instanceof RemoteControlListScreen screen) {
				screen.onMessage(key, message);
			}
		});
		// Maj qui a servi : vu lâché en fin de tick, après les touches et l'entrée du corps de ce tick.
		ClientTickEvents.END_CLIENT_TICK.register(ClientRemoteView::tickShift);
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> reset());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientRemoteNetworking::reset));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset());
	}

	/**
	 * Message relayé à l'écran de liste : commande à distance ({@code message.spacecraft.remote.*}) ; lot 6B, vues de caméra refusées et
	 * stations jointes ({@code message.spacecraft.camera.view.*}, {@code message.spacecraft.camera.join.*}).
	 */
	static boolean relayed(String key) {
		return key.startsWith(MESSAGE_PREFIX) || key.startsWith(CAMERA_VIEW_PREFIX) || key.startsWith(CAMERA_JOIN_PREFIX);
	}

	private static void reset() {
		list = null;
		ClientRemoteView.forget();
	}

	/** Dernière liste reçue, ou null. */
	public static @Nullable RemoteListPayload list() {
		return list;
	}

	/** Demande la liste des drones joignables ; faux si le serveur ne sait pas la donner. */
	public static boolean requestList() {
		return send(RemoteRequestPayload.list());
	}

	/** Prise en main du drone chargé {@code shipId} depuis sa commande {@code control} (position locale). */
	public static boolean take(int shipId, BlockPos control) {
		return send(RemoteRequestPayload.take(shipId, control));
	}

	/** Liaison avec le drone {@code ship} (chargé ou non) : le serveur le prépare, puis prend la main. */
	public static boolean join(UUID ship) {
		return send(RemoteRequestPayload.join(ship));
	}

	/** Fin de la session ({@code RELEASE}). */
	static boolean release() {
		return send(RemoteRequestPayload.release());
	}

	private static boolean send(RemoteRequestPayload payload) {
		if (!ClientPlayNetworking.canSend(RemoteRequestPayload.TYPE)) {
			return false;
		}
		ClientPlayNetworking.send(payload);
		return true;
	}
}
