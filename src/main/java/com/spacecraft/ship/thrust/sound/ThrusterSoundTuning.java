package com.spacecraft.ship.thrust.sound;

/**
 * Réglages des sons de propulseurs (THRUSTER_SOUNDS_DESIGN §4.3 à §4.6), en un seul endroit : ce sont des <b>propositions</b> à régler
 * à l'oreille avec le joueur (hypothèse H10). Aucune autre classe ne porte de valeur de réglage. Unités : S en « petits propulseurs »
 * (somme des poussées relatives, un petit vaut 1), distances en blocs, durées en secondes ({@code TAU}) ou en ticks ({@code TICKS}),
 * volumes et poids dans [0, 1] (le moteur multiplie ensuite par le curseur « Blocs »).
 */
public final class ThrusterSoundTuning {
	// --- Volume (§4.3) : V = G × min(1 ; VOLUME_SCALE × S^VOLUME_EXPONENT) -------------------------------------------------------

	/** Gain de famille de l'hydrogène. */
	public static final double GAIN_HYDROGEN = 1.0;
	/** Gain de famille de l'atmosphérique. */
	public static final double GAIN_ATMOSPHERIC = 0.85;
	/** Gain de famille de l'ionique. */
	public static final double GAIN_ION = 0.6;
	/** Volume d'un petit propulseur seul à pleine poussée (avant le gain de famille). */
	public static final double VOLUME_SCALE = 0.25;
	/** Exposant compressif : environ +2 dB par doublement de S ; plafond atteint à S = 64. */
	public static final double VOLUME_EXPONENT = 1.0 / 3.0;

	// --- Hauteur (§4.3) : k × (BASE + SLOPE × régime), bornée -----------------------------------------------------------------

	/** Facteur k d'un gros propulseur (un petit vaut 1). Ne pas baisser sans revoir la loi : le gros atmosphérique au ralenti est à 0,51. */
	public static final double LARGE_PITCH = 0.75;
	/** Hauteur de l'hydrogène à régime nul. */
	public static final double PITCH_HYDROGEN_BASE = 0.94;
	/** Pente de la hauteur de l'hydrogène avec le régime. */
	public static final double PITCH_HYDROGEN_SLOPE = 0.10;
	/** Hauteur de l'ionique à régime nul. */
	public static final double PITCH_ION_BASE = 0.88;
	/** Pente de la hauteur de l'ionique avec le régime. */
	public static final double PITCH_ION_SLOPE = 0.22;
	/** Hauteur de l'atmosphérique à régime nul (hélice au ralenti). */
	public static final double PITCH_ATMOSPHERIC_BASE = 0.68;
	/** Pente de la hauteur de l'atmosphérique avec le régime de l'hélice. */
	public static final double PITCH_ATMOSPHERIC_SLOPE = 0.47;
	/** Borne basse de la hauteur, celle du moteur ({@code SoundEngine}) : ne pas changer. */
	public static final double PITCH_MIN = 0.5;
	/** Borne haute de la hauteur, celle du moteur ({@code SoundEngine}) : ne pas changer. */
	public static final double PITCH_MAX = 2.0;

	// --- Portée et distance (§4.3) : R = min(RANGE_MAX ; R_f × (1 + RANGE_GROWTH × log10(1 + S))), gain (1 − d/R)² ---------------

	/** Portée de base de l'hydrogène (blocs). */
	public static final double RANGE_HYDROGEN = 48.0;
	/** Portée de base de l'atmosphérique (blocs). */
	public static final double RANGE_ATMOSPHERIC = 40.0;
	/** Portée de base de l'ionique (blocs). */
	public static final double RANGE_ION = 32.0;
	/** Croissance de la portée par décade de S. */
	public static final double RANGE_GROWTH = 0.6;
	/** Portée maximale (blocs). */
	public static final double RANGE_MAX = 160.0;

	// --- Air (§4.3, §4.5) : a = smoothstep(clamp(ρ / AIR_FULL_DENSITY ; 0 ; 1)) -------------------------------------------------

	/** Densité dès laquelle l'air porte pleinement le son : le seuil de respiration (y = 600 dans l'overworld). */
	public static final double AIR_FULL_DENSITY = 0.5;
	/** Lissage de l'air à l'auditeur a_L (s). */
	public static final double AIR_TAU = 0.5;

	// --- Mixage (§4.2, §4.3) ------------------------------------------------------------------------------------------------

