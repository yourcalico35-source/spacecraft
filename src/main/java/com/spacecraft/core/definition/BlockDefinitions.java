package com.spacecraft.core.definition;

import com.spacecraft.ship.joint.JointKind;

/**
 * Valeurs d'équilibrage des blocs fonctionnels, centralisées ici en attendant la configuration : le code, les tests et
 * l'affichage lisent ces valeurs (source unique). Unités : MW, MWh, N, N·m, kg, multiplicateurs sans dimension
 * (1 = vitesse ou rendement de référence).
 *
 * <p><b>Énergie, au rythme de Minecraft.</b> Les MWh se comptent en temps réel (20 ticks = 1 s) ; une journée dure
 * 20 min, soit 1/3 h. D'après la courbe {@code visual/sun_angle} de l'overworld, le soleil reste levé ≈ 11,3 min par
 * jour et l'éclairement moyen d'une face tournée vers le ciel vaut 0,381 sur la journée entière : un panneau de 20 kW
 * produit 2,54 kWh par jour (7,6 kW en moyenne). Cibles, calculées et vérifiées par {@code EnergyBalanceTest} (tableau
 * dans ARCHITECTURE §7) :
 * <ul>
 *   <li>8 panneaux et 1 batterie font tourner un kit de survie dès la première nuit, 7 ensuite ; 6 ne suffisent pas ;</li>
 *   <li>une raffinerie et un assembleur en continu demandent 27 panneaux et 1 batterie (ou plus tard un réacteur) ;</li>
 *   <li>un petit vaisseau (≈ 100 blocs, 60 t, 4 à 6 propulseurs atmosphériques à 30–40 % de commande en moyenne) vole
 *       5 à 10 min avec 1 ou 2 batteries ;</li>
 *   <li>16 panneaux remplissent une batterie vide en une journée, de l'aube au crépuscule.</li>
 * </ul>
 * Comme dans Space Engineers, le solaire est lent : les vaisseaux vivent sur leurs batteries (puis les réacteurs et
 * l'hydrogène), qui délivrent beaucoup de puissance mais se vident en quelques minutes.
 *
 * <p><b>Vaisseaux (P2b).</b> Vaisseau de référence : 300 blocs pour {@value #REFERENCE_SHIP_MASS_KG} kg (≈ 830 kg par
 * bloc en moyenne : armure légère 500 kg, armure lourde 3,3 t, blocs fonctionnels 1 à 2 t, cf. {@code BlockMass}).
 * Avec 4 propulseurs atmosphériques tournés vers le bas au niveau de la mer, il décolle à environ 1,5 g
 * (4 × 920 kN ÷ (250 t × 9,81 m/s²) ≈ 1,50). Les ioniques font les deux tiers de cette poussée dans le vide, et
 * seulement 30 % de celle-ci au niveau de la mer ; les atmosphériques ne poussent plus dans le vide.
 * Côté énergie, une batterie (1 MW en sortie) alimente trois propulseurs atmosphériques à plein régime ; le vaisseau
 * de référence en vol stationnaire (≈ 2/3 de poussée sur 4 propulseurs) demande 0,75 MW.
 */
public final class BlockDefinitions {
	/** Panneau solaire de base (objets vanilla) : 20 kW au zénith (40 kW jusqu'à la 0.3.0). */
	public static final PowerSourceDefinition SOLAR_PANEL = new PowerSourceDefinition(0.02);
	/** Panneau solaire avancé (cellules solaires) : 40 kW, le double du panneau de base (100 kW jusqu'à la 0.3.0). */
	public static final PowerSourceDefinition ADVANCED_SOLAR_PANEL = new PowerSourceDefinition(0.04);
	/** Batterie de base : 40 kWh, 0,5 MW en charge, 1 MW en décharge. */
	public static final PowerStorageDefinition BATTERY = new PowerStorageDefinition(0.04, 0.5, 1.0);
	/**
	 * Batterie avancée (cellules d'énergie), 2×2×2 cases (REFONTE_BLOCS_PLAN D2) : huit fois l'ancienne batterie avancée d'une case
	 * (0,12 MWh, 1 MW en charge, 2 MW en décharge), soit 0,96 MWh, 8 MW en charge, 16 MW en décharge ; 24 fois la capacité de la
	 * batterie de base et 16 fois ses puissances, pour la place de huit batteries de base.
	 */
	public static final PowerStorageDefinition ADVANCED_BATTERY = new PowerStorageDefinition(0.96, 8.0, 16.0);

	/** Kit de survie : raffinage lent à rendement réduit, assemblage des composants de base. */
	public static final MachineDefinition SURVIVAL_KIT = new MachineDefinition(0.05, 0.25, 0.7, 0.5);
	/** Raffinerie : rendement 100 %. */
	public static final MachineDefinition REFINERY = new MachineDefinition(0.12, 1.0, 1.0, 0.0);
	public static final MachineDefinition ASSEMBLER = new MachineDefinition(0.08, 0.0, 0.0, 1.0);

	/** Intervalle (ticks) entre deux échanges d'une machine avec le réseau de convoyeurs. */
	public static final int CONVEYOR_INTERVAL = 10;

