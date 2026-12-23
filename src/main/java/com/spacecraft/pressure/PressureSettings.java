package com.spacecraft.pressure;

import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Réglages de la pressurisation (P7), comme {@code ConstructionSettings} : valeurs par défaut en attendant le fichier de
 * configuration. Les GameTests d'un même lot tournant ensemble, aucun test ne doit les modifier.
 */
public final class PressureSettings {
	/** « O2 équivalent » d'une case d'air (litres par m³) : une case pleine = une recharge de combinaison. */
	public static double litresPerCell = 100.0;
	/** Au-delà de ce volume (cases), une pièce est « trop grande » : traitée comme une fuite. */
	public static int maxRoomCells = 4096;
	/** Délai (ticks) entre le premier changement de bloc touchant une pièce et son recalcul ; jamais repoussé. */
	public static int recomputeDelayTicks = 4;
	/** Cases parcourues par tick et par gestionnaire (monde ou vaisseau) ; un parcours commencé n'est jamais coupé. */
	public static int cellBudgetPerTick = 16384;
	/** Revérification des pièces qui fuient et des graines en attente (chunk inaccessible). */
	public static int leakRecheckTicks = 100;
	/** Revérification des pièces étanches : filet de sécurité contre une écriture de bloc qui contournerait M11. */
	public static int sealedRecheckTicks = 1200;
	/** Rétention des graines de bouche et des pièces qui fuient sans demande d'une bouche (ticks). */
	public static int ventGraceTicks = 40;
	/** Débit d'une bouche en pressurisation comme en dépressurisation (litres par tick). */
	public static double ventFlowLitresPerTick = 20.0;
	/** Puissance d'une bouche pendant le pompage : la moitié d'un kit de survie (25 kW). */
	public static double ventPowerMW = 0.5 * BlockDefinitions.SURVIVAL_KIT.powerMW();
	/** Admission d'O2 d'une bouche en dépressurisation à l'air libre respirable, multipliée par la densité (litres par tick). */
	public static double atmosphereIntakeLitresPerTick = 5.0;
	/** Niveau d'O2 à partir duquel l'air d'une pièce étanche est respirable. */
	public static double breathableRoomLevel = 0.5;
	/** Écriture d'un enregistrement d'O2 en cours de jeu dès que l'O2 a changé de ce pourcentage de la capacité... */
	public static double recordQuantumRatio = 0.01;
	/** ... ou d'au moins ce nombre de litres. */
	public static double recordQuantumLitres = 50.0;
	/** Une perte d'au moins ce nombre de litres d'une pièce étanche devenue non étanche est une décompression. */
	public static double blowoutMinLitres = 200.0;
	/** Souffle d'une décompression : entités poussées vers la brèche (P7 étape 9). */
	public static boolean blowoutEnabled = true;
	/** Durée du souffle (ticks) ; son intensité décroît linéairement jusqu'à zéro. */
	public static int blowoutTicks = 12;
	/** Accélération par tick (blocs/tick²) vers la brèche au début du souffle, multipliée par la pression perdue (0 à 1). */
	public static double blowoutAccel = 0.08;
	/** Vitesse (blocs/tick) au-delà de laquelle le souffle n'accélère plus une entité vers la brèche. */
	public static double blowoutMaxSpeed = 1.0;
	/** Souffles simultanés au plus par gestionnaire de pièces (les suivants sont ignorés). */
	public static int blowoutMaxActive = 16;
	/** Délai (ticks) entre deux phases de la porte coulissante : ouverture complète en trois phases. */
	public static int doorPhaseTicks = 3;
	/** Délai (ticks) entre deux phases de la porte de hangar : rideau levé en trois phases (1,2 s). */
	public static int hangarDoorPhaseTicks = 8;
	/**
	 * Délai (ticks) entre deux quarts de case du rideau de la porte de hangar à caisson : 8 ticks par bloc, 1,6 s pour un rideau
	 * de 4 blocs (HANGAR_SHUTTER_DESIGN, décision 1).
	 */
	public static int hangarShutterStepTicks = 2;
	/** Nombre maximal de blocs d'une porte (groupe de blocs voisins de même axe). */
	public static int doorGroupMax = 64;
	/** Cadence (ticks) de mise à jour de l'état de pièce des joueurs (HUD). */
	public static int hudSyncTicks = 4;
	/** Rayon (blocs) de la superposition de débogage autour d'un opérateur abonné. */
	public static double debugRadius = 64.0;
	/** Cadence (ticks) d'envoi de la superposition de débogage. */
	public static int debugSyncTicks = 10;
	/** Après une connexion ou un changement de dimension, l'air d'une pièce encore en calcul compte comme « en attente ». */
	public static int loginGraceTicks = 100;
	/** Rayon (blocs) dans lequel une pièce en attente retarde le verdict de respiration pendant le délai de grâce. */
	public static double loginGraceRadius = 16.0;

	private PressureSettings() {
	}

	/** Capacité (litres) d'une pièce de {@code cells} cases. */
	public static double capacity(int cells) {
		return cells * litresPerCell;
	}

	/** Écart d'O2 à partir duquel l'enregistrement d'une pièce de cette capacité est réécrit en cours de jeu. */
	public static double recordQuantum(double capacity) {
		return Math.max(capacity * recordQuantumRatio, recordQuantumLitres);
	}
}
