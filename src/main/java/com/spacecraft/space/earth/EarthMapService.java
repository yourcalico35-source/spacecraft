package com.spacecraft.space.earth;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.EarthLayoutPayload;
import com.spacecraft.network.payload.EarthMapPayload;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Util;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import org.jspecify.annotations.Nullable;

/**
 * Carte de la Terre côté serveur (P6C_DESIGN §G) : disposition ancrée, calcul, cache et diffusion. Thread serveur, sauf le
 * relevé des biomes ({@link EarthMapSampler}) qui tourne sur {@code Util.backgroundExecutor()}.
 *
 * <ul>
 *   <li><b>Démarrage</b> ({@code SERVER_STARTED}) : ancre lue dans {@link EarthMapData} (au premier démarrage, le point
 *       d'apparition du monde, alors gardé) ; carte lue du cache si l'empreinte est la même ({@link #fingerprint}), sinon
 *       calculée en arrière-plan.</li>
 *   <li><b>Fin du calcul</b> : de retour sur le thread serveur, la carte est rangée dans le cache et envoyée à tous les
 *       joueurs ({@link EarthMapPayload}). Un calcul remplacé ou un serveur arrêté entre-temps est ignoré.</li>
 *   <li><b>Connexion</b> : disposition ({@link EarthLayoutPayload}), puis carte si elle est prête.</li>
 *   <li><b>Arrêt</b> ({@code SERVER_STOPPING}) : calcul en cours interrompu à la ligne de texels suivante.</li>
 * </ul>
 *
 * <p>État statique, un serveur à la fois (solo ou dédié), remis à zéro à l'arrêt. {@link #layout()} est la disposition
 * de référence pour tout le serveur (rendu, transitions vers l'Overworld, HUD).
 */
public final class EarthMapService {
	private static @Nullable MinecraftServer server;
	private static EarthLayout layout = EarthLayout.DEFAULT;
	/** Serveur dont l'ancre persistée a été chargée ({@link #load}), ou null (avant le démarrage, après l'arrêt). */
	private static @Nullable MinecraftServer loadedServer;
	private static @Nullable ReadyMap map;
	private static @Nullable Computation running;
	/** Mesures : calculs lancés depuis le démarrage, dernier calcul (ns), carte prise du cache au dernier démarrage. */
	private static int computations;
	private static long lastComputeNanos = -1L;
	private static long lastTotalNanos = -1L;
	private static boolean fromCache;

	private EarthMapService() {
	}

	/** Carte prête : palette, octets compressés, empreinte. */
	public record ReadyMap(int[] palette, byte[] compressed, String fingerprint) {
		public EarthMapPayload payload() {
			return EarthMapPayload.of(palette, compressed);
		}
	}

	/** Calcul en cours : son empreinte, sa disposition, son drapeau d'interruption. */
	private record Computation(String fingerprint, EarthLayout layout, AtomicBoolean cancelled, long start) {
	}

	/**
	 * État pour la commande {@code earth info} et les tests.
	 *
	 * @param computeNanos durée du dernier relevé des biomes (−1 : aucun depuis le démarrage)
	 * @param totalNanos   durée du dernier calcul complet, palette et compression comprises (−1 : aucun)
	 */
	public record Status(EarthLayout layout, boolean ready, boolean computing, boolean fromCache, int computations, long computeNanos,
		long totalNanos, int compressedSize, int paletteSize, String fingerprint) {
	}