	/**
	 * Trieur de convoyeurs : 2 kW en service avec un filtre non vide (0 sinon), 800 kg. Il fait passer au plus
	 * {@value #SORTER_ITEMS_PER_CYCLE} objets tous les {@value #CONVEYOR_INTERVAL} ticks (64 par seconde, la foreuse en produit environ
	 * 16), et s'arrête au bout de {@value #SORTER_MAX_REFUSALS} sortes refusées par l'avant dans un même cycle. Ce plafond vaut vers les
	 * cargos ; vers un connecteur en mode Éjecter, seul le débit d'éjection compte.
	 */
	public static final LogicDefinition CONVEYOR_SORTER = new LogicDefinition(0.002, 800.0);
	public static final int SORTER_ITEMS_PER_CYCLE = 32;
	public static final int SORTER_MAX_REFUSALS = 4;

	// --- Vaisseaux (P2b) ---------------------------------------------------------------------------

	/** Masse du vaisseau de référence qui sert à calibrer la poussée (voir la documentation de la classe). */
	public static final double REFERENCE_SHIP_MASS_KG = 250_000.0;

	/** Propulseur atmosphérique : 920 kN au niveau de la mer, rien dans le vide (efficacité = densité de l'air). */
	public static final ThrusterDefinition ATMOSPHERIC_THRUSTER = new ThrusterDefinition(920_000.0, 0.28, 2000.0);
	/**
	 * Propulseur ionique : 600 kN dans le vide, 30 % au niveau de la mer (efficacité = 1 − 0,7 × densité). Par newton,
	 * il consomme 2,5 fois plus que l'atmosphérique.
	 */
	public static final ThrusterDefinition ION_THRUSTER = new ThrusterDefinition(600_000.0, 0.45, 1500.0);
	/**
	 * Grand propulseur atmosphérique (2×2×4) : comme dans SE, dix fois la poussée du petit ; puissance × 7 (SE : 16,8 MW contre
	 * 2,4 MW) ; masse × 8,2 (SE : 32,97 t contre 4 t).
	 */
	public static final ThrusterDefinition LARGE_ATMOSPHERIC_THRUSTER = new ThrusterDefinition(10.0 * ATMOSPHERIC_THRUSTER.maxThrustN(),
		7.0 * ATMOSPHERIC_THRUSTER.maxPowerMW(), 16_500.0);
	/** Gros propulseur ionique (3×2×4) : comme dans SE, dix fois la poussée et la puissance du petit ; masse × 9,9 (SE : 43,2 t contre 4,38 t). */
	public static final ThrusterDefinition LARGE_ION_THRUSTER = new ThrusterDefinition(10.0 * ION_THRUSTER.maxThrustN(), 10.0 * ION_THRUSTER.maxPowerMW(),
		14_800.0);
	/**
	 * Gyroscope : 0,75 MN·m, 0,02 MW à pleine sollicitation. Le couple est la vraie limite de la rotation (ARCHITECTURE §3.3) :
	 * chaque gyroscope ajouté rend le vaisseau plus maniable (accélération angulaire, puis vitesse de rotation à pleine commande,
	 * {@code GyroController#turnRate}), chaque tonne (l'inertie) le rend moins maniable. Lacet parcouru en 1 s à pleine commande
	 * avec 1 / 2 / 4 / 8 / 16 gyroscopes : coque d'armure légère 3×3×4 (17 t) 90 / 127 / 162° (plafond de π rad/s dès 4) ;
	 * 5×4×8 (62 t) 38 / 47 / 51 / 67 / 95° ; la même en armure lourde (409 t) 7 / 13 / 26 / 41 / 49° ; coque légère 7×6×12
	 * (152 t) 7 / 15 / 30 / 43 / 50°.
	 */
	public static final GyroscopeDefinition GYROSCOPE = new GyroscopeDefinition(750_000.0, 0.02, 1500.0);
	/** Masse d'un poste de pilotage (kg). */
	public static final double COCKPIT_MASS_KG = 1200.0;
	/** Masse d'une cabine passager (kg) : la cabine du poste de pilotage, sans son électronique de commande. */
	public static final double PASSENGER_CABIN_MASS_KG = 1000.0;
	/**
	 * Masse d'un siège de pilotage (kg) : le tiers du poste, qui porte une verrière pare-balles et une cabine raccordée aux
	 * convoyeurs ; le siège n'a qu'un socle avec sa plaque d'acier, une assise, un écran et un ordinateur (ordre de grandeur des
	 * sièges de grande grille de Space Engineers, quelques centaines de kilos). Remplacer un poste par un siège allège un vaisseau de 0,8 t : sans effet
	 * notable sur le calibrage de la poussée (vaisseaux de quelques dizaines de tonnes).
	 */
	public static final double PILOT_SEAT_MASS_KG = 400.0;
	/** Masse d'un siège passager (kg) : le siège de pilotage, sans écran, ordinateur, consoles ni manches. */
	public static final double PASSENGER_SEAT_MASS_KG = 300.0;

	// --- Survie spatiale (P5) ------------------------------------------------------------------------
	// Puissances dérivées des valeurs ci-dessus (P5_DESIGN §7.3), gaz en litres, débits par tick.

