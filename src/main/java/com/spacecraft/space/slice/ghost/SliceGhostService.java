package com.spacecraft.space.slice.ghost;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.payload.GhostPlayerLookPayload;
import com.spacecraft.network.payload.GhostPlayerPayload;
import com.spacecraft.network.payload.GhostRemovePayload;
import com.spacecraft.network.payload.GhostShipContentsPayload;
import com.spacecraft.network.payload.GhostShipDeltaPayload;
import com.spacecraft.network.payload.GhostShipPosePayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.look.SuitStatus;
import com.spacecraft.survival.orientation.BodyOrientationState;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Fantômes de la tranche voisine, côté serveur (P6C_DESIGN §J, étape 12) : à chaque joueur proche d'une frontière de tranche,
 * des mandataires (vue seulement) des vaisseaux et des joueurs de l'autre côté, proches de la même frontière et à portée de
 * suivi vanilla. Thread serveur, en fin de tick serveur, dans une phase après la phase par défaut ({@link #PHASE}) : les passages
 * de tranche (file des transitions, vidée en phase par défaut) sont donc déjà faits quand le service passe.
 *
 * <ul>
 *   <li><b>Sélection</b> ({@link GhostSelection}) tous les {@value GhostSettings#SELECTION_INTERVAL_TICKS} ticks, et tout de suite
 *       après un changement de niveau d'un vaisseau ou d'un joueur dont l'origine ou la destination est une tranche
 *       ({@code ServerEntityLevelChangeEvents}) : un vaisseau qui passe la frontière apparaît en fantôme chez l'observateur
 *       resté de l'autre côté dans le tick même où son entité lui est retirée. Au plus {@value GhostSettings#MAX_SHIPS}
 *       vaisseaux et {@value GhostSettings#MAX_PLAYERS} joueurs, les plus proches d'abord. L'observateur est mesuré depuis son
 *       point de vue ({@code RemoteView#listenerPosition}) : l'œil de sa vue déportée pendant une commande à distance, sinon son
 *       corps. Un seul point, pas le plus proche des deux : la frontière vue et la voisine en dépendent, et les alentours du
 *       corps ne sont plus montrés par le client pendant la vue.</li>
 *   <li><b>Vaisseau</b> : contenu à l'apparition ({@link GhostShipContentsPayload}, encodé une fois par contenu et partagé),
 *       puis blocs modifiés tirés du journal du stockage ({@link GhostShipDeltaPayload}) ou contenu renvoyé (stockage remplacé,
 *       journal dépassé), et pose ({@link GhostShipPosePayload}, partagée par tous les observateurs) à chaque tick s'il a bougé,
 *       sinon une fois par seconde.</li>
 *   <li><b>Joueur</b> ({@link GhostPlayerPayload}, partagé) : pose, regard, posture, repère du vaisseau porteur, orientation
 *       libre ; équipement seulement quand il change pour cet observateur ; tenue de même, dans son propre paquet
 *       ({@link GhostPlayerLookPayload}).</li>
 *   <li><b>Retrait</b> ({@link GhostRemovePayload}) : sortie de la bande ou de portée, invisibilité, déconnexion, entité retirée,
 *       observateur parti ou éloigné de la frontière ({@code GONE}) ; sujet désormais dans le niveau de l'observateur, par le
 *       passage de l'un ou de l'autre ({@code ENTERED} : le client garde le fantôme jusqu'à la vraie entité).</li>
 *   <li><b>Débit</b> : seau à jetons par observateur ({@link GhostSettings#BYTES_PER_SECOND}) ; un contenu ou un lot de blocs qui
 *       ne tient pas attend ; poses et joueurs passent toujours (et sont décomptés).</li>
 *   <li><b>Positions</b> : dans le repère de la tranche source (le client convertit) : un même payload sert à tous, et le client
 *       garde ses fantômes justes quand il change lui-même de tranche.</li>
 * </ul>
 * Seuls les clients qui annoncent ces payloads sont servis (un client sans le mod ne reçoit rien) ; en GameTest,
 * {@link TestHooks#ghostAllObservers()} sert aussi les joueurs fictifs (comptés, rien d'envoyé). Aucune donnée ne vient du
 * client : rien à valider en entrée.
 */
public final class SliceGhostService {
	/** Phase de fin de tick serveur, après la phase par défaut (transitions orbitales et de tranche). */
	public static final Identifier PHASE = SpaceCraft.id("slice_ghosts");
	/** Ticks de la fenêtre glissante du débit mesuré (une seconde). */
	private static final int RATE_WINDOW_TICKS = 20;
	/** Retraits gardés par observateur pour les tests. */
	private static final int MAX_REMOVALS_KEPT = 64;

	private static final Map<UUID, Observer> OBSERVERS = new LinkedHashMap<>();
	/** Contenus encodés par vaisseau, réutilisés tant que le stockage, sa version et la tranche n'ont pas changé. */
	private static final Map<UUID, CachedContents> CONTENTS = new HashMap<>();
	private static boolean forceSelection;
	private static long ticks;

	// --- Mesures (tests, commande) ---
	private static long lastTickNanos;
	private static long maxTickNanos;
	private static long totalTickNanos;
	private static long measuredTicks;
	private static long encodedContents;

	private SliceGhostService() {
	}

	/** Dernier retrait envoyé à un observateur (tests). */
	public record Removal(UUID id, byte kind, byte reason, long tick) {
	}

	/** Fantôme montré à un observateur (tests, commande) : dernière position envoyée, dans le repère de sa tranche source. */
	public record Shown(UUID id, byte kind, int sourceSlice, double x, double y, double z) {
		/**
		 * Y dans le repère de la tranche voisine {@code observerSlice} (celui que dessine le client) : conversion vers la voisine,
		 * boucle verticale comprise ({@link SpaceSlices.Range#toNeighbourY}) ; sans tranches présentes, par le Y global continu.
		 */
		public double observerY(int observerSlice) {
			SpaceSlices.Range range = SpaceSliceLevels.range();
			return range == null ? SpaceSlices.convertY(sourceSlice, observerSlice, y) : range.toNeighbourY(sourceSlice, observerSlice, y);
		}
	}

	/**
	 * Compteurs d'un observateur depuis son arrivée dans la pile : octets envoyés (comptés aussi pour un joueur fictif), débit sur
	 * la dernière seconde et son maximum, payloads par genre, contenus différés faute de jetons, vaisseaux trop grands.
	 */
	public record Stats(long bytes, int rateBytesPerSecond, int maxRateBytesPerSecond, int contents, int deltas, int poses, int players, int removes,
		int deferred, int oversized, long ticks) {
	}

	/**
	 * Contenu encodé d'un vaisseau ({@code payload}), ou verdict « trop grand » ({@code payload} nul), avec l'instant de
	 * l'encodage ({@code encodedAt}, ticks du service).
	 */
	private record CachedContents(ShipBlockStorage storage, long version, long paintVersion, int slice, BlockPos seedOrigin, @Nullable GhostShipContentsPayload payload,
		long encodedAt) {
		boolean matches(ShipEntity ship, int slice) {
			return storage == ship.getStorage() && version == ship.getStorage().modificationCount()
				&& paintVersion == ship.getStorage().paintModificationCount() && this.slice == slice
				&& seedOrigin.equals(ship.getSeedOrigin());
		}

		/**
		 * Verdict « trop grand » encore valable pour ce vaisseau modifié depuis : même stockage, même tranche, et moins de
		 * {@link GhostSettings#OVERSIZED_RECHECK_TICKS} écoulés depuis le verdict. Au-delà, quelle que soit la modification
		 * (blocs retirés, remplacés ou ajoutés), il est réencodé une fois, puis de nouveau au plus tous les
		 * {@link GhostSettings#OVERSIZED_RECHECK_TICKS} ticks tant qu'il change. Sans cela, un gros vaisseau en chantier serait
		 * réencodé (plusieurs centaines de Kio jetés, sur le fil serveur) à chaque sélection où son compteur de modifications a
		 * changé ; et un vaisseau dont on remplace des blocs sans en retirer ne serait jamais réévalué.
		 */
		boolean keepsOversizedVerdict(ShipEntity ship, int slice, long now) {
			return payload == null && storage == ship.getStorage() && this.slice == slice && now - encodedAt < GhostSettings.OVERSIZED_RECHECK_TICKS;
		}
	}

	/**
	 * Candidat de la tranche voisine, préparé une fois par niveau, côté et tick (boîte, portée de suivi, bande déjà
	 * vérifiée) : seule la visibilité dépend de l'observateur.
	 */
	private record Prepared<T>(T handle, double x, double z, double minY, double maxY, double range) {
		GhostSelection.Candidate<T> candidate(boolean visible) {
			return new GhostSelection.Candidate<>(handle, x, z, minY, maxY, range, visible);
		}
	}

	/**
	 * Clé des candidats préparés : niveau voisin et côté (sa frontière basse, +1, ou haute, −1, vue de l'observateur). Le côté
	 * compte : avec deux tranches, la même voisine est au-dessus et au-dessous (boucle verticale).
	 */
	private record NeighbourKey(ServerLevel level, int side) {
	}

	private static final class ShipTrack {
		final UUID id;
		ShipEntity ship;
		final ServerLevel level;
		final int slice;
		ShipBlockStorage storage;
		/** Versions envoyées du stockage : blocs, puis peintures. */
		long version;
		long paintVersion;
		BlockPos seedOrigin;
		ShipTransform lastPose;
		final Vector3d lastVelocity = new Vector3d();
		final Vector3d lastAngularVelocity = new Vector3d();
		long lastPoseTick;

		ShipTrack(ShipEntity ship, ServerLevel level, int slice) {
			this.id = ship.getUUID();
			this.ship = ship;
			this.level = level;
			this.slice = slice;
			this.storage = ship.getStorage();
			this.seedOrigin = ship.getSeedOrigin();
			this.lastPose = ship.getTransform();
		}
	}

	private static final class PlayerTrack {
		final UUID id;
		ServerPlayer player;
		final ServerLevel level;
		final int slice;
		@Nullable GhostPlayerPayload last;
		long lastTick;
		final ItemStack[] equipment = new ItemStack[GhostPlayerPayload.SLOTS.size()];
		/** Tenue et état visible envoyés en dernier (null : rien d'envoyé, le joueur n'a jamais composé de tenue). */
		@Nullable SuitLook look;
		byte suitStatus;

		PlayerTrack(ServerPlayer player, ServerLevel level, int slice) {
			this.id = player.getUUID();
			this.player = player;
			this.level = level;
			this.slice = slice;
		}
	}

	private static final class Observer {
		final UUID id;
		ServerPlayer player;
		boolean canSend;
		@Nullable ServerLevel level;
		@Nullable ServerLevel neighbour;
		int slice;
		/** Côté de la voisine vue (+1 au-dessus, −1 au-dessous, 0 aucune) et son indice (boucle comprise). */
		int side;
		int neighbourSlice;
		final LinkedHashMap<UUID, ShipTrack> ships = new LinkedHashMap<>();
		final LinkedHashMap<UUID, PlayerTrack> players = new LinkedHashMap<>();
		double tokens = GhostSettings.BURST_BYTES;
		long bytes;
		int tickBytes;
		final int[] window = new int[RATE_WINDOW_TICKS];
		int windowSum;
		int maxRate;
		int contents;
		int deltas;
		int poses;
		int playerUpdates;
		int removes;
		int deferred;
		int oversized;
		long servedTicks;
		final ArrayDeque<Removal> removals = new ArrayDeque<>();

		Observer(UUID id, ServerPlayer player) {
			this.id = id;
			this.player = player;
		}

		void begin(ServerPlayer current, boolean send) {
			player = current;
			canSend = send;
			tokens = Math.min(GhostSettings.BURST_BYTES, tokens + GhostSettings.BYTES_PER_SECOND / 20.0);
			tickBytes = 0;
		}

		void end() {
			int slot = (int) (servedTicks % RATE_WINDOW_TICKS);
			windowSum += tickBytes - window[slot];
			window[slot] = tickBytes;
			maxRate = Math.max(maxRate, windowSum);
			servedTicks++;
		}

		boolean canAfford(int size) {
			return tokens >= size;
		}

		void send(CustomPacketPayload payload, int size) {
			if (canSend) {
				ServerPlayNetworking.send(player, payload);
			}
			tokens = Math.max(-GhostSettings.BURST_BYTES, tokens - size);
			bytes += size;
			tickBytes += size;
		}

		void remove(UUID ghost, byte kind, byte reason) {
			send(new GhostRemovePayload(ghost, kind, reason), GhostRemovePayload.ENCODED_SIZE);
			removes++;
			removals.addLast(new Removal(ghost, kind, reason, ticks));
			while (removals.size() > MAX_REMOVALS_KEPT) {
				removals.removeFirst();
			}
		}
	}

	/** Payloads partagés d'un tick (une pose par vaisseau, un état par joueur, quel que soit le nombre d'observateurs). */
	private static final class Frame {
		final MinecraftServer server;
		final Map<UUID, GhostShipPosePayload> poses = new HashMap<>();
		final Map<UUID, GhostPlayerPayload> players = new HashMap<>();
		final Set<UUID> shipsInUse = new HashSet<>();
		/** Candidats préparés de ce tick, par niveau voisin et côté (partagés par tous les observateurs de cette frontière). */
		final Map<NeighbourKey, List<Prepared<ShipEntity>>> shipCandidates = new HashMap<>();
		final Map<NeighbourKey, List<Prepared<ServerPlayer>>> playerCandidates = new HashMap<>();

		Frame(MinecraftServer server) {
			this.server = server;
		}

		/** Vaisseaux du niveau voisin dans la bande de la frontière partagée, préparés une fois par tick. */
		List<Prepared<ShipEntity>> ships(ServerLevel neighbour, int side, int radius) {
			return shipCandidates.computeIfAbsent(new NeighbourKey(neighbour, side), key -> {
				List<Prepared<ShipEntity>> prepared = new ArrayList<>();
				for (ShipEntity ship : ShipManager.get(neighbour).ships()) {
					if (ship.isRemoved() || ship.isStaleCopy() || ship.getStorage().isEmpty()) {
						continue;
					}
					AABB bounds = ship.getWorldBounds();
					if (!GhostSelection.inBand(side, bounds.minY, bounds.maxY, radius)) {
						continue;
					}
					prepared.add(new Prepared<>(ship, ship.getX(), ship.getZ(), bounds.minY, bounds.maxY,
						server.getScaledTrackingDistance(ship.getType().clientTrackingRange() * 16)));
				}
				return prepared;
			});
		}

		/** Joueurs vivants du niveau voisin dans la bande de la frontière partagée, préparés une fois par tick. */
		List<Prepared<ServerPlayer>> players(ServerLevel neighbour, int side, int radius) {
			return playerCandidates.computeIfAbsent(new NeighbourKey(neighbour, side), key -> {
				List<Prepared<ServerPlayer>> prepared = new ArrayList<>();
				for (ServerPlayer other : neighbour.players()) {
					double top = other.getY() + other.getBbHeight();
					if (other.isRemoved() || !other.isAlive() || !GhostSelection.inBand(side, other.getY(), top, radius)) {
						continue;
					}
					prepared.add(new Prepared<>(other, other.getX(), other.getZ(), other.getY(), top,
						server.getScaledTrackingDistance(other.getType().clientTrackingRange() * 16)));
				}
				return prepared;
			});
		}

		GhostShipPosePayload pose(ShipEntity ship, int slice) {
			return poses.computeIfAbsent(ship.getUUID(), id -> new GhostShipPosePayload(id, slice, ship.level().getGameTime(), ship.getTransform(),
				toVec3(ship.getVelocity()), toVec3(ship.getAngularVelocity())));
		}

		GhostPlayerPayload player(ServerPlayer player, int slice) {
			return players.computeIfAbsent(player.getUUID(), id -> playerPayload(player, slice));
		}
	}

	/** Branche le service sur le cycle de vie du serveur. */
	public static void initialize() {
		ServerTickEvents.END_SERVER_TICK.addPhaseOrdering(Event.DEFAULT_PHASE, PHASE);
		ServerTickEvents.END_SERVER_TICK.register(PHASE, SliceGhostService::tick);
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> onLevelChange(origin, destination));
		ServerEntityLevelChangeEvents.AFTER_ENTITY_CHANGE_LEVEL.register((original, copy, origin, destination) -> {
			if (copy instanceof ShipEntity) {
				onLevelChange(origin, destination);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> reset());
	}

	/**
	 * Un vaisseau ou un joueur a changé de niveau : si l'un des deux est une tranche, la sélection est refaite à la fin de ce
	 * tick. Point d'accroche des transitions entre tranches (étape 6) : elles passent par {@code Entity#teleport}, qui émet
	 * ces événements ; rien d'autre à appeler.
	 */
	public static void onLevelChange(ServerLevel origin, ServerLevel destination) {
		if (SpaceSliceLevels.isSlice(origin.dimension()) || SpaceSliceLevels.isSlice(destination.dimension())) {
			forceSelection = true;
		}
	}

	/** Force la sélection à la fin du tick courant (tests, commande). */
	public static void requestSelection() {
		forceSelection = true;
	}

	private static void reset() {
		OBSERVERS.clear();
		CONTENTS.clear();
		forceSelection = false;
		ticks = 0L;
	}

	// --- Tick ----------------------------------------------------------------------------------------------------------

	static void tick(MinecraftServer server) {
		long start = System.nanoTime();
		ticks++;
		boolean select = forceSelection || ticks % GhostSettings.SELECTION_INTERVAL_TICKS == 0;
		forceSelection = false;
		PlayerList list = server.getPlayerList();
		if (!OBSERVERS.isEmpty()) {
			// Déconnectés : le client oublie ses fantômes à la déconnexion, rien à envoyer.
			OBSERVERS.values().removeIf(observer -> list.getPlayer(observer.id) == null);
		}
		SpaceSlices.Range range = SpaceSliceLevels.range();
		if (range == null && OBSERVERS.isEmpty()) {
			return;
		}
		Frame frame = new Frame(server);
		for (ServerPlayer player : list.getPlayers()) {
			serve(player, range, select, frame);
		}
		if (select && !CONTENTS.isEmpty()) {
			for (Observer observer : OBSERVERS.values()) {
				frame.shipsInUse.addAll(observer.ships.keySet());
			}
			CONTENTS.keySet().retainAll(frame.shipsInUse);
		}
		long elapsed = System.nanoTime() - start;
		lastTickNanos = elapsed;
		maxTickNanos = Math.max(maxTickNanos, elapsed);
		totalTickNanos += elapsed;
		measuredTicks++;
	}

	private static void serve(ServerPlayer player, SpaceSlices.@Nullable Range range, boolean select, Frame frame) {
		Observer observer = OBSERVERS.get(player.getUUID());
		ServerLevel level = player.level();
		OptionalInt slice = range == null ? OptionalInt.empty() : SpaceSliceLevels.indexOf(level);
		if (slice.isEmpty()) {
			if (observer != null) {
				// Sorti de la pile (overworld, Nether…) : tout disparaît, et l'observateur est oublié.
				observer.begin(player, observer.canSend);
				removeAll(observer, level);
				OBSERVERS.remove(observer.id);
			}
			return;
		}
		boolean canSend = ServerPlayNetworking.canSend(player, GhostRemovePayload.TYPE);
		if (!canSend && !TestHooks.ghostAllObservers()) {
			if (observer != null) {
				OBSERVERS.remove(observer.id);
			}
			return;
		}
		if (observer == null) {
			observer = new Observer(player.getUUID(), player);
			OBSERVERS.put(observer.id, observer);
		}
		observer.begin(player, canSend);
		int radius = GhostSettings.radius();
		// Point de vue de l'observateur : l'œil de sa vue déportée s'il en a une (commande à distance : le client montre les alentours
		// du drone, pas ceux du corps), sinon son corps (revue du lot 3, I-B). La vue est toujours dans le niveau du corps.
		Vec3 eye = RemoteView.listenerPosition(player);
		int side = GhostSelection.neighbourSide(eye.y, radius, range, slice.getAsInt());
		// Voisine du côté vu, boucle verticale comprise (au-dessous de la plus basse, la plus haute, et inversement).
		int neighbourSlice = side == 0 ? 0 : range.neighbour(slice.getAsInt(), side);
		ServerLevel neighbour = side == 0 ? null : SpaceSliceLevels.level(frame.server, neighbourSlice);
		int seenSide = neighbour == null ? 0 : side;
		boolean reframe = observer.level != level || observer.neighbour != neighbour || observer.side != seenSide;
		if (reframe) {
			// Repère changé (passage de l'observateur, frontière quittée, rejointe ou changée : avec deux tranches, la même voisine
			// est des deux côtés) : les fantômes de l'ancien voisin partent, ceux du niveau où il vient d'arriver « entrent » (leur
			// vraie entité les relaie chez le client).
			removeAll(observer, level);
			observer.level = level;
			observer.neighbour = neighbour;
			observer.slice = slice.getAsInt();
			observer.side = seenSide;
			observer.neighbourSlice = neighbourSlice;
		}
		if (neighbour != null) {
			if (select || reframe) {
				select(observer, player, eye, neighbour, radius, frame);
			}
			updateShips(observer, frame);
			updatePlayers(observer, frame);
		}
		observer.end();
	}

	private static void removeAll(Observer observer, ServerLevel arrival) {
		for (ShipTrack track : observer.ships.values()) {
			observer.remove(track.id, GhostRemovePayload.SHIP, track.level == arrival ? GhostRemovePayload.ENTERED : GhostRemovePayload.GONE);
		}
		for (PlayerTrack track : observer.players.values()) {
			observer.remove(track.id, GhostRemovePayload.PLAYER, track.level == arrival ? GhostRemovePayload.ENTERED : GhostRemovePayload.GONE);
		}
		observer.ships.clear();
		observer.players.clear();
	}

	// --- Sélection -----------------------------------------------------------------------------------------------------

	private static void select(Observer observer, ServerPlayer player, Vec3 eye, ServerLevel neighbour, int radius, Frame frame) {
		int neighbourSlice = observer.neighbourSlice;
		// Comme ChunkMap#getPlayerViewDistance : la distance du serveur est bornée à [2 ; 32] par ChunkMap#setServerViewDistance.
		int serverViewDistance = Mth.clamp(frame.server.getPlayerList().getViewDistance(), 2, 32);
		int viewDistance = Mth.clamp(player.requestedViewDistance(), 2, serverViewDistance);

		// Candidats préparés une fois par niveau voisin, côté et tick (Frame) : ici, seulement la visibilité pour cet observateur.
		List<GhostSelection.Candidate<ShipEntity>> shipCandidates = new ArrayList<>();
		for (Prepared<ShipEntity> prepared : frame.ships(neighbour, observer.side, radius)) {
			shipCandidates.add(prepared.candidate(prepared.handle().broadcastToPlayer(player)));
		}
		List<ShipEntity> ships = GhostSelection.select(eye.x, eye.y, eye.z, observer.side, viewDistance, radius,
			GhostSettings.MAX_SHIPS, shipCandidates);
		Set<UUID> wantedShips = new HashSet<>();
		ships.forEach(ship -> wantedShips.add(ship.getUUID()));
		Iterator<ShipTrack> shipTracks = observer.ships.values().iterator();
		while (shipTracks.hasNext()) {
			ShipTrack track = shipTracks.next();
			if (!wantedShips.contains(track.id) && !track.ship.isRemoved()) {
				observer.remove(track.id, GhostRemovePayload.SHIP, GhostRemovePayload.GONE);
				shipTracks.remove();
			}
		}
		for (ShipEntity ship : ships) {
			ShipTrack track = observer.ships.get(ship.getUUID());
			if (track == null) {
				addShip(observer, ship, neighbour, neighbourSlice, frame);
			} else if (track.ship != ship) {
				// Nouvelle instance du même vaisseau dans le même niveau (rechargement) : contenu renvoyé à la prochaine mise à jour.
				track.ship = ship;
			}
		}

		List<GhostSelection.Candidate<ServerPlayer>> playerCandidates = new ArrayList<>();
		for (Prepared<ServerPlayer> prepared : frame.players(neighbour, observer.side, radius)) {
			ServerPlayer other = prepared.handle();
			if (other != player) {
				playerCandidates.add(prepared.candidate(visibleTo(other, player)));
			}
		}
		List<ServerPlayer> players = GhostSelection.select(eye.x, eye.y, eye.z, observer.side, viewDistance, radius,
			GhostSettings.MAX_PLAYERS, playerCandidates);
		Set<UUID> wantedPlayers = new HashSet<>();
		players.forEach(other -> wantedPlayers.add(other.getUUID()));
		Iterator<PlayerTrack> playerTracks = observer.players.values().iterator();
		while (playerTracks.hasNext()) {
			PlayerTrack track = playerTracks.next();
			if (!wantedPlayers.contains(track.id) && track.player.level() == track.level && !track.player.isRemoved()) {
				observer.remove(track.id, GhostRemovePayload.PLAYER, GhostRemovePayload.GONE);
				playerTracks.remove();
			}
		}
		for (ServerPlayer other : players) {
			PlayerTrack track = observer.players.get(other.getUUID());
			if (track == null) {
				track = new PlayerTrack(other, neighbour, neighbourSlice);
				observer.players.put(track.id, track);
				sendPlayer(observer, track, frame, true);
			}
		}
	}

	/** Un joueur voisin est montré : ni spectateur ni invisible, et vanilla le diffuserait à l'observateur. */
	private static boolean visibleTo(ServerPlayer subject, ServerPlayer observer) {
		return !subject.isSpectator() && !subject.isInvisible() && subject.broadcastToPlayer(observer);
	}

	private static void addShip(Observer observer, ShipEntity ship, ServerLevel neighbour, int slice, Frame frame) {
		GhostShipContentsPayload contents = contents(ship, slice);
		// Gardé en cache même s'il est différé : il ne sera pas réencodé à la prochaine sélection.
		frame.shipsInUse.add(ship.getUUID());
		if (contents == null) {
			observer.oversized++;
			return;
		}
		int size = contents.encodedSize();
		if (!observer.canAfford(size)) {
			// Budget épuisé (plusieurs gros vaisseaux d'un coup) : il apparaîtra à une prochaine sélection.
			observer.deferred++;
			return;
		}
		ShipTrack track = new ShipTrack(ship, neighbour, slice);
		CachedContents cached = CONTENTS.get(track.id);
		track.version = cached != null ? cached.version : ship.getStorage().modificationCount();
		track.paintVersion = cached != null ? cached.paintVersion : ship.getStorage().paintModificationCount();
		observer.send(contents, size);
		observer.contents++;
		observer.ships.put(track.id, track);
		sendPose(observer, track, frame);
	}

	/**
	 * Contenu encodé du vaisseau (cache), ou null s'il dépasse {@link GhostSettings#MAX_CONTENTS_BYTES}. Le verdict « trop
	 * grand » est gardé pour le même stockage {@link GhostSettings#OVERSIZED_RECHECK_TICKS} ticks
	 * ({@link CachedContents#keepsOversizedVerdict}) : un vaisseau refusé et modifié est réévalué au plus une fois par période,
	 * jamais à chaque sélection.
	 */
	private static @Nullable GhostShipContentsPayload contents(ShipEntity ship, int slice) {
		CachedContents cached = CONTENTS.get(ship.getUUID());
		if (cached != null && (cached.matches(ship, slice) || cached.keepsOversizedVerdict(ship, slice, ticks))) {
			return cached.payload;
		}
		GhostShipContentsPayload payload = GhostShipContentsPayload.of(ship.getUUID(), slice, ship.getStorage(), ship.getSeedOrigin());
		encodedContents++;
		if (payload.blocks().length > GhostSettings.MAX_CONTENTS_BYTES) {
			SpaceCraft.LOGGER.debug("Vaisseau {} : contenu de {} octets, trop grand pour un fantôme", ship.getUUID(), payload.blocks().length);
			payload = null;
		}
		CONTENTS.put(ship.getUUID(), new CachedContents(ship.getStorage(), ship.getStorage().modificationCount(),
			ship.getStorage().paintModificationCount(), slice, ship.getSeedOrigin(), payload, ticks));
		return payload;
	}

	// --- Mises à jour --------------------------------------------------------------------------------------------------

	private static void updateShips(Observer observer, Frame frame) {
		Iterator<ShipTrack> iterator = observer.ships.values().iterator();
		while (iterator.hasNext()) {
			ShipTrack track = iterator.next();
			ShipEntity ship = track.ship;
			if (ship.isRemoved() || ship.level() != track.level) {
				// Copie recréée ailleurs par un changement de niveau : passée chez l'observateur, ou partie.
				boolean entered = observer.level != null && observer.level.getEntity(track.id) instanceof ShipEntity;
				observer.remove(track.id, GhostRemovePayload.SHIP, entered ? GhostRemovePayload.ENTERED : GhostRemovePayload.GONE);
				iterator.remove();
				continue;
			}
			if (!syncBlocks(observer, track)) {
				iterator.remove();
				continue;
			}
			// Pose ou vitesses changées (un arrêt ne change pas la pose, mais le client cesserait d'extrapoler), sinon battement.
			if (!ship.getTransform().equals(track.lastPose) || !ship.getVelocity().equals(track.lastVelocity)
				|| !ship.getAngularVelocity().equals(track.lastAngularVelocity) || ticks - track.lastPoseTick >= GhostSettings.HEARTBEAT_TICKS) {
				sendPose(observer, track, frame);
			}
		}
	}

	private static void sendPose(Observer observer, ShipTrack track, Frame frame) {
		GhostShipPosePayload pose = frame.pose(track.ship, track.slice);
		observer.send(pose, GhostShipPosePayload.ENCODED_SIZE);
		observer.poses++;
		track.lastPose = pose.pose();
		track.lastVelocity.set(track.ship.getVelocity());
		track.lastAngularVelocity.set(track.ship.getAngularVelocity());
		track.lastPoseTick = ticks;
	}

	/**
	 * Blocs du fantôme tenus à jour : contenu renvoyé si le stockage a été remplacé, si l'origine des graines a changé ou si le
	 * journal ne remonte plus jusqu'à la dernière version envoyée ; sinon les positions modifiées depuis, avec leur état et leur
	 * peinture actuels.
	 * Faute de jetons, la mise à jour attend (la version envoyée ne bouge pas). Faux si le vaisseau ne peut plus être montré
	 * (devenu trop grand) : il est alors retiré.
	 */
	private static boolean syncBlocks(Observer observer, ShipTrack track) {
		ShipEntity ship = track.ship;
		ShipBlockStorage storage = ship.getStorage();
		boolean resend = storage != track.storage || !ship.getSeedOrigin().equals(track.seedOrigin);
		LongLinkedOpenHashSet changed = null;
		if (!resend && (storage.modificationCount() != track.version || storage.paintModificationCount() != track.paintVersion)) {
			changed = new LongLinkedOpenHashSet();
			// Blocs et peintures ensemble peuvent dépasser un payload : le contenu est alors renvoyé, comme pour un journal trop court.
			resend = !storage.replayChangesSince(track.version, changed::add) || !storage.replayPaintsSince(track.paintVersion, changed::add)
				|| changed.size() > GhostShipDeltaPayload.MAX_ENTRIES;
		}
		if (resend) {
			GhostShipContentsPayload contents = contents(ship, track.slice);
			if (contents == null) {
				observer.oversized++;
				observer.remove(track.id, GhostRemovePayload.SHIP, GhostRemovePayload.GONE);
				return false;
			}
			if (observer.canAfford(contents.encodedSize())) {
				observer.send(contents, contents.encodedSize());
				observer.contents++;
				track.storage = storage;
				track.seedOrigin = ship.getSeedOrigin();
				track.version = CONTENTS.get(track.id).version;
				track.paintVersion = CONTENTS.get(track.id).paintVersion;
			} else {
				observer.deferred++;
			}
			return true;
		}
		if (changed != null && !changed.isEmpty()) {
			long[] positions = changed.toLongArray();
			BlockState[] states = new BlockState[positions.length];
			int[] paints = new int[positions.length];
			for (int i = 0; i < positions.length; i++) {
				int x = BlockPos.getX(positions[i]);
				int y = BlockPos.getY(positions[i]);
				int z = BlockPos.getZ(positions[i]);
				states[i] = storage.getBlockState(x, y, z);
				paints[i] = storage.getPaint(x, y, z);
			}
			GhostShipDeltaPayload delta = new GhostShipDeltaPayload(track.id, positions, states, paints);
			int size = delta.encodedSize();
			if (!observer.canAfford(size)) {
				observer.deferred++;
				return true;
			}
			observer.send(delta, size);
			observer.deltas++;
		}
		if (changed != null) {
			track.version = storage.modificationCount();
			track.paintVersion = storage.paintModificationCount();
		}
		return true;
	}

	private static void updatePlayers(Observer observer, Frame frame) {
		PlayerList list = frame.server.getPlayerList();
		Iterator<PlayerTrack> iterator = observer.players.values().iterator();
		while (iterator.hasNext()) {
			PlayerTrack track = iterator.next();
			ServerPlayer current = list.getPlayer(track.id);
			if (current == null) {
				observer.remove(track.id, GhostRemovePayload.PLAYER, GhostRemovePayload.GONE);
				iterator.remove();
				continue;
			}
			// Réapparition : nouvel objet ServerPlayer pour le même joueur.
			track.player = current;
			if (current.level() != track.level) {
				observer.remove(track.id, GhostRemovePayload.PLAYER, current.level() == observer.level ? GhostRemovePayload.ENTERED : GhostRemovePayload.GONE);
				iterator.remove();
				continue;
			}
			if (!current.isAlive() || !visibleTo(current, observer.player)) {
				observer.remove(track.id, GhostRemovePayload.PLAYER, GhostRemovePayload.GONE);
				iterator.remove();
				continue;
			}
			sendPlayer(observer, track, frame, false);
		}
	}

	private static void sendPlayer(Observer observer, PlayerTrack track, Frame frame, boolean first) {
		sendPose(observer, track, frame, first);
		// Après la pose : au premier envoi, c'est elle qui crée le fantôme chez le client.
		sendLook(observer, track);
	}

	/**
	 * Tenue du joueur fantôme si elle ou son état visible a changé depuis le dernier envoi à cet observateur (une comparaison, sinon). Un
	 * joueur qui n'a jamais composé de tenue n'envoie rien avant son premier vol au jetpack, qui part avec la tenue par défaut, invisible.
	 */
	private static void sendLook(Observer observer, PlayerTrack track) {
		SuitLook look = track.player.getAttached(ModAttachments.SUIT_LOOK);
		Byte current = track.player.getAttached(ModAttachments.SUIT_STATUS);
		byte status = current == null ? SuitStatus.CALM : current;
		if (look == null && (track.look != null || SuitStatus.flying(status))) {
			look = SuitLook.DEFAULT;
		}
		if (look == null || look == track.look && status == track.suitStatus) {
			return;
		}
		observer.send(new GhostPlayerLookPayload(track.id, look, status), GhostPlayerLookPayload.MAX_SIZE);
		track.look = look;
		track.suitStatus = status;
	}

	/** État du joueur fantôme si sa pose a changé, si son équipement a changé (avec lui), au battement, ou d'office au premier. */
	private static void sendPose(Observer observer, PlayerTrack track, Frame frame, boolean first) {
		GhostPlayerPayload payload = frame.player(track.player, track.slice);
		List<ItemStack> equipment = equipmentIfChanged(track, first);
		boolean due = first || equipment != null || track.last == null || !payload.samePose(track.last)
			|| ticks - track.lastTick >= GhostSettings.HEARTBEAT_TICKS;
		if (!due) {
			return;
		}
		int size;
		if (equipment != null) {
			payload = payload.withEquipment(equipment);
			size = encodedSize(frame.server, payload);
		} else {
			size = sizeWithoutEquipment(payload);
		}
		observer.send(payload, size);
		observer.playerUpdates++;
		track.last = payload;
		track.lastTick = ticks;
	}

	/** Copies de l'équipement visible s'il a changé depuis le dernier envoi à cet observateur (ou au premier), sinon null. */
	private static @Nullable List<ItemStack> equipmentIfChanged(PlayerTrack track, boolean first) {
		boolean changed = first;
		List<EquipmentSlot> slots = GhostPlayerPayload.SLOTS;
		for (int i = 0; i < slots.size() && !changed; i++) {
			ItemStack before = track.equipment[i];
			changed = before == null || !ItemStack.matches(before, track.player.getItemBySlot(slots.get(i)));
		}
		if (!changed) {
			return null;
		}
		List<ItemStack> copies = new ArrayList<>(slots.size());
		for (int i = 0; i < slots.size(); i++) {
			ItemStack current = track.player.getItemBySlot(slots.get(i));
			// Deux copies : celle de la comparaison reste au serveur, celle du payload part (en solo, l'objet est remis tel quel).
			track.equipment[i] = current.copy();
			copies.add(current.copy());
		}
		return copies;
	}

	private static int sizeWithoutEquipment(GhostPlayerPayload payload) {
		return 68 + (payload.has(GhostPlayerPayload.FRAMED) ? 36 : 0) + (payload.has(GhostPlayerPayload.FREE_ORIENTATION) ? 20 : 0);
	}

	/** Taille exacte (encodage réel) : seulement avec l'équipement, rare. */
	private static int encodedSize(MinecraftServer server, GhostPlayerPayload payload) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), server.registryAccess());
		try {
			GhostPlayerPayload.CODEC.encode(buf, payload);
			return buf.readableBytes();
		} finally {
			buf.release();
		}
	}

	/**
	 * État d'un joueur voisin dans le repère de sa tranche : pieds et regard monde ; repère du vaisseau porteur (attache de vie
	 * à bord, ou poste occupé) avec pieds et regard locaux ; orientation libre ramenée dans ce repère (ou celui du monde). Sans
	 * équipement. Publique pour les tests.
	 */
	public static GhostPlayerPayload playerPayload(ServerPlayer player, int slice) {
		int flags = player.isCrouching() ? GhostPlayerPayload.CROUCHING : 0;
		ShipEntity frame = null;
		Vec3 local = Vec3.ZERO;
		float localYaw = 0.0F;
		float localPitch = 0.0F;
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null && player.level().getEntity(attachment.shipId) instanceof ShipEntity ship && !ship.isRemoved()) {
			frame = ship;
			local = attachment.actualFeet();
			localYaw = attachment.yaw;
			localPitch = attachment.pitch;
		} else if (player.getVehicle() instanceof ShipEntity ship && !ship.isRemoved()) {
			frame = ship;
			flags |= GhostPlayerPayload.SEATED;
			ShipTransform pose = ship.getTransform();
			local = pose.toLocal(player.position());
			Vec3 view = AttachFrames.localView(pose.rotation(), AttachFrames.viewVector(player.getYRot(), player.getXRot()));
			localYaw = AttachFrames.yawOf(view);
			localPitch = AttachFrames.pitchOf(view);
		}
		if (frame != null) {
			flags |= GhostPlayerPayload.FRAMED;
		}
		Quaterniond body = null;
		float headPitch = 0.0F;
		BodyOrientationState orientation = player.getAttached(ModAttachments.BODY_ORIENTATION);
		Quaterniond scratch = new Quaterniond();
		if (orientation != null && orientation.rotation(scratch) != null) {
			Quaterniond world = null;
			if (orientation.frameShipId() < 0) {
				world = new Quaterniond(scratch);
			} else if (frame != null && orientation.frameShipId() == frame.getId()) {
				body = new Quaterniond(scratch);
			} else if (player.level().getEntity(orientation.frameShipId()) instanceof ShipEntity ship) {
				world = new Quaterniond(ship.getTransform().rotation()).mul(scratch);
			}
			if (world != null) {
				body = frame == null ? world : new Quaterniond(frame.getTransform().rotation()).conjugate().mul(world);
			}
			if (body != null) {
				body.normalize();
				flags |= GhostPlayerPayload.FREE_ORIENTATION;
				headPitch = Mth.clamp(orientation.headPitch(), -90.0F, 90.0F);
			}
		}
		return new GhostPlayerPayload(player.getUUID(), slice, player.level().getGameTime(), flags, player.getX(), player.getY(), player.getZ(),
			player.getYRot(), player.getXRot(), player.yBodyRot, frame == null ? null : frame.getUUID(), (float) local.x, (float) local.y, (float) local.z,
			localYaw, localPitch, body == null ? 0.0F : (float) body.x, body == null ? 0.0F : (float) body.y, body == null ? 0.0F : (float) body.z,
			body == null ? 1.0F : (float) body.w, headPitch, null);
	}

	private static Vec3 toVec3(Vector3dc v) {
		return new Vec3(v.x(), v.y(), v.z());
	}

	// --- Lecture (tests, commande) ---------------------------------------------------------------------------------------

	/** Fantômes actuellement montrés à ce joueur (vaisseaux puis joueurs), vide s'il n'est pas observateur. */
	public static List<Shown> shown(ServerPlayer player) {
		Observer observer = OBSERVERS.get(player.getUUID());
		if (observer == null) {
			return List.of();
		}
		List<Shown> shown = new ArrayList<>();
		for (ShipTrack track : observer.ships.values()) {
			Vector3dc p = track.lastPose.position();
			shown.add(new Shown(track.id, GhostRemovePayload.SHIP, track.slice, p.x(), p.y(), p.z()));
		}
		for (PlayerTrack track : observer.players.values()) {
			GhostPlayerPayload last = track.last;
			shown.add(new Shown(track.id, GhostRemovePayload.PLAYER, track.slice, last == null ? Double.NaN : last.x(), last == null ? Double.NaN : last.y(),
				last == null ? Double.NaN : last.z()));
		}
		return shown;
	}

	/** Compteurs de ce joueur, ou null s'il n'est pas observateur. */
	public static @Nullable Stats stats(ServerPlayer player) {
		Observer o = OBSERVERS.get(player.getUUID());
		return o == null ? null : new Stats(o.bytes, o.windowSum, o.maxRate, o.contents, o.deltas, o.poses, o.playerUpdates, o.removes, o.deferred,
			o.oversized, o.servedTicks);
	}

	/** Derniers retraits envoyés à ce joueur (au plus {@value #MAX_REMOVALS_KEPT}), les plus anciens d'abord. */
	public static List<Removal> removals(ServerPlayer player) {
		Observer observer = OBSERVERS.get(player.getUUID());
		return observer == null ? List.of() : List.copyOf(observer.removals);
	}

	/** Dernier état envoyé à {@code observer} pour le joueur fantôme {@code subject} (avec l'équipement s'il y était), ou null. */
	public static @Nullable GhostPlayerPayload lastSent(ServerPlayer observer, UUID subject) {
		Observer o = OBSERVERS.get(observer.getUUID());
		PlayerTrack track = o == null ? null : o.players.get(subject);
		return track == null ? null : track.last;
	}

	/** Dernier état visible ({@code SuitStatus}) envoyé de ce joueur à cet observateur, ou null si rien n'est parti (tests). */
	public static @Nullable Byte lastSentStatus(ServerPlayer observer, UUID subject) {
		Observer o = OBSERVERS.get(observer.getUUID());
		PlayerTrack track = o == null ? null : o.players.get(subject);
		return track == null || track.look == null ? null : track.suitStatus;
	}

	/** Nombre d'observateurs servis. */
	public static int observerCount() {
		return OBSERVERS.size();
	}

	/** Ticks du service depuis le démarrage (tests : la sélection forcée a lieu dans le tick même d'un passage). */
	public static long serviceTicks() {
		return ticks;
	}

	/** Coût du service (ns) : dernier tick, maximum et moyenne depuis le démarrage ; contenus encodés. */
	public static long lastTickNanos() {
		return lastTickNanos;
	}

	public static long maxTickNanos() {
		return maxTickNanos;
	}

	public static double averageTickNanos() {
		return measuredTicks == 0 ? 0.0 : (double) totalTickNanos / measuredTicks;
	}

	public static long encodedContents() {
		return encodedContents;
	}

	/** Remet à zéro le maximum et la moyenne du coût (mesures de test). */
	public static void resetCostMeasures() {
		maxTickNanos = 0L;
		totalTickNanos = 0L;
		measuredTicks = 0L;
	}
}
