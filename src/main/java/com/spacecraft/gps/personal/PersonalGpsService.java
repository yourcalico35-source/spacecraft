package com.spacecraft.gps.personal;

import com.spacecraft.core.RateLimiter;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.GpsSelection;
import com.spacecraft.gps.GpsService;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.network.payload.GpsPointCreatePayload;
import com.spacecraft.network.payload.GpsPointDeletePayload;
import com.spacecraft.network.payload.GpsPointUpdatePayload;
import com.spacecraft.network.payload.PersonalGpsStatePayload;
import com.spacecraft.network.payload.SocialNoticePayload;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Points GPS personnels, côté serveur (docs/SOCIAL_DESIGN.md §3) : création (position actuelle lue ici, ou coordonnées
 * saisies, collage de plusieurs points), modification, suppression ({@link GpsPointCreatePayload},
 * {@link GpsPointUpdatePayload}, {@link GpsPointDeletePayload} : propriété, bornes et débit revus ici), instantané au seul
 * propriétaire ({@link PersonalGpsStatePayload}, à la connexion et après chaque changement), marqueurs du HUD
 * ({@link #markers}, ajoutés par {@link GpsService#update} au paquet du seul joueur).
 *
 * <p><b>Espace</b> : un point est rangé dans la tranche qui possède son Y global, avec son y local ; une saisie dont la
 * tranche n'existe pas est refusée ({@link GpsCoordinates}). Fil du serveur.
 */
public final class PersonalGpsService {
	/** Points personnels au HUD au plus (les plus proches). */
	public static final int MAX_HUD = GpsSelection.MAX_MARKERS;
	private static final RateLimiter CREATIONS = new RateLimiter(RateLimiter.Window.perSecond(4), RateLimiter.Window.perMinute(60));
	private static final RateLimiter EDITS = new RateLimiter(RateLimiter.Window.perSecond(8), RateLimiter.Window.perMinute(240));
	/** Joueurs à qui renvoyer l'instantané en fin de tick. */
	private static final Set<UUID> PENDING_STATE = new LinkedHashSet<>();
	/** Avis et refus envoyés à un joueur : au plus 8 par seconde. */
	private static final RateLimiter NOTICES = new RateLimiter(RateLimiter.Window.perSecond(8));
	/**
	 * Délai minimal entre deux instantanés complets d'un même joueur (ticks) : un instantané peut peser une centaine de kilooctets
	 * (128 points et 32 partages) ; plusieurs changements rapprochés partent en un seul (revue de sécurité : amplification).
	 */
	public static final int STATE_INTERVAL = 10;
	private static final int LIMIT_PURGE_INTERVAL = 1_200;
	/** Tick du dernier instantané envoyé, par joueur. */
	private static final Map<UUID, Long> LAST_STATE = new HashMap<>();
	/** Décalage de l'horloge réelle (tests : expiration des partages), en millisecondes. */
	public static long clockOffsetMs;
	/** Instantanés envoyés (tests). */
	public static int sent;

	private PersonalGpsService() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(GpsPointCreatePayload.TYPE, (payload, context) -> create(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(GpsPointUpdatePayload.TYPE, (payload, context) -> update(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(GpsPointDeletePayload.TYPE, (payload, context) -> delete(context.player(), payload));
		ServerPlayerEvents.JOIN.register(player -> PENDING_STATE.add(player.getUUID()));
		// Débits gardés à la déconnexion (oubliés une fois échus) : se reconnecter ne les remet pas à zéro.
		ServerPlayerEvents.LEAVE.register(player -> {
			PENDING_STATE.remove(player.getUUID());
			LAST_STATE.remove(player.getUUID());
		});
		ServerTickEvents.END_SERVER_TICK.register(PersonalGpsService::flush);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			CREATIONS.clear();
			EDITS.clear();
			PENDING_STATE.clear();
			NOTICES.clear();
			LAST_STATE.clear();
		});
	}

	public static long now() {
		return System.currentTimeMillis() + clockOffsetMs;
	}

	/** Dernier avis construit (tests : encodé pour vérifier qu'il ne peut pas couper la connexion). */
	public static @Nullable SocialNoticePayload lastNotice;

	/** Remet à zéro le seul débit des avis d'un joueur (tests). */
	public static void resetNotices(UUID player) {
		NOTICES.forget(player::equals);
	}

	/** Un instantané est-il en attente pour ce joueur (tests : un refus n'en programme pas) ? */
	public static boolean queued(UUID player) {
		return PENDING_STATE.contains(player);
	}

	/** Remet à zéro les débits d'un joueur (GameTests). */
	public static void resetLimits(UUID player) {
		CREATIONS.forget(player::equals);
		EDITS.forget(player::equals);
		NOTICES.forget(player::equals);
	}

	// --- Position canonique ----------------------------------------------------------------------------------------------

	/** Position rangée : dimension (tranche propriétaire dans l'espace) et position locale arrondie. */
	public record Placement(ResourceKey<Level> dimension, Vec3 position) {
	}

	/** Position actuelle du joueur, rangée dans la tranche qui possède son Y global (la sienne si elle manque). */
	public static Placement here(ServerPlayer player) {
		ResourceKey<Level> dimension = player.level().dimension();
		Vec3 at = player.position();
		OptionalInt slice = SpaceSliceLevels.indexOf(dimension);
		if (slice.isPresent()) {
			double global = SpaceSlices.toGlobalY(slice.getAsInt(), at.y);
			GpsCoordinates.SlicePosition owner = GpsCoordinates.inSpace(global);
			ResourceKey<Level> ownerKey = SpaceSliceLevels.dimension(owner.slice());
			if (ownerKey != null) {
				return new Placement(ownerKey, new Vec3(GpsCoordinates.round(at.x), owner.localY(), GpsCoordinates.round(at.z)));
			}
		}
		return new Placement(dimension, new Vec3(GpsCoordinates.round(at.x), GpsCoordinates.round(at.y), GpsCoordinates.round(at.z)));
	}

	/**
	 * Coordonnées saisies (Y global dans l'espace) dans la famille de la dimension {@code family} : rangées dans la tranche qui
	 * possède le Y global, ou null si elles sont hors bornes ou si cette tranche n'existe pas.
	 */
	public static @Nullable Placement typed(ResourceKey<Level> family, double x, double y, double z) {
		if (!GpsCoordinates.inBounds(x, y, z)) {
			return null;
		}
		if (SpaceSliceLevels.isSlice(family)) {
			SpaceSlices.Range range = SpaceSliceLevels.range();
			if (!GpsCoordinates.sliceAvailable(range, y)) {
				return null;
			}
			GpsCoordinates.SlicePosition owner = GpsCoordinates.inSpace(y);
			ResourceKey<Level> ownerKey = SpaceSliceLevels.dimension(owner.slice());
			return ownerKey == null ? null : new Placement(ownerKey, new Vec3(GpsCoordinates.round(x), owner.localY(), GpsCoordinates.round(z)));
		}
		return new Placement(family, new Vec3(GpsCoordinates.round(x), GpsCoordinates.round(y), GpsCoordinates.round(z)));
	}

	// --- Actions ---------------------------------------------------------------------------------------------------------

	/** Création de points (public pour les GameTests : même chemin que le réseau). */
	public static void create(ServerPlayer player, GpsPointCreatePayload payload) {
		MinecraftServer server = player.level().getServer();
		if (!CREATIONS.tryAcquire(player.getUUID(), server.getTickCount())) {
			refuse(player, "too_fast");
			return;
		}
		PersonalGpsData data = PersonalGpsData.get(server);
		int created = 0;
		String refusal = null;
		String lastName = "";
		for (GpsPointCreatePayload.Draft draft : payload.drafts()) {
			if (data.of(player.getUUID()).size() >= PersonalGpsData.MAX_POINTS) {
				refusal = "full";
				break;
			}
			Placement placement = draft.mode() == GpsPointCreatePayload.Mode.HERE ? here(player)
				: typed(player.level().dimension(), draft.x(), draft.y(), draft.z());
			if (placement == null) {
				refusal = GpsCoordinates.inBounds(draft.x(), draft.y(), draft.z()) ? "no_slice" : "out_of_bounds";
				continue;
			}
			String name = draft.name().isEmpty() ? "Point " + (data.of(player.getUUID()).size() + 1) : draft.name();
			PersonalGps point = new PersonalGps(UUID.randomUUID(), name, draft.description(), placement.dimension(), placement.position(), draft.color(),
				draft.showOnHud(), now(), Optional.empty(), Optional.empty());
			if (data.add(player.getUUID(), point)) {
				created++;
				lastName = name;
			}
		}
		if (created > 0) {
			if (refusal != null) {
				notice(player.level().getServer(), player.getUUID(), "message.spacecraft.gps.created_some", List.of(String.valueOf(created), String.valueOf(payload.drafts().size())),
					true);
			} else if (created == 1) {
				notice(player.level().getServer(), player.getUUID(), "message.spacecraft.gps.created", List.of(lastName), false);
			} else {
				notice(player.level().getServer(), player.getUUID(), "message.spacecraft.gps.created_many", List.of(String.valueOf(created)), false);
			}
			changed(player);
		} else {
			refuse(player, refusal != null ? refusal : "nothing");
		}
	}

	/** Modification d'un point (public pour les GameTests). */
	public static void update(ServerPlayer player, GpsPointUpdatePayload payload) {
		MinecraftServer server = player.level().getServer();
		if (!EDITS.tryAcquire(player.getUUID(), server.getTickCount())) {
			refuse(player, "too_fast");
			return;
		}
		PersonalGpsData data = PersonalGpsData.get(server);
		PersonalGps point = data.of(player.getUUID()).point(payload.id());
		if (point == null) {
			refuse(player, "unknown_point");
			return;
		}
		ResourceKey<Level> dimension = point.dimension();
		Vec3 position = point.position();
		if (payload.setCoords()) {
			Placement placement = typed(point.dimension(), payload.x(), payload.y(), payload.z());
			if (placement == null) {
				refuse(player, GpsCoordinates.inBounds(payload.x(), payload.y(), payload.z()) ? "no_slice" : "out_of_bounds");
				return;
			}
			dimension = placement.dimension();
			position = placement.position();
		}
		String name = payload.name().isEmpty() ? point.name() : payload.name();
		data.replace(player.getUUID(), new PersonalGps(point.id(), name, payload.description(), dimension, position, payload.color(),
			payload.showOnHud(), point.created(), point.author(), point.authorName()));
		notice(player.level().getServer(), player.getUUID(), "message.spacecraft.gps.saved", List.of(name), false);
		changed(player);
	}

	/** Suppression de points (public pour les GameTests). */
	public static void delete(ServerPlayer player, GpsPointDeletePayload payload) {
		MinecraftServer server = player.level().getServer();
		if (!EDITS.tryAcquire(player.getUUID(), server.getTickCount())) {
			refuse(player, "too_fast");
			return;
		}
		int removed = PersonalGpsData.get(server).remove(player.getUUID(), payload.ids());
		if (removed == 0) {
			refuse(player, "unknown_point");
			return;
		}
		notice(player.level().getServer(), player.getUUID(), "message.spacecraft.gps.deleted", List.of(String.valueOf(removed)), false);
		changed(player);
	}

	/**
	 * Refus annoncé au seul joueur : barre d'action et petit avis de l'écran ({@link SocialNoticePayload}), jamais un instantané
	 * complet (revue de sécurité : pas d'amplification).
	 */
	static void refuse(ServerPlayer player, String reason) {
		notice(player.level().getServer(), player.getUUID(), "message.spacecraft.gps.refused." + reason, List.of(), true);
	}

	/** Avis à un joueur connecté (barre d'action pour un refus, et écran), borné à 8 par seconde. */
	static void notice(MinecraftServer server, UUID player, String key, List<String> args, boolean refusal) {
		ServerPlayer online = server.getPlayerList().getPlayer(player);
		if (online == null || !NOTICES.tryAcquire(player, server.getTickCount())) {
			return;
		}
		SocialNoticePayload payload = new SocialNoticePayload(SocialNoticePayload.Channel.GPS, key, List.copyOf(args), refusal);
		lastNotice = payload;
		if (refusal) {
			online.sendOverlayMessage(Component.translatable(key, args.toArray()).withStyle(ChatFormatting.RED));
		}
		if (ServerPlayNetworking.canSend(online, SocialNoticePayload.TYPE)) {
			ServerPlayNetworking.send(online, payload);
		}
	}

	/** Points du joueur changés : instantané à renvoyer, marqueurs du HUD renvoyés tout de suite. */
	static void changed(ServerPlayer player) {
		PENDING_STATE.add(player.getUUID());
		MinecraftServer server = player.level().getServer();
		GpsService.update(player, GpsRegistry.get(server), server.overworld().getGameTime(), true);
	}

	/** Instantané à renvoyer à ce joueur en fin de tick (s'il est en ligne). */
	static void queue(UUID player) {
		PENDING_STATE.add(player);
	}

	// --- Instantanés -------------------------------------------------------------------------------------------------------

	/** Instantanés en attente envoyés, au plus un par joueur tous les {@value #STATE_INTERVAL} ticks ; débits échus oubliés. */
	private static void flush(MinecraftServer server) {
		long tick = server.getTickCount();
		if (tick % LIMIT_PURGE_INTERVAL == 0) {
			CREATIONS.purgeExpired(tick);
			EDITS.purgeExpired(tick);
			NOTICES.purgeExpired(tick);
		}
		if (PENDING_STATE.isEmpty()) {
			return;
		}
		Iterator<UUID> pending = PENDING_STATE.iterator();
		while (pending.hasNext()) {
			UUID id = pending.next();
			ServerPlayer player = server.getPlayerList().getPlayer(id);
			if (player == null) {
				pending.remove();
				continue;
			}
			Long last = LAST_STATE.get(id);
			if (last != null && tick >= last && tick - last < STATE_INTERVAL) {
				continue;
			}
			pending.remove();
			LAST_STATE.put(id, tick);
			send(player);
		}
	}

	/** Envoie au joueur son instantané (à lui seul). */
	public static void send(ServerPlayer player) {
		PersonalGpsStatePayload state = stateFor(player);
		if (ServerPlayNetworking.canSend(player, PersonalGpsStatePayload.TYPE)) {
			ServerPlayNetworking.send(player, state);
			sent++;
		}
	}

	/** Instantané du joueur : ses points et sa boîte (partages non expirés) ; public pour les tests. */
	public static PersonalGpsStatePayload stateFor(ServerPlayer player) {
		PersonalGpsData.Book book = PersonalGpsData.get(player.level().getServer()).of(player.getUUID());
		long now = now();
		List<PersonalGpsStatePayload.Share> inbox = new ArrayList<>();
		for (PendingShare share : book.inbox()) {
			if (!share.expired(now)) {
				inbox.add(new PersonalGpsStatePayload.Share(share.id(), share.senderName(), share.point(),
					(int) Math.max(0L, Math.min(Integer.MAX_VALUE, (share.expires() - now + 59_999L) / 60_000L))));
			}
		}
		return new PersonalGpsStatePayload(List.copyOf(book.points()), List.copyOf(inbox));
	}

	// --- HUD -------------------------------------------------------------------------------------------------------------

	/**
	 * Marqueurs du HUD : points du joueur affichés, de sa dimension ou de la famille des tranches (position convertie dans son
	 * repère, boucle verticale comprise), sans limite de portée, les {@value #MAX_HUD} plus proches, dans leur couleur.
	 */
	public static List<GpsMarkersPayload.Marker> markers(ServerPlayer player) {
		PersonalGpsData.Book book = PersonalGpsData.get(player.level().getServer()).of(player.getUUID());
		if (book.size() == 0) {
			return List.of();
		}
		ResourceKey<Level> viewer = player.level().dimension();
		Vec3 eye = player.position();
		// Vue déportée (revue du lot 3, I-B) : les points les plus proches du corps ou de l'œil du drone.
		Vec3 view = RemoteView.viewEyeOrNull(player);
		SpaceSlices.Range range = SpaceSliceLevels.range();
		record Seen(PersonalGps point, Vec3 position, double distance) {
		}
		List<Seen> seen = new ArrayList<>();
		for (PersonalGps point : book.points()) {
			if (!point.showOnHud()) {
				continue;
			}
			Vec3 position = GpsSelection.positionFrom(point.dimension(), point.position(), viewer, eye.y, range);
			if (position != null) {
				seen.add(new Seen(point, position, RemoteView.nearestDistanceSqr(position, eye, view)));
			}
		}
		seen.sort(Comparator.comparingDouble(Seen::distance));
		List<GpsMarkersPayload.Marker> markers = new ArrayList<>(Math.min(MAX_HUD, seen.size()));
		for (Seen choice : seen.subList(0, Math.min(MAX_HUD, seen.size()))) {
			markers.add(new GpsMarkersPayload.Marker(key(choice.point().id()), GpsMarkersPayload.MarkerKind.PERSONAL, choice.point().color(),
				choice.point().name(), choice.position(), Optional.empty(), Vec3.ZERO));
		}
		return markers;
	}

	/** Identifiant de marqueur d'un point personnel (distinct des émetteurs, stable). */
	static long key(UUID id) {
		return (id.getMostSignificantBits() * 31 + id.getLeastSignificantBits()) ^ 0x5EED_6B5D_0A11_CE55L;
	}
}