	/** Réservoir d'oxygène : 20 000 L (200 pleins de combinaison), 2 t. */
	public static final GasTankDefinition OXYGEN_TANK = new GasTankDefinition(20_000.0, 2000.0);
	/** Réservoir d'hydrogène : 50 000 L (500 pleins de jetpack, ou ≈ 250 s d'un propulseur H2 à plein régime), 2,5 t. */
	public static final GasTankDefinition HYDROGEN_TANK = new GasTankDefinition(50_000.0, 2500.0);
	/**
	 * Générateur O2/H2 : la puissance d'une raffinerie (120 kW) pendant qu'il travaille ; une unité de glace toutes les
	 * 20 ticks à plein régime, et une unité donne 100 L d'O2 et 200 L d'H2 (électrolyse, 1:2), soit 5 L/tick d'O2 et
	 * 10 L/tick d'H2 : de quoi faire tourner un moteur à hydrogène à pleine puissance. Tampons internes 200 et 400 L.
	 */
	public static final GasGeneratorDefinition OXYGEN_HYDROGEN_GENERATOR = new GasGeneratorDefinition(REFINERY.powerMW(), 20, 100.0, 200.0,
		200.0, 400.0, 1500.0);
	/**
	 * Propulseur à hydrogène : 1,2 fois la poussée d'un atmosphérique (1,1 MN), dans l'air comme dans le vide, sans
	 * électricité ; il brûle {@link #HYDROGEN_THRUSTER_FLOW} L d'H2 par tick à plein régime, en proportion de la commande.
	 */
	public static final ThrusterDefinition HYDROGEN_THRUSTER = new ThrusterDefinition(1.2 * ATMOSPHERIC_THRUSTER.maxThrustN(), 0.0,
		ATMOSPHERIC_THRUSTER.massKg());
	/**
	 * Hydrogène brûlé par le petit propulseur H2 à plein régime (L/tick) ; les autres tailles brûlent en proportion de leur poussée
	 * ({@link #hydrogenFlow}).
	 */
	public static final double HYDROGEN_THRUSTER_FLOW = 10.0;
	/**
	 * Gros propulseur à hydrogène (4×3×4), <b>valeurs proposées</b> d'après SE (grande grille : petit 1 080 kN pour 1 420 kg, gros
	 * 7 200 kN pour 6 940 kg) : poussée × 6,67 (7 200 / 1 080), soit 7,36 MN, dans l'air comme dans le vide, sans électricité ;
	 * masse 9,8 t, 4,9 fois celle du petit (SE : × 4,89). Même rendement par newton que le petit : 66,7 L d'H2 par tick à plein
	 * régime ({@link #hydrogenFlow}).
	 */
	public static final ThrusterDefinition LARGE_HYDROGEN_THRUSTER = new ThrusterDefinition(HYDROGEN_THRUSTER.maxThrustN() * 7200.0 / 1080.0,
		0.0, 9800.0);

	/**
	 * Hydrogène brûlé à plein régime (L/tick) par un propulseur H2 de définition {@code definition} : {@link #HYDROGEN_THRUSTER_FLOW}
	 * à l'échelle de sa poussée, soit le même rendement par newton pour toutes les tailles ; la consommation suit la commande.
	 */
	public static double hydrogenFlow(ThrusterDefinition definition) {
		return HYDROGEN_THRUSTER_FLOW * definition.maxThrustN() / HYDROGEN_THRUSTER.maxThrustN();
	}

	/**
	 * Moteur à hydrogène : 500 kW (1 MW jusqu'à la 0.3.0), source à carburant ; 10 L/tick d'H2 à pleine sortie, en
	 * proportion. Tampon de 1000 L rempli au plus à 20 L/tick depuis le réseau. Un générateur à plein régime l'alimente :
	 * gain net ≈ 0,38 MW pour une glace par seconde (la glace est le combustible : ≈ 0,11 kWh net par unité).
	 */
	public static final HydrogenEngineDefinition HYDROGEN_ENGINE = new HydrogenEngineDefinition(0.5, 10.0, 1000.0, 20.0, 2000.0);
	/** Salle médicale : 50 kW (un kit de survie) pendant un soin ; 1 PV/s, +10 % d'énergie par seconde, gaz 2 L/tick. */
	public static final HealingStationDefinition MEDICAL_ROOM = new HealingStationDefinition(SURVIVAL_KIT.powerMW(), 1.0, 0.10, 2.0, false, 1500.0);
	/**
	 * Soin du kit de survie, en plus de ses machines : la moitié de sa puissance (25 kW) ; 0,5 PV/s, +5 %/s, gaz 1 L/tick ;
	 * électrolyse d'une glace de l'inventaire du joueur quand son réseau n'a pas de gaz.
	 */
	public static final HealingStationDefinition SURVIVAL_KIT_STATION = new HealingStationDefinition(0.5 * SURVIVAL_KIT.powerMW(), 0.5, 0.05, 1.0,
		true, 0.0);
	/** Poste de pilotage : recharge de la combinaison d'un joueur assis, 10 kW par joueur, +5 %/s, gaz 1 L/tick. */
	public static final HealingStationDefinition COCKPIT_SUIT_SUPPORT = new HealingStationDefinition(0.2 * SURVIVAL_KIT.powerMW(), 0.0, 0.05, 1.0,
		false, 0.0);
	/** Contenance d'une bouteille d'oxygène ou d'hydrogène (L). */
	public static final double GAS_BOTTLE_LITRES = 100.0;
	/** Remplissage d'une bouteille posée dans un générateur O2/H2 (L par tick) : une seconde pour une bouteille vide. */
	public static final double GAS_BOTTLE_FILL_RATE = 5.0;

