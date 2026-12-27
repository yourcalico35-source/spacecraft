package com.spacecraft.tools;

import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Réglages serveur des outils de vaisseau (P9_DESIGN §15, lot 3), posés au lot S. Statiques comme {@code ShipSettings} ;
 * valeurs par défaut tirées de {@link BlockDefinitions} (source unique).
 */
public final class ShipToolSettings {
	/**
	 * Dureté abattue par tick par une foreuse de vaisseau pleinement alimentée (pierre 1,5 : 16 blocs par seconde). Gardée
	 * pour la zone de 3 × 3 (2026-10-28) : même énergie et même coût par bloc ; le tunnel de 9 blocs par tranche avance à
	 * ≈ 1,8 bloc par seconde dans la pierre (3,2 avec l'ancienne croix de 5).
	 */
	public static double drillRatePerTick = BlockDefinitions.SHIP_DRILL.rate();
	/**
	 * Blocs abattus au plus par une foreuse de vaisseau et par tick (2026-12-16), le reste du budget du tick étant perdu : les
	 * blocs de dureté nulle (herbes, fleurs, torches) ne coûtent rien au débit, et une zone de 18 cases tombait en un tick. La
	 * neige (6 par tick) reste sous la borne.
	 */
	public static int drillMaxBreaksPerTick = 8;
	/**
	 * Foreuse arrêtée par un cargo plein sur un bloc abattu (revue du 2026-12-16, I3) : ticks entre deux essais de casse du même
	 * bloc (accord des protections, butin, place au réseau) ; entre-temps, l'état « cargo plein » est rendu sans rien recalculer.
	 */
	public static int drillCargoRetryInterval = 10;
	/** Vitesses relatives de soudure et de meulage (× outil de référence : 1 = bloc soudé en {@code buildSeconds}). */
	public static double welderSpeed = BlockDefinitions.SHIP_WELDER.rate();
	public static double grinderSpeed = BlockDefinitions.SHIP_GRINDER.rate();
	/** Blocs travaillés au plus à la fois par une soudeuse ou une meuleuse. */
	public static int maxTargets = BlockDefinitions.SHIP_WELDER.maxTargets();
	/**
	 * Cases projetées du monde refusées par la limite de vaisseaux et de bases (nouvelle base) examinées au plus par une soudeuse
	 * et par tick, en plus de ses {@link #maxTargets} cibles : au-delà, ses autres cases projetées du monde attendent le tick
	 * suivant. Chaque refus coûte un parcours « nouvelle base » ({@code StaticGridManager#wouldStartNewGrid}, au plus 256 blocs
	 * membres visités) : une grande projection refusée ne coûte pas un parcours complet à chaque tick.
	 */
	public static int maxBaseRefusals = 16;
	/**
	 * Cases de parties mobiles refusées (place prise, tête refusée par sa base) examinées au plus par une soudeuse et par tick, en plus de ses
	 * {@link #maxTargets} cibles : chacune coûte une recherche d'obstacles dans le terrain et les vaisseaux ({@code CellClearance#blockFits}).
	 */
	public static int maxObstructed = 4;
	/**
	 * Ticks avant de réessayer une case refusée. Si des bras repliés superposent plus de cases que {@link #maxObstructed} n'en laisse examiner
	 * dans ce délai, le balayage reprend chaque fois où il s'est arrêté : une case libre derrière des cases prises finit toujours par passer.
	 */
	public static int obstructedRetryInterval = 10;
	/** Intervalle des effets (particules, sons) d'un outil qui travaille (ticks). */
	public static int effectInterval = 4;
	/**
	 * Foreuse sans pilote aux commandes : intervalle minimal entre deux lâchers d'orbes d'expérience regroupées, à la tête de
	 * la foreuse (ticks ; un dernier à l'arrêt).
	 */
	public static int drillExperienceInterval = 20;
	/**
	 * Refus des mods de protection mémorisés par outil (cibles refusées une fois ne sont plus redemandées tant que l'outil
	 * reste en marche) ; au-delà, la mémoire est vidée (bornée).
	 */
	public static int maxRememberedTargets = 4096;

	private ShipToolSettings() {
	}
}
