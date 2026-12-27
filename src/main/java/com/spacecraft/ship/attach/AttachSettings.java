package com.spacecraft.ship.attach;

/**
 * Réglages de la vie à bord (attache des joueurs, validation serveur). Valeurs par défaut en attendant le fichier de
 * configuration ({@code SpaceCraftConfig}). Distances en blocs, durées en ticks.
 */
public final class AttachSettings {
	/** Attache par zone : un bloc du vaisseau à au plus cette distance sous la boîte locale. */
	public static double supportDistance = 2.0;
	/**
	 * Attache par zone au-dessus d'un pont très penché vers lequel son champ fait tomber le joueur ({@link ShipLocalGravity#pullsOntoDeck}) :
	 * pieds à moins de cette distance au-dessus du bloc le plus haut. Au contact, l'œil reculerait d'un coup de 1,3 à 1,4 bloc
	 * ({@link AttachFrames#uprightFeet}). Un bloc, la marge du serveur ({@link ShipMoveValidator#claim}).
	 */
	public static double fieldAttachReach = 1.0;
	/** Détachement : la boîte prévue doit sortir des limites du vaisseau élargies de cette marge (hystérésis). */
	public static double detachMargin = 0.5;
	/**
	 * En vol au bord d'un vaisseau penché, encore à bord tant que sa boîte, redressée dans le monde, serait à moins de cette distance (blocs)
	 * de la coque ({@link FlightBoarding}, hystérésis). Plus que la poussée d'un tick : elle n'est pas dans la vitesse à l'attache.
	 */
	public static double uprightClearance = 0.25;
	/**
	 * Revendication en vol : distance maximale (blocs) du corps aux limites du vaisseau. Debout dans le monde contre un vaisseau penché, l'œil
	 * en est à 1,68 bloc au plus (coin le plus loin de la boîte) ; à bord, le corps va de 0,3 bloc vers une paroi, mais de 0,18 seulement vers
	 * un plancher au-dessus de sa tête : 1,5 bloc, plus le premier pas à bord, qui peut l'en éloigner (0,15 en vol créatif).
	 */
	public static double flightClaimMargin = 1.75;