	/** Gain de la variante coque (son transmis par la structure, sans atténuation de distance). */
	public static final double HULL_GAIN = 0.6;
	/** Niveau perçu dès lequel une voix est audible (et un son ponctuel joué). */
	public static final double AUDIBLE_LEVEL = 0.004;
	/** Lissage du premier ordre des volumes finals et de la hauteur d'une voix (s). */
	public static final double VOICE_TAU = 0.1;
	/** Distance minimale de la source placée pour la panoramique (blocs) ; le volume, lui, suit la vraie distance. */
	public static final double PAN_MIN_DISTANCE = 16.0;

	// --- Porte de démarrage et d'arrêt (§4.4) ---------------------------------------------------------------------------------

	/** La porte passe à ON dès que S atteint ce seuil. */
	public static final double GATE_ON = 0.15;
	/** La porte repasse à OFF quand S reste sous ce seuil (inclus) pendant {@link #GATE_OFF_TICKS} ticks consécutifs. */
	public static final double GATE_OFF = 0.05;
	/** Ticks consécutifs sous {@link #GATE_OFF} avant le passage à OFF. */
	public static final int GATE_OFF_TICKS = 4;
	/** Réarmement : ticks au moins entre le dernier passage à OFF et un start. */
	public static final int REARM_TICKS = 12;
	/** Ticks au moins entre deux starts d'une voix. */
	public static final int START_INTERVAL_TICKS = 20;
	/** Ticks au moins entre deux stops d'une voix. */
	public static final int STOP_INTERVAL_TICKS = 20;
	/** Régime minimal d'un son ponctuel : une petite correction des amortisseurs n'allume ni n'éteint rien. */
	public static final double EVENT_MIN_REGIME = 0.3;
	/**
	 * Fenêtre d'allumage : ticks après le passage à ON pendant lesquels le start attend encore que le régime atteigne
	 * {@link #EVENT_MIN_REGIME}. Le panache lissé n'atteint que 56 % de sa cible au premier tick : sans fenêtre, une commande de 0,5
	 * passerait ON sous 0,3 et ne s'allumerait jamais.
	 */
	public static final int START_WINDOW_TICKS = 3;
	/**
	 * Stop : ticks au moins de la phase ON avec un régime d'au moins {@link #EVENT_MIN_REGIME}. Un clignotement de 3 ticks n'en
	 * compte que 6 environ ; la décroissance du panache, elle, ne compte pas.
	 */
	public static final int STOP_MIN_ACTIVE_TICKS = 10;

	// --- Cycle de vie des boucles (§4.4) ---------------------------------------------------------------------------------------

	/** Sous ce volume (visé et lissé), une boucle commence à compter vers sa relâche. */
	public static final double RELEASE_LEVEL = 0.003;
	/** Ticks sous {@link #RELEASE_LEVEL} avant la relâche d'une boucle (un redémarrage dans ce délai la réutilise, sans start). */
	public static final int RELEASE_TICKS = 10;
	/** Ticks sans nouvel essai après un démarrage refusé ({@code NOT_STARTED}). */
	public static final int RETRY_TICKS = 40;
	/**
	 * Ticks qu'il faut au plus à un son ponctuel qui joue pour suivre son poids de l'air jusqu'à 0 (appartenance perdue, entrée dans le
	 * vide) : une coupure de 4 s ne continue pas une fois l'auditeur descendu, un étranger ne s'entend pas dans le vide.
	 */
	public static final int ONE_SHOT_FOLLOW_TICKS = 3;

	// --- Appartenance et paires (§4.5) -----------------------------------------------------------------------------------------

	/** Ticks pendant lesquels un vaisseau quitté reste « d'appartenance » (pas de battement au bord des limites d'attache). */
	public static final int OWN_HOLD_TICKS = 10;
	/** Durée du fondu croisé du recalage, quand une voix étrangère qui joue devient « à bord » (ticks). */
	public static final int RESYNC_TICKS = 4;

	// --- Vaisseaux audibles et budget (§4.6) ----------------------------------------------------------------------------------

	/** Vaisseaux audibles au plus. */
	public static final int MAX_SHIPS = 4;
	/** Instances de boucle au plus. */
	public static final int MAX_LOOPS = 16;
	/** Hystérésis de la sélection : un vaisseau étranger déjà retenu est classé à {@code distance × ce facteur}. */
	public static final double SELECTED_DISTANCE_FACTOR = 0.8;
	/** Instances de boucle d'une voix d'appartenance (normale et coque). */
	public static final int OWN_LOOP_COST = 2;
	/** Instances de boucle d'une voix étrangère (normale seule). */
	public static final int FOREIGN_LOOP_COST = 1;

	private ThrusterSoundTuning() {
	}
}
