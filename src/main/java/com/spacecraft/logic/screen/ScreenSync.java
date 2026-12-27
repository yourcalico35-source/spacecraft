package com.spacecraft.logic.screen;

import com.spacecraft.network.ByteBucket;
import com.spacecraft.network.payload.ScreenPagesPayload;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.script.ScreenPage;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Envoi des pages d'écran aux joueurs (SCREENS_DESIGN §4), dans le monde comme à bord, sur le modèle de {@code ProjectionSync}.
 *
 * <ul>
 *   <li>Une passe toutes les {@value #INTERVAL} ticks : un écran réécrit à chaque tick part deux fois par seconde, dans son dernier
 *       état. Un écran inchangé n'envoie rien.</li>
 *   <li>Un joueur reçoit les écrans à moins de {@value #SEND_RANGE} blocs de lui ou de l'œil de sa vue déportée, et les oublie au-delà
 *       de {@value #KEEP_RANGE}. Les autres joueurs ne reçoivent rien, même s'ils suivent le vaisseau.</li>
 *   <li>Seau d'octets par joueur : ce qui n'y tient pas attend la passe suivante. D'abord les écrans qu'il n'a jamais reçus, puis
 *       l'envoi le plus ancien, puis le plus proche : aucun écran n'est oublié.</li>
 * </ul>
 * Rien n'est parcouru entre deux passes, ni quand aucun écran n'a de page. Fil du serveur.
 */
public final class ScreenSync {
	/** Ticks entre deux passes. */
	public static final int INTERVAL = 10;
	/** Distance d'envoi (blocs). */
	public static final int SEND_RANGE = 48;
	/** Distance d'oubli (blocs) : plus grande, pour ne pas renvoyer la page à qui marche sur la limite. */
	public static final int KEEP_RANGE = 64;
	/** Seau d'octets d'un joueur, et ce qu'il regagne par tick. */
	public static final int BUCKET_BYTES = 64 * 1024;
	public static final int BYTES_PER_TICK = 1024;

	/** Ce que le client d'un joueur a d'un écran. */
	private static final class Shown {
		final TextScreenBlockEntity screen;
		final int shipId;
		final BlockPos pos;
		long sentAt;

		Shown(TextScreenBlockEntity screen, int shipId, BlockPos pos) {
			this.screen = screen;
			this.shipId = shipId;
			this.pos = pos;
		}
	}

	/** État d'un joueur, par rang d'écran ({@link ScreenIndex}). */
	private static final class Viewer {
		@Nullable ServerLevel level;
		/** Numéro du contenu reçu, 0 pour un écran inconnu : tout ce qu'une passe lit d'un écran inchangé. */
		int[] versions = new int[0];
		@Nullable Shown[] shown = new Shown[0];
		int count;
		final ByteBucket bytes = new ByteBucket(BUCKET_BYTES, BYTES_PER_TICK);

		void forgetAll() {
			Arrays.fill(versions, 0);
			Arrays.fill(shown, null);
			count = 0;
		}

		void reserve(int slots) {
			if (versions.length < slots) {
				int size = Math.max(slots, 2 * versions.length);
				versions = Arrays.copyOf(versions, size);
				shown = Arrays.copyOf(shown, size);
			}
		}
	}

	/** Écran à envoyer à un joueur ; {@code sentAt} : dernier envoi, −1 s'il ne l'a jamais reçu. */
	private record Pending(TextScreenBlockEntity screen, long sentAt, double distanceSqr) {
		static final Comparator<Pending> ORDER = Comparator.comparingLong(Pending::sentAt).thenComparingDouble(Pending::distanceSqr);
	}

	/**
	 * Écrans d'un niveau, leur place dans le monde et le numéro de leur contenu, relevés une fois par passe, par rang. Un rang libre ou
	 * un écran sans place est à une distance NaN, qui n'est dans aucune portée.
	 */
	private static final class Scene {
		final List<@Nullable TextScreenBlockEntity> screens;
		final int size;
		final int[] versions;
		final double[] x;
		final double[] y;
		final double[] z;

		Scene(List<@Nullable TextScreenBlockEntity> indexed) {
			screens = indexed;
			size = indexed.size();
			versions = new int[size];
			x = new double[size];
			y = new double[size];
			z = new double[size];
			for (int slot = 0; slot < size; slot++) {
				TextScreenBlockEntity screen = indexed.get(slot);
				Vec3 center = screen == null ? null : center(screen);
				if (center == null) {
					x[slot] = Double.NaN;
					continue;
				}
				versions[slot] = screen.version();
				x[slot] = center.x;
				y[slot] = center.y;
				z[slot] = center.z;
			}
		}

		/** Milieu de la case principale dans le monde, ou null si son vaisseau n'est plus là. */
		private static @Nullable Vec3 center(TextScreenBlockEntity screen) {
			Vec3 center = Vec3.atCenterOf(screen.gridPos());
			if (!screen.isHosted()) {
				return center;
			}
			ShipEntity ship = screen.ship();
			return ship == null || ship.isRemoved() ? null : ship.getTransform().toWorld(center);
		}

		/** Carré de la distance de l'écran à l'œil du joueur ou à celui de sa vue déportée, le plus proche des deux. */
		double distanceSqr(int slot, Vec3 eye, @Nullable Vec3 view) {
			double distance = eye.distanceToSqr(x[slot], y[slot], z[slot]);
			return view == null ? distance : Math.min(distance, view.distanceToSqr(x[slot], y[slot], z[slot]));
		}
	}

	private static final Map<UUID, Viewer> VIEWERS = new HashMap<>();
	/** Écrans à envoyer au joueur en cours, réutilisée d'un joueur à l'autre. */
	private static final List<Pending> PENDING = new ArrayList<>();
	/** Entrées et octets envoyés, envois remis faute d'octets, depuis le démarrage (tests, mesures). */
	private static long entriesSent;
	private static long bytesSent;
	private static long deferred;

	private ScreenSync() {
	}

	public static void initialize() {
		ServerTickEvents.END_SERVER_TICK.register(server -> tick(server.getTickCount(), () -> receivers(server)));
		// Un changement de niveau (téléportation ou réapparition ailleurs) vide la table du client, même s'il revient avant la passe
		// suivante. Une réapparition dans la même dimension n'émet rien : le client garde son niveau, donc sa table.
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> forgetAll(player));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> VIEWERS.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> VIEWERS.clear());
	}

	/** Le client du joueur n'a plus une seule page. Son seau d'octets reste dans l'état où il est. */
	private static void forgetAll(ServerPlayer player) {
		Viewer viewer = VIEWERS.get(player.getUUID());
		if (viewer != null) {
			viewer.forgetAll();
		}
	}

	/**
	 * Tick {@code now} du serveur : une passe toutes les {@value #INTERVAL} ticks, rien entre deux (public pour les tests, dont les joueurs
	 * ne déclarent pas les paquets du mod). {@code players} : joueurs à servir, demandés seulement s'il y a une passe.
	 */
	public static void tick(long now, Supplier<List<ServerPlayer>> players) {
		if (now % INTERVAL == 0 && !(VIEWERS.isEmpty() && ScreenIndex.isEmpty())) {
			sync(players.get(), now);
		}
	}

	private static List<ServerPlayer> receivers(MinecraftServer server) {
		List<ServerPlayer> players = new ArrayList<>();
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (ServerPlayNetworking.canSend(player, ScreenPagesPayload.TYPE)) {
				players.add(player);
			}
		}
		return players;
	}

	/** Une passe pour ces joueurs, au tick {@code now} du serveur (public pour les tests et les mesures). */
	public static void sync(List<ServerPlayer> players, long now) {
		Map<ServerLevel, Scene> scenes = new IdentityHashMap<>();
		for (ServerPlayer player : players) {
			ServerLevel level = player.level();
			Scene scene = scenes.computeIfAbsent(level, key -> new Scene(ScreenIndex.screens(key)));
			Viewer viewer = VIEWERS.get(player.getUUID());
			if (viewer == null) {
				if (scene.size == 0) {
					continue;
				}
				viewer = new Viewer();
				VIEWERS.put(player.getUUID(), viewer);
			}
			if (viewer.level != level) {
				// Autre dimension : le client a tout oublié avec son niveau.
				viewer.level = level;
				viewer.forgetAll();
			}
			if (scene.size > 0 || viewer.count > 0) {
				sync(player, viewer, scene, now);
			}
		}
	}

	private static void sync(ServerPlayer player, Viewer viewer, Scene scene, long now) {
		Vec3 eye = player.getEyePosition();
		Vec3 view = RemoteView.viewEyeOrNull(player);
		List<ScreenPagesPayload.Entry> entries = new ArrayList<>();
		PENDING.clear();
		viewer.reserve(scene.size);
		int[] versions = viewer.versions;
		for (int slot = 0; slot < scene.size; slot++) {
			int version = versions[slot];
			double distance = scene.distanceSqr(slot, eye, view);
			if (version != 0) {
				if (distance <= KEEP_RANGE * KEEP_RANGE) {
					if (version == scene.versions[slot]) {
						continue;
					}
					Shown shown = viewer.shown[slot];
					if (shown.screen == scene.screens.get(slot)) {
						PENDING.add(new Pending(shown.screen, shown.sentAt, distance));
						continue;
					}
				}
				forget(viewer, entries, slot);
			}
			if (distance <= SEND_RANGE * SEND_RANGE) {
				PENDING.add(new Pending(scene.screens.get(slot), -1L, distance));
			}
		}
		// Rangs d'une autre passe, quand le niveau n'a plus un seul écran.
		for (int slot = scene.size; slot < versions.length && viewer.count > 0; slot++) {
			if (versions[slot] != 0) {
				forget(viewer, entries, slot);
			}
		}
		if (PENDING.size() > 1) {
			PENDING.sort(Pending.ORDER);
		}
		for (int i = 0; i < PENDING.size(); i++) {
			if (!viewer.bytes.canSend(now)) {
				deferred += PENDING.size() - i;
				break;
			}
			send(viewer, entries, PENDING.get(i).screen(), now);
		}
		PENDING.clear();
		for (int from = 0; from < entries.size(); from += ScreenPagesPayload.MAX_ENTRIES) {
			ServerPlayNetworking.send(player, new ScreenPagesPayload(entries.subList(from,
				Math.min(entries.size(), from + ScreenPagesPayload.MAX_ENTRIES))));
		}
	}

	/**
	 * Écran hors de portée, retiré, ou dont le rang a été repris par un autre. Les retraits partent avant les pages : l'écran d'un vaisseau
	 * scindé ou fusionné revient sous la même clé avec une autre block entity.
	 */
	private static void forget(Viewer viewer, List<ScreenPagesPayload.Entry> entries, int slot) {
		Shown shown = viewer.shown[slot];
		viewer.shown[slot] = null;
		viewer.versions[slot] = 0;
		viewer.count--;
		add(viewer, entries, ScreenPagesPayload.Entry.removal(shown.shipId, shown.pos));
	}

	private static void send(Viewer viewer, List<ScreenPagesPayload.Entry> entries, TextScreenBlockEntity screen, long now) {
		ScreenPage page = screen.page();
		if (page == null) {
			return;
		}
		Shown shown = viewer.shown[screen.slot];
		if (shown == null) {
			ShipEntity ship = screen.ship();
			shown = new Shown(screen, ship == null ? ScreenPagesPayload.WORLD : ship.getId(), screen.gridPos());
			viewer.shown[screen.slot] = shown;
			viewer.count++;
		}
		viewer.versions[screen.slot] = screen.version();
		shown.sentAt = now;
		add(viewer, entries, new ScreenPagesPayload.Entry(shown.shipId, shown.pos, page, screen.notice()));
	}

	private static void add(Viewer viewer, List<ScreenPagesPayload.Entry> entries, ScreenPagesPayload.Entry entry) {
		int bytes = entry.bytes();
		viewer.bytes.consume(bytes);
		entries.add(entry);
		entriesSent++;
		bytesSent += bytes;
	}

	/** Écrans que le client du joueur a en ce moment (tests). */
	public static int shownCount(ServerPlayer player) {
		Viewer viewer = VIEWERS.get(player.getUUID());
		return viewer == null ? 0 : viewer.count;
	}

	/** Entrées envoyées depuis le démarrage, retraits compris (tests, mesures). */
	public static long entriesSent() {
		return entriesSent;
	}

	/** Octets de pages envoyés depuis le démarrage (tests, mesures). */
	public static long bytesSent() {
		return bytesSent;
	}

	/** Envois remis à une passe suivante faute d'octets dans le seau d'un joueur (tests, mesures). */
	public static long deferred() {
		return deferred;
	}
}
