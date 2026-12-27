package com.spacecraft.grid.construction;

/**
 * Réglages de la construction façon Space Engineers (P4), comme {@code ShipSettings} : valeurs par défaut en attendant le
 * fichier de configuration. Les invariants anti-duplication ne dépendent d'aucun de ces réglages.
 */
public final class ConstructionSettings {
	/** Vitesse de la soudeuse (1 : soudure complète en {@code buildSeconds}). */
	public static double welderSpeed = 1.0;
	/** Vitesse de la meuleuse : meuler va deux fois plus vite que souder. */
	public static double grinderSpeed = 2.0;
	/** Vitesse des outils en créatif (rien n'est consommé ni rendu). */
	public static double creativeWelderSpeed = 10.0;
	/** Sous cette fraction de l'intégrité maximale, le bloc s'affiche en squelette. */
	public static double frameRatio = 1.0 / 3.0;
	/** Vitesse d'approche sans dégâts (m/s) : un atterrissage normal n'abîme rien. */
	public static double impactSafeSpeed = 5.0;
	/**
	 * Énergie dissipée (J) pour un point d'intégrité perdu par un bloc de référence (armure légère : 2,5 kg par point) ; un bloc
	 * plus dense en demande plus ({@link #impactReferenceDensity}). Dégâts de collision v2 (COLLISION_DAMAGE.md §2.5) : valeur
	 * de P4 gardée, le surplus des blocs détruits se propageant désormais dans la coque.
	 */
	public static double impactEnergyPerPoint = 5000.0;
	/**
	 * En dessous de ces points par bloc et par tick, un choc ne laisse pas de trace : un atterrissage à peine trop rapide
	 * n'abîme pas tout un pont pour quelques dixièmes de point.
	 */
	public static double impactMinPoints = 1.0;
	/** Part de l'énergie d'un choc reçue par un bloc constructible du monde (station) ; le vaisseau reçoit le reste. */
	public static double worldBlockShare = 0.5;
	/**
	 * Propagation d'un choc dans la coque ({@code CrashPropagation}, COLLISION_DAMAGE.md §2.3) : fraction du surplus d'un bloc
	 * détruit transmise aux blocs suivants (le reste se perd en déformation).
	 */
	public static double impactAttenuation = 0.75;
	/** Part de l'énergie transmise aux 4 voisins perpendiculaires à la direction d'impact (cône), le reste allant vers l'avant. */
	public static double impactConeShare = 0.3;
	/**
	 * Résistance au choc d'un bloc : {@code Q_b = impactEnergyPerPoint × clamp((masse / intégrité max) / impactReferenceDensity,
	 * 1, impactMaxResistance)} ; l'énergie d'un vaisseau croît avec sa masse, une armure lourde (5 kg par point) demande donc
	 * deux fois plus d'énergie par point qu'une armure légère (2,5 kg par point). Lié : {@link #functionalMaxResistance} vaut la
	 * densité de l'armure lourde (3 300 kg / 660 points = 5 kg par point) divisée par cette densité de référence ; à revoir avec
	 * elle (le GameTest {@code functionalBlocksResistNoMoreThanHeavyArmor} vérifie l'accord).
	 */
	public static double impactReferenceDensity = 2.5;
	public static double impactMaxResistance = 3.0;
	/**
	 * Résistance au choc maximale d'un bloc fonctionnel (à block entity) : celle de l'armure lourde (5 kg par point → 2). Décision de
	 * la relecture de la raffinerie : dans SE, les machines sont plus fragiles que l'armure ; sans plafond, un bloc fonctionnel
	 * léger en points et pesant la tonne par défaut (kit de survie, batterie, panneau solaire, petit cargo, salle médicale)
	 * résistait davantage par point que l'armure lourde. Vaut densité de l'armure lourde / {@link #impactReferenceDensity}
	 * (5 / 2,5).
	 */
	public static double functionalMaxResistance = 2.0;
	/** Blocs traités par les propagations de chocs, par niveau et par tick (tous vaisseaux) ; le reste attend le tick suivant. */
	public static int impactBlocksPerTick = 512;
	/** Couches au plus d'une propagation (profondeur en blocs depuis le point d'impact). */
	public static int impactMaxDepth = 64;
	/**
	 * Énergie (J) d'un choc (un vaisseau, un tick) au-delà de laquelle il produit une explosion visuelle et sonore au point
	 * d'impact, s'il détruit au moins un bloc ; taille {@code clamp(∛(E / impactExplosionEnergy), 1, 6)}.
	 */
	public static double impactExplosionEnergy = 5.0e6;
	/**
	 * Durée (ticks) pendant laquelle un vaisseau éperonné répond toujours des suites de l'éperonnage avec son éperonneur (audit de
	 * sécurité du 2026-12-05, 4.H3 ; COLLISION_DAMAGE.md §2.10, §9.1) : chocs, blessures des occupants, souffles et cratères qui
	 * suivent, quelle que soit sa vitesse ou ce que fait son équipage (voulu : ses amortisseurs, qui le freinent tout de suite, ne
	 * l'en font pas sortir à l'instant). 5 s : un vaisseau projeté à 40 m/s a parcouru 200 m. Au-delà, les suites durent tant qu'il
	 * vole sur sa lancée, jusqu'à {@link #rammingBlameMaxTicks}.
	 */
	public static int rammingBlameTicks = 100;
	/**
	 * Plafond (ticks) des suites d'un éperonnage (audit 4.H3, COLLISION_DAMAGE.md §9.1) : passé {@link #rammingBlameTicks}, un
	 * vaisseau éperonné en répond encore avec son éperonneur tant qu'il vole sur sa lancée (depuis l'éperonnage : aucune commande de
	 * pilote, aucune poussée, aucun amarrage, pas de repos durable, {@link #rammingBlameRestSpeed}), au plus 60 s après le dernier
	 * éperonnage : une dérive sans amortissement ne sort pas de la fenêtre avant d'arriver.
	 */
	public static int rammingBlameMaxTicks = 1200;
	/**
	 * Armes coupées sur un serveur multijoueur : durée (ticks) après son dernier éperonnage pendant laquelle le vaisseau d'un joueur est
	 * épargné par les chocs qui en sont la suite ({@code WeaponRules#sparesProperty}). 10 s : projeté à 40 m/s, il a parcouru 400 m.
	 * Au-delà, il s'abîme comme s'il s'écrasait seul ; sinon un éperonnage le rendrait indestructible tant que durent les suites.
	 */
	public static int rammingSpareTicks = 200;
	/**
	 * Repos qui met fin au vol sur sa lancée d'un vaisseau éperonné (audit 4.H3, revue du lot A) : moins de
	 * {@code rammingBlameRestSpeed} m/s pendant {@link #rammingBlameRestTicks} ticks d'affilée. Un ralentissement passager (rebond,
	 * sommet d'une trajectoire) ne suffit pas.
	 */
	public static double rammingBlameRestSpeed = 1.0;
	/** Durée (ticks) du repos de {@link #rammingBlameRestSpeed} : 2 s. */
	public static int rammingBlameRestTicks = 40;
	/**
	 * Cratères des crashs dans le terrain ({@code CollisionCraters}, COLLISION_DAMAGE.md §7) : puissance d'explosion vanilla
	 * {@code P = craterPowerScale × (∛(E / 1 MJ) − 1)} (petit vaisseau de 13,5 t : 0,5 à 20 m/s, 1,5 à 40, 3,9 à 100, une TNT ;
	 * grand de 144 t : 10 à 100 m/s), rien sous {@link #craterMinEnergy} (J), au plus {@link #craterMaxPower}.
	 */
	public static double craterPowerScale = 1.25;
	public static double craterMinEnergy = 1.0e6;
	public static double craterMaxPower = 12.0;
	/** Profondeur (blocs) du centre de l'explosion sous le point de choc, le long de la normale. */
	public static double craterDepth = 1.0;
	/** Points de choc d'une même face distants de moins de ce rayon (blocs) : un seul cratère. */
	public static double craterClusterRadius = 4.0;
	/** Cratères au plus par tick serveur (en plus du budget de blocs), le reste attend. */
	public static int craterMaxPerTick = 2;
	/** Entités objets au plus par cratère, après regroupement en piles pleines. */
	public static int craterMaxItems = 64;
	/** Fraction des unités montées récupérée quand un bloc est détruit par un choc. */
	public static double destroySalvageRatio = 0.3;
	/** Fraction des unités montées récupérée quand un bloc est détruit par une explosion. */
	public static double explosionSalvageRatio = 0.3;
	/**
	 * Explosions vanilla (P9, lot 4 : W7 pour les blocs du monde, C5 pour les blocs de vaisseau) : points d'intégrité par unité
	 * de rayon au centre ({@code ExplosionDamage}) et portée en rayons (décroissance linéaire jusqu'à 0).
	 */
	public static double explosionPointsPerRadius = 125.0;
	public static double explosionReach = 1.5;
	/**
	 * Portée des dégâts de grille des grosses explosions ({@code ExplosionDamage#reach}) :
	 * {@code min(explosionReach·r ; explosionReachOffset + explosionReachSlope·r)}. Rien ne change jusqu'à r = 6 (TNT, creeper,
	 * réservoir plein, missiles) ; un réacteur (r = 8 à 16) porte à 10 à 14 blocs au lieu de 12 à 24.
	 */
	public static double explosionReachOffset = 6.0;
	public static double explosionReachSlope = 0.5;
	/** Rayon d'explosion d'un réservoir d'hydrogène : {@code hydrogenBlastBase + hydrogenBlastSpan × remplissage} (6 plein). */
	public static double hydrogenBlastBase = 1.5;
	public static double hydrogenBlastSpan = 4.5;
	/**
	 * Explosions de réacteurs au plus par chaîne (compteur séparé du plafond de 16 des réservoirs et des lance-missiles) ; au-delà, un
	 * réacteur qui cède ne fait qu'un « pschitt » : son uranium est consommé, sans explosion.
	 */
	public static int maxReactorBlastsPerChain = 64;
	/**
	 * Explosions différées des réservoirs et des réacteurs ({@code BlastJobs}) : coût des détonations par tick et par niveau, une
	 * détonation de rayon r coûtant {@code ceil(r³)} (r = 16 : 4096 ; r = 8 : 512 ; réservoir plein : 216). La première détonation
	 * d'un tick part toujours. 1024 (4096 dans la conception) après mesure du lot 6 : une détonation r = 8 dans le vide coûte 2 à
	 * 6 ms selon la charge de la machine (explosion vanilla surtout) ; à huit puis quatre par tick, les ticks du vaisseau de
	 * 100 réacteurs montaient à 25-28 ms, au-dessus du 95e centile visé. Deux par tick (r = 8) laissent de la marge ; un réacteur
	 * de rayon plus grand part seul dans son tick (les gros réacteurs l'étaient déjà) ; réservoirs pleins : 4 par tick.
	 */
	public static int blastDetonationCostPerTick = 1024;
	/** Travail des tranches d'explosion par tick et par niveau (unités : bloc de terrain {@link #blastTerrainUnitCost}, de grille {@link #blastGridUnitCost}). */
	public static int blastWorkPerTick = 512;
	/** Cible de grille seulement abîmée (unités de {@link #blastWorkPerTick}). */
	public static int blastGridUnitCost = 2;
	/**
	 * Cible de grille détruite : retrait des cases, contenu et récupération lâchés, réacteur armé ; mesuré au lot 6 jusqu'à 240 µs
	 * pour un petit réacteur de vaisseau, quatre fois une cible abîmée.
	 */
	public static int blastGridDestroyedUnitCost = 8;
	public static int blastTerrainUnitCost = 1;
	/**
	 * Garde de temps des explosions différées, par tick et par niveau (ns) : les tranches s'arrêtent dès que le tick a passé ce temps,
	 * détonations du même tick comprises ; au moins une cible est traitée par tick. Le budget d'unités ({@link #blastWorkPerTick})
	 * reste la borne ordinaire ; la garde ne sert que quand les cibles coûtent plus que prévu (machine chargée, gros blocs détruits).
	 */
	public static long blastSliceNanosPerTick = 12_000_000L;
	/** Une nouvelle détonation ne part que si le travail restant des tranches est au plus {@code blastBacklogFactor × blastWorkPerTick}. */
	public static int blastBacklogFactor = 2;
	/** Entités objets de terrain au plus par explosion de réservoir ou de réacteur (les plus grosses piles). */
	public static int blastTerrainMaxItems = 64;
	/** Durée maximale (ticks) du gel des scissions d'un vaisseau visé par une explosion en cours de tranches. */
	public static int maxSplitHoldTicks = 40;
	/** Foreuse à main : rayon de la sphère forée (blocs). */
	public static double drillRadius = 1.3;
	/** Foreuse à main : dureté abattue par tick (pierre 1,5 : 8 blocs par seconde). */
	public static double drillPowerPerTick = 0.6;
	/**
	 * Foreuse à main : blocs abattus au plus par tick, le reste du budget du tick étant perdu. Les blocs de dureté nulle (herbes,
	 * fleurs, torches) ne coûtent rien au débit : sans borne, une sphère entière tombait en un tick. Plus de plafond de dureté
	 * depuis le 2026-12-16 (l'obsidienne se fore, en Σ dureté / débit) : la règle est {@code DrillRules}.
	 */
	public static int drillMaxBreaksPerTick = 8;
	/** Cible d'outil annoncée par le client : périmée au-delà de ce délai (ticks). */
	public static int toolTargetTimeoutTicks = 10;

	private ConstructionSettings() {
	}
}
