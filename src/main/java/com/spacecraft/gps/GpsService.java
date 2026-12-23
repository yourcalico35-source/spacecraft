package com.spacecraft.gps;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.menu.TransmitterMenu;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.grid.GridContext;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.network.payload.TransmitterConfigPayload;
import com.spacecraft.remote.RemoteSession;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Diffusion des marqueurs GPS (P6B_DESIGN §7.4), serveur : chaque joueur une fois par seconde (étalé selon son
 * identifiant), sélection par {@link GpsSelection}, payload envoyé seulement si l'empreinte de la liste change, ou
 * toutes les 5 s. Les points GPS personnels du joueur s'y ajoutent ({@link PersonalGpsService#markers}, à lui seul ;
 * docs/SOCIAL_DESIGN.md §3) ; un changement de ses points force l'envoi. Reçoit aussi les réglages des émetteurs
 * ({@link TransmitterConfigPayload}) et purge le registre.
 */
public final class GpsService {
	private static final int SEND_INTERVAL = 20;
	private static final int KEEPALIVE_TICKS = 100;
	private static final int PURGE_INTERVAL = 200;
	/** Réglages d'émetteur acceptés par joueur et par seconde ; les suivants sont ignorés. */
	private static final int MAX_CONFIGS_PER_SECOND = 4;

	private static final class PlayerState {
		int fingerprint;
		long lastSent = Long.MIN_VALUE;
		long configWindow = Long.MIN_VALUE;
		int configCount;
	}

	private static final Map<UUID, PlayerState> PLAYERS = new HashMap<>();
	/** Payloads envoyés (tests). */
	public static int sent;

	private GpsService() {
	}