	// Listes de construction des blocs de survie (composants SE proposés) : ConstructionDefinitions#declare (P4), source
	// unique ; ces blocs n'ont plus de recette d'établi.

	// --- Espace II (P6b) : réacteurs, gravité artificielle, émetteurs GPS (P6B_DESIGN §10) ---------------

	/**
	 * Énergie d'un lingot d'uranium (MWh), brûlée en proportion de la puissance tirée : 1 MW pendant 5 min, soit ≈ 83 kWh (0,5 MWh
	 * jusqu'à la 0.3.0). À pleine sortie, un petit réacteur en consomme un toutes les 5 min réelles, un grand un par minute ; une base
	 * industrielle (≈ 640 kW) un toutes les 7,8 min.
	 */
	public static final double URANIUM_INGOT_MWH = 1.0 / 12.0;
	/**
	 * Petit réacteur : 1 MW (une batterie en décharge ; 1,5 MW jusqu'à la 0.3.0), 3 emplacements d'uranium, 2,5 t ; détruit en marche avec de l'uranium, il
	 * explose dans un rayon de 8 (un lingot) à 12 (plein, 192 lingots).
	 */
	public static final ReactorDefinition SMALL_REACTOR = new ReactorDefinition(1.0, 3, 2500.0, 8.0, 12.0);
	/**
	 * Grand réacteur : 5 MW (5 petits ; 12 MW jusqu'à la 0.3.0), 9 emplacements, 9 t : il en faut 3 au plus gros vaisseau en vol
	 * stationnaire au sol ; rayon d'explosion de 13 (un lingot) à 16 (plein, 576 lingots).
	 */
	public static final ReactorDefinition LARGE_REACTOR = new ReactorDefinition(5.0, 9, 9000.0, 13.0, 16.0);
	/**
	 * Générateur de gravité : demi-côté maximal 32 (champ de 65³), 2 kW au repos, 250 kW de plus pour le champ maximal à
	 * 1 g ; la puissance suit {@code |s| × (V / 65³)^(2/3)} (surface du champ) : 19 kW pour le champ par défaut.
	 */
	public static final GravityGeneratorDefinition GRAVITY_GENERATOR = new GravityGeneratorDefinition(32, 0.002, 0.25, 2000.0);
	/** Champ par défaut d'un générateur posé : 21 × 11 × 21 blocs, 1 g. */
	public static final int GRAVITY_DEFAULT_HALF_X = 10;
	public static final int GRAVITY_DEFAULT_HALF_Y = 5;
	public static final int GRAVITY_DEFAULT_HALF_Z = 10;
	/** Balise : portée jusqu'à 2 km (500 m par défaut), 1 à 20 kW selon la portée. */
	public static final TransmitterDefinition BEACON = new TransmitterDefinition(2000, 500, 0.001, 0.020, 800.0);
	/**
	 * Antenne : portée bridée à 2 km comme la balise (retour de jeu du 14/10/2026 ; 10 km auparavant), 2 km par défaut, 2 à
	 * 13,6 kW (même consommation qu'avant à portée égale). Comme la balise, elle ne fait que signaler sa grille au GPS (choix du
	 * joueur : ni terminal à distance ni relais) ; à bord, elle diffuse le nom du vaisseau.
	 */
	public static final TransmitterDefinition ANTENNA = new TransmitterDefinition(2000, 2000, 0.002, 0.0136, 1500.0);
	/** Pas de réglage de la portée d'un émetteur (m). */
	public static final int TRANSMITTER_RANGE_STEP = 50;

	// --- Logique (P9, lot 2, P9_DESIGN §14) : puissance en service et masse ------------------------------

	/** Minuterie : 0,2 kW, 300 kg. */
	public static final LogicDefinition TIMER = new LogicDefinition(0.0002, 300.0);
	/** Capteur : 2 kW, 300 kg. */
	public static final LogicDefinition SENSOR = new LogicDefinition(0.002, 300.0);
	/** Contrôleur d'événements : 0,2 kW, 300 kg. */
	public static final LogicDefinition EVENT_CONTROLLER = new LogicDefinition(0.0002, 300.0);
	/** Panneau de boutons : 0,1 kW, 200 kg. */
	public static final LogicDefinition BUTTON_PANEL = new LogicDefinition(0.0001, 200.0);
	/** Lampe intérieure : 0,5 kW, 100 kg. */
	public static final LogicDefinition INTERIOR_LIGHT = new LogicDefinition(0.0005, 100.0);
	/** Bloc programmable (lot 6) : 0,5 kW, 800 kg. */
	public static final LogicDefinition PROGRAMMABLE_BLOCK = new LogicDefinition(0.0005, 800.0);
	/** Écrans des programmes (SCREENS_DESIGN §6) : 100 W et 100 kg par bloc de dalle. */
	public static final LogicDefinition SCREEN_1X1 = new LogicDefinition(0.0001, 100.0);
	public static final LogicDefinition SCREEN_2X1 = new LogicDefinition(0.0002, 200.0);
	public static final LogicDefinition SCREEN_3X2 = new LogicDefinition(0.0006, 600.0);
	/**
	 * Commande à distance (REMOTE_CONTROL_DESIGN, valeurs proposées) : 2 kW, 140 kg (masse de SE, somme des composants). Poste
	 * sans siège : la même barre d'outils que le poste de pilotage, pilotée de loin.
	 */
	public static final LogicDefinition REMOTE_CONTROL = new LogicDefinition(0.002, 140.0);
	/** Caméra (REMOTE_CONTROL_DESIGN, valeurs proposées) : 0,5 kW, 70 kg (masse de SE, somme des composants). */
	public static final LogicDefinition CAMERA = new LogicDefinition(0.0005, 70.0);

