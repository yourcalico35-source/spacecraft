package com.spacecraft.remote;

import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.network.payload.RemoteListPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Drones joignables par un joueur (REMOTE_CONTROL_DESIGN, lot 3, étape 7 ; liste {@link RemoteListPayload}) :
 * <ol>
 *   <li>émetteurs du registre GPS de genre antenne, actifs, dans le niveau du corps, dont la portée atteint le corps (dernier état
 *       connu : il survit au déchargement), à bord d'un vaisseau ou sur une station (grille du monde : son antenne rend joignable un
 *       drone amarré à cette station, même règle de liaison que D13 et même calcul {@link AntennaLink#covers}) ; une station n'est
 *       lue que chargée (sa grille est connue), et rien d'elle n'est envoyé, pas même son nom ;</li>
 *   <li>droits d'abord (revue du lot 2, I-2) : protection inactive, tout drone ; active, un drone qui a un propriétaire (Q3) dont le
 *       joueur est de l'équipage, ou opérateur ({@code ShipOwnership#mayPilot} pour un drone chargé ; propriétaire noté au
 *       {@link ShipRegistry} sinon). Rien d'un drone refusé n'est lu plus loin ni envoyé, pas même son nom ;</li>
 *   <li>drone chargé : liaison relue sur l'état réel ({@link AntennaLink}), une ligne par commande à distance en état de marche (avec
 *       son nom, positions lues dans {@code ShipSeats}), sauf le vaisseau où le corps est assis ; la construction du porteur de
 *       l'antenne est lue en entier (revue du lot 3, M-d) : un drone sans antenne propre, amarré à un porteur qui en a une, est listé
 *       (droits établis pour lui), et rien du porteur n'est envoyé s'il est refusé ; de même pour un drone amarré à une station ;
 *       hors zone : une ligne par vaisseau (dernière position connue), seulement si la vue déportée est permise
 *       ({@code remote.far_view} : sinon, un drone hors zone est forcément hors de la vue du corps) ; repli
 *       {@code remote.far_view = 0} : un drone chargé hors de la vue du corps n'est pas listé non plus ;</li>
 *   <li>triées par distance, au plus {@value RemoteListPayload#MAX_LINES} lignes.</li>
 * </ol>
 * Coût : deux passes sur le registre GPS (antennes de vaisseau, puis de station), puis, par porteur chargé retenu (jusqu'à la liste
 * pleine), le parcours des grilles de sa construction ; droits et commandes à distance sont testés avant la portée (revue du lot 3,
 * M-b) : la liste des antennes d'une construction sans drone prenable n'est jamais relevée. Au plus une fois par seconde et par
 * joueur ({@code RemoteServerHandlers}).
 * Thread du serveur.
 */
public final class RemoteCandidates {
	private RemoteCandidates() {
	}

	/**
	 * Drone candidat : antenne du registre GPS qui couvre le corps avec la plus grande marge (la sienne, ou celle d'un vaisseau de sa
	 * construction), position du drone (dernière connue hors zone), instance chargée ou null.
	 */
	public record Candidate(UUID ship, @Nullable ShipEntity loaded, Vec3 position, String name, int range) {
	}

	/** Commande à distance prenable : vaisseau (drone de la construction) et position locale. */
	public record Control(ShipEntity ship, BlockPos pos) {
	}

	/**
	 * Porteur d'une antenne du registre : vaisseau ({@code ship}, chargé ou non, position dernière connue hors zone) ou station
	 * chargée ({@code station} : contexte de sa grille du monde, {@code ship} null).
	 */
	private record Source(@Nullable UUID ship, GpsEntry antenna, @Nullable ShipEntity loaded, Vec3 position, @Nullable GridContext station) {
	}

	/** Liste des drones joignables par le joueur (voir la classe). */
	public static List<RemoteListPayload.Line> list(ServerPlayer player) {
		ServerLevel level = player.level();
		MinecraftServer server = level.getServer();
		Vec3 body = player.position();
		List<RemoteListPayload.Line> lines = new ArrayList<>();
		Map<UUID, GpsEntry> best = antennas(player, null);
		Map<StaticGrid, GpsEntry> stations = stations(player);
		if (best.isEmpty() && stations.isEmpty()) {
			return lines;
		}
		boolean protection = ShipOwnership.protectionActive(server);
		ShipRegistry registry = ShipRegistry.get(server);
		List<Source> sources = new ArrayList<>(best.size());
		for (Map.Entry<UUID, GpsEntry> slot : best.entrySet()) {
			UUID uuid = slot.getKey();
			ShipEntity loaded = loaded(level, uuid);
			ShipRegistry.Entry entry = loaded == null ? registry.get(uuid) : null;
			if (loaded == null && entry != null && entry.dimension() != level.dimension()) {
				continue;
			}
			Vec3 position = loaded != null ? loaded.position() : entry != null ? entry.position() : slot.getValue().position();
			sources.add(new Source(uuid, slot.getValue(), loaded, position, null));
		}
		for (Map.Entry<StaticGrid, GpsEntry> slot : stations.entrySet()) {
			sources.add(new Source(null, slot.getValue(), null, slot.getValue().position(), slot.getKey().context()));
		}
		sources.sort(Comparator.comparingDouble(source -> source.position().distanceToSqr(body)));
		Set<UUID> listed = new HashSet<>();
		for (Source source : sources) {
			if (lines.size() >= RemoteListPayload.MAX_LINES) {
				break;
			}
			ShipEntity ship = source.loaded();
			if (source.station() != null) {
				// Station chargée (correction de M-d) : sa construction est lue comme celle d'un porteur, rien d'elle n'est envoyé.
				addControls(player, ConstructResolver.contexts(source.station()), protection, listed, body, lines);
				continue;
			}
			if (ship == null) {
				Candidate far = RemoteSettings.farView() ? unloaded(player, source.ship(), source.antenna(), protection, registry) : null;
				if (far != null && listed.add(far.ship())) {
					lines.add(new RemoteListPayload.Line(far.ship(), -1, BlockPos.ZERO, far.name(), "",
						(int) Math.round(far.position().distanceTo(body)), far.range()));
				}
				continue;
			}
			ShipBlockEntityHost host = ship.blockEntityHost();
			if (host == null) {
				continue;
			}
			// Droits et commandes d'abord (revue du lot 3, M-b) : la portée n'est mesurée que pour une construction qui porte au moins
			// un drone que le joueur peut prendre. Construction lue en entier (M-d) : un drone sans antenne propre, amarré à un
			// porteur qui en a une, est listé par celle du porteur.
			addControls(player, ConstructResolver.contexts(host.context()), protection, listed, body, lines);
		}
		lines.sort(Comparator.comparingInt(RemoteListPayload.Line::distance));
		return lines;
	}

	/**
	 * Lignes des commandes à distance de la construction {@code members} (porteur de l'antenne {@code antenna} en premier, vaisseau
	 * ou station), si elle porte un drone que le joueur peut prendre et qu'une antenne active la relie au corps.
	 */
	private static void addControls(ServerPlayer player, List<GridContext> members, boolean protection, Set<UUID> listed,
		Vec3 body, List<RemoteListPayload.Line> lines) {
		List<ShipEntity> drones = commandable(player, members, protection, listed);
		// Seules les antennes de l'équipage relient (revue du lot 7, I-f) : portée montrée, celle de l'antenne qui relie.
		AntennaLink.Covering covering = drones.isEmpty() ? null : AntennaLink.covering(members, body, player);
		if (covering == null) {
			return;
		}
		List<RemoteListPayload.Line> controls = new ArrayList<>();
		for (ShipEntity drone : drones) {
			listed.add(drone.getUUID());
			ShipBlockEntityHost droneHost = drone.blockEntityHost();
			for (BlockPos pos : drone.seats().remoteControlPositions()) {
				Vec3 eye = drone.getTransform().toWorld(Vec3.atCenterOf(pos));
				if (RemoteSettings.farView() || RemoteView.withinBodyView(player, eye)) {
					String name = droneHost != null && droneHost.get(pos) instanceof RemoteControlBlockEntity control ? control.customName() : "";
					controls.add(new RemoteListPayload.Line(drone.getUUID(), drone.getId(), pos, nameOf(drone), name,
						(int) Math.round(eye.distanceTo(body)), covering.range()));
				}
			}
		}
		controls.sort(Comparator.comparingInt(RemoteListPayload.Line::distance).thenComparing(RemoteListPayload.Line::control));
		for (RemoteListPayload.Line line : controls) {
			if (lines.size() >= RemoteListPayload.MAX_LINES) {
				break;
			}
			lines.add(line);
		}
	}

	/**
	 * Le drone {@code ship} est-il joignable par le joueur (antenne active du registre qui couvre le corps, droits établis) ? Le
	 * candidat, ou null : drone inconnu, hors de portée, ou que le joueur n'a pas le droit de commander (indiscernables). Un drone
	 * chargé sans antenne propre est joignable par celle d'un vaisseau de sa construction (revue du lot 3, M-d), ou par celle de la
	 * station où il est amarré (état réel des antennes, {@link AntennaLink#coveringRange(List, Vec3)}). Toute antenne qui relie passe la
	 * seule règle de confiance ({@link AntennaLink#trustedOwner}) : la sienne aussi, chargé ou non (revue du build de la 0.3.0 : sans
	 * protection, le drone chargé d'un autre équipage n'est plus joignable par sa propre antenne, sauf pour un opérateur).
	 */
	public static @Nullable Candidate candidate(ServerPlayer player, UUID ship) {
		ServerLevel level = player.level();
		MinecraftServer server = level.getServer();
		boolean protection = ShipOwnership.protectionActive(server);
		ShipEntity loaded = loaded(level, ship);
		GpsEntry own = antennas(player, ship).get(ship);
		if (own != null) {
			if (loaded != null) {
				// Son antenne : propriétaire effectif, celui du vaisseau (GridOwners), comme pour un porteur ou un drone hors zone.
				return mayCommand(player, loaded, protection) && AntennaLink.trustedOwner(player, loaded.owner(), loaded.ownerName(), protection)
					? new Candidate(ship, loaded, loaded.position(), nameOf(loaded), own.range()) : null;
			}
			return unloaded(player, ship, own, protection, ShipRegistry.get(server));
		}
		ShipBlockEntityHost host = loaded == null ? null : loaded.blockEntityHost();
		if (host == null || !mayCommand(player, loaded, protection)) {
			return null;
		}
		Map<UUID, GpsEntry> all = null;
		boolean station = false;
		List<GridContext> members = ConstructResolver.contexts(host.context());
		for (GridContext member : members) {
			if (member.ship().orElse(null) instanceof ShipEntity other && other != loaded) {
				if (all == null) {
					all = antennas(player, null);
				}
				GpsEntry carrier = all.get(other.getUUID());
				// Porteur d'un tiers : pas un relais (revue du lot 7, I-f).
				if (carrier != null && AntennaLink.trustedOwner(player, other.owner(), other.ownerName())) {
					return new Candidate(ship, loaded, loaded.position(), nameOf(loaded), carrier.range());
				}
			} else if (member.ship().isEmpty()) {
				station = true;
			}
		}
		if (station) {
			// Amarré à une station (correction de M-d) : la liaison de la construction, sur l'état réel de ses antennes.
			AntennaLink.Covering covering = AntennaLink.covering(members, player.position(), player);
			if (covering != null) {
				return new Candidate(ship, loaded, loaded.position(), nameOf(loaded), covering.range());
			}
		}
		return null;
	}

	/**
	 * Commandes à distance en état de marche que le joueur peut prendre dans la construction du vaisseau {@code ship} (lui d'abord,
	 * puis ce qui lui est relié : revue du lot 3, M-d), droits établis pour chaque drone, sauf celui où le corps est assis.
	 */
	public static List<Control> controls(ServerPlayer player, ShipEntity ship) {
		List<Control> controls = new ArrayList<>();
		ShipBlockEntityHost host = ship.isRemoved() ? null : ship.blockEntityHost();
		if (host == null) {
			return controls;
		}
		boolean protection = ShipOwnership.protectionActive(player.level().getServer());
		for (ShipEntity drone : commandable(player, ConstructResolver.contexts(host.context()), protection, Set.of())) {
			for (BlockPos pos : drone.seats().remoteControlPositions()) {
				controls.add(new Control(drone, pos));
			}
		}
		return controls;
	}

	/**
	 * Vaisseaux membres de la construction qui ont une commande à distance en état de marche, que le joueur a le droit de commander,
	 * où son corps n'est pas assis, et pas encore listés.
	 */
	private static List<ShipEntity> commandable(ServerPlayer player, List<GridContext> members, boolean protection, Set<UUID> listed) {
		List<ShipEntity> drones = new ArrayList<>(1);
		for (GridContext member : members) {
			if (member.ship().orElse(null) instanceof ShipEntity drone && !drone.isRemoved() && !drone.isUnreadable()
				&& drone.level() == player.level() && drone.seats().remoteControlCount() > 0 && !listed.contains(drone.getUUID())
				&& mayCommand(player, drone, protection) && !aboard(player, drone)) {
				drones.add(drone);
			}
		}
		return drones;
	}

	/** Droits sur un drone chargé : le joueur peut le piloter, et protection active, il a un propriétaire (Q3). */
	private static boolean mayCommand(ServerPlayer player, ShipEntity ship, boolean protection) {
		return ShipOwnership.mayPilot(player, ship) && !(protection && ship.owner() == null);
	}

	/** Vaisseau chargé et lisible de ce niveau, ou null. */
	private static @Nullable ShipEntity loaded(ServerLevel level, UUID uuid) {
		return level.getEntity(uuid) instanceof ShipEntity ship && !ship.isRemoved() && !ship.isUnreadable() && ship.level() == level ? ship : null;
	}

	/**
	 * Candidat hors zone (droits lus au {@link ShipRegistry}), ou null : autre dimension, ou droits refusés. Droits : la seule règle de
	 * confiance des antennes ({@link AntennaLink#trustedOwner}, revue finale, M-3), comme pour un drone chargé, que seules les antennes
	 * de l'équipage relient : opérateur, ou propriétaire de l'équipage du joueur, protection active ou non ; sans propriétaire,
	 * seulement sans protection (Q3 : protection active, jamais un drone sans propriétaire, même pour un opérateur).
	 */
	private static @Nullable Candidate unloaded(ServerPlayer player, UUID uuid, GpsEntry antenna, boolean protection, ShipRegistry registry) {
		ServerLevel level = player.level();
		ShipRegistry.Entry entry = registry.get(uuid);
		if (entry != null && entry.dimension() != level.dimension()) {
			return null;
		}
		UUID owner = entry == null ? null : entry.owner().orElse(null);
		if (protection && owner == null || !AntennaLink.trustedOwner(player, owner, null, protection)) {
			return null;
		}
		Vec3 position = entry != null ? entry.position() : antenna.position();
		String name = entry != null && entry.name().isPresent() ? entry.name().get() : antenna.label();
		return new Candidate(uuid, null, position, name, antenna.range());
	}

	/**
	 * Antennes actives du registre GPS, à bord d'un vaisseau, dans le niveau du corps, qui le couvrent : la plus grande marge par
	 * vaisseau ; {@code only} : ce vaisseau seulement. Aucun droit lu ici.
	 */
	private static Map<UUID, GpsEntry> antennas(ServerPlayer player, @Nullable UUID only) {
		ServerLevel level = player.level();
		Vec3 body = player.position();
		Map<UUID, GpsEntry> best = new HashMap<>();
		for (GpsEntry entry : GpsRegistry.get(level.getServer()).entries()) {
			if (entry.kind() != TransmitterKind.ANTENNA || !entry.active() || entry.ship().isEmpty() || entry.dimension() != level.dimension()) {
				continue;
			}
			UUID ship = entry.ship().get();
			if (only != null && !only.equals(ship)) {
				continue;
			}
			double distance = entry.position().distanceTo(body);
			if (distance > entry.range()) {
				continue;
			}
			GpsEntry kept = best.get(ship);
			if (kept == null || entry.range() - distance > kept.range() - kept.position().distanceTo(body)) {
				best.put(ship, entry);
			}
		}
		return best;
	}

	/**
	 * Antennes actives du registre GPS posées dans le monde (stations), dans le niveau du corps, qui le couvrent, dont la grille est
	 * chargée : la plus grande marge par grille (identité). Aucun droit lu ici, aucun chunk chargé.
	 */
	private static Map<StaticGrid, GpsEntry> stations(ServerPlayer player) {
		ServerLevel level = player.level();
		Vec3 body = player.position();
		Map<StaticGrid, GpsEntry> best = new IdentityHashMap<>();
		StaticGridManager grids = null;
		for (GpsEntry entry : GpsRegistry.get(level.getServer()).entries()) {
			if (!coversAsStation(entry, level, body) || level.getChunkSource().getChunkNow(entry.pos().getX() >> 4, entry.pos().getZ() >> 4) == null) {
				continue;
			}
			if (grids == null) {
				grids = StaticGridManager.get(level);
			}
			StaticGrid grid = grids.gridAt(entry.pos());
			if (grid == null) {
				continue;
			}
			GpsEntry kept = best.get(grid);
			if (kept == null || entry.range() - entry.position().distanceTo(body) > kept.range() - kept.position().distanceTo(body)) {
				best.put(grid, entry);
			}
		}
		return best;
	}

	/** Antenne du monde, active, de ce niveau, dont la portée (dernière connue) atteint le corps ? */
	private static boolean coversAsStation(GpsEntry entry, ServerLevel level, Vec3 body) {
		return entry.kind() == TransmitterKind.ANTENNA && entry.active() && entry.ship().isEmpty() && entry.dimension() == level.dimension()
			&& entry.position().distanceTo(body) <= entry.range();
	}

	/** Nom donné au vaisseau, vide sans nom (le client affiche le nom par défaut). */
	private static String nameOf(ShipEntity ship) {
		Component custom = ship.getCustomName();
		return custom == null ? "" : custom.getString();
	}

	/** Le corps est-il assis à bord de ce vaisseau (prise en main refusée : à bord, il le pilote depuis son poste) ? */
	private static boolean aboard(ServerPlayer player, ShipEntity ship) {
		return player.getVehicle() == ship || player.getRootVehicle() == ship;
	}
}
