package com.spacecraft.logic;

/**
 * Réglages serveur de la logique (P9_DESIGN §15), statiques comme {@code ShipSettings} (en attendant une configuration
 * de mod). Posés au lot S : ceux du socle (plafonds d'actions, file différée, débits) ; les autres servent aux blocs du
 * lot 2 (minuterie, capteur, contrôleur, terminal, barre d'outils).
 *
 * <p>Audit de sécurité du 2026-12-05 (P9_DESIGN §25) : les bornes déterministes par construction (actions, visites, quotas
 * de la file par construction) valent partout ; celles par propriétaire ou fondées sur le temps (quota par propriétaire,
 * part réservée, budget de travail de la file et part d'un propriétaire, garde-fou en millisecondes, visites par
 * propriétaire, {@code trigger_now}, mémoire des protections, débit des boutons) ne jouent qu'en multijoueur
 * ({@link GridAgent#ownerRequired}) : une partie solo garde son comportement.
 */
public final class LogicSettings {
	/**
	 * Actions exécutées au plus par construction et par tick (D8), pour chaque propriétaire d'auteur (audit 2.B4, 2026-12-05) :
	 * les automatismes d'un joueur n'épuisent pas le budget d'un autre sur une construction partagée.
	 */
	public static int actionsPerConstructPerTick = 256;
	/**
	 * Visites au plus par construction, par propriétaire d'auteur et par tick (audit 6.C1, 2026-12-05) : chaque cible résolue
	 * et chaque membre de groupe parcouru, exécuté ou non ; tous les membres d'un même propriétaire que l'auteur ne peut pas
	 * commander comptent pour une seule visite. Une action de groupe s'arrête dès que ce budget (ou celui des actions) est
	 * épuisé. Large : neuf emplacements sur un groupe de 900 blocs passent en un tick.
	 */
	public static int visitsPerConstructPerTick = 8_192;
	/**
	 * Visites au plus par propriétaire d'auteur et par tick dans un niveau, toutes constructions confondues (relecture de
	 * l'audit 6.C1, 2026-12-05 ; multijoueur seulement) : multiplier les constructions ne multiplie pas le budget. Nettement
	 * sous {@link #deferredWorkPerTick} (contre-revue) : un joueur ne peut pas, seul, prendre tout le travail de la file. Un
	 * joueur à plusieurs comptes en a un par compte.
	 */
	public static int visitsPerOwnerPerTick = 16_384;
	/** Taille maximale de la file des actions différées d'un niveau (D8), entrées reportées comprises. */
	public static int deferredQueueMax = 1024;
	/**
	 * Actions différées en attente au plus par construction et par propriétaire de la source (revue finale de P9, I3 ; par
	 * propriétaire depuis la relecture de l'audit du 2026-12-05) : une seule construction ne peut pas remplir la file de tout
	 * le niveau, ni un joueur y épuiser la part d'un autre.
	 */
	public static int deferredPerConstruct = 128;
	/**
	 * Actions différées en attente au plus par propriétaire de la source (audit 6.M1, 2026-12-05 ; multijoueur seulement) : un
	 * joueur, même avec plusieurs constructions, ne remplit pas la file des autres.
	 */
	public static int deferredPerOwner = 256;
	/**
	 * Part de la file différée réservée aux actions qu'un joueur déclenche lui-même (bouton, terminal, barre d'outils, écran ;
	 * audit 6.M1, 2026-12-05 ; multijoueur seulement) : les automatismes (minuteries, capteurs, programmes) n'en disposent pas.
	 * Bornée à la moitié de la file.
	 */
	public static int deferredReservedForPlayers = 128;
	/**
	 * Travail au plus de la file différée d'un niveau par tick (audit 6.C1, 2026-12-05 ; multijoueur seulement depuis la
	 * contre-revue : en solo, la file s'exécute en entier, comme avant l'audit) : une unité par entrée exécutée et par visite
	 * qu'elle entraîne. Au-delà, les entrées restantes attendent le tick suivant, à leur rang (une au moins par tick). Tant que
	 * d'autres propriétaires attendent, un propriétaire n'en prend pas plus de la moitié.
	 */
	public static int deferredWorkPerTick = 32_768;
	/**
	 * Garde-fou temps réel de la file différée (ms par tick et par niveau, audit 6.C1 ; multijoueur seulement) : au-delà, les
	 * entrées restantes attendent le tick suivant (une au moins par tick). 0 : désactivé.
	 */
	public static double deferredMillisPerTick = 5.0;
	/**
	 * Durée de la mémoire des réponses des protections du monde (ticks, audit 6.B1, 2026-12-05 ; multijoueur seulement),
	 * partagée par tous les blocs automatiques d'un même propriétaire dans un niveau : un programme ou une minuterie lancés à
	 * chaque tick ne redemandent aux mods de protection la même position qu'une fois par période ; une protection modifiée est
	 * prise en compte au plus tard une période après.
	 */
	public static int claimsMemoTicks = 20;
	/**
	 * Délai de la minuterie, en ticks (1 s à 1 h). En multijoueur, aussi l'écart minimal entre deux {@code trigger_now} d'une
	 * même minuterie venus d'un automatisme (audit 6.C1, 2026-12-05) : plus tôt, le déclenchement attend la fin du délai.
	 */
	public static int timerMinTicks = 20;
	public static int timerMaxTicks = 72_000;
	/** Étendue maximale de la boîte du capteur, en blocs, par direction. */
	public static int sensorMaxExtent = 32;
	public static int sensorIntervalTicks = 10;
	public static int eventIntervalTicks = 10;
	/** Entrées au plus dans le terminal de grille. */
	public static int terminalMaxEntries = 1024;
	/**
	 * Énergie du terminal de grille (2026-12-22) : positions du monde demandées au plus aux protections par relevé, en plus de celles déjà
	 * vérifiées pour la liste. Au-delà, les blocs du monde suivants ne sont pas comptés et l'écran le dit. Les vaisseaux n'en demandent
	 * aucune : leur propriétaire répond pour tous leurs blocs.
	 */
	public static int terminalPowerChecks = 1024;
	/** Débits par joueur : réglages de blocs ({@code BlockConfigPayload}) et barre d'outils, par seconde. */
	public static int configPerSecond = 10;
	public static int toolbarPerSecond = 10;
	/** Réglages de blocs copiés, collés ou appliqués à tous ({@code BlockSettingsPayload}) : opérations par joueur et par seconde. */
	public static int settingsCopyPerSecond = 4;
	/** Blocs modifiés au plus par un « Appliquer à tous » ; au-delà, l'écran le dit et un nouveau clic reprend la suite. */
	public static int settingsCopyMaxBlocks = 1024;
	/** Appuis par joueur et par seconde sur les panneaux de boutons (contre-revue de l'audit du 2026-12-05 ; multijoueur seulement). */
	public static int buttonPressesPerSecond = 10;
	/** Noms de groupes envoyés au plus à un écran (suggestions de l'écran de configuration, terminal). */
	public static int groupNamesMax = 32;

	private LogicSettings() {
	}
}