	// --- Outils de vaisseau (P9, lot 3, P9_DESIGN §14) -----------------------------------------------------
	// Soudeuse et meuleuse : sphère de travail de rayon 1,5 centrée 1,5 bloc devant le centre du bloc (face avant + 1,0).
	// Foreuse (2026-10-28) : boîte de 3 × 3 blocs de section (demi-côté = rayon 1,5) sur 2 de profondeur (2 × avance 1,0)
	// devant la face avant, même centre. Débits par défaut des réglages serveur ShipToolSettings (foreuse : dureté abattue par
	// tick, ≈ 16 blocs de pierre par seconde, inchangé par la zone de 3 × 3 ; soudeuse et meuleuse : multiplicateur de l'outil
	// à main de référence, 1 = soudure complète en buildSeconds).

	/** Foreuse de vaisseau : 150 kW en marche, 1,2 de dureté par tick, 2,5 t. */
	public static final ShipToolDefinition SHIP_DRILL = new ShipToolDefinition(0.15, 1.2, 1.5, 1.0, 0, 2500.0);
	/** Soudeuse de vaisseau : 100 kW en marche, 1,5 × la soudure de référence, 4 blocs à la fois, 1,5 t. */
	public static final ShipToolDefinition SHIP_WELDER = new ShipToolDefinition(0.10, 1.5, 1.5, 1.0, 4, 1500.0);
	/** Meuleuse de vaisseau : 100 kW en marche, 3 × la soudure de référence, 4 blocs à la fois, 1,5 t. */
	public static final ShipToolDefinition SHIP_GRINDER = new ShipToolDefinition(0.10, 3.0, 1.5, 1.0, 4, 1500.0);

	// --- Projecteur de plans (P9, lot 5, P9_DESIGN §14) ------------------------------------------------------

	/** Projecteur : 10 kW pendant la projection, 1,2 t. */
	public static final LogicDefinition PROJECTOR = new LogicDefinition(0.01, 1200.0);

	// --- Mécanique (P9, lot 1) -------------------------------------------------------------------------
	// Valeurs proposées (P9_DESIGN §14, [NV] : non relues dans SE). Couple de 10 MN·m : un bras de 50 t à 5 blocs (2,5 MN·m)
	// se lève à plein couple ; l'effort se règle de 0 à 100 % (calage, P9_DESIGN §5.5).

	/** Rotor : 30 tr/min au plus, angle libre (limites facultatives), 0,5 kW au repos et jusqu'à 10 kW en rotation, 1,8 t. */
	public static final JointDefinition ROTOR = new JointDefinition(JointKind.ROTOR, Math.PI, 10.0e6,
		Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, 0.0005, 0.01, 1800.0);
	/** Charnière : 30 tr/min au plus, ±90°, 1,5 t. */
	public static final JointDefinition HINGE = new JointDefinition(JointKind.HINGE, Math.PI, 10.0e6, -Math.PI / 2.0,
		Math.PI / 2.0, 0.0005, 0.01, 1500.0);
	/** Piston : 5 m/s au plus, course de 0 à 10 blocs, 2 t. */
	public static final JointDefinition PISTON = new JointDefinition(JointKind.PISTON, 5.0, 10.0e6, 0.0, 10.0, 0.0005,
		0.01, 2000.0);
	/** Masse d'une tête d'articulation (kg). */
	public static final double JOINT_HEAD_MASS_KG = 600.0;

	// --- Roues (véhicules terrestres, WHEELS_DESIGN) ----------------------------------------------------------
	// Suspension + roue électrique, en trois tailles. Puissance demandée seulement en propulsion, P = min(P_max·%, |F|·max(|v|, 1)) :
	// rien au repos, au frein ou en roue libre. Hauteur franchissable ≈ rayon + détente − 0,31 × rayon (dalles et rampes pour la
	// 1×1, une marche d'un bloc pour la 2×2, 1,5 bloc pour la 3×3).
	// Réglage de la 1×1 (« Réglage 1×1 » de WHEELS_DESIGN) : un rover à châssis plat doit franchir une dalle (0,5) sans rien régler.
	// Force motrice 30 kN (la puissance reste 50 kW : seule la force à basse vitesse change, le coude P/F passe de 2,5 à 1,67 m/s) et
	// axe abaissé à 0,70 sous le centre du bloc : garde au sol d'environ 0,55 bloc à charge nominale (0,70 + 0,5 − 0,5 − 4 t·g /
	// 250 kN/m = 0,54 ; 0,58 pour le rover de 12 t), donc au-dessus d'une dalle, que le châssis ne heurte plus avant la roue. Les
	// gardes au sol des 2×2 et 3×3 (≈ 1,15 et ≈ 1,95) dépassent déjà leur marche franchissable. Limite mesurée : l'escalier de blocs
	// d'escalier vanilla (45°) n'est pas franchi avec μ = 0,8 (adhérence : il faudrait μ > tan 45° = 1), voir WHEELS_DESIGN.

