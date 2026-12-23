package com.spacecraft.remote.camera;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.GridIndexes;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.remote.AntennaLink;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Caméras qu'un joueur peut regarder (REMOTE_CONTROL_DESIGN, complément D13 §2, lot 6B ; réponse {@link CameraListPayload}) :
 * <ol>
 *   <li><b>locales</b> : celles de la construction du poste où le corps est assis ou du drone qu'il commande
 *       ({@link CameraViews#cameras}) ;</li>
 *   <li><b>liées</b> (vues liées permises, {@code cameras.linked_view_radius} &gt; 0) : émetteurs du registre GPS de genre antenne,
 *       actifs, dans le niveau du corps, dont la portée (dernière connue) atteint le corps ; pour chaque construction chargée (vaisseau
 *       et ce qui lui est relié, station et ce qui y est amarré), la liaison est relue sur l'état réel de ses antennes
 *       ({@link AntennaLink#covering}, mesurée depuis le corps, sans relais ; seules les antennes de l'équipage du joueur relient, revue
 *       du lot 6B, I-6 ; toutes pour un opérateur, revue du lot 8, I-3 : {@link AntennaLink#trustedOwner}), puis ses caméras, une à
 *       une : droits
 *       ({@link TargetRights}), propriétaire effectif si la protection est active (Q3), état de marche, et vue du corps si la vue
 *       lointaine est coupée. Rien d'une construction refusée n'est envoyé, pas même son nom ;</li>
 *   <li><b>station hors zone</b> (vue lointaine permise) : une seule ligne par station (la plus proche de ses antennes, revue du lot 6B,
 *       M-b), désignée par son antenne, à joindre ({@code RemotePreload#joinStation}) ; droits lus sur le poseur de l'antenne retenu par
 *       le registre ({@link GpsRegistry#stationOwner}, enregistré : I-7) : inconnu, la ligne n'est pas montrée quand la protection est
 *       active. Un vaisseau hors zone
 *       n'est pas listé (ses caméras n'ont pas d'état sans simulation).</li>
 * </ol>
 * Ordre et plafonds : {@link CameraListOrder} ({@value CameraListOrder#MAX_CAMERAS} caméras, {@value CameraListOrder#MAX_LINKED_CONSTRUCTIONS}
 * constructions liées, les plus proches d'abord). Lectures non chargeantes ({@code getChunkNow}). Coût : une passe sur le registre GPS,
 * puis, par construction chargée retenue, les caméras de chacune de ses grilles membres, gardées tant que l'empreinte de la grille ne
 * change pas ({@link GridIndexes#stamp} : block entity ajoutée, retirée ou relocalisée ; grille statique refaite), et les droits des
 * caméras examinées tant qu'il reste de la place. Au plus une liste par seconde et par joueur ({@code RemoteServerHandlers}). Thread
 * du serveur.
 */
public final class CameraDirectory {
	/**
	 * Caméra listée : son entrée, et de quoi la vérifier ({@code context}, {@code camera}) ; une station hors zone n'a ni l'un ni
	 * l'autre (son entrée désigne son antenne).
	 */
	record Listed(CameraListPayload.Entry entry, @Nullable GridContext context, @Nullable CameraBlockEntity camera) {
	}

	/** Caméra d'une construction : contexte de sa grille et block entity. */
	private record Found(GridContext context, CameraBlockEntity camera) {
	}

	/** Caméras d'une grille relevées pour son empreinte {@code stamp} ({@link GridIndexes#stamp}). */
	private record Cached(long stamp, List<CameraBlockEntity> cameras) {
	}

	/** Par grille (clé faible : une grille disparue ne reste pas), vidé à l'arrêt du serveur. */
	private static final Map<BlockGrid, Cached> CACHE = new WeakHashMap<>();

	/**
	 * Caméras de la dernière liste envoyée au joueur (null : oubliée au changement de niveau), l'origine d'où elle a été faite (UUID du
	 * vaisseau ou du siège du monde, et position du siège ; null : debout) et son rang parmi les listes envoyées à ce joueur. Aucune
	 * référence forte à une entité (revue du lot 7) : un vaisseau retiré ne reste pas retenu par la liste.
	 */
	private record Sent(@Nullable List<CameraRef> cameras, @Nullable UUID vehicle, @Nullable BlockPos seat, int serial) {
	}

	/**
	 * Par joueur : parcours {@code ]} et {@code [} sans refaire la liste (revue du lot 6B, I-1), oublié à la déconnexion ; caméras
	 * oubliées au changement de niveau (revue du lot 7), rang gardé.
	 */
	private static final Map<UUID, Sent> LAST_SENT = new HashMap<>();
	private static int sent;
	private static long rebuilds;

	private CameraDirectory() {
	}

	public static void initialize() {
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			CACHE.clear();
			LAST_SENT.clear();
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> LAST_SENT.remove(handler.player.getUUID()));
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) ->
			LAST_SENT.computeIfPresent(player.getUUID(), (id, last) -> new Sent(null, null, null, last.serial())));
	}

	/** Liste des caméras que le joueur peut regarder (voir la classe). */
	public static List<CameraListPayload.Entry> list(ServerPlayer player) {
		List<Listed> listed = listed(player);
		List<CameraListPayload.Entry> entries = new ArrayList<>(listed.size());
		for (Listed entry : listed) {
			entries.add(entry.entry());
		}
		return entries;
	}

	/**
	 * Caméras chargées de la dernière liste envoyée au joueur, dans son ordre (parcours {@code ]} et {@code [}, revue du lot 6B, I-1),
	 * si elle a été faite depuis la même origine {@code session} ; null sinon (aucune liste, ou faite depuis un autre poste).
	 */
	public static @Nullable List<CameraRef> lastListed(ServerPlayer player, @Nullable SeatSession session) {
		Sent last = LAST_SENT.get(player.getUUID());
		if (last == null || last.cameras() == null) {
			return null;
		}
		boolean same = session == null ? last.vehicle() == null
			: session.vehicle().getUUID().equals(last.vehicle()) && session.seat().equals(last.seat());
		return same ? last.cameras() : null;
	}

	/** Liste faite et envoyée au joueur (LIST, station jointe), si son client sait la lire. */
	public static void send(ServerPlayer player) {
		List<CameraListPayload.Entry> entries = list(player);
		CameraListPayload payload = new CameraListPayload(entries);
		List<CameraRef> cameras = new ArrayList<>(entries.size());
		for (CameraListPayload.Entry entry : payload.entries()) {
			if (entry.loaded()) {
				cameras.add(entry.ref());
			}
		}
		SeatSession session = SeatSession.of(player);
		Sent previous = LAST_SENT.get(player.getUUID());
		LAST_SENT.put(player.getUUID(), new Sent(List.copyOf(cameras), session == null ? null : session.vehicle().getUUID(),
			session == null ? null : session.seat().immutable(), previous == null ? 1 : previous.serial() + 1));
		// Compté même sans client qui la lise (faux joueurs des GameTests) : une liste faite pour être envoyée.
		sent++;
		if (ServerPlayNetworking.canSend(player, CameraListPayload.TYPE)) {
			ServerPlayNetworking.send(player, payload);
		}
	}

	/** Listes faites pour être envoyées depuis le démarrage (tests). */
	public static int sent() {
		return sent;
	}

	/**
	 * Listes faites pour être envoyées à ce joueur (tests, revue du lot 7, B-1 : attendre la liste de ce joueur, pas le compteur de tout le
	 * serveur), depuis sa connexion ; 0 aucune.
	 */
	public static int sentTo(ServerPlayer player) {
		Sent last = LAST_SENT.get(player.getUUID());
		return last == null ? 0 : last.serial();
	}

	/** Oublie les listes de caméras gardées : la prochaine liste les refait toutes (tests de coût). */
	public static void forgetCache() {
		CACHE.clear();
	}

	/** Listes des caméras d'une grille refaites depuis le démarrage (tests). */
	public static long rebuilds() {
		return rebuilds;
	}

	static List<Listed> listed(ServerPlayer player) {
		ServerLevel level = player.level();
		MinecraftServer server = level.getServer();
		Vec3 body = player.position();
		List<CameraListOrder.Group<Listed>> groups = new ArrayList<>();
		Set<BlockGrid> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		SeatSession session = SeatSession.of(player);
		if (session != null) {
			// Locales : déjà filtrées (droits, état) et triées par CameraViews.
			List<CameraListOrder.Camera<Listed>> cameras = new ArrayList<>();
			for (GridContext member : ConstructResolver.contexts(session.context())) {
				seen.add(member.grid());
			}
			String construction = shipName(session.ship());
			for (CameraBlockEntity camera : CameraViews.cameras(player, session)) {
				Vec3 eye = camera.eyeWorld();
				int distance = eye == null ? 0 : (int) Math.round(eye.distanceTo(body));
				CameraRef ref = CameraViews.refOf(camera);
				CameraListPayload.Entry entry = new CameraListPayload.Entry(ref, camera.terminalName().getString(), construction, distance, 0, true,
					true);
				cameras.add(new CameraListOrder.Camera<>(sortKey(ref), entry.name(), camera.gridPos(), new Listed(entry, null, null)));
			}
			groups.add(new CameraListOrder.Group<>(true, 0.0, cameras));
		}
		if (CameraSettings.linkedViews()) {
			addLinked(player, level, server, body, seen, groups);
		}
		// Locales filtrées par CameraViews, liées filtrées au parcours (addLinked) : l'ordre et les plafonds seuls.
		return CameraListOrder.order(groups, listed -> true);
	}

	/**
	 * Clé qui départage deux caméras de même nom à la même position ({@link CameraListOrder.Camera#key}) : genre, puis UUID du vaisseau.
	 * Pas le {@code toString} du record, qui met la position en forme à chaque caméra (le plus gros poste d'une liste à chaud, revue du
	 * lot 6B, I-5). Deux caméras du monde ne sont jamais à la même position : le genre suffit.
	 */
	private static String sortKey(CameraRef ref) {
		if (ref instanceof CameraRef.Ship ship) {
			UUID uuid = ship.ship();
			return "s" + Long.toHexString(uuid.getMostSignificantBits()) + ':' + Long.toHexString(uuid.getLeastSignificantBits());
		}
		return "w";
	}

	/** Antenne candidate du registre : entrée GPS, et sa distance au corps (m). */
	private record Candidate(GpsEntry entry, double distance) {
	}

	/**
	 * Constructions liées par antenne (chargées) et stations hors zone, en groupes de la liste. Coût borné (revue du lot 6B, I-3) : les
	 * antennes du registre qui atteignent le corps sont triées par distance ; celles d'autrui sont écartées d'emblée (poseur retenu pour
	 * une station, propriétaire pour un vaisseau : seules les antennes de l'équipage relient, I-6) ; les caméras de chaque construction
	 * sont filtrées tout de suite, et le parcours s'arrête dès que les plafonds de la liste sont atteints ({@link CameraListOrder}).
	 */
	private static void addLinked(ServerPlayer player, ServerLevel level, MinecraftServer server, Vec3 body, Set<BlockGrid> seen,
		List<CameraListOrder.Group<Listed>> groups) {
		GpsRegistry registry = GpsRegistry.get(server);
		boolean protection = ShipOwnership.protectionActive(server);
		List<Candidate> candidates = new ArrayList<>();
		for (GpsEntry entry : registry.entries()) {
			if (entry.kind() != TransmitterKind.ANTENNA || !entry.active() || entry.dimension() != level.dimension()) {
				continue;
			}
			double distance = entry.position().distanceTo(body);
			if (distance <= entry.range()) {
				candidates.add(new Candidate(entry, distance));
			}
		}
		if (candidates.isEmpty()) {
			return;
		}
		candidates.sort(Comparator.comparingDouble(Candidate::distance));
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(player), level);
		int cameraCount = 0;
		for (CameraListOrder.Group<Listed> group : groups) {
			cameraCount += group.cameras().size();
		}
		int linkedCount = 0;
		Set<GpsEntry.Key> farStations = new HashSet<>();
		StaticGridManager grids = null;
		for (Candidate candidate : candidates) {
			if (linkedCount >= CameraListOrder.MAX_LINKED_CONSTRUCTIONS || cameraCount >= CameraListOrder.MAX_CAMERAS) {
				break;
			}
			GpsEntry entry = candidate.entry();
			double distance = candidate.distance();
			GridContext source;
			if (entry.ship().isPresent()) {
				// Vaisseau hors zone : pas listé (ses caméras n'ont pas d'état sans simulation ; seule une station se joint).
				ShipEntity ship = level.getEntity(entry.ship().get()) instanceof ShipEntity found && !found.isRemoved() && !found.isUnreadable()
					&& found.level() == level ? found : null;
				ShipBlockEntityHost host = ship == null ? null : ship.blockEntityHost();
				if (host == null || !AntennaLink.trustedOwner(player, ship.owner(), ship.ownerName(), protection)) {
					continue;
				}
				source = host.context();
			} else {
				GpsRegistry.StationOwner owner = registry.stationOwner(entry.key());
				if (owner != null && !AntennaLink.trustedOwner(player, owner.owner(), owner.name(), protection)) {
					continue;
				}
				if (level.getChunkSource().getChunkNow(entry.pos().getX() >> 4, entry.pos().getZ() >> 4) == null) {
					// Une ligne par station : la plus proche de ses antennes (revue du lot 6B, M-b).
					GpsEntry.Key station = owner == null || owner.station() == null ? entry.key()
						: GpsEntry.Key.world(entry.dimension(), owner.station());
					if (farStations.add(station) && addFarStation(player, level, registry, entry, distance, protection, groups)) {
						linkedCount++;
						cameraCount++;
					}
					continue;
				}
				if (grids == null) {
					grids = StaticGridManager.get(level);
				}
				StaticGrid grid = grids.gridAt(entry.pos());
				if (grid == null) {
					continue;
				}
				source = grid.context();
			}
			if (seen.contains(source.grid())) {
				continue;
			}
			List<GridContext> members = ConstructResolver.contexts(source);
			for (GridContext member : members) {
				seen.add(member.grid());
			}
			AntennaLink.Covering covering = AntennaLink.covering(members, body, player);
			List<Found> found = covering == null ? List.of() : cameras(members);
			if (found.isEmpty()) {
				continue;
			}
			String construction = label(covering, player);
			int shown = (int) Math.round(covering.distance());
			List<CameraListOrder.Camera<Listed>> cameras = new ArrayList<>(found.size());
			for (Found camera : found) {
				// Filtrées tout de suite, avant de faire la ligne : une construction dont aucune caméra n'est retenue ne compte pas dans les
				// plafonds.
				if (!allowed(player, rights, protection, camera.context(), camera.camera())) {
					continue;
				}
				CameraRef ref = CameraViews.refOf(camera.camera());
				CameraListPayload.Entry line = new CameraListPayload.Entry(ref, camera.camera().terminalName().getString(), construction, shown,
					covering.range(), false, true);
				Listed listed = new Listed(line, camera.context(), camera.camera());
				cameras.add(new CameraListOrder.Camera<>(sortKey(ref), line.name(), camera.camera().gridPos(), listed));
			}
			if (cameras.isEmpty()) {
				continue;
			}
			// Rangée à la distance de sa plus proche antenne (ordre du parcours) ; la ligne montre celle de l'antenne qui relie.
			groups.add(new CameraListOrder.Group<>(false, distance, cameras));
			linkedCount++;
			cameraCount += cameras.size();
		}
	}

	/**
	 * Station hors zone (vue lointaine permise) : une ligne désignée par son antenne, si son poseur, retenu par le registre GPS (enregistré
	 * avec lui : revue du lot 6B, I-7), le permet ({@link #farStationAllowed}).
	 */
	private static boolean addFarStation(ServerPlayer player, ServerLevel level, GpsRegistry registry, GpsEntry entry, double distance,
		boolean protection, List<CameraListOrder.Group<Listed>> groups) {
		if (!RemoteSettings.farView() || !farStationAllowed(player, level, registry.stationOwner(entry.key()), protection)) {
			return false;
		}
		CameraRef ref = new CameraRef.World(entry.dimension(), entry.pos());
		CameraListPayload.Entry line = new CameraListPayload.Entry(ref, "", entry.label(), (int) Math.round(distance), entry.range(), false,
			false);
		groups.add(new CameraListOrder.Group<>(false, distance, List.of(new CameraListOrder.Camera<>(sortKey(ref), "", entry.pos(),
			new Listed(line, null, null)))));
		return true;
	}

	/**
	 * Une station hors zone peut-elle être montrée au joueur (et jointe) ? Seule l'antenne d'une station de son équipage relie (revue du
	 * lot 6B, I-6) : poseur retenu de son équipage. Antenne sans poseur, ou poseur jamais retenu : seulement sans protection des biens
	 * (Q3). Un opérateur passe, comme partout ({@link AntennaLink#trustedOwner}, revue du lot 8, I-3).
	 */
	public static boolean farStationAllowed(ServerPlayer player, ServerLevel level, GpsRegistry.@Nullable StationOwner owner, boolean protection) {
		return owner == null ? AntennaLink.trustedOwner(player, null, null, protection)
			: AntennaLink.trustedOwner(player, owner.owner(), owner.name(), protection);
	}

	/** Une caméra liée peut-elle être listée : droits, propriétaire (Q3), état de marche, et vue du corps sans vue lointaine ? */
	private static boolean allowed(ServerPlayer player, TargetRights rights, boolean protection, GridContext context,
		CameraBlockEntity camera) {
		if (camera.isRemoved() || !rights.allows(context, camera)) {
			return false;
		}
		if (protection && GridOwners.ownerOf(context, camera) == null) {
			return false;
		}
		if (!CameraViews.linkWorking(camera)) {
			return false;
		}
		if (RemoteSettings.farView()) {
			return true;
		}
		Vec3 eye = camera.eyeWorld();
		return eye != null && RemoteView.withinBodyView(player, eye);
	}

	/**
	 * Nom de la construction : vaisseau nommé porteur de l'antenne, sinon nom de l'antenne (vide : nom par défaut chez le client,
	 * « Vaisseau » ou « Station »). Le nom d'une liaison d'autrui n'est jamais montré, sauf à un opérateur (revue du lot 6B, I-6 ; revue
	 * du lot 8, I-3) : même règle que la liaison ({@link AntennaLink#trusted}) : de l'équipage du joueur, ou opérateur ; sans
	 * propriétaire, seulement sans protection des biens (elle n'est à personne, et elle relie alors).
	 */
	static String label(AntennaLink.Covering covering, ServerPlayer player) {
		return label(covering, AntennaLink.trusted(player, covering.context(), covering.antenna()));
	}

	/** {@link #label(AntennaLink.Covering, ServerPlayer)} quand le verdict {@link AntennaLink#trusted} est déjà connu. */
	static String label(AntennaLink.Covering covering, boolean trusted) {
		if (!trusted) {
			return "";
		}
		String ship = covering.context().ship().orElse(null) instanceof ShipEntity carrier ? shipName(carrier) : "";
		return ship.isEmpty() ? covering.antenna().name() : ship;
	}

	private static String shipName(@Nullable ShipEntity ship) {
		Component custom = ship == null ? null : ship.getCustomName();
		return custom == null ? "" : custom.getString();
	}

	/** Caméras des grilles membres {@code members} (la racine en premier), chacune gardée tant que sa grille ne change pas. */
	private static List<Found> cameras(List<GridContext> members) {
		List<Found> found = new ArrayList<>();
		for (GridContext member : members) {
			for (CameraBlockEntity camera : cameras(member.grid())) {
				found.add(new Found(member, camera));
			}
		}
		return found;
	}

	/**
	 * Caméras de la grille {@code grid}, refaites quand son empreinte change ou qu'une caméra gardée est retirée : une station
	 * déchargée puis rechargée garde sa grille et sa taille, mais ses block entities sont neuves.
	 */
	private static List<CameraBlockEntity> cameras(BlockGrid grid) {
		long stamp = GridIndexes.stamp(grid);
		Cached cached = CACHE.get(grid);
		if (cached != null && cached.stamp() == stamp && noneRemoved(cached.cameras())) {
			return cached.cameras();
		}
		List<CameraBlockEntity> cameras = new ArrayList<>();
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			if (blockEntity instanceof CameraBlockEntity camera && !camera.isRemoved()) {
				cameras.add(camera);
			}
		}
		List<CameraBlockEntity> frozen = List.copyOf(cameras);
		CACHE.put(grid, new Cached(stamp, frozen));
		rebuilds++;
		return frozen;
	}

	private static boolean noneRemoved(List<CameraBlockEntity> cameras) {
		for (CameraBlockEntity camera : cameras) {
			if (camera.isRemoved()) {
				return false;
			}
		}
		return true;
	}
}