	public static void initialize() {
		ServerTickEvents.END_SERVER_TICK.register(GpsService::tick);
		ServerPlayNetworking.registerGlobalReceiver(TransmitterConfigPayload.TYPE, (payload, context) -> onConfig(context.player(), payload));
		ServerPlayerEvents.LEAVE.register(player -> PLAYERS.remove(player.getUUID()));
		// Le client efface ses marqueurs au changement de niveau : ceux de la nouvelle dimension partent aussitôt.
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) ->
			update(player, GpsRegistry.get(destination.getServer()), destination.getGameTime(), true));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> PLAYERS.clear());
	}

	private static void tick(MinecraftServer server) {
		long now = server.overworld().getGameTime();
		GpsRegistry registry = GpsRegistry.get(server);
		if (now % PURGE_INTERVAL == 0) {
			registry.purge(server);
		}
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if ((now + player.getId()) % SEND_INTERVAL == 0) {
				update(player, registry, now, false);
			}
		}
	}

	/** Sélection et envoi au joueur (immédiat si {@code force}) ; renvoie les marqueurs retenus. */
	public static List<GpsMarkersPayload.Marker> update(ServerPlayer player, GpsRegistry registry, long now, boolean force) {
		// Position dans le repère du joueur : un émetteur d'une autre tranche est converti par l'écart de Y global le plus court,
		// boucle verticale comprise (P6C_DESIGN §I et « Boucle verticale »).
		// Vue déportée (revue du lot 3, I-B) : signaux reçus aussi à l'œil du drone.
		// Vue liée (revue du lot 6B, I-8) : les émetteurs de la grille regardée sont cachés (marqueur collé à la caméra) ; le vaisseau du
		// corps, lui, se montre : vu de loin, son marqueur sert.
		Predicate<GpsEntry> hidden = CameraViews.isLinked(player) ? viewedGrid(player) : null;
		List<GpsSelection.Selected> selected = GpsSelection.selectFrom(registry.entries(), player.level().dimension(), player.position(),
			RemoteView.viewEyeOrNull(player), hidden != null ? null : ownShip(player), hidden, GpsSelection.MAX_MARKERS, SpaceSliceLevels.range());
		List<GpsMarkersPayload.Marker> markers = new ArrayList<>(selected.size());
		for (GpsSelection.Selected choice : selected) {
			GpsEntry entry = choice.entry();
			markers.add(new GpsMarkersPayload.Marker(entry.key().networkId(), GpsMarkersPayload.MarkerKind.of(entry.kind()), 0, entry.label(),
				choice.position(), entry.ship(), entry.onShip() ? Vec3.atCenterOf(entry.pos()) : Vec3.ZERO));
		}
		// Points personnels du seul joueur (sans portée, les plus proches), après les signaux.
		markers.addAll(PersonalGpsService.markers(player));
		PlayerState state = PLAYERS.computeIfAbsent(player.getUUID(), uuid -> new PlayerState());
		int fingerprint = fingerprint(markers);
		if ((force || fingerprint != state.fingerprint || elapsed(state.lastSent, now) >= KEEPALIVE_TICKS)
			&& ServerPlayNetworking.canSend(player, GpsMarkersPayload.TYPE)) {
			state.fingerprint = fingerprint;
			state.lastSent = now;
			ServerPlayNetworking.send(player, new GpsMarkersPayload(markers));
			sent++;
		}
		return markers;
	}

	/**
	 * Vaisseau propre du joueur, dont les émetteurs ne s'affichent pas : celui sur lequel il est assis ou attaché ; pendant une session
	 * distante, le drone (revue du lot 4, I-3) : son antenne resterait collée à la caméra, à un mètre de l'œil, et le porteur du corps,
	 * vu depuis le drone, montre de nouveau la sienne.
	 */
	static @Nullable UUID ownShip(ServerPlayer player) {
		RemoteSession session = RemoteSessions.sessionOf(player);
		if (session != null) {
			return session.ship();
		}
		if (player.getVehicle() instanceof ShipEntity ship) {
			return ship.getUUID();
		}
		ShipEntity attached = ServerShipAttachments.shipOf(player);
		return attached != null ? attached.getUUID() : null;
	}

	/**
	 * Émetteurs de la grille de la caméra d'une vue liée (revue du lot 6B, I-8) : ceux du vaisseau (son UUID), ou ceux de la grille de la
	 * station (leurs clés monde, gardées avec la vue : {@link CameraViews#viewedTransmitters}, revue du lot 7). Rien si la caméra n'est
	 * plus résolue.
	 */
	static Predicate<GpsEntry> viewedGrid(ServerPlayer player) {
		CameraBlockEntity camera = CameraViews.linkedCamera(player);
		GridContext context = camera == null ? null : camera.gridContext();
		if (context == null) {
			return entry -> false;
		}
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			UUID viewed = ship.getUUID();
			return entry -> entry.ship().map(viewed::equals).orElse(false);
		}
		Set<GpsEntry.Key> keys = CameraViews.viewedTransmitters(player, context.grid(), () -> {
			Set<GpsEntry.Key> found = new HashSet<>();
			for (SEBlockEntity blockEntity : context.grid().blockEntities()) {
				if (blockEntity instanceof TransmitterBlockEntity transmitter && !transmitter.isRemoved()) {
					found.add(GpsEntry.Key.world(player.level().dimension(), transmitter.gridPos()));
				}
			}
			return Set.copyOf(found);
		});
		if (keys == null) {
			return entry -> false;
		}
		return entry -> !entry.onShip() && keys.contains(entry.key());
	}

	/** Empreinte de la liste : identité, genre, couleur, libellé et position au bloc près. */
	private static int fingerprint(List<GpsMarkersPayload.Marker> markers) {
		int hash = markers.size();
		for (GpsMarkersPayload.Marker marker : markers) {
			hash = 31 * hash + Long.hashCode(marker.key());
			hash = 31 * hash + marker.kind().ordinal();
			hash = 31 * hash + marker.color();
			hash = 31 * hash + marker.label().hashCode();
			hash = 31 * hash + Objects.hash((int) Math.floor(marker.position().x), (int) Math.floor(marker.position().y), (int) Math.floor(marker.position().z));
		}
		return hash;
	}

	/** Réglages d'un émetteur reçus du client (thread serveur) : menu de ce numéro ouvert et valide, débit borné. */
	/** Ticks écoulés depuis {@code since} ; « jamais » ({@code Long.MIN_VALUE}) ou date future : aussi grand que possible. */
	static long elapsed(long since, long now) {
		return since == Long.MIN_VALUE || now < since ? Long.MAX_VALUE : now - since;
	}

	/** Réglages d'un émetteur reçus de son menu (public pour les GameTests). */
	public static void onConfig(ServerPlayer player, TransmitterConfigPayload payload) {
		if (!(player.containerMenu instanceof TransmitterMenu menu) || menu.containerId != payload.containerId() || !menu.stillValid(player)) {
			return;
		}
		PlayerState state = PLAYERS.computeIfAbsent(player.getUUID(), uuid -> new PlayerState());
		long now = player.level().getGameTime();
		// Retour de jeu : « now − Long.MIN_VALUE » débordait (négatif), la fenêtre ne se rouvrait jamais et tout réglage
		// d'émetteur au-delà des 4 premiers de la partie était ignoré.
		if (elapsed(state.configWindow, now) >= 20) {
			state.configWindow = now;
			state.configCount = 0;
		}
		if (++state.configCount > MAX_CONFIGS_PER_SECOND) {
			return;
		}
		TransmitterBlockEntity transmitter = menu.transmitter();
		if (transmitter != null) {
			transmitter.configure(player, payload.name(), payload.range(), payload.enabled());
		}
	}
}
