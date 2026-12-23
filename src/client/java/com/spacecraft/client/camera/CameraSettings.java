package com.spacecraft.client.camera;

import com.spacecraft.camera.OrbitLimits;
import com.spacecraft.client.ClientSettings;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

/**
 * Réglages de la caméra orbitale ({@code CAMERA_DESIGN.md} décision 6), dans {@code config/spacecraft-client.properties}
 * ({@link ClientSettings}, partagé avec F7) :
 * <ul>
 *   <li>{@code camera.mode} : {@code orbit} (caméra du mod à la troisième personne, défaut) ou {@code vanilla} ;</li>
 *   <li>{@code camera.halo}, {@code camera.reticle}, {@code camera.levelHorizon}, {@code camera.listenerAtTarget} : halo du
 *       joueur caché, réticule projeté, horizon de niveau au volant en gravité, écoute des sons au pivot (vrais par défaut) ;</li>
 *   <li>{@code camera.smoothing} ∈ [0,25 ; 2] (1 : défaut) : pulsations des ressorts divisées par ce facteur ; plancher de 0,25,
 *       jamais rigide (la caméra ne doit pas passer d'un côté d'un mur à l'autre d'une image à la suivante) ;</li>
 *   <li>{@code camera.foot.distance} : recul à pied à l'échelle 1, [1,5 ; 16], 4 = vanilla ; {@code camera.vehicle.zoom} :
 *       rapport au recul par défaut du véhicule.</li>
 * </ul>
 * Écritures différées de 2 s (molette : une écriture par geste, pas par cran), forcées à la
 * déconnexion et à l'arrêt du client. Thread client.
 */
public final class CameraSettings {
	public enum Mode {
		ORBIT, VANILLA
	}

	static final String KEY_MODE = "camera.mode";
	static final String KEY_HALO = "camera.halo";
	static final String KEY_RETICLE = "camera.reticle";
	static final String KEY_LEVEL_HORIZON = "camera.levelHorizon";
	static final String KEY_LISTENER = "camera.listenerAtTarget";
	static final String KEY_SMOOTHING = "camera.smoothing";
	static final String KEY_FOOT_DISTANCE = "camera.foot.distance";
	static final String KEY_VEHICLE_ZOOM = "camera.vehicle.zoom";
	/** Écriture différée (2 s) : un geste de molette n'écrit qu'une fois. */
	private static final long SAVE_DELAY_NANOS = 2_000_000_000L;
	/** Bornes du rapport de zoom au volant enregistré (le zoom effectif est borné par la taille du vaisseau). */
	private static final double VEHICLE_ZOOM_MIN = 0.05;
	private static final double VEHICLE_ZOOM_MAX = 20.0;

	private static Mode mode = Mode.ORBIT;
	private static boolean halo = true;
	private static boolean reticle = true;
	private static boolean levelHorizon = true;
	private static boolean listenerAtTarget = true;
	private static double smoothing = 1.0;
	private static double footDistance = OrbitLimits.FOOT_DEFAULT;
	private static double vehicleZoom = 1.0;
	/** Écriture différée en attente, et son échéance ({@code System.nanoTime}, qui peut être négatif). */
	private static boolean savePending;
	private static long saveDeadline;
	/** Lissage minimal : aucun réglage ne rend la caméra rigide (elle traverserait un mur d'une image à l'autre). */
	static final double SMOOTHING_MIN = 0.25;

	private CameraSettings() {
	}

