package com.spacecraft.client.gps;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.render.space.SpaceSkyState;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.gps.personal.EarthGps;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.solar.SunDirection;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Marqueurs GPS reçus du serveur (P6B_DESIGN §7.4), thread client : la liste de la dimension courante, vidée au changement
 * de niveau et à la déconnexion. Un marqueur de vaisseau dont l'entité est chargée chez le client est placé à chaque image
 * par la pose de rendu du vaisseau ({@link ClientShipState#renderTransform}) : il suit le vaisseau sans sauter. La touche
 * {@link ModKeyMappings#GPS_TOGGLE} masque ou affiche les marqueurs.
 *
 * <p>Dans l'espace (toutes les tranches), deux marqueurs fixes s'y ajoutent, calculés ici sans le serveur
 * ({@link #spaceMarkers}) : « Terre · 3.24 km » et « Soleil » (P6C_DESIGN §I). Pas de repère d'astéroïde (D3 retirée). Les
 * points personnels de l'Overworld y sont aussi vus sur la Terre ({@link #earthPoints}, docs/SOCIAL_DESIGN.md §13), projetés
 * ici depuis l'instantané des points ({@link ClientPersonalGps}) : le serveur ne les envoie pas dans l'espace.
 */
public final class ClientGps {
	/** Le marqueur du Soleil est projeté depuis ce point, loin dans sa direction (blocs). */
	private static final double SUN_MARKER_DISTANCE = 1.0e6;
	private static List<GpsMarkersPayload.Marker> markers = List.of();
	private static boolean visible = true;

	private ClientGps() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(GpsMarkersPayload.TYPE, (payload, context) -> markers = payload.markers());
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> markers = List.of());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(() -> markers = List.of()));
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (ModKeyMappings.GPS_TOGGLE.consumeClick()) {
				visible = !visible;
				if (client.player != null) {
					client.player.sendOverlayMessage(Component.translatable(visible ? "message.spacecraft.gps.shown" : "message.spacecraft.gps.hidden"));
				}
			}
		});
	}

	public static List<GpsMarkersPayload.Marker> markers() {
		return markers;
	}

	public static boolean visible() {
		return visible;
	}

	/** Genre de marqueur fixe de l'espace. */
	public enum SpaceMarkerKind {
		EARTH,
		SUN
	}

	/**
	 * Marqueur fixe de l'espace (P6C_DESIGN §I), calculé par le client : la Terre, placée sur son centre dans le repère de la
	 * tranche du spectateur, avec la distance globale à sa surface ; le Soleil, très loin dans sa direction (distance NaN :
	 * pas de distance affichée).
	 */
	public record SpaceMarker(SpaceMarkerKind kind, Vec3 position, double distance) {
	}

	/**
	 * Marqueurs fixes de la Terre et du Soleil pour un œil du niveau courant, vide hors de l'espace (ou si la touche
	 * {@link ModKeyMappings#GPS_TOGGLE} les masque, comme les autres marqueurs). La Terre est omise si l'œil est dedans.
	 */
	public static List<SpaceMarker> spaceMarkers(ClientLevel level, Vec3 eye) {
		OptionalInt slice = ClientEarth.slice(level);
		if (!visible || slice.isEmpty()) {
			return List.of();
		}
		List<SpaceMarker> fixed = new ArrayList<>(2);
		EarthLayout layout = ClientEarth.layout();
		int n = slice.getAsInt();
		double distance = EarthMapping.distanceToSurface(layout, eye.x, SpaceSlices.toGlobalY(n, eye.y), eye.z);
		if (distance > 0.0) {
			fixed.add(new SpaceMarker(SpaceMarkerKind.EARTH, new Vec3(layout.centerX(), SpaceSlices.toLocalY(n, layout.centerY()), layout.centerZ()),
				distance));
		}
		Vec3 sun = SunDirection.ofAngle(SpaceSkyState.sunAngle() * Mth.RAD_TO_DEG);
		fixed.add(new SpaceMarker(SpaceMarkerKind.SUN, eye.add(sun.scale(SUN_MARKER_DISTANCE)), Double.NaN));
		return fixed;
	}

	/**
	 * Points personnels de l'Overworld vus sur la Terre depuis un œil du niveau courant ({@link EarthGps#project}, repère de sa
	 * tranche, distance à l'œil), dans l'ordre du carnet, <b>sans tri</b> : le plafond du HUD ({@link EarthGps#cap}) trie l'union
	 * avec les points du serveur. Vide hors de l'espace, si la touche {@link ModKeyMappings#GPS_TOGGLE} masque les marqueurs ou si
	 * l'œil est dans la Terre (comme le marqueur de la Terre), et tant que l'instantané des points n'est pas reçu. Au plus
	 * {@link com.spacecraft.gps.personal.PersonalGpsData#MAX_POINTS} projections affines par appel, sans cache.
	 */
	public static List<EarthGps.EarthPoint> earthPoints(ClientLevel level, Vec3 eye) {
		OptionalInt slice = ClientEarth.slice(level);
		if (!visible || slice.isEmpty()) {
			return List.of();
		}
		EarthLayout layout = ClientEarth.layout();
		int n = slice.getAsInt();
		if (!(EarthMapping.distanceToSurface(layout, eye.x, SpaceSlices.toGlobalY(n, eye.y), eye.z) > 0.0)) {
			return List.of();
		}
		return EarthGps.project(ClientPersonalGps.state().points(), layout, n, eye);
	}

	/** Position monde du marqueur pour l'image : pose de rendu du vaisseau chargé, sinon la position connue du serveur. */
	public static Vec3 position(GpsMarkersPayload.Marker marker, float partialTick) {
		if (marker.ship().isEmpty()) {
			return marker.position();
		}
		ClientLevel level = Minecraft.getInstance().level;
		if (level != null) {
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (!ship.isRemoved() && ship.getUUID().equals(marker.ship().get()) && ship.getClientExtension() instanceof ClientShipState state
					&& !Double.isNaN(state.playbackTick())) {
					return state.renderTransform(partialTick).toWorld(marker.local());
				}
			}
		}
		return marker.position();
	}
}