	/** Roue 1×1 : rover léger (4 roues pour ≈ 12 t), 30 kN, 50 kW, axe à 0,70 sous le centre du bloc, 600 kg. */
	public static final WheelDefinition WHEEL_1X1 = new WheelDefinition(0.5, 0.5, 0.40, 0.70, 4_000.0, 250_000.0, 30_000.0, 0.05,
		15.0, 30.0, 30.0, 600.0);
	/** Roue 2×2 : camion (4 roues pour ≈ 35 t), 60 kN, 150 kW, 1,6 t. */
	public static final WheelDefinition WHEEL_2X2 = new WheelDefinition(1.0, 0.75, 0.60, 0.90, 12_000.0, 500_000.0, 60_000.0, 0.15,
		20.0, 35.0, 25.0, 1600.0);
	/** Roue 3×3 : porteur (6 roues pour ≈ 110 t), 200 kN, 450 kW, 3,6 t. */
	public static final WheelDefinition WHEEL_3X3 = new WheelDefinition(1.5, 1.0, 0.90, 1.30, 40_000.0, 1_100_000.0, 200_000.0, 0.45,
		25.0, 40.0, 20.0, 3600.0);

	/** Définition d'une articulation selon sa nature. */
	public static JointDefinition joint(JointKind kind) {
		return switch (kind) {
			case ROTOR -> ROTOR;
			case HINGE -> HINGE;
			case PISTON -> PISTON;
		};
	}

	// --- Armes (P9, lot 4, P9_DESIGN §14) -------------------------------------------------------------------
	// Vitesses en m/s (1 bloc = 1 m), dégâts aux blocs en points d'intégrité P4 (armure légère : 200), aux entités en points
	// de vie. Les balles de gatling vont en ligne droite ; le missile accélère jusqu'à sa vitesse maximale.

	/** Gatling fixe : 10 coups par seconde à 400 m/s, portée 400 m, 30 points par balle, 100 coups par caisse, 1 t. */
	public static final WeaponDefinition GATLING = new WeaponDefinition(2, 400.0, 400.0, 0.0, 400.0, 0.6F, 30.0, 0.0, 4.0F, 100, 0.0, 1000.0,
		2);
	/** Lance-missiles : un missile par seconde, 50 → 200 m/s (300 m/s²), portée 800 m, 500 points au centre sur 4 m, 1,5 t. */
	public static final WeaponDefinition MISSILE = new WeaponDefinition(20, 50.0, 200.0, 300.0, 800.0, 0.2F, 500.0, 4.0, 20.0F, 1, 0.0, 1500.0,
		2);
	/**
	 * Tourelle gatling : balles de la gatling, portée de 96 m par défaut (recherche des cibles et distance parcourue par ses balles),
	 * réglable de 16 m à {@link #TURRET_MAX_RANGE}, 2 kW, 2 t.
	 */
	public static final WeaponDefinition GATLING_TURRET = new WeaponDefinition(2, 400.0, 400.0, 0.0, 96.0, 0.6F, 30.0, 0.0, 4.0F, 100, 0.002,
		2000.0, 2);
	/**
	 * Portée maximale réglable de la tourelle gatling (m, demande du joueur du 2026-10-22) : 2,5 s de vol à 400 m/s ; la portée par
	 * défaut reste celle de la définition (96 m).
	 */
	public static final double TURRET_MAX_RANGE = 1000.0;
	/** Vitesse de rotation de la tête de tourelle (lacet et tangage), rad/s. */
	public static final double TURRET_TURN_RATE = 2.0;
	/**
	 * Tourelle lance-missiles (demande du joueur du 2026-10-22) : missiles du lance-missiles (un par seconde, 50 → 200 m/s,
	 * 500 points et 20 PV au centre sur 4 m), portée de 800 m par défaut (recherche des cibles et distance parcourue par ses
	 * missiles), réglable de 16 m à {@link #MISSILE_TURRET_MAX_RANGE} ; 5 kW, 3 t (valeurs proposées, non relues dans SE).
	 */
	public static final WeaponDefinition MISSILE_TURRET = new WeaponDefinition(20, 50.0, 200.0, 300.0, 800.0, 0.2F, 500.0, 4.0, 20.0F, 1, 0.005,
		3000.0, 2);
	/** Portée maximale réglable de la tourelle lance-missiles (m, demande du joueur) : 10,2 s de vol. */
	public static final double MISSILE_TURRET_MAX_RANGE = 2000.0;
	/**
	 * Guidage léger des missiles de la tourelle lance-missiles (P9_DESIGN §8.13) : vitesse tournée vers le point d'interception
	 * d'au plus 6°/s (≈ 21 m/s² de virage à 200 m/s).
	 */
	public static final double MISSILE_GUIDANCE_TURN_RATE = Math.toRadians(6.0);
	/** Demi-angle du cône de l'autodirecteur (rad) : une cible qui en sort (manquée, dépassée) est perdue pour de bon. */
	public static final double MISSILE_SEEKER_HALF_ANGLE = Math.toRadians(45.0);

	private BlockDefinitions() {
	}

