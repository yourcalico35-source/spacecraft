package com.spacecraft.client.gps;

import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.space.ClientSlices;
import com.spacecraft.gps.GpsSelection;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.network.payload.GpsPointCreatePayload;
import com.spacecraft.network.payload.GpsPointDeletePayload;
import com.spacecraft.network.payload.GpsPointUpdatePayload;
import com.spacecraft.network.payload.PersonalGpsStatePayload;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Points GPS personnels reçus du serveur ({@link PersonalGpsStatePayload}, docs/SOCIAL_DESIGN.md §3), thread client : dernier
 * instantané (points et boîte de réception), avis de la dernière action (serveur, ou client : collage, copie), pastille de
 * l'onglet (points reçus). Coordonnées montrées en Y global dans l'espace ({@link #shownY}), distances dans le repère du
 * joueur ({@link #distance}). Rien n'est appliqué localement : chaque action part au serveur.
 */
public final class ClientPersonalGps {
	private static final long NOTICE_MILLIS = 8_000L;
	private static final PersonalGpsStatePayload EMPTY = new PersonalGpsStatePayload(List.of(), List.of());

	private static PersonalGpsStatePayload state = EMPTY;
	private static boolean received;
	private static int revision;
	private static @Nullable Component notice;
	private static boolean noticeRefusal;
	private static long noticeAt;

	private ClientPersonalGps() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(PersonalGpsStatePayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientPersonalGps::clear));
	}

	private static void accept(PersonalGpsStatePayload payload) {
		state = payload;
		received = true;
		revision++;
	}

	private static void clear() {
		state = EMPTY;
		received = false;
		revision++;
		notice = null;
	}

	public static PersonalGpsStatePayload state() {
		return state;
	}

	public static boolean received() {
		return received;
	}

	public static int revision() {
		return revision;
	}

	/** Pastille de l'onglet « GPS » : points reçus en attente. */
	public static int badge() {
		return state.inbox().size();
	}

	/** Avis local (collage, copie) ou du serveur. */
	public static void notice(Component text, boolean refusal) {
		notice = text;
		noticeRefusal = refusal;
		noticeAt = Util.getMillis();
	}

	/** Avis récent (moins de 8 s), ou null. */
	public static @Nullable Component notice() {
		return notice != null && Util.getMillis() - noticeAt < NOTICE_MILLIS ? notice : null;
	}

	public static boolean noticeRefusal() {
		return noticeRefusal;
	}

	public static @Nullable PersonalGps point(UUID id) {
		for (PersonalGps point : state.points()) {
			if (point.id().equals(id)) {
				return point;
			}
		}
		return null;
	}

	// --- Coordonnées ---------------------------------------------------------------------------------------------------------

	/** Indice de tranche de la dimension du point, vide hors de l'espace. */
	public static OptionalInt slice(PersonalGps point) {
		return SpaceSliceLevels.indexOf(point.dimension());
	}

	/** Y montré : global dans l'espace, vanilla ailleurs. */
	public static double shownY(PersonalGps point) {
		return GpsCoordinates.shownY(slice(point), point.position().y);
	}

	/**
	 * Position du point dans le repère du joueur (autre tranche comprise, boucle verticale), ou null (autre dimension). Pendant une
	 * vue déportée, repère de l'œil du drone (revue du lot 4).
	 */
	public static @Nullable Vec3 seenFrom(PersonalGps point, LocalPlayer player) {
		return GpsSelection.positionFrom(point.dimension(), point.position(), player.level().dimension(),
			ClientRemoteView.viewPoint(player.position()).y, ClientSlices.range());
	}

	/** Distance au joueur (à l'œil du drone pendant une vue déportée), ou NaN si le point est dans une autre dimension. */
	public static double distance(PersonalGps point) {
		LocalPlayer player = Minecraft.getInstance().player;
		Vec3 seen = player == null ? null : seenFrom(point, player);
		return seen == null ? Double.NaN : seen.distanceTo(ClientRemoteView.viewPoint(player.position()));
	}

	/** Y global (espace) ou vanilla de la position actuelle du joueur. */
	public static double playerShownY(LocalPlayer player) {
		OptionalInt slice = SpaceSliceLevels.indexOf(player.level().dimension());
		return GpsCoordinates.shownY(slice, player.getY());
	}

	/** Le joueur est-il dans une tranche de l'espace ? */
	public static boolean inSpace(LocalPlayer player) {
		return SpaceSliceLevels.isSlice(player.level().dimension());
	}

	/** Export au format de Space Engineers (Y global dans l'espace, couleur comprise). */
	public static String export(PersonalGps point) {
		return GpsCoordinates.format(point.name(), point.position().x, shownY(point), point.position().z, point.color());
	}

	// --- Envois --------------------------------------------------------------------------------------------------------------

	public static void create(List<GpsPointCreatePayload.Draft> drafts) {
		send(new GpsPointCreatePayload(List.copyOf(drafts)));
	}

	public static void update(GpsPointUpdatePayload payload) {
		send(payload);
	}

	public static void delete(List<UUID> ids) {
		send(new GpsPointDeletePayload(List.copyOf(ids)));
	}

	static void send(CustomPacketPayload payload) {
		if (ClientPlayNetworking.canSend(payload.type())) {
			ClientPlayNetworking.send(payload);
		}
	}
}
