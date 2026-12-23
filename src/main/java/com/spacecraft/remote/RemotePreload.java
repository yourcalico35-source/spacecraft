package com.spacecraft.remote;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.link.PowerLinks;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.payload.RemoteListPayload;
import com.spacecraft.remote.camera.CameraDirectory;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraSettings;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Préparation d'un drone avant sa prise en main (REMOTE_CONTROL_DESIGN, lot 3, étape 6), sur le modèle d'{@code OrbitPreload} :
 * <ol>
 *   <li><b>Recherche</b> (drone hors zone, {@link #join}) : ticket {@code spacecraft:remote_preload} ({@link #TICKET}, chargement
 *       seul, sans simulation) de rayon {@value #RADIUS} au chunk de sa dernière position connue (registre des vaisseaux, sinon son
 *       antenne au registre GPS) ; on attend que le vaisseau soit chargé ({@code level.getEntity(uuid)}).</li>
 *   <li><b>Mise en route</b> (drone chargé mais hors des chunks simulés : chargé par la vue d'un joueur, ou tout juste par la
 *       recherche ; {@link #warmUp}) : un chunk seulement chargé ne fait pas tiquer le vaisseau, et ses blocs ne savent ni leur
 *       énergie ni l'état de leur antenne (relus à chaque tick) ; ticket {@code spacecraft:remote_warmup} ({@link #WARMUP},
 *       simulation, rayon de simulation d'un vaisseau) et chargement autour du vaisseau, jusqu'à {@value #WARMUP_TICKS} ticks
 *       simulés du vaisseau.</li>
 *   <li><b>Prise en main</b> : par {@link RemoteSessions#take}, qui vérifie tout sur l'état réel (la session pose alors les tickets
 *       du drone) ; tickets de la préparation rendus aussitôt après. Un drone joint sans commande désignée : sa seule commande à
 *       distance ; s'il en a plusieurs, la liste est renvoyée au joueur pour qu'il choisisse.</li>
 * </ol>
 * Bornes (contre un chargeur de chunks) : seulement un drone joignable par le joueur ({@link RemoteCandidates#candidate} : droits
 * d'abord, antenne active qui couvre le corps) ; une préparation à la fois par joueur, {@value #WAIT_TICKS} ticks au plus (recherche
 * et mise en route comprises), puis {@value #COOLDOWN_TICKS} ticks d'attente avant la suivante ; tout est rendu au départ du joueur,
 * à son changement de niveau et à l'arrêt du serveur. Coût : rien sans préparation (une table vide). Thread du serveur.
 *
 * <p><b>Station hors zone</b> (lot 6B, « Joindre » de la liste des caméras, {@link #joinStation}) : même ticket de recherche, de rayon
 * {@value #STATION_RADIUS}, au chunk de son antenne, mêmes bornes ; une fois sa grille connue et son réseau résolu
 * ({@value #WARMUP_TICKS} ticks), la liste des caméras est renvoyée au joueur ({@link CameraDirectory#send}) ; le ticket est tenu
 * jusqu'au bout des {@value #WAIT_TICKS} ticks, le temps de choisir une caméra (la vue prend alors son propre ticket).
 */
public final class RemotePreload {
	/** Délai de la préparation entière (ticks) : au-delà, elle échoue. */
	public static final int WAIT_TICKS = 100;
	/** Attente entre deux préparations d'un joueur (ticks) : 5 s. */
	public static final int COOLDOWN_TICKS = 100;
	/** Rayon (chunks) du ticket de recherche. */
	public static final int RADIUS = 1;
	/** Rayon (chunks) du ticket de préparation d'une station hors zone (lot 6B). */
	public static final int STATION_RADIUS = 2;
	/** Ticks simulés du vaisseau avant la prise en main (énergie et antennes relues au moins une fois). */
	public static final int WARMUP_TICKS = 2;
	private static final int REFRESH_INTERVAL = 20;

	/** Recherche : chargement seul, sans persistance ; expire de lui-même si la préparation disparaît sans le rendre. */
	public static final TicketType TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("remote_preload"),
		new TicketType(WAIT_TICKS, TicketType.FLAG_LOADING));
	/** Mise en route : simulation seule (le chargement vient de {@link #TICKET}), sans persistance. */
	public static final TicketType WARMUP = Registry.register(BuiltInRegistries.TICKET_TYPE, SpaceCraft.id("remote_warmup"),
		new TicketType(40L, TicketType.FLAG_SIMULATION));

	/** Issue d'une demande. */
	public enum Outcome {
		/** Session commencée tout de suite (drone chargé et simulé). */
		STARTED,
		/** Préparation en cours : la prise en main suivra. */
		PREPARING,
		/** Refusée (message envoyé au joueur). */
		REFUSED
	}

	/**
	 * Préparation d'un joueur : drone visé, commande désignée (null : à choisir), ou station hors zone ({@code station} : position monde
	 * de son antenne, {@code ship} null) ; tickets tenus.
	 */
	private static final class Pending {
		final ServerPlayer player;
		final @Nullable UUID ship;
		final @Nullable BlockPos control;
		final @Nullable BlockPos station;
		final ServerLevel level;
		final long started;
		@Nullable ChunkPos searchChunk;
		int searchRadius = RADIUS;
		@Nullable ChunkPos warmChunk;
		@Nullable ShipEntity found;
		int warmTicks;
		long refreshed;
		/** Station : liste des caméras renvoyée. */
		boolean listed;

		Pending(ServerPlayer player, @Nullable UUID ship, @Nullable BlockPos control, @Nullable BlockPos station, ServerLevel level,
			long started) {
			this.player = player;
			this.ship = ship;
			this.control = control;
			this.station = station;
			this.level = level;
			this.started = started;
			this.refreshed = started;
		}
	}

	private static final Map<UUID, Pending> PENDING = new HashMap<>();
	/** Tick serveur à partir duquel un joueur peut préparer de nouveau. */
	private static final Map<UUID, Long> COOLDOWN = new HashMap<>();

	private RemotePreload() {
	}

	public static void initialize() {
		ServerTickEvents.END_SERVER_TICK.register(RemotePreload::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> cancel(handler.player));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			PENDING.clear();
			COOLDOWN.clear();
		});
	}

	/** Le joueur a-t-il une préparation en cours ? */
	public static boolean isPending(ServerPlayer player) {
		return !PENDING.isEmpty() && PENDING.containsKey(player.getUUID());
	}

	/** Préparations en cours (tests). */
	public static int pendingCount() {
		return PENDING.size();
	}

	/**
	 * Joindre le drone {@code ship} (opération JOIN) : chargé et simulé, prise en main tout de suite ; chargé mais pas simulé, mise en
	 * route ; hors zone, recherche puis mise en route. Refus : drone inconnu, hors de portée ou que le joueur n'a pas le droit de
	 * commander (refus générique, sans nom), vue déportée coupée pour un drone hors zone, préparation déjà en cours ou trop récente.
	 */
	public static Outcome join(ServerPlayer player, UUID ship) {
		if (!RemoteSettings.enabled()) {
			RemoteMessages.tell(player, RemoteRules.Refusal.DISABLED.message(Component.empty()));
			return Outcome.REFUSED;
		}
		if (busy(player)) {
			return Outcome.REFUSED;
		}
		RemoteCandidates.Candidate candidate = RemoteCandidates.candidate(player, ship);
		if (candidate == null) {
			RemoteMessages.tell(player, RemoteRules.Refusal.DRONE_UNAVAILABLE.message(Component.empty()));
			return Outcome.REFUSED;
		}
		ShipEntity loaded = candidate.loaded();
		if (loaded != null) {
			if (simulated(loaded)) {
				return takeJoined(player, loaded) ? Outcome.STARTED : Outcome.REFUSED;
			}
			return begin(player, ship, null, loaded, null) ? Outcome.PREPARING : Outcome.REFUSED;
		}
		if (!RemoteSettings.farView()) {
			// Un drone hors zone est hors de la vue du corps (les chunks de sa vue sont chargés) ; droits déjà établis : nommé.
			RemoteMessages.tell(player, RemoteRules.Refusal.OUT_OF_VIEW.message(Component.literal(candidate.name())));
			return Outcome.REFUSED;
		}
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(candidate.position()));
		return begin(player, ship, null, null, chunk) ? Outcome.PREPARING : Outcome.REFUSED;
	}

	/**
	 * Prise en main d'un drone chargé dont le vaisseau n'est pas simulé (opération TAKE) : mise en route, puis
	 * {@link RemoteSessions#take} depuis la commande {@code control}. Mêmes bornes que {@link #join} ; un drone que le joueur ne peut
	 * pas joindre passe directement par {@link RemoteSessions#take}, qui le refuse avec le message attendu.
	 */
	public static Outcome warmUp(ServerPlayer player, ShipEntity ship, BlockPos control) {
		if (!RemoteSettings.enabled() || RemoteCandidates.candidate(player, ship.getUUID()) == null) {
			return RemoteSessions.take(player, ship, control).accepted() ? Outcome.STARTED : Outcome.REFUSED;
		}
		if (busy(player)) {
			return Outcome.REFUSED;
		}
		return begin(player, ship.getUUID(), control, ship, null) ? Outcome.PREPARING : Outcome.REFUSED;
	}

	/**
	 * « Joindre » la station hors zone dont l'antenne est désignée par {@code antenna} (lot 6B, liste des caméras) : chargement de ses
	 * chunks autour de l'antenne, puis la liste des caméras renvoyée. Station déjà chargée : liste renvoyée tout de suite. Refus : vues
	 * liées ou vue lointaine coupées, antenne inconnue, éteinte, hors de portée du corps ou d'une station que le joueur ne peut pas
	 * voir (refus générique, sans nom), préparation déjà en cours ou trop récente.
	 */
	public static Outcome joinStation(ServerPlayer player, CameraRef antenna) {
		if (!CameraSettings.linkedViews()) {
			RemoteMessages.tell(player, Component.translatable(CameraViews.Refusal.LINK_DISABLED.messageKey()));
			return Outcome.REFUSED;
		}
		if (!RemoteSettings.farView()) {
			RemoteMessages.tell(player, Component.translatable(CameraViews.Refusal.OUT_OF_VIEW.messageKey()));
			return Outcome.REFUSED;
		}
		ServerLevel level = player.level();
		GpsRegistry registry = GpsRegistry.get(level.getServer());
		GpsEntry entry = antenna instanceof CameraRef.World world && world.dimension() == level.dimension()
			? registry.get(GpsEntry.Key.world(world.dimension(), world.pos())) : null;
		if (entry == null || entry.kind() != TransmitterKind.ANTENNA || !entry.active() || entry.position().distanceTo(player.position()) > entry.range()
			|| !CameraDirectory.farStationAllowed(player, level, registry.stationOwner(entry.key()), ShipOwnership.protectionActive(level.getServer()))) {
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.camera.join.unavailable"));
			return Outcome.REFUSED;
		}
		BlockPos pos = entry.pos();
		if (stationLoaded(level, pos)) {
			resolveUnknownPower(level, pos);
			// Même porte que LIST (revue du lot 6B, I-1) : une jointure d'une station chargée ne contourne pas le débit de la liste.
			if (!RemoteServerHandlers.sendCameraList(player)) {
				RemoteMessages.tell(player, Component.translatable("message.spacecraft.camera.join.wait"));
				return Outcome.REFUSED;
			}
			return Outcome.STARTED;
		}
		if (busy(player)) {
			return Outcome.REFUSED;
		}
		Pending pending = new Pending(player, null, null, pos, level, now(player));
		pending.searchChunk = ChunkPos.containing(pos);
		pending.searchRadius = STATION_RADIUS;
		SharedTickets.acquire(level, TICKET, pending.searchChunk, STATION_RADIUS);
		PENDING.put(player.getUUID(), pending);
		RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.join.linking"));
		return Outcome.PREPARING;
	}

	/**
	 * La station de l'antenne {@code pos} est-elle prête à être listée ? Sans rien charger : chunk de l'antenne chargé ; block entity de
	 * l'antenne en service, dans la grille connue à sa position ; aucune block entity en attente de la reconstruction de cette grille
	 * (revue du lot 7, B-1 : des chunks revenus avant la dissolution de l'ancienne grille rendent des block entities neuves, sans grille
	 * jusqu'à la suivante ; listée trop tôt, la station viendrait sans ses caméras, et la liste ne serait plus renvoyée) ; complète dans la
	 * zone chargée par la jointure.
	 */
	private static boolean stationLoaded(ServerLevel level, BlockPos pos) {
		if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
			return false;
		}
		StaticGridManager manager = StaticGridManager.get(level);
		StaticGrid grid = manager.gridAt(pos);
		if (grid == null || !(level.getBlockEntity(pos) instanceof TransmitterBlockEntity antenna) || antenna.isRemoved()) {
			return false;
		}
		GridContext context = antenna.gridContext();
		if (context == null || context.grid() != grid || manager.awaitsRebuild(grid)) {
			return false;
		}
		// Complète dans la zone chargée par la jointure : une station à cheval sur deux chunks, dont le second arrive un peu plus tard
		// (caméra au bord), serait sinon listée sans ses caméras de ce chunk ; elle est refaite quand il arrive.
		return !grid.stopsNear(ChunkPos.containing(pos), STATION_RADIUS);
	}

	/**
	 * Station en préparation : liste renvoyée une fois sa grille connue, complète dans la zone chargée, depuis {@value #WARMUP_TICKS}
	 * ticks d'affilée (réseau résolu, caméras alimentées ; compte remis à zéro dès qu'elle ne l'est plus, revue du lot 8) ; ticket tenu
	 * jusqu'au bout des {@value #WAIT_TICKS} ticks, puis rendu (délai sans liste : annoncé).
	 */
	private static void stepStation(Pending pending, long now) {
		ServerPlayer player = pending.player;
		if (!pending.listed) {
			if (!stationLoaded(pending.level, pending.station)) {
				pending.warmTicks = 0;
			} else if (++pending.warmTicks >= WARMUP_TICKS) {
				pending.listed = true;
				resolveUnknownPower(pending.level, pending.station);
				CameraDirectory.send(player);
			}
		}
		if (now - pending.started >= WAIT_TICKS) {
			finish(pending, true);
			releaseTickets(pending);
			if (!pending.listed) {
				RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.join.timeout"));
			}
			return;
		}
		if (now - pending.refreshed >= REFRESH_INTERVAL && pending.searchChunk != null) {
			pending.refreshed = now;
			SharedTickets.refresh(pending.level, TICKET, pending.searchChunk, pending.searchRadius);
		}
	}

	/**
	 * Station figée d'une sauvegarde d'avant le lot 6B (revue du lot 7) : une antenne ou une caméra de la grille de l'antenne {@code pos}
	 * ne sait pas son dernier état d'alimentation (clé absente : inconnu, pas éteint) et ne tique pas ; son réseau est alors résolu une
	 * fois (un tick d'énergie), qui le leur apprend, avec ses grilles reliées comme à chaque tick ({@link PowerLinks#resolve}, revue du
	 * lot 8 : une station alimentée par un vaisseau amarré l'apprend aussi). Sans effet sur une station simulée (son réseau se résout à
	 * chaque tick) ou connue.
	 */
	private static void resolveUnknownPower(ServerLevel level, BlockPos pos) {
		StaticGrid grid = StaticGridManager.get(level).gridAt(pos);
		if (grid == null) {
			return;
		}
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			boolean unknown = blockEntity instanceof TransmitterBlockEntity antenna && !antenna.lastPoweredKnown()
				|| blockEntity instanceof CameraBlockEntity camera && !camera.lastPoweredKnown();
			if (unknown && blockEntity.unsimulatedInWorld()) {
				PowerLinks.resolve(level, grid, level.getServer().getTickCount());
				return;
			}
		}
	}

	/** Le vaisseau est-il simulé (chunk en tick d'entités) : ses blocs savent leur énergie et leurs antennes ? */
	public static boolean simulated(ShipEntity ship) {
		return ship.level() instanceof ServerLevel level && level.isPositionEntityTicking(ship.blockPosition());
	}

	/** Préparation en cours ou trop récente : message, vrai. */
	private static boolean busy(ServerPlayer player) {
		if (PENDING.containsKey(player.getUUID())) {
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.join.busy"));
			return true;
		}
		Long until = COOLDOWN.get(player.getUUID());
		if (until != null && now(player) < until) {
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.join.wait"));
			return true;
		}
		return false;
	}

	private static boolean begin(ServerPlayer player, UUID ship, @Nullable BlockPos control, @Nullable ShipEntity loaded,
		@Nullable ChunkPos searchChunk) {
		ServerLevel level = player.level();
		Pending pending = new Pending(player, ship, control, null, level, now(player));
		if (searchChunk != null) {
			pending.searchChunk = searchChunk;
			SharedTickets.acquire(level, TICKET, searchChunk, RADIUS);
		}
		if (loaded != null) {
			startWarmUp(pending, loaded);
		}
		PENDING.put(player.getUUID(), pending);
		RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.join.linking"));
		return true;
	}

	/** Vaisseau chargé : tickets de mise en route autour de lui (chargement, puis simulation). */
	private static void startWarmUp(Pending pending, ShipEntity ship) {
		ChunkPos chunk = ChunkPos.containing(ship.blockPosition());
		SharedTickets.acquire(pending.level, TICKET, chunk, ShipChunkTicket.MIN_LOAD_RADIUS);
		SharedTickets.acquire(pending.level, WARMUP, chunk, ShipChunkTicket.SIMULATION_RADIUS);
		pending.found = ship;
		pending.warmChunk = chunk;
		pending.warmTicks = 0;
	}

	private static void tick(MinecraftServer server) {
		if (PENDING.isEmpty()) {
			return;
		}
		for (Pending pending : new ArrayList<>(PENDING.values())) {
			step(pending);
		}
	}

	private static void step(Pending pending) {
		ServerPlayer player = pending.player;
		long now = now(player);
		if (player.isRemoved() || player.hasDisconnected() || player.level() != pending.level) {
			finish(pending, false);
			return;
		}
		if (pending.station != null) {
			stepStation(pending, now);
			return;
		}
		ShipEntity ship = pending.found;
		if (ship == null && pending.ship != null && pending.level.getEntity(pending.ship) instanceof ShipEntity loaded && !loaded.isRemoved() && !loaded.isUnreadable()) {
			startWarmUp(pending, loaded);
			ship = loaded;
		}
		if (ship != null && ship.isRemoved()) {
			// Retiré pendant la mise en route (déchargé, rangé, détruit) : peut-être rechargé sous une autre instance.
			releaseWarmUp(pending);
			ship = null;
		}
		if (ship != null && simulated(ship) && ++pending.warmTicks >= WARMUP_TICKS) {
			// Session d'abord (elle pose les tickets du drone), tickets de la préparation ensuite : aucun chunk n'est lâché entre les deux.
			finish(pending, true);
			if (pending.control != null) {
				RemoteSessions.take(player, ship, pending.control);
			} else {
				takeJoined(player, ship);
			}
			releaseTickets(pending);
			return;
		}
		if (now - pending.started >= WAIT_TICKS) {
			finish(pending, true);
			releaseTickets(pending);
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.join.timeout"));
			return;
		}
		if (now - pending.refreshed >= REFRESH_INTERVAL) {
			pending.refreshed = now;
			if (pending.searchChunk != null) {
				SharedTickets.refresh(pending.level, TICKET, pending.searchChunk, pending.searchRadius);
			}
			if (pending.warmChunk != null) {
				SharedTickets.refresh(pending.level, TICKET, pending.warmChunk, ShipChunkTicket.MIN_LOAD_RADIUS);
				SharedTickets.refresh(pending.level, WARMUP, pending.warmChunk, ShipChunkTicket.SIMULATION_RADIUS);
			}
		}
	}

	/**
	 * Prise en main d'un drone joint sans commande désignée : sa seule commande à distance prenable, cherchée dans sa construction
	 * (un drone amarré au porteur joint : revue du lot 3, M-d) ; aucune, refus nommé (droits établis) ; plusieurs, la liste au joueur
	 * pour qu'il choisisse, sous le débit des listes ({@code REMOTE_LIST}, M-c : un JOIN ne contourne pas la limite de LIST). Vrai
	 * si une session a commencé.
	 */
	private static boolean takeJoined(ServerPlayer player, ShipEntity ship) {
		List<RemoteCandidates.Control> controls = RemoteCandidates.controls(player, ship);
		if (controls.size() == 1) {
			RemoteCandidates.Control control = controls.getFirst();
			return RemoteSessions.take(player, control.ship(), control.pos()).accepted();
		}
		if (controls.isEmpty()) {
			RemoteMessages.tell(player, RemoteRules.Refusal.NOT_A_REMOTE_CONTROL.message(ship.getName()));
			return false;
		}
		if (RateLimits.tryConsume(player, RateLimits.Channel.REMOTE_LIST, RemoteServerHandlers.LIST_PER_SECOND)
			&& ServerPlayNetworking.canSend(player, RemoteListPayload.TYPE)) {
			ServerPlayNetworking.send(player, new RemoteListPayload(RemoteCandidates.list(player)));
		}
		RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.join.choose", ship.getName()));
		return false;
	}

	/** Préparation retirée (tickets rendus à part) ; {@code cooldown} : attente avant la suivante. */
	private static void finish(Pending pending, boolean cooldown) {
		PENDING.remove(pending.player.getUUID());
		if (cooldown) {
			COOLDOWN.put(pending.player.getUUID(), now(pending.player) + COOLDOWN_TICKS);
		} else {
			releaseTickets(pending);
		}
	}

	private static void releaseTickets(Pending pending) {
		if (pending.searchChunk != null) {
			SharedTickets.release(pending.level, TICKET, pending.searchChunk, pending.searchRadius);
			pending.searchChunk = null;
		}
		releaseWarmUp(pending);
	}

	private static void releaseWarmUp(Pending pending) {
		if (pending.warmChunk != null) {
			SharedTickets.release(pending.level, TICKET, pending.warmChunk, ShipChunkTicket.MIN_LOAD_RADIUS);
			SharedTickets.release(pending.level, WARMUP, pending.warmChunk, ShipChunkTicket.SIMULATION_RADIUS);
			pending.warmChunk = null;
		}
		pending.found = null;
	}

	/** Préparation du joueur abandonnée (départ) : tickets rendus. */
	private static void cancel(ServerPlayer player) {
		Pending pending = PENDING.isEmpty() ? null : PENDING.get(player.getUUID());
		if (pending != null) {
			finish(pending, false);
		}
		COOLDOWN.remove(player.getUUID());
	}

	private static long now(ServerPlayer player) {
		return player.level().getServer().getTickCount();
	}
}