	/**
	 * Arme (P9, lot 4).
	 *
	 * @param cooldownTicks ticks entre deux tirs (cadence)
	 * @param muzzleSpeed   vitesse de sortie relative à la bouche (m/s)
	 * @param maxSpeed      vitesse relative maximale (missile qui accélère ; égale à {@code muzzleSpeed} sinon)
	 * @param accel         accélération propre (m/s², missile)
	 * @param range         distance parcourue au plus (m) ; pour une tourelle, portée par défaut (recherche et projectiles),
	 *                      réglable jusqu'à {@link #TURRET_MAX_RANGE} (gatling) ou {@link #MISSILE_TURRET_MAX_RANGE}
	 *                      (lance-missiles)
	 * @param spreadDeg     demi-angle de dispersion (degrés)
	 * @param blockDamage   points d'intégrité retirés au bloc touché (au centre de l'explosion pour un missile)
	 * @param blastRadius   rayon d'explosion (m, 0 : pas d'explosion)
	 * @param entityDamage  points de vie retirés à l'entité touchée (au centre de l'explosion)
	 * @param roundsPerItem coups par objet de munition
	 * @param idleMW        puissance demandée en marche (tourelle : recherche et rotation)
	 * @param massKg        masse du bloc
	 * @param bufferItems   objets de munition gardés dans l'emplacement de l'arme (rempli par les convoyeurs)
	 */
	public record WeaponDefinition(int cooldownTicks, double muzzleSpeed, double maxSpeed, double accel, double range, float spreadDeg,
		double blockDamage, double blastRadius, float entityDamage, int roundsPerItem, double idleMW, double massKg, int bufferItems) {
		/**
		 * Vie d'une balle (vitesse constante) qui parcourt {@code distance} m à la vitesse de sortie, en ticks (fractionnaire : le
		 * dernier pas est raccourci). La gatling (400 m à 400 m/s) : 20 ticks pleins.
		 */
		public double bulletLife(double distance) {
			return Math.max(0.05, distance / muzzleSpeed * 20.0);
		}
	}

	/**
	 * Bloc logique (P9, lot 2).
	 *
	 * @param powerMW consommation en service
	 * @param massKg  masse du bloc
	 */
	public record LogicDefinition(double powerMW, double massKg) {
	}

	/**
	 * Outil de vaisseau (foreuse, soudeuse, meuleuse).
	 *
	 * @param activeMW   puissance demandée en marche (outil utilisé)
	 * @param rate       débit par défaut (foreuse : dureté par tick ; soudeuse et meuleuse : multiplicateur de soudure)
	 * @param radius     rayon de la sphère de travail (blocs) ; foreuse : demi-côté de la section carrée de sa zone (1,5 : 3 × 3)
	 * @param forward    avance du centre de la sphère au-delà de la face avant (blocs) ; foreuse : demi-profondeur de sa zone,
	 *                   qui part de la face avant (1,0 : 2 blocs)
	 * @param maxTargets blocs travaillés au plus à la fois (0 : sans objet, la foreuse abat les blocs un par un)
	 * @param massKg     masse du bloc
	 */
	public record ShipToolDefinition(double activeMW, double rate, double radius, double forward, int maxTargets, double massKg) {
	}

	/**
	 * Articulation (rotor, charnière, piston ; P9_DESIGN §14).
	 *
	 * @param maxRate   vitesse maximale (rad/s ou m/s)
	 * @param maxEffort couple (N·m) ou force (N) maximal
	 * @param minValue  limite basse par défaut (radians ou blocs ; −∞ : sans limite)
	 * @param maxValue  limite haute par défaut
	 * @param idleMW    consommation en marche, immobile
	 * @param maxMW     consommation supplémentaire à la vitesse maximale (linéaire)
	 * @param massKg    masse de la base
	 */
	public record JointDefinition(JointKind kind, double maxRate, double maxEffort, double minValue, double maxValue,
		double idleMW, double maxMW, double massKg) {
		/** Puissance demandée à la vitesse {@code rate}. */
		public double powerMW(double rate) {
			return idleMW + maxMW * Math.min(1.0, Math.abs(rate) / maxRate);
		}
	}

	/**
	 * Suspension + roue (véhicules terrestres, WHEELS_DESIGN). Longueurs en blocs (1 bloc = 1 m), repère du bloc : la roue
	 * est hors du bloc, du côté de sa face de montage ; la suspension travaille selon −Y local du vaisseau.
	 *
	 * @param radius          rayon de la roue
	 * @param width           largeur de la bande de roulement
	 * @param maxTravel       course maximale de la suspension (et course par défaut)
	 * @param axleDrop        position de l'axe à pleine détente, sous le centre du bloc
	 * @param nominalLoadKg   charge nominale par roue (calibre la raideur et les tests d'équilibrage)
	 * @param stiffnessRef    raideur à 50 % de force (N/m) ; raideur = 2 × force % × stiffnessRef
	 * @param maxForceN       force motrice maximale au contact
	 * @param maxPowerMW      puissance électrique maximale (propulsion)
	 * @param defaultMaxSpeed vitesse maximale par défaut (m/s)
	 * @param maxSpeedCap     borne du réglage de vitesse maximale (m/s)
	 * @param defaultSteerDeg braquage maximal par défaut (degrés ; réglable de 0 à 45)
	 * @param massKg          masse du bloc
	 */
	public record WheelDefinition(double radius, double width, double maxTravel, double axleDrop, double nominalLoadKg,
		double stiffnessRef, double maxForceN, double maxPowerMW, double defaultMaxSpeed, double maxSpeedCap,
		double defaultSteerDeg, double massKg) {
	}