	/**
	 * Plus vite (blocs par tick, par rapport au vaisseau), un joueur en vol ne monte pas à bord devant une ouverture ({@link FlightBoarding}) :
	 * son premier pas serait trop long pour la continuité exigée par le serveur ({@link #attachContinuity}).
	 */
	public static double openingMaxSpeed = 1.25;
	/** Distance d'appui qui garde un joueur en l'air attaché au-dessus du pont (saut, vol créatif bas). */
	public static double detachSupportDistance = 2.5;
	/** Un bloc du monde plus haut de cette distance que le bloc du vaisseau, sous le joueur, le porte à sa place ({@link ShipHold#support}). */
	public static double supportHidden = 0.1;
	/** Distance (blocs) à laquelle un joueur que le vaisseau ne porte pas touche un bloc du monde : il est rendu au monde. */
	public static double terrainTouch = 0.02;
	/** En vol sans appui, pas d'attache à moins de cette distance (blocs) d'un bloc du monde (hystérésis de {@link #terrainTouch}). */
	public static double terrainClearance = 1.0;
	/** Portée (blocs) de la recherche des parois d'un intérieur du vaisseau ({@link ShipHold#enclosed}). */
	public static int interiorReach = 32;
	/** Écart maximal (blocs) dont un bloc du monde repousse un joueur porté que la rotation du vaisseau y enfonce ({@link TerrainBody#carry}). */
	public static double terrainPush = 0.6;
	/**
	 * Ticks sans pas accepté après lesquels les pieds annoncés d'un joueur qu'un bloc du monde retient à bord rejoignent sa place. Plus qu'un
	 * aller-retour à 300 ms : un client normal, qui envoie un pas par tick, n'est pas concerné.
	 */
	public static int heldAlignTicks = 10;
	/** Déplacement (blocs par tick) au-delà duquel un vaisseau s'est téléporté, pas déplacé ({@link TerrainBody#carry}). */
	public static double terrainCarryLimit = 8.0;
	/** Écart maximal (blocs) entre l'œil et la place libre d'un joueur rendu au monde ({@link TerrainBody#uprightPlace}). */
	public static double uprightPush = 1.5;
	/** Boîtes comparées au plus pour chercher cette place (0,5 ms environ) : au-delà, il n'y en a pas. */
	public static int uprightTests = 100_000;
	/** Après un détachement, pas de ré-attache au même vaisseau pendant ce délai (sauf contact par le dessus). */
	public static int reattachCooldown = 5;
	/** Adhérence statique : pas de glissade tant que la pente gravitaire reste sous ce rapport (≈ 31°). */
	public static double stiction = 0.6;
	/**
	 * La même dans le champ d'un vaisseau (≈ 46°, donc 45° compris) : un générateur se penche ({@code GravityPull}), et l'équipage doit tenir
	 * debout jusque-là. Sans champ, ou là où la gravité naturelle les annule, c'est {@link #stiction} ({@link #grip}).
	 */
	public static double fieldStiction = 1.05;
	/** Pas local maximal par tick client accepté par le serveur. */
	public static double maxStepPerTick = 2.0;
	/**
	 * Seau de pas (audit du 2026-12-05, 1.H2) : distance locale acceptée rendue par tick serveur (blocs), comme le pas maximal.
	 * Le seau borne la distance totale acceptée sur une durée, quel que soit le nombre de paquets reçus.
	 */
	public static double stepBudgetPerTick = 2.0;
	/**
	 * Contenance du seau de pas (blocs) : rafale tolérée quand des paquets retenus par le réseau arrivent d'un coup. 64 blocs,
	 * c'est 64 ticks au jetpack à pleine vitesse (1 bloc/tick), la profondeur de l'historique des poses : un à-coup de plus de
	 * 3 s est de toute façon hors de l'historique.
	 */
	public static double stepBudgetCapacity = 64.0;
	/**
	 * Seau de balayage (audit du 2026-12-05, 1.H2, quatrième passage) : longueur (blocs) de balayage dans le monde rendue par tick
	 * serveur pour les revendications et détachements d'un joueur ({@code CarrySweep}). Un client modifié qui alterne revendications
	 * et détachements à une pose ancienne d'un vaisseau rapide ferait balayer jusqu'à deux fois 256 blocs par tick ; seau vide, la
	 * revendication est refusée (le client recommence) et le détachement part de la pose courante (balayage d'un tick). 16 blocs
	 * par tick (320 par seconde) : une transition honnête à 100 m/s sous 36 ticks de retard en coûte 180.
	 */
	public static double sweepBudgetPerTick = 16.0;
	/**
	 * Contenance du seau de balayage (blocs) : près de trois transitions honnêtes de suite dans le pire cas (100 m/s, 36 ticks de
	 * retard), une douzaine à 50 m/s sous 16 ticks.
	 */
	public static double sweepBudgetCapacity = 512.0;
	/**
	 * Marge (blocs) autour des limites des blocs du vaisseau au-delà de laquelle le serveur détache un joueur attaché (1.H2).
	 * Le client se détache lui-même bien avant : boîte prévue hors des limites élargies de {@link #detachMargin} (0,5) sans
	 * bloc à moins de {@link #detachSupportDistance} (2,5) dessous. 4 blocs couvrent cette enveloppe, un pas d'un tick (2 au
	 * plus) et un bloc retiré que le client n'a pas encore vu.
	 */
	public static double serverBoundsMargin = 4.0;
	/**
	 * Vol sans appui (1.H2) : ticks serveur tolérés sans aucun bloc autour du joueur, à la gravité vanilla d'un joueur (0,08),
	 * comme l'anticheat vanilla ({@code getMaximumFlyingTicks}) ; multipliés par {@code 0,08 / g} sous une gravité locale plus
	 * faible. Les ticks de descente ne comptent pas ({@link #fallPerTick}) ; en apesanteur, le compteur reste à zéro.
	 */
	public static int maxUnsupportedTicks = 80;
	/**
	 * Juge aussi le vol sans appui à bord quand le serveur autorise le vol ({@code allow-flight}). Faux : comme vanilla, qui ne juge
	 * alors pas le vol dans le monde (serveur dédié réglé ainsi, solo, LAN). Les GameTests le mettent à vrai (leur serveur autorise
	 * le vol).
	 */
	public static boolean judgeFloatingWhenFlightAllowed = false;
	/**
	 * Vol sans appui (1.H2) : un tick n'est pas compté quand le dernier pas accepté descend de plus de cette distance par tick
	 * selon la gravité locale, comme vanilla ({@code clientIsFloating} exige un déplacement vertical d'au moins −0,03125).
	 */
	public static double fallPerTick = 0.03125;
	/**
	 * Recul (ticks) toléré du {@code poseTick} annoncé derrière le plus grand vu dans la session (claims, pas et détachements) :
	 * l'horloge de lecture du client avance d'un tick par tick, deux vaisseaux ne diffèrent que de leur correction de dérive, et un
	 * détachement sans pose connue annonce le tick courant (en avance de 3 ticks sur la lecture). Plus loin, le tick est relevé.
	 */
	public static double poseTickRewind = 3.0;
	/**
	 * Retard de pose toléré (ticks) au-delà du retard d'affichage et de la latence du client ({@code ShipBlocksAround#lagTicks},
	 * latence plafonnée à 20 ticks) : l'horloge de lecture du client dérive jusqu'à 10 ticks avant de se recaler. Un
	 * {@code poseTick} plus ancien est relevé (1.H2) : une première revendication ne dispose pas des 64 ticks de l'historique.
	 */
	public static double poseLagMargin = 10.0;
	/**
	 * Revendication du même vaisseau dans ce délai (ticks) après en avoir été détaché (1.H2) : continuité locale depuis le point de
	 * détachement (pas maximal, seau de pas, aucun nouveau contact sur le chemin), quels que soient les ticks de pose annoncés.
	 */
	public static int reclaimWindow = 20;
	/**
	 * Jeu (blocs) des tests de contact du serveur (boîte de départ libre, rejeu, nouveau contact, balayage du joueur porté) : la
	 * pose que reçoit le client (rotation en flottants) diffère de celle de l'historique du serveur (doubles) de quelques
	 * millionièmes de bloc. Un joueur enfoncé de moins que ce jeu est jugé libre, et le rejeu l'arrête au bloc suivant ; détaché,
	 * il en est sorti ({@code CarrySweep#settle}).
	 */
	public static double contactSlack = 1.0E-3;
	/** Distance (blocs) autour de la boîte du joueur dans laquelle un bloc (du vaisseau ou du monde) le porte encore. */
	public static double supportReach = 0.6;
	/** Écart² toléré entre le pas annoncé et le rejeu des collisions par le serveur (comme vanilla). */
	public static double moveErrorSq = 0.0625;
	/** Revendication d'attache : écart toléré entre l'œil annoncé et l'œil serveur, plus deux ticks de vitesse. */
	public static double attachContinuity = 1.5;
	/** Corrections consécutives avant un détachement forcé. */
	public static int maxCorrections = 20;
	/** Délai minimal entre deux corrections envoyées. */
	public static int correctionCooldown = 5;
	/** Profondeur de l'historique des poses de vaisseau. */
	public static int poseHistoryTicks = 64;
	/** Restauration d'un joueur reconnecté : abandon après ce délai. */
	public static int restoreTimeout = 200;
	/** Rediffusion de l'état d'attache d'un joueur à ses observateurs, au moins à cet intervalle. */
	public static int keepalive = 20;
	/** Déplacement monde d'un joueur attaché par un tiers (autre mod, setPos) au-delà duquel il est détaché. */
	public static double externalMoveTolerance = 0.5;
	/**
	 * Inclinaison maximale pour une attache par zone (cosinus de l'angle entre le haut du vaisseau et le haut du monde, ou l'opposé de
	 * la gravité ressentie à bord : {@link ShipLocalGravity#tiltAllowsAttach}).
	 */
	public static double attachMaxTiltCos = 0.5;
	/**
	 * Coques en mouvement face à un joueur non attaché (audit du 2026-12-05, 1.H2, sixième passage, {@code HullGuard}) : le client
	 * annonce la pose qu'il voit des vaisseaux à moins de cette distance (blocs) de sa boîte ({@code ShipViewPayload}).
	 */
	public static double hullViewRadius = 16.0;
	/** Entrées au plus d'une annonce de vue (les vaisseaux les plus proches) ; le serveur ignore les suivantes. */
	public static int hullViewMaxEntries = 8;
	/**
	 * Délai de grâce (ticks) d'un client qui se tait, en plus de son retard d'affichage et de sa latence : la poussée de fin de tick
	 * part d'une pose en retard d'autant sur celle qu'il voyait encore (un client honnête l'a déjà traitée).
	 */
	public static int hullGraceTicks = 10;
	/** Sortie (blocs) essayée en fin de tick quand aucune ne tient en 2 blocs (paroi épaisse) ; au-delà, le joueur est laissé. */
	public static double hullPinnedReach = 4.0;
	/** Seau de jugements (rejeu d'une position ou d'une vue près d'une coque) : jugements rendus par tick serveur. */
	public static double hullJudgementsPerTick = 4.0;
	/** Contenance du seau de jugements : rafale de paquets retenus par le réseau. */
	public static double hullJudgementsCapacity = 64.0;
	/**
	 * Intervalle minimal (ticks serveur) entre deux recalages d'horloge en arrière acceptés pour un même vaisseau
	 * ({@code ShipViewPayload}, septième passage) : le plancher de ses ticks de vue est alors abaissé, et l'écart rejoué comme un
	 * recul. Un client honnête ne se recale qu'après un gel du serveur ou une dérive de plus de 10 ticks.
	 */
	public static int hullResyncCooldown = 20;
	/**
	 * Échantillons de rejeu (candidats × échantillons) couverts par un jeton du seau de jugements (huitième passage) : un jugement
	 * honnête (une à huit coques, un échantillon chacune) coûte un jeton, un rejeu de 10 coques sur 36 échantillons en coûte 45.
	 */
	public static double hullSamplesPerToken = 8.0;
	/**
	 * Jetons au plus pris dans un tick serveur par un joueur (huitième passage) : au-delà, le paquet est refusé même seau plein. Borne
	 * le travail d'un tick à 256 échantillons ; une rafale honnête (paquets retenus par le réseau, un jeton chacun) en tient 32.
	 */
	public static double hullJudgementTokensPerTickCap = 32.0;
	/**
	 * Saut de pose (blocs, au point le plus déplacé du vaisseau) au-delà duquel un changement de branche du rejeu (historique, pose
	 * extrapolée d'une autre base) est balayé par des poses interpolées (huitième passage).
	 */
	public static double hullBranchStep = 0.3;
	/**
	 * Âge (ticks) en deçà duquel un vaisseau qui recouvre un joueur sans avoir bougé sur lui est tenu pour apparu sur lui (neuvième
	 * passage, BL-A : imprimé, restauré, chargé) : coincé, jamais sorti au travers. Serveur : premier tick de son historique ; client :
	 * âge de l'entité chez lui. Plus vieux : coincé aussi s'il n'a pas bougé sur lui, sauf preuve de formes changées (dixième passage,
	 * {@link #hullChangeTicks}).
	 */
	public static int hullAppearTicks = 20;
	/**
	 * Fenêtre (ticks) de la preuve des « formes changées » (dixième passage, B-1) : un recouvrement qui commence sur une case dont la
	 * forme de collision a grandi depuis au plus autant de ticks (porte ou trappe qui se ferme, bloc posé ;
	 * {@code ShipEntity#shapeChanges}) suit la règle vanilla. Client : à son horloge ; serveur : élargie du retard maximal de la vue du
	 * joueur. Sans preuve, un recouvrement dont l'arrivée est inconnue laisse le joueur coincé.
	 */
	public static int hullChangeTicks = 20;
	/**
	 * Durée (ticks serveur) pendant laquelle les mémoires de l'écrasement d'un joueur parti sont gardées et rendues à sa reconnexion
	 * (dixième passage, B-1) : 5 minutes. Au-delà, ou sans mémoire, un joueur qui se reconnecte dans une coque y reste coincé.
	 */
	public static int hullCrushMemoryTicks = 6000;
	/**
	 * Échantillons de rejeu au plus faits pour le serveur, par joueur et par tick (neuvième passage, BL-B) : fin de tick, attente
	 * d'une confirmation, et le premier échantillon de chaque candidat d'un rejeu à l'arrêt (dixième passage, M-1 : le reste de
	 * l'arrêt, déclenché par les vues du client, est pris dans son seau). Hors du seau du joueur (ses paquets ne le vident pas) ; une
	 * fois par tick chacun, courts puisqu'ils enregistrent à chaque fois. Au-delà, rien n'est fait ce tick-là.
	 */
	public static int hullServerSamplesPerTick = 512;

	private AttachSettings() {
	}

	/** Adhérence statique dans le champ d'un vaisseau atténué de {@code attenuation} par la gravité naturelle (1 : plein, dans l'espace). */
	public static double grip(double attenuation) {
		return stiction + (fieldStiction - stiction) * attenuation;
	}
}
