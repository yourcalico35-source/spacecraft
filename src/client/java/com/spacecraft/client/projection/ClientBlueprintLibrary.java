package com.spacecraft.client.projection;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintIndex;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.payload.BlueprintOpenLibraryPayload;
import com.spacecraft.network.payload.BlueprintSavePayload;
import com.spacecraft.network.payload.BlueprintUploadPayload;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Bibliothèque des plans du PC du joueur, côté client (bibliothèque côté client, 2026-12-05, P9_DESIGN §9.7). Sur un serveur
 * distant (serveur dédié, invité d'une partie en réseau local), les plans du joueur restent dans le dossier {@code blueprints/} de
 * son jeu : ses captures y arrivent ({@link BlueprintSavePayload}), et il en envoie au serveur pour écrire un plan vierge ou charger
 * un projecteur ({@link #upload}). L'hôte d'une partie solo n'y passe jamais : son serveur intégré écrit et lit le même dossier.
 *
 * <p>Dossier calculé ici ({@link #root}), jamais reçu du réseau ; même bibliothèque que celle du serveur
 * ({@link BlueprintLibrary#openLocal}) : noms de fichiers sûrs, jamais d'écrasement, bornes du disque. Tailles de plans : toujours
 * l'enveloppe fixe ({@code BlueprintSettings.Limits#CEILING}), jamais les réglages du serveur, que le client ne connaît pas (le
 * serveur les vérifie quand il reçoit un plan : un plan du PC trop grand pour lui reste listé ici, son envoi est refusé avec la
 * limite). Un plan reçu n'est accepté
 * que s'il répond à une action du joueur notée ici dans les {@value #ACTION_WINDOW_MS} ms (clic avec un plan vierge pour une
 * capture, commande {@code /spacecraft blueprint download} pour un téléchargement ; un plan par action, sinon il est ignoré et
 * journalisé) ; débit borné par un seau de {@value #RECEIVE_BURST} jetons rechargé d'un par seconde, au plus
 * {@value #RECEIVED_PER_CONNECTION} par connexion, et seulement si le dossier pèse moins de 256 Mio et compte moins de
 * {@code BlueprintSettings#total} fichiers. Il est décodé hors du fil de rendu avec ces bornes, attend le premier parcours du
 * dossier, puis il est encodé et écrit sur le fil d'entrées-sorties ({@link BlueprintLibrary#saveAsync}). Chaque plan enregistré
 * est annoncé dans le chat avec le nom de son fichier et un lien vers le dossier, créé ici ; un refus aussi, et dans la barre
 * d'action. L'écran « Bibliothèque » demandé par le serveur ne s'ouvre que dans les {@value #OPEN_WINDOW_MS} ms d'un clic avec un
 * plan vierge, sans autre écran ouvert. Fil du client.
 */
public final class ClientBlueprintLibrary {
	/** Plans reçus au plus par connexion. */
	public static final int RECEIVED_PER_CONNECTION = 64;
	/** Taille au plus du dossier pour y enregistrer un plan reçu (256 Mio). */
	public static final long MAX_FOLDER_BYTES = 256L << 20;
	/** Plans reçus d'affilée au plus (seau de jetons plein). */
	public static final int RECEIVE_BURST = 4;
	/** Un jeton rendu au seau toutes les {@value} ms. */
	private static final long RECEIVE_REFILL_MS = 1_000L;
	/** Délai pendant lequel une action du joueur (capture, téléchargement) autorise un plan reçu. */
	public static final long ACTION_WINDOW_MS = 10_000L;
	/** Délai pendant lequel un clic avec un plan vierge autorise l'ouverture de l'écran « Bibliothèque » demandée par le serveur. */
	public static final long OPEN_WINDOW_MS = 2_000L;
	/** Actions en attente gardées au plus, par sorte. */
	private static final int MAX_PENDING_ACTIONS = 8;

	/** Plan reçu, décodé hors du fil de rendu ; {@code problem} non nul : refusé. */
	private record Received(@Nullable BlueprintData data, BlueprintFiles.@Nullable Problem problem) {
	}

	/**
	 * Plan relu et réencodé pour l'envoi ; {@code problem} non nul : rien à envoyer. {@code repaired} : des blocs inconnus de ce jeu
	 * ont été changés en air.
	 */
	private record Prepared(byte @Nullable [] bytes, BlueprintFiles.@Nullable Problem problem, boolean repaired) {
	}

	private static @Nullable BlueprintLibrary library;
	private static @Nullable Path libraryRoot;
	/** Numéro de la connexion : un envoi préparé pendant une connexion ne part pas sur la suivante. */
	private static int connection;
	private static int received;
	private static double tokens = RECEIVE_BURST;
	private static long lastRefill = Long.MIN_VALUE / 2;
	private static boolean uploading;
	/** Instants des clics avec un plan vierge (captures) et des commandes de téléchargement, pas encore servis. */
	private static final Deque<Long> CAPTURE_ACTIONS = new ArrayDeque<>();
	private static final Deque<Long> DOWNLOAD_ACTIONS = new ArrayDeque<>();
	private static long lastBlankClick = Long.MIN_VALUE / 2;

	private ClientBlueprintLibrary() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(BlueprintSavePayload.TYPE, (payload, context) -> onSave(context.client(), payload));
		ClientPlayNetworking.registerGlobalReceiver(BlueprintOpenLibraryPayload.TYPE, (payload, context) -> onOpenLibrary(context.client(),
			payload.hand()));
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(() -> {
			resetConnection();
			// Serveur distant : le dossier est parcouru tout de suite, en arrière-plan, pour que l'écran et /blueprint le trouvent lu.
			if (isRemote(client)) {
				library(client);
			}
		}));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(ClientBlueprintLibrary::resetConnection));
		// Actions du joueur qui appellent un plan du serveur : clic avec un plan vierge (capture, ou écran « Bibliothèque »)…
		UseItemCallback.EVENT.register((player, level, hand) -> {
			if (level.isClientSide()) {
				noteBlankClick(player, hand);
			}
			return InteractionResult.PASS;
		});
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			if (level.isClientSide()) {
				noteBlankClick(player, hand);
			}
			return InteractionResult.PASS;
		});
		// … et commande de téléchargement envoyée au serveur.
		ClientSendMessageEvents.COMMAND.register(command -> {
			if (command.strip().startsWith("spacecraft blueprint download")) {
				note(DOWNLOAD_ACTIONS, Util.getMillis());
			}
		});
	}

	private static void resetConnection() {
		connection++;
		received = 0;
		tokens = RECEIVE_BURST;
		lastRefill = Long.MIN_VALUE / 2;
		uploading = false;
		CAPTURE_ACTIONS.clear();
		DOWNLOAD_ACTIONS.clear();
		lastBlankClick = Long.MIN_VALUE / 2;
	}

	/** Clic du joueur local avec un plan vierge en main : une capture peut suivre, ou l'écran « Bibliothèque ». */
	private static void noteBlankClick(Player player, InteractionHand hand) {
		if (BlueprintItem.isBlank(player.getItemInHand(hand))) {
			long now = Util.getMillis();
			note(CAPTURE_ACTIONS, now);
			lastBlankClick = now;
		}
	}

	private static void note(Deque<Long> actions, long now) {
		actions.addLast(now);
		while (actions.size() > MAX_PENDING_ACTIONS) {
			actions.removeFirst();
		}
	}

	/** Sert une action récente (moins de {@value #ACTION_WINDOW_MS} ms) ; faux s'il n'y en a pas. */
	private static boolean consumeAction(Deque<Long> actions, long now) {
		while (!actions.isEmpty() && now - actions.peekFirst() > ACTION_WINDOW_MS) {
			actions.removeFirst();
		}
		return actions.pollFirst() != null;
	}

	/**
	 * Seau de jetons des plans reçus : {@value #RECEIVE_BURST} d'affilée, puis un par {@value #RECEIVE_REFILL_MS} ms ; consomme un
	 * jeton, faux s'il n'y en a plus.
	 */
	private static boolean takeToken(long now) {
		tokens = Math.min(RECEIVE_BURST, tokens + Math.max(0L, now - lastRefill) / (double) RECEIVE_REFILL_MS);
		lastRefill = now;
		if (tokens < 1.0) {
			return false;
		}
		tokens -= 1.0;
		return true;
	}

	/** Partie sur un serveur distant : les plans du joueur sont ceux de son PC, échangés par le réseau. */
	public static boolean isRemote(Minecraft minecraft) {
		return !minecraft.hasSingleplayerServer();
	}

	/** Dossier des plans du PC : celui du jeu ({@link BlueprintLibrary#root()}), sauf le dossier client imposé par un test. */
	public static Path root() {
		Path hook = TestHooks.clientBlueprintRoot();
		return hook != null ? hook.toAbsolutePath().normalize() : BlueprintLibrary.root();
	}

	/** Bibliothèque du dossier du PC, ouverte au premier appel (parcours en arrière-plan). Fil du client. */
	public static BlueprintLibrary library(Minecraft minecraft) {
		Path root = root();
		BlueprintLibrary current = library;
		if (current == null || current.isClosed() || !root.equals(libraryRoot)) {
			if (current != null && !current.isClosed()) {
				current.close();
			}
			current = BlueprintLibrary.openLocal(root, minecraft, minecraft::isSameThread);
			library = current;
			libraryRoot = root;
		}
		return current;
	}

	/** Un envoi est en cours (fichier relu, paquet pas encore parti). */
	public static boolean uploading() {
		return uploading;
	}

	// --- Plans reçus du serveur ------------------------------------------------------------------------

	private static void onSave(Minecraft minecraft, BlueprintSavePayload payload) {
		if (!isRemote(minecraft)) {
			// Hôte : le serveur intégré écrit lui-même dans ce dossier et n'envoie jamais de plan.
			return;
		}
		long now = Util.getMillis();
		Deque<Long> actions = payload.reason() == BlueprintSavePayload.Reason.DOWNLOAD ? DOWNLOAD_ACTIONS : CAPTURE_ACTIONS;
		if (!consumeAction(actions, now)) {
			// Aucun clic ni aucune commande du joueur dans les dix dernières secondes : le serveur n'a pas à remplir son dossier.
			SpaceCraft.LOGGER.warn("Plans : plan du serveur ({}) reçu sans action du joueur, ignoré", payload.reason());
			return;
		}
		if (received >= RECEIVED_PER_CONNECTION || !takeToken(now)) {
			warn(minecraft, Component.translatable("message.spacecraft.blueprint.received.too_many", RECEIVE_BURST, RECEIVED_PER_CONNECTION));
			return;
		}
		received++;
		BlueprintLibrary local = library(minecraft);
		byte[] bytes = payload.bytes();
		int session = connection;
		try {
			// Décodé hors du fil de rendu ; enregistré une fois le premier parcours du dossier fini (index complet, doublons vus).
			CompletableFuture<Received> decoding = CompletableFuture.supplyAsync(() -> decode(bytes), Util.ioPool());
			decoding.thenCombine(local.opening().handle((report, error) -> null), (result, ignored) -> result)
				.thenAcceptAsync(result -> save(minecraft, local, result, bytes.length, session), minecraft)
				.exceptionally(error -> {
					SpaceCraft.LOGGER.error("Plans : plan reçu non enregistré", error);
					return null;
				});
		} catch (RejectedExecutionException e) {
			warn(minecraft, Component.translatable("message.spacecraft.blueprint.received.io_error"));
		}
	}

	/** Décode le plan reçu avec les bornes du disque (enveloppe des plans) ; fil d'entrées-sorties, sans état partagé. */
	private static Received decode(byte[] bytes) {
		try {
			return new Received(BlueprintFiles.decodeTransfer(bytes).data(), null);
		} catch (BlueprintFiles.PlanFileException e) {
			return new Received(null, e.problem());
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.warn("Plans : plan reçu illisible", e);
			return new Received(null, BlueprintFiles.Problem.CORRUPT);
		}
	}

	/**
	 * Enregistre le plan reçu dans le dossier (encodé et écrit sur le fil d'entrées-sorties), sans écraser ni doubler un plan déjà
	 * présent ; annonce le résultat. Rien si la connexion ou la bibliothèque ont changé entre-temps.
	 */
	private static void save(Minecraft minecraft, BlueprintLibrary local, Received result, int bytes, int session) {
		if (session != connection || local.isClosed() || local != library) {
			return;
		}
		BlueprintData data = result.data();
		if (data == null) {
			BlueprintFiles.Problem problem = result.problem() != null ? result.problem() : BlueprintFiles.Problem.CORRUPT;
			warn(minecraft, Component.translatable("message.spacecraft.blueprint.received.unreadable", Component.translatable(problem.translationKey())));
			return;
		}
		BlueprintIndex.Entry existing = local.index().entry(data.id());
		if (existing != null) {
			// Même plan déjà dans le dossier (capturé ou téléchargé deux fois) : rien à écrire.
			notice(minecraft, Component.translatable("message.spacecraft.blueprint.received.already", data.name(), existing.fileName()));
			return;
		}
		if (local.isSaving(data.id())) {
			// Le même plan, reçu deux fois de suite, est déjà en cours d'écriture : il sera annoncé une fois.
			return;
		}
		if (local.totalBytes() + bytes > MAX_FOLDER_BYTES) {
			warn(minecraft, Component.translatable("message.spacecraft.blueprint.received.folder_full", MAX_FOLDER_BYTES >> 20));
			return;
		}
		local.saveAsync(data, true).thenAccept(saved -> {
			switch (saved) {
				case BlueprintLibrary.SaveResult.Saved done -> notice(minecraft, Component.translatable("message.spacecraft.blueprint.received.saved",
					data.name(), done.fileName()));
				case BlueprintLibrary.SaveResult.Refused refused -> warn(minecraft, switch (refused.reason()) {
					case TOTAL_QUOTA -> Component.translatable("message.spacecraft.blueprint.received.too_many_files", refused.limit());
					case TOO_LARGE -> Component.translatable("message.spacecraft.blueprint.received.unreadable",
						Component.translatable(BlueprintFiles.Problem.TOO_MANY_BLOCKS.translationKey()));
					case TOO_SPREAD -> Component.translatable("message.spacecraft.blueprint.received.unreadable",
						Component.translatable(BlueprintFiles.Problem.TOO_SPREAD.translationKey()));
					case PLAYER_QUOTA, IO_ERROR -> Component.translatable("message.spacecraft.blueprint.received.io_error");
				});
			}
		}).exceptionally(error -> {
			SpaceCraft.LOGGER.error("Plans : plan reçu « {} » non annoncé", data.name(), error);
			return null;
		});
	}

	/** Ligne du chat suivie du lien vers le dossier des plans, créé ici (jamais reçu du serveur). */
	private static void notice(Minecraft minecraft, Component message) {
		if (minecraft.player != null) {
			minecraft.player.sendSystemMessage(Component.empty().append(message).append(" ").append(folderLink()).withStyle(ChatFormatting.GRAY));
		}
	}

	/**
	 * Avertissement (refus d'un plan reçu, plan envoyé réparé) : dans le chat, et dans la barre d'action, où il remplace l'annonce
	 * du serveur (« envoyé sur votre PC »).
	 */
	private static void warn(Minecraft minecraft, Component message) {
		if (minecraft.player != null) {
			minecraft.player.sendSystemMessage(message.copy().withStyle(ChatFormatting.YELLOW));
			minecraft.player.sendOverlayMessage(message.copy().withStyle(ChatFormatting.YELLOW));
		}
	}

	/** Lien « [Ouvrir le dossier] » vers le dossier des plans du PC. */
	public static MutableComponent folderLink() {
		Path folder = root();
		return Component.translatable("message.spacecraft.blueprint.received.open").withStyle(style -> style.withColor(ChatFormatting.GREEN)
			.withClickEvent(new ClickEvent.OpenFile(folder)).withHoverEvent(new HoverEvent.ShowText(Component.literal(folder.toString()))));
	}

	/** Ouvre le dossier des plans du PC dans l'explorateur de fichiers (créé s'il manque). */
	public static void openFolder() {
		Path folder = root();
		try {
			Files.createDirectories(folder);
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("Plans : création du dossier {} impossible", folder, e);
			return;
		}
		Util.getPlatform().openPath(folder);
	}

	// --- Plans envoyés au serveur ----------------------------------------------------------------------

	/**
	 * Demande du serveur d'ouvrir l'écran « Bibliothèque » (plan vierge cliqué dans le vide) : seulement sans autre écran ouvert, et
	 * dans les {@value #OPEN_WINDOW_MS} ms d'un clic du joueur avec un plan vierge ; une demande par clic. Sinon ignorée : le serveur
	 * ne peut pas ouvrir d'écran de lui-même. ({@code /blueprint} côté client ouvre l'écran sans passer par le serveur.)
	 */
	private static void onOpenLibrary(Minecraft minecraft, InteractionHand hand) {
		long now = Util.getMillis();
		if (minecraft.gui.screen() != null || now - lastBlankClick > OPEN_WINDOW_MS) {
			SpaceCraft.LOGGER.debug("Plans : ouverture de la bibliothèque demandée par le serveur sans clic récent, ignorée");
			return;
		}
		lastBlankClick = Long.MIN_VALUE / 2;
		openScreen(minecraft, new BlueprintUploadPayload.Target.Hand(hand));
	}

	/** Écran « Bibliothèque » du dossier du PC, pour la cible donnée (plan vierge en main) ; serveur distant seulement. */
	public static void openScreen(Minecraft minecraft, BlueprintUploadPayload.Target target) {
		if (minecraft.player == null || !isRemote(minecraft)) {
			return;
		}
		minecraft.gui.setScreen(new BlueprintLibraryScreen(target));
	}

	/**
	 * Envoie le plan {@code id} du dossier au serveur pour {@code target} : le fichier est relu (bornes du disque) et réencodé sur le
	 * fil d'entrées-sorties, puis le paquet part du fil du client. Le futur rend vrai si le paquet est parti ; le résultat arrive
	 * ensuite par la barre d'action et l'inventaire. Rien ne part si le serveur ne connaît pas le paquet, si un envoi est déjà en
	 * cours, si le plan a disparu ou n'est plus lisible (le joueur en est prévenu), ou si la connexion a changé pendant la relecture.
	 * Blocs inconnus de ce jeu changés en air : le plan part, et le joueur en est prévenu (chat et barre d'action).
	 */
	public static CompletableFuture<Boolean> upload(Minecraft minecraft, BlueprintUploadPayload.Target target, UUID id) {
		if (!ClientPlayNetworking.canSend(BlueprintUploadPayload.TYPE)) {
			overlay(minecraft, Component.translatable("message.spacecraft.blueprint.send.no_server_mod"));
			return CompletableFuture.completedFuture(false);
		}
		if (uploading) {
			overlay(minecraft, Component.translatable("message.spacecraft.blueprint.upload.busy"));
			return CompletableFuture.completedFuture(false);
		}
		Optional<Path> file = library(minecraft).file(id);
		if (file.isEmpty()) {
			overlay(minecraft, Component.translatable("message.spacecraft.blueprint.send.unreadable",
				Component.translatable(BlueprintFiles.Problem.MISSING.translationKey())));
			return CompletableFuture.completedFuture(false);
		}
		uploading = true;
		int session = connection;
		Path path = file.get();
		CompletableFuture<Prepared> reading;
		try {
			reading = CompletableFuture.supplyAsync(() -> prepare(path, id), Util.ioPool());
		} catch (RejectedExecutionException e) {
			uploading = false;
			return CompletableFuture.completedFuture(false);
		}
		return reading.thenApplyAsync(prepared -> {
			if (session != connection) {
				// Déconnecté (ou reconnecté) pendant la relecture : l'envoi appartenait à l'ancienne connexion.
				SpaceCraft.LOGGER.info("Plans : envoi de {} abandonné, connexion changée", path.getFileName());
				return false;
			}
			uploading = false;
			byte[] bytes = prepared.bytes();
			if (bytes == null) {
				BlueprintFiles.Problem problem = prepared.problem() != null ? prepared.problem() : BlueprintFiles.Problem.IO;
				overlay(minecraft, Component.translatable("message.spacecraft.blueprint.send.unreadable", Component.translatable(problem.translationKey())));
				return false;
			}
			if (minecraft.getConnection() == null || !ClientPlayNetworking.canSend(BlueprintUploadPayload.TYPE)) {
				return false;
			}
			if (prepared.repaired()) {
				warn(minecraft, Component.translatable("message.spacecraft.blueprint.send.repaired"));
			}
			ClientPlayNetworking.send(new BlueprintUploadPayload(target, bytes));
			return true;
		}, minecraft);
	}

	/** Plan du fichier relu et réencodé pour l'envoi ; fil d'entrées-sorties, sans état partagé. */
	private static Prepared prepare(Path file, UUID id) {
		try {
			BlueprintFiles.Read read = BlueprintFiles.read(file);
			BlueprintData data = read.data();
			if (!data.id().equals(id)) {
				// Fichier remplacé à la main par un autre plan depuis la dernière lecture du dossier.
				return new Prepared(null, BlueprintFiles.Problem.MISSING, false);
			}
			return new Prepared(BlueprintFiles.encodeTransfer(data), null, read.repaired());
		} catch (BlueprintFiles.PlanFileException e) {
			return new Prepared(null, e.problem(), false);
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.warn("Plans : {} illisible pour l'envoi", file, e);
			return new Prepared(null, BlueprintFiles.Problem.IO, false);
		}
	}

	private static void overlay(Minecraft minecraft, Component message) {
		if (minecraft.player != null) {
			minecraft.player.sendOverlayMessage(message);
		}
	}

	/** Cible « plan vierge en main principale » (commande {@code /blueprint load}, écran ouvert par la commande). */
	public static BlueprintUploadPayload.Target mainHand() {
		return new BlueprintUploadPayload.Target.Hand(InteractionHand.MAIN_HAND);
	}
}
