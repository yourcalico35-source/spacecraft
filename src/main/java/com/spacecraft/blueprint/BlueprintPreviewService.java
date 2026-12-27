package com.spacecraft.blueprint;

import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.core.TestHooks;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.ByteBucket;
import com.spacecraft.network.payload.BlueprintPreviewHidePayload;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;

/**
 * Aperçu 3D des plans côté serveur (P9_DESIGN §9.9, {@link BlueprintMarketApi#showPreview}) : contrôles, débit, envoi.
 *
 * <p>Le contenu envoyé suit toujours un plan posé dans une case du conteneur ouvert du joueur, case désignée par un code serveur
 * de confiance (hôtel des ventes, commande d'opérateur) : le client ne peut rien demander, aucun paquet ne va du client au
 * serveur. Débits par joueur : {@link BlueprintSettings#previewsPerSecond} demandes par seconde
 * ({@link RateLimits.Channel#BLUEPRINT_PREVIEW}), et un seau d'octets ({@link ByteBucket},
 * {@link BlueprintSettings#previewBytes}, regagnés à {@link BlueprintSettings#previewBytesPerTick} par tick) qui doit couvrir tout
 * le plan, sinon l'aperçu répond « occupé ». Seaux oubliés à la déconnexion et à l'arrêt du serveur. Fil du serveur.
 */
public final class BlueprintPreviewService {
	private static final Map<UUID, ByteBucket> BUCKETS = new HashMap<>();

	private BlueprintPreviewService() {
	}

	public static void initialize() {
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> BUCKETS.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> BUCKETS.clear());
	}

	/**
	 * Voir {@link BlueprintMarketApi#showPreview}, dans cet ordre : conteneur ouvert et case valide ({@code NO_MENU}), plan écrit
	 * dans la case ({@code NOT_A_BLUEPRINT}), client qui connaît le canal ({@code NO_CHANNEL}), débit des demandes
	 * ({@code RATE_LIMITED}) ; ces refus n'envoient rien. Ensuite un aperçu part toujours ({@code SHOWN}) : plan introuvable ou trop
	 * grand, statut sans contenu ; seau d'octets qui ne couvre pas le plan, « occupé » ; sinon le contenu.
	 */
	public static BlueprintMarketApi.Preview show(ServerPlayer player, int slot) {
		AbstractContainerMenu menu = player.containerMenu;
		if (menu == player.inventoryMenu || slot < 0 || slot >= menu.slots.size()) {
			return BlueprintMarketApi.Preview.NO_MENU;
		}
		Optional<BlueprintMarketApi.PlanRef> plan = BlueprintMarketApi.plan(menu.getSlot(slot).getItem());
		if (plan.isEmpty()) {
			return BlueprintMarketApi.Preview.NOT_A_BLUEPRINT;
		}
		if (!canSend(player)) {
			return BlueprintMarketApi.Preview.NO_CHANNEL;
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.BLUEPRINT_PREVIEW, BlueprintSettings.previewsPerSecond)) {
			return BlueprintMarketApi.Preview.RATE_LIMITED;
		}
		BlueprintMarketApi.PlanRef ref = plan.get();
		int containerId = menu.containerId;
		Optional<BlueprintData> found = BlueprintResolver.resolve(player.level().getServer(), ref.id());
		BlueprintPreviewShowPayload payload;
		if (found.isEmpty()) {
			payload = BlueprintPreviewShowPayload.unavailable(containerId, ref.id(), ref.name(), ref.blocks(), BlueprintPreviewShowPayload.Status.NOT_FOUND);
		} else if (!BlueprintResolver.usable(found.get()) || !BlueprintPreviewShowPayload.fits(found.get())) {
			// Trop grand pour les réglages, ou (garde-fou) pour le paquet : statut sans contenu, jamais un paquet impossible à encoder.
			BlueprintData data = found.get();
			payload = BlueprintPreviewShowPayload.unavailable(containerId, data.id(), data.name(), data.totalBlockCount(),
				BlueprintPreviewShowPayload.Status.UNUSABLE);
		} else {
			BlueprintData data = found.get();
			long size = data.networkBytes().length;
			ByteBucket bucket = bucket(player);
			if (bucket.balance(RateLimits.now(player)) >= size) {
				bucket.consume(size);
				payload = BlueprintPreviewShowPayload.ok(containerId, data);
			} else {
				payload = BlueprintPreviewShowPayload.unavailable(containerId, data.id(), data.name(), data.totalBlockCount(),
					BlueprintPreviewShowPayload.Status.BUSY);
			}
		}
		ServerPlayNetworking.send(player, payload);
		return BlueprintMarketApi.Preview.SHOWN;
	}

	/** Voir {@link BlueprintMarketApi#hidePreview} : retire l'aperçu du conteneur ouvert, si le client connaît le canal. */
	public static void hide(ServerPlayer player) {
		if (canSend(player)) {
			ServerPlayNetworking.send(player, new BlueprintPreviewHidePayload(player.containerMenu.containerId));
		}
	}

	/** Le client du joueur connaît l'aperçu (ou un test le suppose : un joueur fictif n'a pas de client). */
	private static boolean canSend(ServerPlayer player) {
		return ServerPlayNetworking.canSend(player, BlueprintPreviewShowPayload.TYPE) || TestHooks.assumeBlueprintChannel(player.getUUID());
	}

	/** Seau d'octets du joueur, créé aux réglages du moment à sa première demande. */
	static ByteBucket bucket(ServerPlayer player) {
		return BUCKETS.computeIfAbsent(player.getUUID(),
			id -> new ByteBucket(BlueprintSettings.previewBytes, BlueprintSettings.previewBytesPerTick));
	}

	/** Oublie le seau du joueur (tests : le suivant est créé aux réglages du moment). */
	public static void forget(ServerPlayer player) {
		BUCKETS.remove(player.getUUID());
	}
}
