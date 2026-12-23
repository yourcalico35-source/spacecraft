package com.spacecraft.camera;

/**
 * Distances de la caméra orbitale ({@code CAMERA_DESIGN.md} décision 1), en blocs.
 * <ul>
 *   <li>À pied : défaut vanilla ({@code max(échelle·attribut, échelle monture·attribut monture)}, 4 blocs sans modification) ;
 *       le réglage du joueur est une distance « à l'échelle 1 » ({@value #FOOT_DEFAULT} = vanilla), bornée à
 *       [{@value #FOOT_MIN} ; {@value #FOOT_MAX}] puis mise à l'échelle du défaut vanilla.</li>
 *   <li>Véhicule, de rayon r (demi-diagonale des bornes de blocs) : {@code d_min = r + 1,5} (hors de la sphère englobante),
 *       {@code d_défaut = max(d_min, 6, min(2,2·r + 2 ; 192))} (champ vertical de 70° : d ≥ r / sin 35° ≈ 1,74·r, plus une
 *       marge), {@code d_max = max(d_défaut, 24, min(5·r + 8 ; 320))}. Le réglage du joueur est un rapport à {@code d_défaut}.</li>
 * </ul>
 * Zoom : ×{@value #ZOOM_STEP}^(−crans) par cran de molette (vers l'avant : rapprocher).
 */
public final class OrbitLimits {
	public static final double ZOOM_STEP = 1.15;
	public static final double FOOT_DEFAULT = 4.0;
	public static final double FOOT_MIN = 1.5;
	public static final double FOOT_MAX = 16.0;

	private OrbitLimits() {
	}

	/** Demi-diagonale (blocs) de bornes de dimensions {@code dx × dy × dz}. */
	public static double radius(double dx, double dy, double dz) {
		return 0.5 * Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	public static double vehicleMin(double radius) {
		return radius + 1.5;
	}

	public static double vehicleDefault(double radius) {
		return Math.max(Math.max(vehicleMin(radius), 6.0), Math.min(2.2 * radius + 2.0, 192.0));
	}

	public static double vehicleMax(double radius) {
		return Math.max(Math.max(vehicleDefault(radius), 24.0), Math.min(5.0 * radius + 8.0, 320.0));
	}

	/** Distance voulue au volant : {@code zoom · d_défaut}, bornée à [d_min ; d_max]. */
	public static double vehicleDistance(double radius, double zoom) {
		return OrbitMath.clamp(zoom * vehicleDefault(radius), vehicleMin(radius), vehicleMax(radius));
	}

	/** Rapport de zoom au volant après {@code notches} crans, borné pour que la distance reste dans [d_min ; d_max]. */
	public static double zoomVehicle(double zoom, double notches, double radius) {
		double def = vehicleDefault(radius);
		return OrbitMath.clamp(zoom(zoom, notches), vehicleMin(radius) / def, vehicleMax(radius) / def);
	}

	/**
	 * Distance voulue à pied : réglage du joueur {@code user} (blocs à l'échelle 1, {@value #FOOT_DEFAULT} = vanilla) rapporté au
	 * défaut vanilla de l'entité {@code vanillaDefault}, bornée à [1,5 ; 16]·{@code scale}.
	 */
	public static double footDistance(double user, double vanillaDefault, double scale) {
		double clampedUser = OrbitMath.clamp(user, FOOT_MIN, FOOT_MAX);
		return OrbitMath.clamp(clampedUser * vanillaDefault / FOOT_DEFAULT, FOOT_MIN * scale, FOOT_MAX * scale);
	}

	/** Réglage à pied après {@code notches} crans, borné à [{@value #FOOT_MIN} ; {@value #FOOT_MAX}]. */
	public static double zoomFoot(double user, double notches) {
		return OrbitMath.clamp(zoom(user, notches), FOOT_MIN, FOOT_MAX);
	}

	/** {@code value · 1,15^(−notches)}. */
	public static double zoom(double value, double notches) {
		return value * Math.pow(ZOOM_STEP, -notches);
	}
}
