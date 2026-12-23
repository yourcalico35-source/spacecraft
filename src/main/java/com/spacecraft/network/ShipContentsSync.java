package com.spacecraft.network;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.network.payload.ShipContentsPayload;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Contenu complet des vaisseaux envoyé aux joueurs qui commencent à les suivre (audit de sécurité du 2026-12-05, 5.C1 et 1.B3).
 * Vanilla réévalue le suivi à chaque paquet de mouvement : un client modifié qui oscille à la limite du suivi de K vaisseaux
 * provoquait K encodages et K envois complets par paquet.
 * <ul>
 *   <li><b>Encodage partagé</b> : les octets du contenu sont gardés par stockage et par version
 *       ({@link ShipBlockStorage#contentVersion}) ; tous les joueurs et tous les renvois d'une même version les partagent. Un
 *       encodage inutilisé depuis {@link #CACHE_IDLE_TICKS} ticks est oublié.</li>
 *   <li><b>Envois limités, en multijoueur seulement</b> ({@link GridAgent#ownerRequired}), par joueur ({@link FullSendLimiter}) :
 *       premier envoi tout de suite ; renvoi d'un vaisseau reçu il y a moins de {@link #RECENT_TICKS} ticks limité par couple
 *       (joueur, vaisseau) et par un seau d'octets du joueur, dont un envoi ne prend pas plus de {@link #MAX_SEND_CHARGE} octets. Un
 *       renvoi refusé est mis en attente et part dès que la limite le permet, tant que le joueur suit le vaisseau
 *       ({@code STOP_TRACKING} l'annule) ; la file est servie du plus proche au plus loin. Pose, postes, gravité, roues et
 *       propulseurs muets partent toujours au début du suivi.</li>
 *   <li><b>Priorité</b> : le vaisseau où le joueur est assis, pilote ou attaché, dès le début du suivi, et les autres membres de son
 *       groupe amarré une fois suivis (servis depuis la file en fin de tick serveur, dans le même tick) ({@link #aboard}, relevé une
 *       fois par joueur et par tick) passent le seau d'octets ({@link FullSendLimiter.Decision#PRIORITY}, jusqu'à une dette
 *       bornée) : des vaisseaux tiers qui vident son seau ne retardent pas le sien. Le jeton du couple reste exigé (contre-revue du
 *       lot D, BL1) : un client qui fait osciller le suivi d'un membre de son groupe n'obtient que {@link #PAIR_BURST} renvois
 *       immédiats, puis un par seconde.</li>
 *   <li><b>Solo</b> : aucune limite, rien de compté ; seul l'encodage partagé reste (invisible pour le joueur).</li>
 * </ul>
 * Un joueur honnête qui s'approche d'un vaisseau le reçoit aussi vite qu'avant, dans le même tick. Thread du serveur.
 */
public final class ShipContentsSync {
	/** Un vaisseau reçu il y a moins longtemps (ticks) est un renvoi ; au-delà, un premier envoi. */
	public static final long RECENT_TICKS = 1_200L;
	/** Renvois immédiats d'un même vaisseau au même joueur, puis un de plus tous les {@link #PAIR_REFILL_TICKS} ticks. */
	public static final int PAIR_BURST = 3;
	public static final long PAIR_REFILL_TICKS = 20L;
	/**
	 * Seau d'octets des renvois d'un joueur : 8 Mio, regagnés à 32 Kio par tick (640 Kio/s) ; un envoi y prend 1 Mio au plus. Réglages
	 * lus à la création de l'état d'un joueur (modifiables par les tests).
	 */
	public static long byteCapacity = 8L << 20;
	public static long byteRefillPerTick = 32L << 10;
	public static final long MAX_SEND_CHARGE = 1L << 20;
	/** Encodage oublié s'il n'a servi à aucun envoi depuis ce délai (ticks). */
	public static final long CACHE_IDLE_TICKS = 600L;
	private static final int PRUNE_INTERVAL = 200;

	/** Octets du contenu d'une version d'un stockage. */
	private static final class Encoded {
		final long version;
		final byte[] bytes;
		final boolean oversize;
		long lastUse;

		Encoded(long version, byte[] bytes, boolean oversize) {
			this.version = version;
			this.bytes = bytes;
			this.oversize = oversize;
		}
	}

	/** État d'un joueur : limite de ses envois, vaisseaux suivis dont le contenu attend, vaisseaux où il est à bord (ce tick). */
	private static final class Viewer {
		final FullSendLimiter limiter = new FullSendLimiter(RECENT_TICKS, PAIR_BURST, PAIR_REFILL_TICKS, byteCapacity, byteRefillPerTick,
			MAX_SEND_CHARGE);
		final Map<UUID, ShipEntity> pending = new LinkedHashMap<>();
		/**
		 * {@link #aboardShips} relevé au tick {@link #aboardTick}, avec la monture et l'attache du joueur d'alors : un seul parcours du
		 * groupe par joueur et par tick, refait dans le tick s'il s'assoit, descend, s'attache ou se détache.
		 */
		Set<UUID> aboardShips = Set.of();
		/** Vaisseau qui porte le joueur (poste ou attache) dans {@link #aboardShips}, ou null. */
		@Nullable UUID aboardCarrier;
		/** Drone que le joueur commande à distance, dans {@link #aboardShips} avec son groupe (revue du lot 3, I-B), ou null. */
		@Nullable UUID aboardDrone;
		long aboardTick = Long.MIN_VALUE;
		@Nullable Entity aboardVehicle;
		@Nullable ShipAttachment aboardAttachment;
		@Nullable ShipEntity aboardDroneEntity;
	}

	/** Clés faibles : un stockage qui n'est plus tenu par aucun vaisseau libère son encodage (identité, pas d'equals). */
	private static final Map<ShipBlockStorage, Encoded> ENCODED = new WeakHashMap<>();
	private static final Map<UUID, Viewer> VIEWERS = new HashMap<>();
	/** Vaisseaux dont le contenu trop gros pour le réseau a déjà été journalisé (une fois par vaisseau, jusqu'à l'arrêt). */
	private static final Set<UUID> OVERSIZE_REPORTED = new HashSet<>();
	private static final byte[] NOTHING = new byte[0];
	/** Compteurs depuis le démarrage (tests, mesures) : encodages faits, contenus complets envoyés, relevés « à bord ». */
	private static long encodings;
	private static long contentSends;
	private static long aboardScans;
	private static long prioritySends;

	private ShipContentsSync() {
	}

	/** Écouteurs ; à appeler une fois à l'initialisation du mod. */
	public static void initialize() {
		// Appelé après l'envoi du paquet de création de l'entité : le client a donc déjà (ou aura) l'entité.
		EntityTrackingEvents.START_TRACKING.register((entity, player) -> {
			if (entity instanceof ShipEntity ship) {
				onStartTracking(ship, player);
			}
		});
		EntityTrackingEvents.STOP_TRACKING.register((entity, player) -> {
			if (entity instanceof ShipEntity ship) {
				onStopTracking(ship, player);
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(ShipContentsSync::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> VIEWERS.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			VIEWERS.clear();
			ENCODED.clear();
			OVERSIZE_REPORTED.clear();
		});
	}

	/**
	 * Le joueur commence à suivre le vaisseau : contenu complet (en multijoueur, si la limite le permet ou s'il est à bord ; sinon en
	 * attente), puis état de suivi.
	 */
	public static void onStartTracking(ShipEntity ship, ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		long now = server.getTickCount();
		if (!GridAgent.ownerRequired(server)) {
			// Solo (audit, revue B1) : tout de suite, sans rien compter.
			sendContents(ship, player, null, null, now);
			ShipSync.sendTrackingState(ship, player);
			return;
		}
		Viewer viewer = VIEWERS.computeIfAbsent(player.getUUID(), id -> new Viewer());
		viewer.pending.remove(ship.getUUID());
		FullSendLimiter.Decision decision = decide(viewer, ship, player, now, false);
		if (decision == FullSendLimiter.Decision.DEFER) {
			viewer.pending.put(ship.getUUID(), ship);
		} else {
			sendContents(ship, player, viewer, decision, now);
		}
		ShipSync.sendTrackingState(ship, player);
	}

	/**
	 * Décision du limiteur ; seau vide, priorité (seulement si un jeton reste, relevé « à bord » une fois par tick) pour le vaisseau qui
	 * porte le joueur, et pour les autres membres de son groupe s'ils sont déjà suivis ({@code tracked} : servis depuis la file). Un
	 * membre qui entre dans le suivi attend la fin du tick : des bascules dans le tick ne lui donnent rien.
	 */
	private static FullSendLimiter.Decision decide(Viewer viewer, ShipEntity ship, ServerPlayer player, long now, boolean tracked) {
		return viewer.limiter.decide(ship.getUUID(), now, () -> {
			refreshAboard(viewer, player, now);
			return tracked ? viewer.aboardShips.contains(ship.getUUID())
				: ship.getUUID().equals(viewer.aboardCarrier) || ship.getUUID().equals(viewer.aboardDrone);
		});
	}

	/**
	 * Vaisseaux où le joueur est à bord ce tick ({@link #aboard}), et drone qu'il commande à distance avec son groupe amarré (revue du
	 * lot 3, I-B : le pilote distant est servi en priorité, comme à bord), relevés une fois par joueur et par tick (et de nouveau si sa
	 * monture, son attache ou son drone change dans le tick).
	 */
	private static void refreshAboard(Viewer viewer, ServerPlayer player, long now) {
		Entity vehicle = player.getVehicle();
		ShipAttachment attachment = ShipAttachable.of(player);
		ShipEntity drone = RemoteSessions.droneOf(player);
		if (viewer.aboardTick != now || viewer.aboardVehicle != vehicle || viewer.aboardAttachment != attachment || viewer.aboardDroneEntity != drone) {
			ShipEntity carrier = carrier(player);
			Set<UUID> ships = aboardShips(carrier);
			if (drone != null && drone != carrier) {
				Set<UUID> withDrone = new HashSet<>(ships);
				withDrone.addAll(aboardShips(drone));
				ships = withDrone;
			}
			viewer.aboardShips = ships;
			viewer.aboardCarrier = carrier == null ? null : carrier.getUUID();
			viewer.aboardDrone = drone == null ? null : drone.getUUID();
			viewer.aboardTick = now;
			viewer.aboardVehicle = vehicle;
			viewer.aboardAttachment = attachment;
			viewer.aboardDroneEntity = drone;
		}
	}

	/**
	 * Le joueur est-il à bord de ce vaisseau : assis (pilote compris) ou attaché sur lui, ou sur un vaisseau de son groupe amarré ?
	 * Sans cache (tests) ; la synchronisation passe par le relevé du tick.
	 */
	public static boolean aboard(ServerPlayer player, ShipEntity ship) {
		return aboardShips(carrier(player)).contains(ship.getUUID());
	}

	/** UUID du vaisseau qui porte le joueur (poste ou attache) et des membres de son groupe amarré ; vide s'il n'est à bord de rien. */
	private static Set<UUID> aboardShips(@Nullable ShipEntity carrier) {
		aboardScans++;
		if (carrier == null) {
			return Set.of();
		}
		ShipCluster cluster = carrier.dock().cluster();
		if (cluster == null) {
			return Set.of(carrier.getUUID());
		}
		Set<UUID> ships = new HashSet<>();
		ships.add(carrier.getUUID());
		for (ShipEntity member : cluster.members()) {
			ships.add(member.getUUID());
		}
		return ships;
	}

	/** Vaisseau où le joueur est assis, ou auquel il est attaché, dans son niveau ; null sinon. */
	private static @Nullable ShipEntity carrier(ServerPlayer player) {
		if (player.getVehicle() instanceof ShipEntity ship && ship.seats().seatOf(player.getId()) != null) {
			return ship;
		}
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment == null || !(player.level() instanceof ServerLevel level)) {
			return null;
		}
		// Identifiant d'entité, ou UUID : un vaisseau recréé par un passage garde son UUID, pas son identifiant.
		if (level.getEntity(attachment.shipId) instanceof ShipEntity ship && ship.getUUID().equals(attachment.shipUuid)) {
			return ship;
		}
		return level.getEntity(attachment.shipUuid) instanceof ShipEntity ship ? ship : null;
	}

	/** Le joueur cesse de suivre le vaisseau : un contenu en attente n'a plus lieu d'être. */
	public static void onStopTracking(ShipEntity ship, ServerPlayer player) {
		Viewer viewer = VIEWERS.get(player.getUUID());
		if (viewer != null) {
			viewer.pending.remove(ship.getUUID());
		}
	}

	/**
	 * Contenus en attente envoyés dès que la limite le permet, du plus proche du joueur au plus loin (vaisseau où il est à bord : sans
	 * attendre le seau, avec un jeton) ; ménage périodique.
	 */
	private static void tick(MinecraftServer server) {
		long now = server.getTickCount();
		boolean limited = GridAgent.ownerRequired(server);
		for (Map.Entry<UUID, Viewer> entry : VIEWERS.entrySet()) {
			Viewer viewer = entry.getValue();
			if (viewer.pending.isEmpty()) {
				continue;
			}
			ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
			if (player == null) {
				viewer.pending.clear();
				continue;
			}
			List<ShipEntity> queue = new ArrayList<>(viewer.pending.values());
			queue.removeIf(ship -> ship.isRemoved() || ship.level() != player.level());
			// Du plus proche du corps ou de l'œil de sa vue déportée (revue du lot 3, I-B) au plus loin.
			Vec3 body = player.position();
			Vec3 eye = RemoteView.viewEyeOrNull(player);
			queue.sort(Comparator.comparingDouble(ship -> RemoteView.nearestDistanceSqr(ship.position(), body, eye)));
			viewer.pending.clear();
			for (ShipEntity ship : queue) {
				FullSendLimiter.Decision decision = limited ? decide(viewer, ship, player, now, true) : FullSendLimiter.Decision.PRIORITY;
				if (decision == FullSendLimiter.Decision.DEFER) {
					viewer.pending.put(ship.getUUID(), ship);
				} else {
					sendContents(ship, player, limited ? viewer : null, decision, now);
				}
			}
		}
		if (now % PRUNE_INTERVAL == 0) {
			for (Viewer viewer : VIEWERS.values()) {
				viewer.limiter.prune(now, viewer.pending::containsKey);
			}
			ENCODED.values().removeIf(encoded -> now - encoded.lastUse >= CACHE_IDLE_TICKS || now < encoded.lastUse);
		}
	}

	/** Envoie le contenu ; {@code viewer} nul (solo) : rien n'est compté. */
	private static void sendContents(ShipEntity ship, ServerPlayer player, @Nullable Viewer viewer, FullSendLimiter.@Nullable Decision decision,
		long now) {
		Encoded encoded = encoded(ship.getStorage(), ship, now);
		int size = encoded.oversize ? 0 : encoded.bytes.length;
		if (!encoded.oversize) {
			// Trop gros : envoyer quand même ferait déconnecter le joueur (payload refusé à l'encodage) ; signalé une fois par vaisseau.
			ServerPlayNetworking.send(player, new ShipContentsPayload(ship.getId(), encoded.bytes, ship.getSeedOrigin()));
			contentSends++;
		}
		if (viewer != null && decision != null) {
			viewer.limiter.sent(ship.getUUID(), now, size, decision);
			if (decision == FullSendLimiter.Decision.PRIORITY) {
				prioritySends++;
			}
		}
	}

	/**
	 * Octets du contenu de la version courante du stockage, encodés au plus une fois par version. Taille calculée d'abord, sans
	 * encoder ({@link ShipContentsPayload#encodedSize(ShipBlockStorage)}) : un contenu au-delà de la limite réseau n'est jamais encodé
	 * (le serveur ne refait pas des centaines de Mio à chaque version), et il est journalisé une fois par vaisseau.
	 */
	private static Encoded encoded(ShipBlockStorage storage, ShipEntity ship, long now) {
		long version = storage.contentVersion();
		Encoded encoded = ENCODED.get(storage);
		if (encoded == null || encoded.version != version) {
			long size = ShipContentsPayload.encodedSize(storage);
			boolean oversize = size > ShipContentsPayload.MAX_SIZE;
			byte[] bytes = NOTHING;
			if (oversize) {
				if (OVERSIZE_REPORTED.add(ship.getUUID())) {
					SpaceCraft.LOGGER.error("Vaisseau {} ({}) : contenu de {} octets au-delà de la limite réseau ({} octets), non envoyé (signalé "
						+ "une fois)", ship.getId(), ship.getUUID(), size, ShipContentsPayload.MAX_SIZE);
				}
			} else {
				bytes = ShipContentsPayload.encodeBlocks(storage);
				encodings++;
			}
			encoded = new Encoded(version, bytes, oversize);
			ENCODED.put(storage, encoded);
		}
		encoded.lastUse = now;
		return encoded;
	}

	/** Encodages faits depuis le démarrage (tests, mesures). */
	public static long encodings() {
		return encodings;
	}

	/** Contenus complets envoyés depuis le démarrage (tests, mesures). */
	public static long contentSends() {
		return contentSends;
	}

	/** Contenus envoyés grâce à la priorité « à bord » (seau vide), depuis le démarrage (tests). */
	public static long prioritySends() {
		return prioritySends;
	}

	/** Relevés des vaisseaux où un joueur est à bord, depuis le démarrage (tests : un par joueur et par tick au plus). */
	public static long aboardScans() {
		return aboardScans;
	}

	/** Vaisseaux dont le contenu attend pour ce joueur (tests). */
	public static int pendingCount(ServerPlayer player) {
		Viewer viewer = VIEWERS.get(player.getUUID());
		return viewer == null ? 0 : viewer.pending.size();
	}
}