	/**
	 * Réacteur.
	 *
	 * @param maxOutputMW    sortie maximale
	 * @param slots          emplacements d'uranium
	 * @param massKg         masse du bloc
	 * @param blastMinRadius rayon d'explosion avec un lingot (ou du combustible entamé seul)
	 * @param blastMaxRadius rayon d'explosion à pleine capacité ({@code slots × 64} lingots)
	 */
	public record ReactorDefinition(double maxOutputMW, int slots, double massKg, double blastMinRadius, double blastMaxRadius) {
	}

	/**
	 * Générateur de gravité artificielle.
	 *
	 * @param maxHalfExtent demi-côté maximal du champ (blocs)
	 * @param idleMW        consommation en marche, champ nul
	 * @param maxMW         consommation supplémentaire du champ maximal à 1 g
	 * @param massKg        masse du bloc
	 */
	public record GravityGeneratorDefinition(int maxHalfExtent, double idleMW, double maxMW, double massKg) {
	}

	/**
	 * Émetteur GPS (balise, antenne).
	 *
	 * @param maxRange     portée maximale (m)
	 * @param defaultRange portée à la pose (m)
	 * @param minMW        consommation à portée nulle
	 * @param maxMW        consommation à portée maximale (linéaire entre les deux)
	 * @param massKg       masse du bloc
	 */
	public record TransmitterDefinition(int maxRange, int defaultRange, double minMW, double maxMW, double massKg) {
		/** Puissance demandée à la portée {@code range} (m). */
		public double powerMW(int range) {
			return minMW + (maxMW - minMW) * Math.clamp((double) range / maxRange, 0.0, 1.0);
		}
	}

	/** Producteur : puissance crête. */
	public record PowerSourceDefinition(double maxOutputMW) {
	}

	/** Batterie : capacité et puissances de charge/décharge. */
	public record PowerStorageDefinition(double capacityMWh, double maxInputMW, double maxOutputMW) {
	}

	/**
	 * Machine de production.
	 *
	 * @param powerMW       consommation pendant le travail
	 * @param refiningSpeed vitesse de raffinage (0 : ne raffine pas)
	 * @param refiningYield rendement de raffinage appliqué à celui de la recette
	 * @param assemblySpeed vitesse d'assemblage (0 : n'assemble pas)
	 */
	public record MachineDefinition(double powerMW, double refiningSpeed, double refiningYield, double assemblySpeed) {
	}

	/**
	 * Propulseur.
	 *
	 * @param maxThrustN poussée maximale à efficacité 1 (N)
	 * @param maxPowerMW consommation à plein régime ; proportionnelle à la commande
	 * @param massKg     masse du bloc
	 */
	public record ThrusterDefinition(double maxThrustN, double maxPowerMW, double massKg) {
	}

	/**
	 * Gyroscope.
	 *
	 * @param maxTorqueNm couple maximal par axe (N·m)
	 * @param maxPowerMW  consommation à pleine sollicitation ; proportionnelle au couple demandé
	 * @param massKg      masse du bloc
	 */
	public record GyroscopeDefinition(double maxTorqueNm, double maxPowerMW, double massKg) {
	}

	/** Réservoir de gaz : capacité (L) et masse du bloc (kg). */
	public record GasTankDefinition(double capacityLitres, double massKg) {
	}

	/**
	 * Générateur O2/H2.
	 *
	 * @param powerMW        consommation pendant le travail
	 * @param ticksPerIce    ticks pour électrolyser une unité de glace à pleine puissance
	 * @param oxygenPerIce   oxygène produit par unité de glace (L)
	 * @param hydrogenPerIce hydrogène produit par unité de glace (L)
	 * @param oxygenBuffer   tampon interne d'oxygène (L)
	 * @param hydrogenBuffer tampon interne d'hydrogène (L)
	 * @param massKg         masse du bloc
	 */
	public record GasGeneratorDefinition(double powerMW, int ticksPerIce, double oxygenPerIce, double hydrogenPerIce, double oxygenBuffer,
		double hydrogenBuffer, double massKg) {
	}

	/**
	 * Moteur à hydrogène.
	 *
	 * @param maxOutputMW     sortie maximale
	 * @param hydrogenPerTick hydrogène brûlé par tick à pleine sortie (L)
	 * @param bufferLitres    tampon interne (L)
	 * @param fillPerTick     remplissage maximal du tampon depuis le réseau (L/tick)
	 * @param massKg          masse du bloc
	 */
	public record HydrogenEngineDefinition(double maxOutputMW, double hydrogenPerTick, double bufferLitres, double fillPerTick, double massKg) {
	}

	/**
	 * Station de soin et de recharge de la combinaison (salle médicale, kit de survie, poste de pilotage).
	 *
	 * @param powerMW         puissance demandée pendant un soin (par joueur pour le poste de pilotage)
	 * @param healPerSecond   points de vie rendus par seconde
	 * @param energyPerSecond énergie de combinaison rendue par seconde (fraction)
	 * @param gasPerTick      débit de chaque gaz depuis le réseau (L/tick)
	 * @param electrolysis    électrolyse de la glace du joueur quand le réseau n'a pas de gaz (kit de survie)
	 * @param massKg          masse du bloc (0 : bloc décrit ailleurs)
	 */
	public record HealingStationDefinition(double powerMW, double healPerSecond, double energyPerSecond, double gasPerTick, boolean electrolysis,
		double massKg) {
	}
}
