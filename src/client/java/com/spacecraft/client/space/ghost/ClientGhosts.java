package com.spacecraft.client.space.ghost;

import com.google.common.annotations.VisibleForTesting;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.space.ClientSlices;
import com.spacecraft.client.suit.FlightMotion;
import com.spacecraft.network.payload.GhostPlayerLookPayload;
import com.spacecraft.network.payload.GhostPlayerPayload;
import com.spacecraft.network.payload.GhostRemovePayload;
import com.spacecraft.network.payload.GhostShipContentsPayload;
import com.spacecraft.network.payload.GhostShipDeltaPayload;
import com.spacecraft.network.payload.GhostShipPosePayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.slice.ghost.GhostSettings;
import com.spacecraft.survival.look.SuitLook;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Fantômes de la tranche voisine, côté client (P6C_DESIGN §J, étape 12) : réception des payloads, files de poses, relais au
 * passage d'une frontière, disparition. Le dessin est dans {@link GhostShipRenderer} et {@link GhostPlayerRenderer}. Thread
 * client (récepteurs, ticks et rendu).
 *
 * <ul>
 *   <li><b>Repère</b> : les poses arrivent dans le repère de leur tranche source ; elles sont converties au rendu dans celui de
 *       la tranche courante ({@link ClientSlices#offset}). Un fantôme reste donc juste quand l'observateur change lui-même de
 *       tranche.</li>
 *   <li><b>Boucle verticale</b> : la voisine du dessous de la tranche la plus basse est la plus haute, et inversement. Le
 *       voisinage (« tranche source voisine ») et la conversion suivent la plage des tranches du serveur
 *       ({@link ClientSlices}) : un vaisseau en haut de +7 est vu en fantôme depuis le bas de −7, 4 064 blocs plus bas que son
 *       y local.</li>
 *   <li><b>Disparition</b> : retrait par le serveur ({@code GONE}), sans nouvelle depuis
 *       {@value GhostSettings#CLIENT_TIMEOUT_TICKS} ticks, déconnexion, niveau hors de la pile ou trop loin de sa source.</li>
 *   <li><b>Relais fantôme → entité</b> (observateur qui passe, ou sujet qui entre dans le niveau de l'observateur : {@code
 *       ENTERED}) : le fantôme reste dessiné, au plus {@value GhostSettings#CLIENT_AWAIT_REAL_TICKS} ticks, jusqu'à la vraie
 *       entité. Le premier contenu d'un vrai vaisseau reprend son maillage ({@link ShipMesh#adopt}) et sa file de poses
 *       convertie ({@link #handOverToReal}) : aucune image sans géométrie ni saut.</li>
 *   <li><b>Relais entité → fantôme</b> (vaisseau qui passe la frontière sous les yeux de l'observateur, ou observateur qui quitte
 *       une tranche dont les vaisseaux restent proches) : un vaisseau d'une tranche retiré du niveau client est « garé » une
 *       seconde et demie ({@link #park}) ; si son fantôme arrive (le serveur l'envoie dans le tick même du retrait), il reprend
 *       ses sections et sa file de poses.</li>
 *   <li><b>Fantôme provisoire</b> (étape 14) : le serveur envoie le fantôme dans le tick du passage, mais après tout le transfert
 *       (occupants, registre, participants : 2 à 30 ms), et les paquets de fin de tick partent un à un ; le client peut donc
 *       dessiner une image entre le retrait de l'entité et l'arrivée du fantôme (mesuré : une image sur un vrai passage). Un
 *       vaisseau retiré du niveau courant alors qu'il franchit le seuil de sa tranche ({@link #crossing}) reste dessiné tel
 *       quel, dans son repère, au plus {@value #PROVISIONAL_TICKS} ticks : le fantôme du serveur reprend alors ses sections et
 *       sa file de poses (en cours de lecture, sans retour en arrière), sinon il disparaît. Pas pour le vaisseau qui porte le
 *       joueur local (il passe avec lui : relais par {@code ShipMeshCache}).</li>
 *   <li><b>Plafonds</b> : au plus {@value #MAX_SHIPS} vaisseaux et {@value #MAX_PLAYERS} joueurs (le serveur en envoie
 *       16 de chaque), contenu borné par le codec.</li>
 * </ul>
 */
public final class ClientGhosts {
	static final int MAX_SHIPS = 32;
	static final int MAX_PLAYERS = 32;
	private static final int MAX_PARKED = 16;
	private static final long PARK_NANOS = 1_500_000_000L;
	/** Durée de vie d'un fantôme provisoire sans relais du serveur (ticks client). */
	static final int PROVISIONAL_TICKS = 10;
	/**
	 * Bande sous le seuil où un vaisseau retiré qui s'en éloigne vers l'extérieur est tenu pour passant : le point qui décide
	 * du passage d'un groupe amarré est son centre de masse, pas celui de chaque membre.
	 */
	private static final double PROVISIONAL_BAND = 128.0;
	/** Marge autour de la boîte d'un vaisseau où le joueur local est tenu pour embarqué (il passe avec lui). */
	private static final double ABOARD_MARGIN = 4.0;
	/** Identifiants d'entité des joueurs fantômes : négatifs, loin de ceux du serveur. */
	private static final int GHOST_ENTITY_ID_BASE = -0x40000000;

	private static final Map<UUID, GhostShip> SHIPS = new LinkedHashMap<>();
	private static final Map<UUID, GhostPlayer> PLAYERS = new LinkedHashMap<>();
	/** Ce que porte chaque joueur que le serveur nous montre, oublié à son retrait par le serveur seulement ({@link GhostPlayer.Worn}). */
	private static final Map<UUID, GhostPlayer.Worn> WORN = new HashMap<>();
	private static final Map<UUID, Parked> PARKED = new LinkedHashMap<>();
	private static int clientTicks;
	private static int nextEntityId;

	/** Compteurs (tests, mesures). */
	public static int contentsReceived;
	public static long contentBytesReceived;
	public static int posesReceived;
	public static int deltasReceived;
	public static int playerUpdatesReceived;
	public static int removesReceived;
	public static int timeouts;
	/** Relais fantôme → vrai vaisseau, et sections reprises au dernier. */
	public static int handovers;
	public static int lastHandoverReusedSections;
	public static int lastHandoverTotalSections;
	/** Relais vrai vaisseau → fantôme (maillage et poses repris d'un vaisseau garé), et sections reprises au dernier. */
	public static int adoptedFromReal;
	public static int lastAdoptedSections;
	/** Fantômes provisoires créés, et ceux qui ont expiré sans relais du serveur. */
	public static int provisionals;
	public static int provisionalsExpired;

	/** Vaisseau réel d'une tranche retiré du niveau client, gardé pour son fantôme éventuel. */
	private record Parked(UUID id, int slice, ShipBlockStorage storage, BlockPos seedOrigin, ShipMesh mesh, ClientShipState.Timeline timeline,
		long expiresAt) {
	}

	private ClientGhosts() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(GhostShipContentsPayload.TYPE, (payload, context) -> onContents(payload));
		ClientPlayNetworking.registerGlobalReceiver(GhostShipDeltaPayload.TYPE, (payload, context) -> onDelta(payload));
		ClientPlayNetworking.registerGlobalReceiver(GhostShipPosePayload.TYPE, (payload, context) -> onPose(payload));
		ClientPlayNetworking.registerGlobalReceiver(GhostPlayerPayload.TYPE, (payload, context) -> onPlayer(payload));
		ClientPlayNetworking.registerGlobalReceiver(GhostPlayerLookPayload.TYPE, (payload, context) -> onPlayerLook(payload));
		ClientPlayNetworking.registerGlobalReceiver(GhostRemovePayload.TYPE, (payload, context) -> onRemove(payload));
		// Après l'avance des vaisseaux réels (enregistrée plus tôt) : mêmes poses au même tick.
		ClientTickEvents.START_LEVEL_TICK.register(ClientGhosts::tick);
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> onLevelChange(level));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientGhosts::clear));
		LevelRenderEvents.END_EXTRACTION.register(context -> {
			GhostShipRenderer.extract(context);
			GhostPlayerRenderer.extract(context);
			updateWatch(context.level());
		});
		LevelRenderEvents.COLLECT_SUBMITS.register(context -> {
			GhostShipRenderer.submit(context);
			GhostPlayerRenderer.submit(context);
		});
	}

	// --- Réception -----------------------------------------------------------------------------------------------------

	/** Tranche du niveau client courant, ou vide hors de la pile. */
	static OptionalInt currentSlice() {
		ClientLevel level = Minecraft.getInstance().level;
		return level == null ? OptionalInt.empty() : SpaceSliceLevels.indexOf(level);
	}

	/** La tranche source est voisine de la tranche courante, boucle comprise (le serveur n'envoie que celles-là). */
	private static boolean adjacent(int source) {
		OptionalInt current = currentSlice();
		return current.isPresent() && ClientSlices.adjacent(source, current.getAsInt());
	}

	private static void onContents(GhostShipContentsPayload payload) {
		if (!adjacent(payload.sourceSlice())) {
			return;
		}
		ShipBlockStorage storage;
		try {
			storage = payload.decode();
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.warn("Fantôme {} : contenu illisible, ignoré ({})", payload.shipId(), e.toString());
			return;
		}
		contentsReceived++;
		contentBytesReceived += payload.blocks().length;
		GhostShip ghost = SHIPS.get(payload.shipId());
		if (ghost != null && ghost.sourceSlice == payload.sourceSlice()) {
			ghost.replaceContents(storage, payload.seedOrigin());
			ghost.lastHeard = clientTicks;
			ghost.awaitingUntil = -1;
			ghost.provisional = false;
			return;
		}
		if (ghost != null && ghost.provisional && ghost.seedOrigin.equals(payload.seedOrigin())
			&& ClientSlices.adjacent(ghost.sourceSlice, payload.sourceSlice())) {
			// Le vaisseau a passé la frontière et son fantôme provisoire est à l'écran : le fantôme du serveur reprend ses sections
			// et sa file de poses telle qu'elle est lue maintenant (pas celle, plus ancienne, du vaisseau garé).
			GhostShip next = new GhostShip(payload.shipId(), payload.sourceSlice(), storage, payload.seedOrigin());
			next.lastHeard = clientTicks;
			lastAdoptedSections = next.mesh.adopt(ghost.mesh, ghost.storage, storage);
			next.continueTimeline(ghost);
			adoptedFromReal++;
			PARKED.remove(payload.shipId());
			SHIPS.put(next.id, next);
			return;
		}
		if (ghost == null && SHIPS.size() >= MAX_SHIPS) {
			return;
		}
		ghost = new GhostShip(payload.shipId(), payload.sourceSlice(), storage, payload.seedOrigin());
		ghost.lastHeard = clientTicks;
		Parked parked = takeParked(payload.shipId(), payload.seedOrigin(), payload.sourceSlice());
		if (parked != null) {
			// Le vaisseau vient de quitter le niveau (passage) : sections et file de poses reprises, converties dans son nouveau repère.
			lastAdoptedSections = ghost.mesh.adopt(parked.mesh(), parked.storage(), storage);
			ghost.restoreTimeline(parked.timeline().shifted(ClientSlices.offset(parked.slice(), payload.sourceSlice(),
				referenceY(parked.timeline()))));
			adoptedFromReal++;
		} else {
			ghost.mesh.markAllDirty(storage);
		}
		SHIPS.put(ghost.id, ghost);
	}

	private static void onDelta(GhostShipDeltaPayload payload) {
		GhostShip ghost = SHIPS.get(payload.shipId());
		if (ghost != null) {
			ghost.applyBlockChanges(payload.positions(), payload.states(), payload.paints());
			ghost.lastHeard = clientTicks;
			deltasReceived++;
		}
	}

	private static void onPose(GhostShipPosePayload payload) {
		GhostShip ghost = SHIPS.get(payload.shipId());
		if (ghost != null && ghost.sourceSlice == payload.sourceSlice()) {
			ghost.timeline.add(payload.tick(), new GhostShip.Pose(payload.pose(), payload.velocity(), payload.angularVelocity()));
			ghost.lastHeard = clientTicks;
			ghost.posesReceived++;
			posesReceived++;
		}
	}

	/** Ce que porte ce joueur ; au-delà de {@value #MAX_PLAYERS} joueurs (le serveur en montre moins), rien n'est retenu. */
	private static GhostPlayer.Worn worn(UUID id) {
		// Un fantôme qui attend sa vraie entité a déjà été oublié, mais peut resservir : il garde le même objet.
		GhostPlayer ghost = PLAYERS.get(id);
		GhostPlayer.Worn worn = ghost != null ? ghost.worn : WORN.get(id);
		if (worn == null) {
			worn = new GhostPlayer.Worn();
		}
		if (WORN.size() < MAX_PLAYERS) {
			WORN.put(id, worn);
		}
		return worn;
	}

	private static void onPlayer(GhostPlayerPayload payload) {
		GhostPlayer.Worn worn = worn(payload.playerId());
		if (payload.equipment() != null) {
			worn.equip(payload.equipment());
		}
		GhostPlayer ghost = PLAYERS.get(payload.playerId());
		if (ghost != null && ghost.sourceSlice != payload.sourceSlice()) {
			PLAYERS.remove(payload.playerId());
			ghost = null;
		}
		if (ghost == null) {
			if (!adjacent(payload.sourceSlice()) || PLAYERS.size() >= MAX_PLAYERS) {
				return;
			}
			ghost = new GhostPlayer(payload.playerId(), payload.sourceSlice(), nameOf(payload.playerId()), GHOST_ENTITY_ID_BASE - nextEntityId++,
				worn);
			PLAYERS.put(ghost.id, ghost);
		}
		ghost.timeline.add(payload.tick(), GhostPlayer.Pose.of(payload));
		if (payload.equipment() != null) {
			ghost.wornChanged();
		}
		ghost.lastHeard = clientTicks;
		ghost.awaitingUntil = -1;
		playerUpdatesReceived++;
	}

	private static void onPlayerLook(GhostPlayerLookPayload payload) {
		worn(payload.playerId()).dress(payload.look(), payload.status());
		GhostPlayer ghost = PLAYERS.get(payload.playerId());
		if (ghost != null) {
			ghost.wornChanged();
		}
	}

	/** Nom du joueur dans la liste des joueurs (commune à toutes les dimensions), pour son profil ; « ? » s'il n'y est pas. */
	private static String nameOf(UUID id) {
		ClientPacketListener connection = Minecraft.getInstance().getConnection();
		PlayerInfo info = connection == null ? null : connection.getPlayerInfo(id);
		return info == null ? "?" : info.getProfile().name();
	}

	private static void onRemove(GhostRemovePayload payload) {
		removesReceived++;
		boolean entered = payload.reason() == GhostRemovePayload.ENTERED;
		if (payload.kind() == GhostRemovePayload.SHIP) {
			GhostShip ghost = SHIPS.get(payload.id());
			if (ghost != null && entered) {
				ghost.awaitingUntil = clientTicks + GhostSettings.CLIENT_AWAIT_REAL_TICKS;
			} else {
				SHIPS.remove(payload.id());
			}
		} else {
			// Le serveur renverra tout s'il le montre de nouveau.
			WORN.remove(payload.id());
			GhostPlayer ghost = PLAYERS.get(payload.id());
			if (ghost != null && entered) {
				ghost.awaitingUntil = clientTicks + GhostSettings.CLIENT_AWAIT_REAL_TICKS;
			} else {
				PLAYERS.remove(payload.id());
			}
		}
	}

	// --- Relais ----------------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau réel retiré du niveau client ({@code ClientShipState#setAsideMesh}) : s'il était dans une tranche, son maillage et
	 * sa file de poses sont gardés {@value #PARK_NANOS} ns pour son fantôme éventuel (passage de frontière). Retiré du niveau
	 * courant ({@code removed} : paquet de retrait, pas changement de niveau du client) alors qu'il franchit le seuil, il reste
	 * dessiné en fantôme provisoire jusqu'au fantôme du serveur.
	 *
	 * @param removed entité retirée par le serveur (raison de retrait posée : {@code Entity#isRemoved}), et non déchargée avec le
	 *                niveau que quitte le client
	 */
	public static void park(ShipEntity ship, ShipMesh mesh, ClientShipState.Timeline timeline, boolean removed) {
		OptionalInt slice = SpaceSliceLevels.indexOf(ship.level());
		if (slice.isEmpty() || Double.isNaN(timeline.playbackTick())) {
			return;
		}
		purgeParked();
		PARKED.remove(ship.getUUID());
		PARKED.put(ship.getUUID(), new Parked(ship.getUUID(), slice.getAsInt(), ship.getStorage(), ship.getSeedOrigin(), mesh, timeline,
			System.nanoTime() + PARK_NANOS));
		while (PARKED.size() > MAX_PARKED) {
			Iterator<UUID> oldest = PARKED.keySet().iterator();
			oldest.next();
			oldest.remove();
		}
		if (removed && crossing(timeline) && !SHIPS.containsKey(ship.getUUID()) && SHIPS.size() < MAX_SHIPS && !carriesLocalPlayer(ship)) {
			GhostShip provisional = new GhostShip(ship.getUUID(), slice.getAsInt(), ship.getStorage(), ship.getSeedOrigin());
			provisional.mesh.adopt(mesh, ship.getStorage(), ship.getStorage());
			provisional.restoreTimeline(timeline);
			if (provisional.timeline.ready()) {
				provisional.provisional = true;
				provisional.lastHeard = clientTicks;
				provisional.awaitingUntil = clientTicks + PROVISIONAL_TICKS;
				SHIPS.put(provisional.id, provisional);
				provisionals++;
			}
		}
	}

	/**
	 * Le vaisseau franchit le seuil de passage de sa tranche d'après sa dernière pose reçue (y local, repère de sa tranche) : au
	 * delà de ±{@value SpaceSlices#THRESHOLD}, ou à moins de {@value #PROVISIONAL_BAND} blocs en deçà en s'en éloignant vers
	 * l'extérieur (membre d'un groupe amarré dont le centre de masse passe).
	 */
	static boolean crossing(ClientShipState.Timeline timeline) {
		if (timeline.snapshots().isEmpty()) {
			return false;
		}
		ClientShipState.TimelineSnapshot newest = timeline.snapshots().getLast();
		double y = newest.pose().position().y();
		double beyond = Math.abs(y) - SpaceSlices.THRESHOLD;
		return beyond > 0.0 || beyond > -PROVISIONAL_BAND && y * newest.velocity().y > 0.0;
	}

	/** Le joueur local est à bord (ou tout contre) : il change de tranche avec le vaisseau, qui n'a pas à rester en fantôme. */
	private static boolean carriesLocalPlayer(ShipEntity ship) {
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.player == null || minecraft.level != ship.level()
			|| ship.getWorldBounds().inflate(ABOARD_MARGIN).contains(minecraft.player.position());
	}

	/** Y local de la pose la plus récente d'une file de vaisseau réel (repère de sa tranche) : la frontière dont il est proche. */
	private static double referenceY(ClientShipState.Timeline timeline) {
		if (!timeline.snapshots().isEmpty()) {
			return timeline.snapshots().getLast().pose().position().y();
		}
		return timeline.current() == null ? 0.0 : timeline.current().position().y();
	}

	private static @Nullable Parked takeParked(UUID id, BlockPos seedOrigin, int sourceSlice) {
		purgeParked();
		Parked parked = PARKED.get(id);
		if (parked == null || !parked.seedOrigin().equals(seedOrigin)
			|| parked.slice() != sourceSlice && !ClientSlices.adjacent(parked.slice(), sourceSlice)) {
			return null;
		}
		PARKED.remove(id);
		return parked;
	}

	private static void purgeParked() {
		if (!PARKED.isEmpty()) {
			long now = System.nanoTime();
			PARKED.values().removeIf(parked -> parked.expiresAt() - now < 0L);
		}
	}

	/**
	 * Premier contenu d'un vrai vaisseau ({@code ClientShipState#onContentsReplaced}) : si son fantôme est là (même vaisseau, même
	 * origine des graines, tranche source voisine, boucle comprise, ou la même), son maillage est repris section par section et
	 * sa file de poses, convertie dans le repère du niveau, continue l'interpolation ; le fantôme disparaît. Faux sinon.
	 */
	public static boolean handOverToReal(ShipEntity ship, ClientShipState state) {
		GhostShip ghost = SHIPS.get(ship.getUUID());
		OptionalInt slice = SpaceSliceLevels.indexOf(ship.level());
		if (ghost == null || slice.isEmpty() || !ghost.seedOrigin.equals(ship.getSeedOrigin())
			|| ghost.sourceSlice != slice.getAsInt() && !ClientSlices.adjacent(ghost.sourceSlice, slice.getAsInt())) {
			return false;
		}
		lastHandoverReusedSections = state.mesh().adopt(ghost.mesh, ghost.storage, ship.getStorage());
		lastHandoverTotalSections = ship.getStorage().sectionKeys().size();
		if (ghost.timeline.ready()) {
			state.importTimeline(ship, ghost.toClientTimeline(slice.getAsInt()));
		}
		SHIPS.remove(ghost.id);
		handovers++;
		return true;
	}

	// --- Tick et niveau --------------------------------------------------------------------------------------------------

	static void tick(ClientLevel level) {
		clientTicks++;
		OptionalInt slice = SpaceSliceLevels.indexOf(level);
		if (slice.isEmpty()) {
			SHIPS.clear();
			PLAYERS.clear();
			WORN.clear();
			return;
		}
		Iterator<GhostShip> ships = SHIPS.values().iterator();
		while (ships.hasNext()) {
			GhostShip ghost = ships.next();
			if (ghost.awaitingUntil >= 0 ? clientTicks > ghost.awaitingUntil || realShipShown(level, ghost.id)
				: clientTicks - ghost.lastHeard > GhostSettings.CLIENT_TIMEOUT_TICKS) {
				if (ghost.awaitingUntil < 0) {
					timeouts++;
				} else if (ghost.provisional && clientTicks > ghost.awaitingUntil) {
					provisionalsExpired++;
				}
				ships.remove();
				continue;
			}
			ghost.timeline.advance();
			ghost.sampleLight(level, slice.getAsInt());
		}
		Iterator<GhostPlayer> players = PLAYERS.values().iterator();
		while (players.hasNext()) {
			GhostPlayer ghost = players.next();
			if (ghost.awaitingUntil >= 0 ? clientTicks > ghost.awaitingUntil || level.getPlayerByUUID(ghost.id) != null
				: clientTicks - ghost.lastHeard > GhostSettings.CLIENT_TIMEOUT_TICKS) {
				if (ghost.awaitingUntil < 0) {
					timeouts++;
				}
				players.remove();
				continue;
			}
			ghost.timeline.advance();
			ghost.tickAnimation();
		}
	}

	/** La vraie entité du vaisseau est dans le niveau et a de la géométrie (relais fait par un autre chemin que le fantôme). */
	private static boolean realShipShown(Level level, UUID id) {
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (ship.getUUID().equals(id) && ship.getClientExtension() instanceof ClientShipState state && !state.mesh().sections().isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Changement de niveau : hors de la pile, tout disparaît ; sinon les fantômes de la tranche où l'on arrive attendent leur vraie
	 * entité, ceux d'une tranche voisine (boucle comprise) restent (le serveur les tient à jour), les autres disparaissent.
	 */
	private static void onLevelChange(ClientLevel level) {
		OptionalInt slice = level == null ? OptionalInt.empty() : SpaceSliceLevels.indexOf(level);
		if (slice.isEmpty()) {
			SHIPS.clear();
			PLAYERS.clear();
			WORN.clear();
			return;
		}
		int current = slice.getAsInt();
		SHIPS.values().removeIf(ghost -> !keep(ghost.sourceSlice, current, () -> ghost.awaitingUntil = clientTicks + GhostSettings.CLIENT_AWAIT_REAL_TICKS));
		PLAYERS.values().removeIf(ghost -> !keep(ghost.sourceSlice, current,
			() -> ghost.awaitingUntil = clientTicks + GhostSettings.CLIENT_AWAIT_REAL_TICKS));
	}

	private static boolean keep(int source, int current, Runnable awaitReal) {
		if (source == current) {
			awaitReal.run();
			return true;
		}
		return ClientSlices.adjacent(source, current);
	}

	private static void clear() {
		SHIPS.clear();
		PLAYERS.clear();
		WORN.clear();
		PARKED.clear();
	}

	/** Comme si le serveur s'était tu trop longtemps : les joueurs fantômes disparaissent au prochain tick (tests). */
	@VisibleForTesting
	public static void expirePlayers() {
		PLAYERS.values().forEach(ghost -> ghost.lastHeard = clientTicks - GhostSettings.CLIENT_TIMEOUT_TICKS);
	}

	// --- Continuité visuelle (tests) ----------------------------------------------------------------------------------------

	private static @Nullable UUID watched;
	private static long previousExtractionNanos;
	/** Images extraites depuis {@link #watch} : avec le vaisseau suivi dessiné en vrai, en fantôme, ou ni l'un ni l'autre. */
	public static int watchedFrames;
	public static int watchedFramesReal;
	public static int watchedFramesGhost;
	public static int watchedFramesMissing;

	/**
	 * Suit un vaisseau image par image (tests de relais au passage d'une frontière) : à chaque fin d'extraction, il compte comme
	 * dessiné s'il l'a été en vrai (maillage non vide mis à jour pendant cette extraction, donc à l'écran) ou en fantôme. Null :
	 * plus de suivi. Remet les compteurs à zéro.
	 */
	public static void watch(@Nullable UUID id) {
		watched = id;
		watchedFrames = 0;
		watchedFramesReal = 0;
		watchedFramesGhost = 0;
		watchedFramesMissing = 0;
	}

	private static void updateWatch(@Nullable ClientLevel level) {
		long now = System.nanoTime();
		UUID id = watched;
		if (id != null && level != null) {
			boolean ghost = GhostShipRenderer.drew(id);
			boolean real = false;
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (ship.getUUID().equals(id) && ship.getClientExtension() instanceof ClientShipState state && !state.mesh().sections().isEmpty()
					&& state.mesh().lastUpdateNanos() > previousExtractionNanos) {
					real = true;
				}
			}
			watchedFrames++;
			watchedFramesReal += real ? 1 : 0;
			watchedFramesGhost += ghost ? 1 : 0;
			watchedFramesMissing += real || ghost ? 0 : 1;
		}
		previousExtractionNanos = now;
	}

	/**
	 * Mesures cumulées du dessin des fantômes : images avec au moins un vaisseau fantôme, temps d'extraction (ns), d'émission
	 * (ns, rappels de géométrie) et de maillage (ns, passes d'image), quads émis ; images avec au moins un joueur fantôme, temps
	 * d'extraction, joueurs extraits, orientations libres appliquées, joueurs dessinés dans un poste reconnu.
	 */
	public record RenderStats(long shipFrames, long shipExtractNanos, long shipEmitNanos, long shipMeshNanos, long shipQuads, long playerFrames,
		long playerExtractNanos, long playersExtracted, long freeOrientationApplied, long seatedAtPost) {
	}

	public static RenderStats renderStats() {
		return new RenderStats(GhostShipRenderer.frames, GhostShipRenderer.extractNanos, GhostShipRenderer.emitNanos, GhostShipRenderer.meshNanos,
			GhostShipRenderer.emittedQuads, GhostPlayerRenderer.frames, GhostPlayerRenderer.extractNanos, GhostPlayerRenderer.extractedPlayers,
			GhostPlayerRenderer.freeOrientationApplied, GhostPlayerRenderer.seatedAtPost);
	}

	// --- Lecture (rendu, tests) -------------------------------------------------------------------------------------------

	static Collection<GhostShip> ships() {
		return Collections.unmodifiableCollection(SHIPS.values());
	}

	static Collection<GhostPlayer> players() {
		return Collections.unmodifiableCollection(PLAYERS.values());
	}

	static @Nullable GhostShip ship(UUID id) {
		return SHIPS.get(id);
	}

	/**
	 * Vue d'un vaisseau fantôme (tests) : tranche source, pose courante dans le repère de l'observateur, sections, attente,
	 * poses reçues du serveur pour ce fantôme et vitesse (m/s) de la plus récente en file (celle que l'extrapolation suivrait).
	 */
	public record ShipView(UUID id, int sourceSlice, double x, double y, double z, int blocks, int sections, int framesWithoutGeometry,
		boolean awaitingReal, int posesReceived, Vec3 latestVelocity) {
	}

	/**
	 * Vue d'un joueur fantôme (tests) : tranche source, pieds dans le repère de l'observateur, drapeaux de pose, tenue, équipement et pose
	 * de vol dessinés.
	 */
	public record PlayerView(UUID id, int sourceSlice, double x, double y, double z, int flags, boolean awaitingReal, @Nullable SuitLook look,
		List<ItemStack> equipment, FlightMotion.@Nullable Pose flight) {
	}

	/** Maillages des vaisseaux fantômes à jour (tests ; un fantôme hors du champ n'avance pas). */
	public static boolean settled() {
		for (GhostShip ghost : SHIPS.values()) {
			if (!ghost.mesh.isSettled()) {
				return false;
			}
		}
		return true;
	}

	/** Vaisseaux fantômes affichables (pose reçue), dans le repère de la tranche courante. */
	public static List<ShipView> shipViews() {
		OptionalInt slice = currentSlice();
		List<ShipView> views = new ArrayList<>();
		for (GhostShip ghost : SHIPS.values()) {
			if (!ghost.timeline.ready() || slice.isEmpty()) {
				continue;
			}
			Vector3dc position = ghost.currentPose(slice.getAsInt()).position();
			GhostShip.Pose newest = ghost.timeline.newest();
			views.add(new ShipView(ghost.id, ghost.sourceSlice, position.x(), position.y(), position.z(), ghost.storage.blockCount(),
				ghost.mesh.sections().size(), ghost.mesh.framesWithoutGeometry(), ghost.awaitingUntil >= 0, ghost.posesReceived,
				newest == null ? ghost.timeline.current().velocity() : newest.velocity()));
		}
		return views;
	}

	/** Joueurs fantômes affichables (pose reçue), dans le repère de la tranche courante. */
	public static List<PlayerView> playerViews() {
		OptionalInt slice = currentSlice();
		List<PlayerView> views = new ArrayList<>();
		for (GhostPlayer ghost : PLAYERS.values()) {
			if (!ghost.timeline.ready() || slice.isEmpty()) {
				continue;
			}
			GhostPlayer.Pose pose = ghost.timeline.current();
			views.add(new PlayerView(ghost.id, ghost.sourceSlice, pose.x(), pose.y() + ghost.offsetTo(slice.getAsInt()), pose.z(), pose.flags(),
				ghost.awaitingUntil >= 0, ghost.shownLook(), ghost.shownEquipment(), ghost.flight));
		}
		return views;
	}
}
