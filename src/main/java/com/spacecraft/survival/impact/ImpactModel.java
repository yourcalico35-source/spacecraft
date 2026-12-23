package com.spacecraft.survival.impact;

import com.spacecraft.survival.SuitSettings;

/**
 * Chocs du personnage (COLLISION_DAMAGE.md §8), partie pure : courbe des dégâts et freinage maximal sans contact.
 *
 * <p>Courbe : {@code 20 × (Δv² − Δv₀²) / (Δv_mort² − Δv₀²)} au-delà de {@code Δv₀}, la même formule que pour les occupants
 * d'un vaisseau qui s'écrase ({@code CrashInjuries}, 12 et 32 m/s), avec des seuils propres au personnage
 * ({@link SuitSettings#impactSafeSpeedChange}, {@link SuitSettings#impactLethalSpeedChange} : 12 et 45 m/s) : 15 m/s
 * 0,86 point, 20 m/s (vitesse maximale de la poussée du jetpack) 2,72, 25 m/s 5,11, 30 m/s 8,04, 35 m/s 11,5, 40 m/s 15,5,
 * 45 m/s 20 (mortel), 50 m/s 24,9.
 */
public final class ImpactModel {
	/** Ticks par seconde : vitesses des échantillons en blocs/tick, seuils en m/s. */
	public static final double TICKS_PER_SECOND = 20.0;

	private ImpactModel() {
	}

	/** Dégâts (points de vie) d'une variation de vitesse {@code speedChange} (m/s) ; 0 jusqu'à {@code safe}. */
	public static float damage(double speedChange, double safe, double lethal) {
		if (!(speedChange > safe) || !(lethal > safe)) {
			return 0.0F;
		}
		return (float) (20.0 * (speedChange * speedChange - safe * safe) / (lethal * lethal - safe * safe));
	}

	/** Dégâts d'un choc du personnage avec les réglages courants ({@link SuitSettings#impactSafeSpeedChange}). */
	public static float damage(double speedChange) {
		return damage(speedChange, SuitSettings.impactSafeSpeedChange, SuitSettings.impactLethalSpeedChange);
	}

	/**
	 * Freinage maximal qu'un joueur peut obtenir en un tick sans rien toucher (blocs/tick²), dans n'importe quelle direction :
	 * poussée du jetpack sur ses trois axes s'il est utilisable ({@code A·√3}), gravité ({@code g}, qui freine une montée),
	 * plus {@link SuitSettings#impactBrakingTolerance}. Sans jetpack en apesanteur, presque rien : on ne freine pas dans le vide.
	 *
	 * @param gravity intensité de la gravité ressentie (blocs/tick²)
	 */
	public static double braking(boolean jetpack, double gravity) {
		double thrust = jetpack ? SuitSettings.jetpackAcceleration * Math.sqrt(3.0) : 0.0;
		return thrust + Math.abs(gravity) + SuitSettings.impactBrakingTolerance;
	}

	/**
	 * Seuil d'examen d'une approche (blocs/tick) : la moitié de la vitesse sans dégât (6 m/s), pour suivre les contacts à
	 * temps ; en dessous, aucune requête de collision.
	 */
	public static double watchedApproach() {
		return 0.5 * SuitSettings.impactSafeSpeedChange / TICKS_PER_SECOND;
	}
}
