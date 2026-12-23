package com.spacecraft.remote.camera;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur de la famille « caméras » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings} ;
 * REMOTE_CONTROL_DESIGN, lot 6).
 * <ul>
 *   <li>{@link #MAX_SCAN_RANGE} : plafond de la charge de balayage d'une caméra (m), 2 000 par défaut comme dans Space Engineers ;
 *       la charge monte de 2 000 m/s ({@link ScanCharge}) jusqu'à ce plafond. Abaissé, il borne aussitôt la charge des caméras ; 0
 *       interdit tout balayage et tout verrouillage.</li>
 *   <li>{@link #LINKED_VIEW_RADIUS} (lot 6B, complément D13 §3) : rayon (chunks) du ticket de chargement, sans simulation, autour d'une
 *       caméra liée regardée ({@code CameraViewTicket}), borné par la distance de vue du serveur ; 4 par défaut (81 chunks), 0 coupe
 *       les vues liées (les vues ouvertes finissent au contrôle suivant).</li>
 * </ul>
 */
public final class CameraSettings {
	/** Nom du plafond de la charge de balayage. */
	public static final String MAX_SCAN_RANGE_NAME = "cameras.max_scan_range";
	public static final IntSetting MAX_SCAN_RANGE = new IntSetting(MAX_SCAN_RANGE_NAME, 2000, 0, 10_000,
		"config.spacecraft.cameras.max_scan_range");

	/** Nom du rayon du ticket des vues liées. */
	public static final String LINKED_VIEW_RADIUS_NAME = "cameras.linked_view_radius";
	public static final IntSetting LINKED_VIEW_RADIUS = new IntSetting(LINKED_VIEW_RADIUS_NAME, 4, 0, 32,
		"config.spacecraft.cameras.linked_view_radius");

	public static final List<IntSetting> ALL = List.of(MAX_SCAN_RANGE, LINKED_VIEW_RADIUS);

	private CameraSettings() {
	}

	/** Plafond de la charge de balayage (m). */
	public static double maxScanRange() {
		return MAX_SCAN_RANGE.get();
	}

	/** Rayon (chunks) du ticket des vues liées ; 0 : vues liées coupées. */
	public static int linkedViewRadius() {
		return LINKED_VIEW_RADIUS.get();
	}

	/** Les vues liées par antenne sont-elles permises ? */
	public static boolean linkedViews() {
		return LINKED_VIEW_RADIUS.get() > 0;
	}
}