	public static void initialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(EarthMapService::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(EarthMapService::stop);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, minecraftServer) -> sendTo(handler.player));
	}

	/** Vrai si l'ancre persistée de ce serveur est chargée : {@link #layout()} est alors la disposition du jeu. */
	public static boolean isLoaded(MinecraftServer server) {
		return loadedServer == server;
	}

	/** Disposition de la Terre du serveur courant (ancre comprise). */
	public static EarthLayout layout() {
		return layout;
	}

	/** Carte prête, ou null (calcul en cours, ou serveur arrêté). */
	public static @Nullable ReadyMap map() {
		return map;
	}

	public static Status status() {
		ReadyMap ready = map;
		return new Status(layout, ready != null, running != null, fromCache, computations, lastComputeNanos, lastTotalNanos,
			ready != null ? ready.compressed().length : 0, ready != null ? ready.palette().length : 0, ready != null ? ready.fingerprint() : "");
	}

	// --- Démarrage, arrêt ----------------------------------------------------------------------------------------------

	/**
	 * Démarrage du serveur : état remis à zéro, ancre lue (ou posée sur le point d'apparition), carte lue du cache ou
	 * calculée ({@link #ensure}). Les tests l'appellent pour simuler un redémarrage.
	 */
	public static void load(MinecraftServer minecraftServer) {
		Computation current = running;
		if (current != null) {
			current.cancelled().set(true);
		}
		running = null;
		server = minecraftServer;
		computations = 0;
		lastComputeNanos = -1L;
		lastTotalNanos = -1L;
		fromCache = false;
		map = null;
		EarthMapData data = EarthMapData.get(minecraftServer);
		EarthMapData.Anchor anchor = persistedAnchor(minecraftServer);
		data.setAnchor(anchor.x(), anchor.z());
		layout = EarthLayout.DEFAULT.withAnchor(anchor.x(), anchor.z());
		loadedServer = minecraftServer;
		// Un joueur déjà connecté (redémarrage simulé par un test) reçoit la disposition ancrée.
		broadcast(minecraftServer, new EarthLayoutPayload(layout));
		ensure(minecraftServer);
	}

	/**
	 * Carte à jour pour la disposition courante : lue du cache si l'empreinte correspond et que les octets se décodent,
	 * sinon recalculée (un calcul de même empreinte déjà en cours est gardé).
	 */
	public static void ensure(MinecraftServer minecraftServer) {
		String fingerprint = fingerprint(minecraftServer.overworld(), layout);
		ReadyMap ready = map;
		if (ready != null && ready.fingerprint().equals(fingerprint)) {
			return;
		}
		Computation current = running;
		if (current != null && current.fingerprint().equals(fingerprint)) {
			return;
		}
		EarthMapData.Cached cached = EarthMapData.get(minecraftServer).cached(fingerprint).orElse(null);
		if (cached != null) {
			try {
				EarthMapFormat.validate(cached.palette(), EarthMapFormat.decompress(cached.compressed(), EarthMapFormat.RAW_SIZE));
				install(minecraftServer, new ReadyMap(cached.palette(), cached.compressed(), fingerprint), false);
				fromCache = true;
				SpaceCraft.LOGGER.info("Carte de la Terre lue du cache ({} octets, {} couleurs)", cached.compressed().length, cached.palette().length);
				return;
			} catch (IllegalArgumentException e) {
				SpaceCraft.LOGGER.warn("Carte de la Terre en cache illisible, recalcul : {}", e.getMessage());
			}
		}
		compute(minecraftServer, fingerprint);
	}

	private static void stop(MinecraftServer minecraftServer) {
		Computation current = running;
		if (current != null) {
			current.cancelled().set(true);
		}
		running = null;
		map = null;
		server = null;
		layout = EarthLayout.DEFAULT;
		loadedServer = null;
	}

	/** Ancre par défaut : le point d'apparition du monde (x, z de son bloc, entiers). */
	private static EarthMapData.Anchor spawnAnchor(MinecraftServer minecraftServer) {
		BlockPos spawn = minecraftServer.getRespawnData().pos();
		return new EarthMapData.Anchor(spawn.getX(), spawn.getZ());
	}

	/**
	 * Ancre du monde, seule source de l'ancre pour tout le serveur : celle persistée dans {@link EarthMapData}, sinon le point
	 * d'apparition (même arrondi : x, z entiers de son bloc). Lecture seule (rien n'est écrit) : sert au démarrage ({@link #load})
	 * et, avant lui, à {@link EarthLayouts#current} (entités chargées pendant la préparation des niveaux).
	 */
	static EarthMapData.Anchor persistedAnchor(MinecraftServer minecraftServer) {
		return EarthMapData.get(minecraftServer).anchor().orElseGet(() -> spawnAnchor(minecraftServer));
	}

	// --- Commandes -----------------------------------------------------------------------------------------------------

	/**
	 * Recalcul demandé ({@code /spacecraft earth regenerate}) : le cache est ignoré. Avec {@code recenter}, l'ancre est
	 * ramenée au point d'apparition actuel du monde et la nouvelle disposition est envoyée à tous les joueurs.
	 */
	public static void regenerate(MinecraftServer minecraftServer, boolean recenter) {
		if (recenter) {
			EarthMapData.Anchor anchor = spawnAnchor(minecraftServer);
			EarthMapData.get(minecraftServer).setAnchor(anchor.x(), anchor.z());
			layout = EarthLayout.DEFAULT.withAnchor(anchor.x(), anchor.z());
			broadcast(minecraftServer, new EarthLayoutPayload(layout));
		}
		EarthMapData.get(minecraftServer).invalidate();
		map = null;
		fromCache = false;
		compute(minecraftServer, fingerprint(minecraftServer.overworld(), layout));
	}

	// --- Calcul --------------------------------------------------------------------------------------------------------

	private static void compute(MinecraftServer minecraftServer, String fingerprint) {
		Computation previous = running;
		if (previous != null) {
			previous.cancelled().set(true);
		}
		Computation computation = new Computation(fingerprint, layout, new AtomicBoolean(), System.nanoTime());
		running = computation;
		computations++;
		EarthMapSampler sampler = EarthMapSampler.of(minecraftServer.overworld(), computation.layout());
		AtomicBoolean cancelled = computation.cancelled();
		CompletableFuture<EarthMapSampler.Result> sampled = sampler.computeAsync(Util.backgroundExecutor(), cancelled::get);
		sampled.thenApplyAsync(result -> new Computed(result, EarthMapFormat.compress(result.raw())), Util.backgroundExecutor())
			.whenComplete((computed, error) -> minecraftServer.execute(() -> finish(minecraftServer, computation, computed, error)));
	}

	private record Computed(EarthMapSampler.Result result, byte[] compressed) {
	}

	/** Thread serveur : la carte calculée est installée si le calcul est toujours celui en cours. */
	private static void finish(MinecraftServer minecraftServer, Computation computation, @Nullable Computed computed, @Nullable Throwable error) {
		if (running != computation || server != minecraftServer) {
			return;
		}
		running = null;
		Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
		if (cause instanceof CancellationException || computation.cancelled().get()) {
			return;
		}
		if (cause != null || computed == null) {
			SpaceCraft.LOGGER.error("Calcul de la carte de la Terre impossible", cause);
			return;
		}
		lastComputeNanos = computed.result().nanos();
		lastTotalNanos = System.nanoTime() - computation.start();
		ReadyMap ready = new ReadyMap(computed.result().palette(), computed.compressed(), computation.fingerprint());
		EarthMapData.get(minecraftServer).store(ready.fingerprint(), ready.palette(), ready.compressed());
		install(minecraftServer, ready, true);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT,
			"Carte de la Terre calculée : %d échantillons en %.0f ms (relevé %.0f ms, %d fils), %d octets compressés, %d couleurs",
			EarthMapFormat.RAW_SIZE, lastTotalNanos / 1.0e6, lastComputeNanos / 1.0e6, Util.maxAllowedExecutorThreads(),
			ready.compressed().length, ready.palette().length));
	}

	private static void install(MinecraftServer minecraftServer, ReadyMap ready, boolean send) {
		map = ready;
		if (send) {
			broadcast(minecraftServer, ready.payload());
		}
	}

	// --- Diffusion -----------------------------------------------------------------------------------------------------

	private static void sendTo(ServerPlayer player) {
		if (ServerPlayNetworking.canSend(player, EarthLayoutPayload.TYPE)) {
			ServerPlayNetworking.send(player, new EarthLayoutPayload(layout));
		}
		ReadyMap ready = map;
		if (ready != null && ServerPlayNetworking.canSend(player, EarthMapPayload.TYPE)) {
			ServerPlayNetworking.send(player, ready.payload());
		}
	}

	private static void broadcast(MinecraftServer minecraftServer, CustomPacketPayload payload) {
		for (ServerPlayer player : PlayerLookup.all(minecraftServer)) {
			if (ServerPlayNetworking.canSend(player, payload.type())) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	// --- Empreinte -----------------------------------------------------------------------------------------------------

	/**
	 * Empreinte du calcul : versions du format et des catégories, graine, classes du générateur et de la source de biomes,
	 * biomes possibles (identifiants triés, hachés), disposition (ancre comprise), résolutions et hauteur d'échantillonnage.
	 * Ne voit pas un changement de tags ou de paramètres de bruit à classes égales : {@code /spacecraft earth regenerate}.
	 */
	public static String fingerprint(ServerLevel overworld, EarthLayout layout) {
		BiomeSource source = overworld.getChunkSource().getGenerator().getBiomeSource();
		String biomes = source.possibleBiomes().stream().map(EarthMapService::biomeId).sorted(Comparator.naturalOrder())
			.collect(Collectors.joining(","));
		return String.format(Locale.ROOT, "v%d/c%d;seed=%d;gen=%s;src=%s;biomes=%08x;c=%s,%s,%s;h=%s;k=%s;anchor=%s,%s;res=%d/%d;qy=%d",
			EarthMapFormat.VERSION, EarthBiomeCategory.VERSION, overworld.getSeed(), overworld.getChunkSource().getGenerator().getClass().getName(),
			source.getClass().getName(), biomes.hashCode(), layout.centerX(), layout.centerY(), layout.centerZ(), layout.halfSize(), layout.scale(),
			layout.anchorX(), layout.anchorZ(), EarthMapFormat.TOP_RESOLUTION, EarthMapFormat.SIDE_RESOLUTION, EarthMapSampler.samplingQuartY(overworld));
	}

	private static String biomeId(Holder<Biome> biome) {
		return biome.unwrapKey().map(key -> key.identifier().toString()).orElse("?");
	}
}
