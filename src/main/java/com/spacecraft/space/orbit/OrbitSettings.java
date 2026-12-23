package com.spacecraft.space.orbit;

import com.spacecraft.ship.ShipSettings;

/**
 * Réglages des transitions orbitales et des passages entre tranches (P6B_DESIGN §3.1, P6C_DESIGN §A et §C), champs
 * statiques comme {@link ShipSettings} en attendant le fichier de configuration. Java pur : lu par le champ d'astéroïdes
 * (génération, tous threads) et par les tests JUnit.
 *
 * <p>Overworld → espace quand le point de transit (centre de masse) atteint {@link #toSpaceY()} : arrivée dans la tranche 0
 * au-dessus du point correspondant de la Terre ({@code EarthLayout#spaceArrivalGap} + dépassement). La seule entrée vers
 * l'Overworld est la Terre (tranche 0) : arrivée à {@link #overworldArrivalY()} moins la pénétration, à
 * {@link #HYSTERESIS} blocs sous le seuil de montée (pas d'aller-retour immédiat). Le reste (préchargement, attente,
 * délais) vaut aussi pour les passages entre tranches.
 */
public final class OrbitSettings {
	/** Écart (blocs) entre un seuil et le point d'arrivée de l'autre côté : hystérésis. */
	public static final double HYSTERESIS = 32.0;
	/** Préchargement : distance d'anticipation du seuil = max(minimum, vitesse d'approche × ce délai). */
	public static double preloadLeadSeconds = 3.0;
	public static double preloadMinBlocks = 64.0;
	/** Ticks entre deux essais de passage d'un vaisseau qui attend (chunks, obstruction, bordure). */
	public static int arrivalRetryTicks = 10;
	/** Destination obstruée : le délai entre deux essais double à chaque refus, jusqu'à ce plafond (ticks). */
	public static int maxObstructedRetryTicks = 200;
	/** Délai sans nouveau passage après une transition (vaisseau ou joueur seul). */
	public static int transitCooldownTicks = 40;
	/** Croisière après un passage (amortisseurs et gyroscopes en pause tant que le pilote ne renvoie rien), au plus. */
	public static int transitCoastTicks = 40;
	/** Les joueurs seuls (jetpack, vol créatif) suivent les mêmes règles (Terre et tranches). */
	public static boolean playerTransit = true;
	/** Le ticket de préchargement est rendu ce nombre de ticks après le passage. */
	public static int preloadReleaseTicks = 60;
	/** Message d'attente au pilote : après ce délai, puis à cet intervalle (ticks). */
	public static int waitMessageDelayTicks = 40;
	public static int waitMessageIntervalTicks = 100;

	private OrbitSettings() {
	}

	/** Overworld : seuil de passage vers l'espace, l'altitude d'orbite (gravité naturelle nulle). */
	public static double toSpaceY() {
		return ShipSettings.orbitAltitudeY;
	}

	/** Overworld : arrivée d'une rentrée (point de transit), avant la pénétration retranchée ; sous le seuil de montée. */
	public static double overworldArrivalY() {
		return toSpaceY() - HYSTERESIS;
	}
}
