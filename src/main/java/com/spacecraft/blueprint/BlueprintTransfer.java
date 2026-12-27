package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintSettings.Limits;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.network.payload.BlueprintOpenLibraryPayload;
import com.spacecraft.network.payload.BlueprintSavePayload;
import com.spacecraft.network.payload.BlueprintUploadPayload;
import com.spacecraft.ship.ShipEntity;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Échange des plans avec le PC d'un joueur distant (bibliothèque côté client, 2026-12-05, P9_DESIGN §9.7) : serveur dédié, ou
 * invité d'une partie en réseau local ({@link BlueprintCapture#sharesFolder} faux). L'hôte d'une partie solo n'y passe jamais.
 *
 * <p><b>Vers le client</b> ({@link #sendToClient}) : la capture d'un vaisseau et {@code /spacecraft blueprint download} envoient
 * le plan au format du fichier ({@link BlueprintSavePayload}) ; le client l'écrit dans son dossier {@code blueprints/}. Rien n'est
 * écrit sur le serveur.
 *
 * <p><b>Depuis le client</b> ({@link #onUpload}) : un plan du PC, pour le plan vierge tenu en main (il devient le plan écrit,
 * rangé dans le dépôt du monde, {@link UploadedBlueprints}) ou pour le projecteur dont l'écran est ouvert (il le charge). Avant de
 * décoder : cible valable, débit ({@link RateLimits.Channel#BLUEPRINT_UPLOAD}), un seul envoi en cours par joueur, au plus
 * {@link BlueprintSettings#concurrentUploadDecodes} décodages sur tout le serveur. Décodage sur le fil d'entrées-sorties avec les
 * bornes du disque ({@link BlueprintFiles#decodeTransfer}), identifiant dérivé par le serveur ({@link BlueprintIds#uploadId}),
 * plan réencodé. Au retour sur le fil du serveur, tout est revérifié (même joueur toujours connecté, cible, droits) ; le plan
 * vierge n'est consommé qu'en cas de succès. Un message par refus dans la barre d'action. Un envoi en cours est oublié à la
 * déconnexion et à l'arrêt du serveur : son résultat tardif est jeté.
 */
public final class BlueprintTransfer {
	/** Résultat d'un envoi vers le client. */
	public enum Sent {
		SENT,
		/** Le client ne connaît pas le paquet (mod absent ou trop ancien). */
		NO_CHANNEL,
		/** Plan encodé plus gros que {@link BlueprintFiles#TRANSFER_MAX_BYTES}. */
		TOO_BIG,
		ERROR
	}

	/** Issue d'un plan reçu d'un client (public pour les GameTests). */
	public enum Outcome {
		/** Plan rangé dans le dépôt et plan vierge écrit. */
		WRITTEN,
		/** Plan chargé dans le projecteur. */
		LOADED,
		/** Pas (ou plus) de plan vierge dans la main désignée. */
		NO_BLANK,
		/** Pas (ou plus) l'écran de ce projecteur ouvert. */
		NO_PROJECTOR,
		/** Pas le droit de régler ce projecteur. */
		DENIED,
		/** Projecteur inachevé ou endommagé. */
		NOT_FUNCTIONAL,
		RATE_LIMITED,
		/** Un envoi du joueur est déjà en cours. */
		BUSY,
		/** Trop de plans en cours de décodage sur le serveur. */
		SERVER_BUSY,
		TOO_BIG,
		TOO_MANY_BLOCKS,
		TOO_SPREAD,
		CORRUPT,
		UNKNOWN_VERSION,
		/** Géométrie qu'aucune capture ne produit (fichier forgé). */
		BAD_GEOMETRY,
		/** Dépôt du monde plein. */
		WORLD_FULL,
		IO_ERROR,
		/** Joueur parti (ou serveur arrêté) pendant le décodage : rien n'est gardé. */
		CANCELLED
	}

	/** Plan décodé hors du fil du serveur : plan à l'identifiant dérivé et ses octets réencodés, ou refus. */
	private record Decoded(@Nullable BlueprintData data, byte @Nullable [] encoded, boolean repaired, @Nullable Outcome refusal) {
		static Decoded refused(Outcome refusal) {
			return new Decoded(null, null, false, refusal);
		}
	}

	/** Envoi en cours par joueur : numéro de l'envoi (un résultat dont le numéro ne correspond plus est jeté). */
	private static final Map<UUID, Long> PENDING = new HashMap<>();
	/** Décodages en cours sur tout le serveur (décrémenté par le fil d'entrées-sorties). */
	private static final AtomicInteger DECODES = new AtomicInteger();
	private static long serials;

	private BlueprintTransfer() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(BlueprintUploadPayload.TYPE, (payload, context) -> onUpload(context.player(), payload));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> PENDING.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> PENDING.clear());
	}

	// --- Vers le client --------------------------------------------------------------------------------

	/** Le client du joueur connaît ce paquet (ou un test le suppose : un joueur fictif n'a pas de client). */
	private static boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> type) {
		return ServerPlayNetworking.canSend(player, type) || TestHooks.assumeBlueprintChannel(player.getUUID());
	}

	/** Envoie le plan au client du joueur, qui l'enregistre dans son dossier {@code blueprints/}. */
	public static Sent sendToClient(ServerPlayer player, BlueprintSavePayload.Reason reason, BlueprintData data) {
		if (!canSend(player, BlueprintSavePayload.TYPE)) {
			return Sent.NO_CHANNEL;
		}
		byte[] bytes;
		try {
			bytes = BlueprintFiles.encodeTransfer(data);
		} catch (BlueprintFiles.PlanFileException e) {
			return e.problem() == BlueprintFiles.Problem.TOO_BIG ? Sent.TOO_BIG : Sent.ERROR;
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.error("Plan {} : encodage pour {} impossible", data.id(), player.getScoreboardName(), e);
			return Sent.ERROR;
		}
		ServerPlayNetworking.send(player, new BlueprintSavePayload(reason, bytes));
		return Sent.SENT;
	}

	/**
	 * Capture d'un joueur distant : plan tiré du vaisseau ({@link BlueprintCapture#prepare}, mêmes conditions), envoyé sur son PC ;
	 * rien n'est écrit sur le serveur et l'objet reste vierge (D2). Le chat dit ce qu'il en est des parties mobiles. Renvoie le message de la
	 * barre d'action.
	 */
	public static Component captureToClient(ServerPlayer player, ShipEntity ship, @Nullable String name) {
		BlueprintCapture.Prepared prepared = BlueprintCapture.prepare(player, ship, name);
		BlueprintData data = prepared.data();
		if (data == null) {
			return prepared.refusal();
		}
		return switch (sendToClient(player, BlueprintSavePayload.Reason.CAPTURE, data)) {
			case SENT -> {
				prepared.notes().forEach(player::sendSystemMessage);
				yield Component.translatable("message.spacecraft.blueprint.captured_remote", data.name(), data.totalBlockCount());
			}
			case NO_CHANNEL -> Component.translatable("message.spacecraft.blueprint.no_client_mod");
			case TOO_BIG -> message(Outcome.TOO_BIG, Limits.current());
			case ERROR -> Component.translatable("message.spacecraft.blueprint.io_error");
		};
	}

	/** Ouvre l'écran « Bibliothèque » du client pour le plan vierge de cette main ; faux si le client ne le connaît pas. */
	public static boolean openLibrary(ServerPlayer player, InteractionHand hand) {
		if (!canSend(player, BlueprintOpenLibraryPayload.TYPE)) {
			return false;
		}
		ServerPlayNetworking.send(player, new BlueprintOpenLibraryPayload(hand));
		return true;
	}

	// --- Depuis le client ------------------------------------------------------------------------------

	/**
	 * Plan reçu d'un client (public pour les GameTests, qui simulent le paquet). Le futur se termine sur le fil du serveur ; refusé
	 * avant le décodage, il est déjà terminé. Un paquet traité après la déconnexion du joueur est ignoré ({@link Outcome#CANCELLED}) :
	 * il ne laisse pas d'envoi en cours derrière lui. Les réglages de taille des plans ({@link BlueprintSettings#MAX_BLOCKS},
	 * {@link BlueprintSettings#MAX_SECTIONS}) sont figés ici, sur le fil du serveur, à la réception : le décodage (fil
	 * d'entrées-sorties) et le message de refus utilisent ces limites, même si le réglage change entre-temps. De même pour l'auteur du
	 * plan : c'est toujours l'envoyeur, à l'identité que le serveur lui connaît, jamais celle qu'annonce le fichier.
	 */
	public static CompletableFuture<Outcome> onUpload(ServerPlayer player, BlueprintUploadPayload payload) {
		if (player.hasDisconnected()) {
			return CompletableFuture.completedFuture(Outcome.CANCELLED);
		}
		Outcome target = checkTarget(player, payload.target());
		if (target != null) {
			return done(player, target);
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.BLUEPRINT_UPLOAD, BlueprintSettings.uploadsPerSecond)) {
			return done(player, Outcome.RATE_LIMITED);
		}
		UUID uploader = player.getUUID();
		String uploaderName = player.getScoreboardName();
		if (PENDING.containsKey(uploader)) {
			return done(player, Outcome.BUSY);
		}
		if (DECODES.incrementAndGet() > BlueprintSettings.concurrentUploadDecodes) {
			DECODES.decrementAndGet();
			return done(player, Outcome.SERVER_BUSY);
		}
		long serial = ++serials;
		PENDING.put(uploader, serial);
		byte[] bytes = payload.bytes();
		Limits limits = Limits.current();
		CompletableFuture<Decoded> decoding;
		try {
			decoding = CompletableFuture.supplyAsync(() -> {
				try {
					return decode(uploader, uploaderName, bytes, limits);
				} finally {
					DECODES.decrementAndGet();
				}
			}, Util.ioPool());
		} catch (RejectedExecutionException e) {
			DECODES.decrementAndGet();
			PENDING.remove(uploader);
			return done(player, Outcome.SERVER_BUSY);
		}
		MinecraftServer server = player.level().getServer();
		return decoding.handleAsync((decoded, error) -> {
			// Quoi qu'il arrive (décodage interrompu, exception au retour), l'envoi en cours est libéré et l'erreur journalisée.
			try {
				if (error != null) {
					SpaceCraft.LOGGER.error("Plan reçu de {} : décodage interrompu", player.getScoreboardName(), error);
					return finish(player, serial, payload.target(), Decoded.refused(Outcome.IO_ERROR), limits);
				}
				return finish(player, serial, payload.target(), decoded, limits);
			} catch (RuntimeException e) {
				SpaceCraft.LOGGER.error("Plan reçu de {} : traitement impossible", player.getScoreboardName(), e);
				return Outcome.IO_ERROR;
			} finally {
				if (server.isSameThread()) {
					PENDING.remove(uploader, serial);
				}
			}
		}, server);
	}

	/** Un envoi du joueur est en cours (tests : nettoyage à la déconnexion). */
	public static boolean isPending(UUID player) {
		return PENDING.containsKey(player);
	}

	/**
	 * Décode le plan reçu dans les limites figées à la réception, dérive son identifiant, l'attribue à l'envoyeur et le réencode ; fil
	 * d'entrées-sorties, sans état partagé.
	 */
	private static Decoded decode(UUID uploader, String uploaderName, byte[] bytes, Limits limits) {
		try {
			BlueprintFiles.Read read = BlueprintFiles.decodeTransfer(bytes, limits);
			BlueprintData data = read.data().withId(BlueprintIds.uploadId(uploader, bytes)).withAuthor(uploader, uploaderName);
			return new Decoded(data, BlueprintFiles.encodeTransfer(data), read.repaired(), null);
		} catch (BlueprintFiles.PlanFileException e) {
			return Decoded.refused(switch (e.problem()) {
				case TOO_BIG -> Outcome.TOO_BIG;
				case TOO_MANY_BLOCKS -> Outcome.TOO_MANY_BLOCKS;
				case TOO_SPREAD -> Outcome.TOO_SPREAD;
				case UNKNOWN_VERSION -> Outcome.UNKNOWN_VERSION;
				case BAD_GEOMETRY -> Outcome.BAD_GEOMETRY;
				default -> Outcome.CORRUPT;
			});
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.warn("Plan reçu de {} : décodage impossible", uploader, e);
			return Decoded.refused(Outcome.CORRUPT);
		}
	}

	/** Retour sur le fil du serveur : tout est revérifié, puis le plan est rangé (objet) ou chargé (projecteur). */
	private static Outcome finish(ServerPlayer player, long serial, BlueprintUploadPayload.Target target, Decoded decoded, Limits limits) {
		MinecraftServer server = player.level().getServer();
		if (!server.isSameThread()) {
			// Serveur arrêté : sa boucle n'accepte plus de tâche et l'exécute sur place (fil d'entrées-sorties).
			return Outcome.CANCELLED;
		}
		Long pending = PENDING.get(player.getUUID());
		if (pending == null || pending != serial) {
			return Outcome.CANCELLED;
		}
		PENDING.remove(player.getUUID());
		if (player.hasDisconnected() || server.getPlayerList().getPlayer(player.getUUID()) != player) {
			return Outcome.CANCELLED;
		}
		BlueprintData data = decoded.data();
		byte[] encoded = decoded.encoded();
		if (decoded.refusal() != null || data == null || encoded == null) {
			return report(player, decoded.refusal() != null ? decoded.refusal() : Outcome.CORRUPT, limits);
		}
		Outcome check = checkTarget(player, target);
		if (check != null) {
			return report(player, check);
		}
		Outcome outcome = switch (target) {
			case BlueprintUploadPayload.Target.Hand hand -> write(player, hand.hand(), data, encoded);
			case BlueprintUploadPayload.Target.Projector projector -> load(player, data);
		};
		if (decoded.repaired() && (outcome == Outcome.WRITTEN || outcome == Outcome.LOADED)) {
			player.sendSystemMessage(Component.translatable("message.spacecraft.blueprint.upload.repaired").withStyle(ChatFormatting.GRAY));
		}
		return outcome;
	}

	/** Range le plan dans le dépôt du monde, prévient le joueur des plans retirés, puis écrit le plan vierge. */
	private static Outcome write(ServerPlayer player, InteractionHand hand, BlueprintData data, byte[] encoded) {
		UploadedBlueprints.StoreResult result = UploadedBlueprints.get(player.level().getServer()).store(player.getUUID(), data, encoded);
		if (result instanceof UploadedBlueprints.StoreResult.Refused refused) {
			return report(player, switch (refused.reason()) {
				case TOO_BIG -> Outcome.TOO_BIG;
				// Jamais rendu par le dépôt des envois (éviction au quota du joueur) : traité comme un dépôt plein.
				case WORLD_FULL, OWNER_FULL -> Outcome.WORLD_FULL;
				case IO_ERROR -> Outcome.IO_ERROR;
			});
		}
		if (result instanceof UploadedBlueprints.StoreResult.Stored stored) {
			for (String name : stored.purged()) {
				player.sendSystemMessage(Component.translatable("message.spacecraft.blueprint.upload.purged", name, BlueprintSettings.uploadsPerPlayer)
					.withStyle(ChatFormatting.GRAY));
			}
			for (String name : stored.idle()) {
				player.sendSystemMessage(Component.translatable("message.spacecraft.blueprint.upload.purged_idle", name, BlueprintSettings.uploadIdleDays)
					.withStyle(ChatFormatting.GRAY));
			}
		}
		BlueprintItem.write(player, hand, player.getItemInHand(hand), BlueprintRef.of(data.info()));
		player.sendOverlayMessage(Component.translatable("message.spacecraft.blueprint.uploaded", data.name(), data.totalBlockCount()));
		return Outcome.WRITTEN;
	}

	/** Charge le plan dans le projecteur de l'écran ouvert (vérifié par {@link #checkTarget}) ; les écrans ouverts suivent. */
	private static Outcome load(ServerPlayer player, BlueprintData data) {
		if (!(player.containerMenu instanceof ProjectorMenu menu) || !(menu.configTarget() instanceof ProjectorBlockEntity projector)) {
			return report(player, Outcome.NO_PROJECTOR);
		}
		projector.setPlan(SharedPlans.intern(data));
		// Même fichier déjà envoyé vers un objet : il vient de resservir.
		UploadedBlueprints.get(player.level().getServer()).touch(data.id());
		BlockConfigService.broadcastState(player, projector);
		player.sendOverlayMessage(Component.translatable("message.spacecraft.blueprint.loaded", data.name(), data.totalBlockCount()));
		return Outcome.LOADED;
	}

	/** Cible encore valable : plan vierge dans la main, ou écran du projecteur ouvert, réglable et achevé ; null si oui. */
	private static @Nullable Outcome checkTarget(ServerPlayer player, BlueprintUploadPayload.Target target) {
		return switch (target) {
			case BlueprintUploadPayload.Target.Hand hand -> {
				ItemStack stack = player.getItemInHand(hand.hand());
				yield BlueprintItem.isBlank(stack) ? null : Outcome.NO_BLANK;
			}
			case BlueprintUploadPayload.Target.Projector projector -> {
				if (!(player.containerMenu instanceof ProjectorMenu menu) || menu.configContainerId() != projector.containerId() || !menu.stillValid(player)
					|| !(menu.configTarget() instanceof ProjectorBlockEntity blockEntity)) {
					yield Outcome.NO_PROJECTOR;
				}
				GridContext context = blockEntity.gridContext();
				if (context == null) {
					yield Outcome.NO_PROJECTOR;
				}
				if (!LogicPermissions.mayConfigure(player, context, blockEntity.gridPos())) {
					yield Outcome.DENIED;
				}
				yield context.isFunctional(blockEntity.gridPos()) ? null : Outcome.NOT_FUNCTIONAL;
			}
		};
	}

	private static CompletableFuture<Outcome> done(ServerPlayer player, Outcome outcome) {
		return CompletableFuture.completedFuture(report(player, outcome));
	}

	/** Annonce un refus dans la barre d'action ; renvoie l'issue. Refus qui ne dépend pas des tailles de plans : réglages du moment. */
	private static Outcome report(ServerPlayer player, Outcome outcome) {
		return report(player, outcome, Limits.current());
	}

	/** Annonce un refus dans la barre d'action, avec les limites de l'envoi ; renvoie l'issue. */
	private static Outcome report(ServerPlayer player, Outcome outcome, Limits limits) {
		if (outcome != Outcome.CANCELLED) {
			player.sendOverlayMessage(message(outcome, limits));
		}
		return outcome;
	}

	/**
	 * Message d'un refus : {@code message.spacecraft.blueprint.upload.<issue>}, avec la borne dépassée s'il y en a une (tailles de
	 * plans : {@code limits}, celles qui ont servi au décodage).
	 */
	static Component message(Outcome outcome, Limits limits) {
		String key = "message.spacecraft.blueprint.upload." + outcome.name().toLowerCase(Locale.ROOT);
		return switch (outcome) {
			case TOO_BIG -> Component.translatable(key, BlueprintFiles.TRANSFER_MAX_BYTES >> 10);
			case TOO_MANY_BLOCKS -> Component.translatable(key, limits.maxBlocks());
			case TOO_SPREAD -> Component.translatable(key, limits.maxSections());
			case WORLD_FULL -> Component.translatable(key, BlueprintSettings.uploadsPerWorld);
			default -> Component.translatable(key);
		};
	}
}