	/** Relit les réglages et branche l'écriture différée (fin de tick), forcée à la déconnexion et à l'arrêt. */
	public static void initialize() {
		reload();
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (savePending && System.nanoTime() - saveDeadline >= 0L) {
				flush();
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(CameraSettings::flush));
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> flush());
	}

	/** Relit le fichier (valeurs par défaut pour les clés absentes ou illisibles). */
	public static void reload() {
		Properties properties = ClientSettings.read();
		mode = "vanilla".equalsIgnoreCase(properties.getProperty(KEY_MODE, "orbit").trim()) ? Mode.VANILLA : Mode.ORBIT;
		halo = ClientSettings.getBoolean(properties, KEY_HALO, true);
		CameraHalo.setEnabled(halo);
		reticle = ClientSettings.getBoolean(properties, KEY_RETICLE, true);
		levelHorizon = ClientSettings.getBoolean(properties, KEY_LEVEL_HORIZON, true);
		listenerAtTarget = ClientSettings.getBoolean(properties, KEY_LISTENER, true);
		smoothing = ClientSettings.getDouble(properties, KEY_SMOOTHING, 1.0, SMOOTHING_MIN, 2.0);
		footDistance = ClientSettings.getDouble(properties, KEY_FOOT_DISTANCE, OrbitLimits.FOOT_DEFAULT, OrbitLimits.FOOT_MIN,
			OrbitLimits.FOOT_MAX);
		vehicleZoom = ClientSettings.getDouble(properties, KEY_VEHICLE_ZOOM, 1.0, VEHICLE_ZOOM_MIN, VEHICLE_ZOOM_MAX);
		savePending = false;
	}

	public static Mode mode() {
		return mode;
	}

	/** Halo du joueur (ou du vaisseau piloté) caché par le terrain (lot 5, {@code CameraHalo}). */
	public static boolean halo() {
		return halo;
	}

	public static boolean reticle() {
		return reticle;
	}

	public static boolean levelHorizon() {
		return levelHorizon;
	}

	public static boolean listenerAtTarget() {
		return listenerAtTarget;
	}

	public static double smoothing() {
		return smoothing;
	}

	public static double footDistance() {
		return footDistance;
	}

	public static double vehicleZoom() {
		return vehicleZoom;
	}

	public static void setMode(Mode value) {
		mode = value;
		scheduleSave();
	}

	public static void setHalo(boolean value) {
		halo = value;
		CameraHalo.setEnabled(value);
		scheduleSave();
	}

	public static void setReticle(boolean value) {
		reticle = value;
		scheduleSave();
	}

	public static void setLevelHorizon(boolean value) {
		levelHorizon = value;
		scheduleSave();
	}

	public static void setListenerAtTarget(boolean value) {
		listenerAtTarget = value;
		scheduleSave();
	}

	public static void setSmoothing(double value) {
		smoothing = Math.clamp(value, SMOOTHING_MIN, 2.0);
		scheduleSave();
	}

	public static void setFootDistance(double value) {
		footDistance = Math.clamp(value, OrbitLimits.FOOT_MIN, OrbitLimits.FOOT_MAX);
		scheduleSave();
	}

	public static void setVehicleZoom(double value) {
		vehicleZoom = Math.clamp(value, VEHICLE_ZOOM_MIN, VEHICLE_ZOOM_MAX);
		scheduleSave();
	}

	/** Une écriture est-elle en attente ? (tests) */
	public static boolean savePending() {
		return savePending;
	}

	/** Écrit maintenant les réglages en attente (toutes les clés de la caméra, les autres clés du fichier gardées). */
	public static void flush() {
		if (!savePending) {
			return;
		}
		savePending = false;
		Map<String, String> values = new LinkedHashMap<>();
		values.put(KEY_MODE, mode == Mode.VANILLA ? "vanilla" : "orbit");
		values.put(KEY_HALO, Boolean.toString(halo));
		values.put(KEY_RETICLE, Boolean.toString(reticle));
		values.put(KEY_LEVEL_HORIZON, Boolean.toString(levelHorizon));
		values.put(KEY_LISTENER, Boolean.toString(listenerAtTarget));
		values.put(KEY_SMOOTHING, number(smoothing));
		values.put(KEY_FOOT_DISTANCE, number(footDistance));
		values.put(KEY_VEHICLE_ZOOM, number(vehicleZoom));
		ClientSettings.write(values);
	}

	private static void scheduleSave() {
		saveDeadline = System.nanoTime() + SAVE_DELAY_NANOS;
		savePending = true;
	}

	private static String number(double value) {
		return String.format(Locale.ROOT, "%.4f", value);
	}
}
