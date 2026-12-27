package com.spacecraft.survival;

import com.spacecraft.survival.jetpack.JetpackMotion;

/**
 * Réglages de la survie spatiale (combinaison, respiration, jetpack, gravité de l'espace). Valeurs par défaut en attendant
 * le fichier de configuration ({@code SpaceCraftConfig}), comme {@code ShipSettings}. Unités : litres, ticks, fraction
 * d'énergie (1 = combinaison pleine), blocs par tick et blocs par tick².
 *
 * <p>Ordres de grandeur (P5_DESIGN §5.1) : 10 min d'oxygène sur un plein ; le jetpack tient un vol stationnaire en 1 g
 * pendant ≈ 3 min sur un plein d'hydrogène et ≈ 15 min sur une charge d'énergie ; soudeuse et meuleuse tiennent 15 min
 * d'usage continu, la foreuse 10 min.
 */
public final class SuitSettings {
	// --- Combinaison ---------------------------------------------------------------------------------

	/** Réservoir d'oxygène de la combinaison (L). */
	public static double oxygenCapacity = 100.0;
	/** Réservoir d'hydrogène du jetpack (L). */
	public static double hydrogenCapacity = 100.0;
	/** Respiration, casque fermé ou air irrespirable : un plein dure 12 000 ticks (10 min). */
	public static double breathPerTick = 100.0 / 12_000.0;

	// --- Jetpack ---------------------------------------------------------------------------------------

	/** Hydrogène brûlé par tick à pleine poussée sur un axe ({@code throttle = 1}). */
	public static double jetpackHydrogenPerTick = 0.04;
	/** Énergie consommée par tick à {@code throttle = 1} (fraction de la batterie de la combinaison). */
	public static double jetpackEnergyPerTick = 1.0 / 12_000.0;
	/** Poussée par axe (blocs/tick²) : 1,5 fois la gravité vanilla d'un joueur (0,08), comme les vaisseaux. */
	public static double jetpackAcceleration = 0.12;
	/** Constante de temps des amortisseurs (ticks), régulateur proportionnel sans oscillation. */
	public static double jetpackDampingTicks = 2.0;
	/** Vitesse maximale que la poussée peut donner (blocs/tick), relative au repère de référence. */
	public static double jetpackMaxSpeed = 1.0;
	/** Attache à un vaisseau en jetpack sans contact : vitesse relative maximale au point du vaisseau (blocs/tick). */
	public static double jetpackAttachMaxRelativeSpeed = 0.5;
	// --- Outils (P4) ------------------------------------------------------------------------------------

	/** Soudeuse : énergie de la combinaison par tick d'utilisation sur une cible (un plein : 15 min de soudure continue). */
	public static double welderEnergyPerTick = 1.0 / 18_000.0;
	/** Meuleuse : énergie par tick d'utilisation sur une cible (un plein : 15 min de meulage continu). */
	public static double grinderEnergyPerTick = 1.0 / 18_000.0;
	/** Foreuse à main : énergie par tick de forage (un plein : 10 min de forage continu, comme le jetpack à pleine poussée). */
	public static double drillEnergyPerTick = 1.0 / 12_000.0;
	/** Pistolet à peinture : énergie par bloc repeint (4 ticks de foreuse ; un plein : 3 000 blocs). */
	public static double paintEnergyPerBlock = 1.0 / 3_000.0;

	// --- Jetpack (suite) -------------------------------------------------------------------------------

	/** Durée de validité de la poussée annoncée par le client (ticks). */
	public static int throttleValidityTicks = 5;
	/** Dégâts de chute annulés pendant ce nombre de ticks après le dernier usage du jetpack. */
	public static int jetpackFallGraceTicks = 2;

	// --- Orientation libre en apesanteur (P6, point 7) --------------------------------------------------

	/**
	 * Gravité ressentie (blocs/tick²) en dessous de laquelle le jetpack passe en orientation libre (5 % de la gravité vanilla
	 * d'un joueur) ; il en sort au-dessus de {@link #freeOrientationExitGravity} (hystérésis de 10 %).
	 */
	public static double freeOrientationEnterGravity = 0.004;
	public static double freeOrientationExitGravity = 0.008;
	/** Vitesse du roulis A/E en orientation libre (degrés par tick : 90°/s). */
	public static double rollDegreesPerTick = 4.5;
	/** Redressement : constante de temps (ticks) de l'approche exponentielle qui retire le roulis en gardant l'avant. */
	public static double rightingTimeConstantTicks = 3.0;
	/** Durée (ticks) du passage du corps entier au corps debout (et retour) : part de tête de 0 à 1. */
	public static double headShareRampTicks = 10.0;
	/** Le redressement est calé (roulis retiré d'un coup, retour au regard vanilla) au plus tard après ce nombre de ticks. */
	public static int rightingMaxTicks = 20;
	/** Serveur : orientation encore acceptée ce nombre de ticks après la dernière fois où jetpack et apesanteur étaient réunis. */
	public static int orientationServerGraceTicks = 30;
	/** Serveur : écart (degrés) au-delà duquel l'orientation diffusée aux autres joueurs est remise à jour. */
	public static double orientationBroadcastDegrees = 1.0;
	/**
	 * Serveur : débit des orientations reçues (seau à jetons) : {@link #orientationPacketsPerTick} par tick en régime établi,
	 * rafale de {@link #orientationPacketBurst} au plus (paquets groupés par le réseau) ; au-delà, ignorées. Dans un tick,
	 * la dernière orientation valide l'emporte ; un retour au regard vanilla n'est jamais limité.
	 */
	public static int orientationPacketsPerTick = 2;
	public static int orientationPacketBurst = 10;
	/**
	 * Serveur : l'orientation diffusée est retirée si aucune orientation active n'a été reçue depuis ce nombre de ticks (le
	 * client la renvoie au moins tous les 10 ticks ; marge pour un client figé ou un pic réseau) : un retour vanilla perdu ne
	 * la fige pas.
	 */
	public static int orientationExpiryTicks = 50;

	// --- Chocs du personnage (COLLISION_DAMAGE.md §8) ------------------------------------------------------

	/**
	 * Variation de vitesse relative à la surface touchée (m/s) jusqu'à laquelle un choc ne blesse pas, et celle qui inflige
	 * 20 points de vie. Réglages propres au personnage, plus cléments que ceux des occupants d'un vaisseau qui s'écrase
	 * ({@code ShipSettings.crashSafeSpeedChange}, {@code crashLethalSpeedChange} : 12 et 32 m/s) : même seuil sans dégâts,
	 * mortel plus loin. 15 m/s 0,86 point ; 20 m/s (vitesse maximale de la poussée du jetpack) 2,72 ; 25 m/s 5,11 ;
	 * 30 m/s 8,04 ; 35 m/s 11,5 ; 40 m/s 15,5 ; mortel à 45 m/s. Le seuil d'examen des contacts en dépend
	 * ({@code ImpactModel.watchedApproach} : la moitié du seuil sans dégâts, 6 m/s).
	 */
	public static double impactSafeSpeedChange = 12.0;
	public static double impactLethalSpeedChange = 45.0;
	/** Échantillons de vitesse gardés pour estimer l'approche d'une surface (un par tick client : 0,5 s). */
	public static int impactWindowSamples = 10;
	/** Marge ajoutée au freinage maximal sans contact (poussée du jetpack et gravité), blocs/tick². */
	public static double impactBrakingTolerance = 0.02;
	/**
	 * Après un souffle de décompression, la vitesse qu'il peut donner est retirée des chocs du joueur, jusqu'à son premier choc
	 * ou son premier arrêt une fois le souffle passé, et au plus pendant ce nombre de ticks (10 s : traverser la pièce et la
	 * brèche, dériver dehors).
	 */
	public static int impactBlowoutGraceTicks = 200;
	/**
	 * Armes coupées, durée (ticks) au plus de l'excuse d'un joueur projeté par la coque d'un autre ({@code PlayerImpacts}) : 60 s, comme les
	 * suites d'un éperonnage. En apesanteur rien ne le freine avant le mur ; son premier choc ou son premier arrêt y met fin.
	 */
	public static int impactThrownGraceTicks = 1200;

	// --- Élan en apesanteur, contrôlé par le serveur (P5_DESIGN §15, R2 ; survival/drift) -----------------------

	/**
	 * Élan (blocs/tick) sans cause connue que le serveur passe à un joueur en apesanteur avant de refuser un déplacement : 10 m/s, rendus
	 * en {@link #driftUnexplainedRefillTicks} ticks. Toutes les causes connues sont comptées à part : la réserve ne sert qu'aux oublis.
	 */
	public static double driftUnexplainedSpeed = 0.5;
	public static int driftUnexplainedRefillTicks = 1200;
	/** Marge (blocs/tick) sur l'élan gardé en quittant un vaisseau ou un siège : le client et le serveur ne le voient pas au même instant. */
	public static double driftDetachMargin = 1.0;
	/**
	 * Durée (ticks) après laquelle une poussée à laquelle le client n'a pas répondu est oubliée : 30 s, le plus long silence que vanilla
	 * tolère. Un client qui répond la fait oublier bien plus tôt ({@code DriftLedger#heard}).
	 */
	public static int driftCauseTicks = 600;
	/** Durée (ticks), en plus du retard du client, où il peut encore se croire porté par le jetpack ou dans un champ de gravité. */
	public static int driftGraceTicks = 10;
	/**
	 * Vitesse (blocs/tick) admise sans cause juste après une gravité ou un vol permis (marche, saut, vol créatif), et en élytres. Un élan plus
	 * grand se garde, sans plus augmenter.
	 */
	public static double driftEntrySpeed = 1.2;
	public static double driftGlideSpeed = 3.5;
	/**
	 * Vitesse (blocs/tick) gardée au plus à la sortie d'une gravité, d'une échelle, d'un liquide ou d'un vol plané sans cause connue : la chute
	 * libre à la vitesse limite de vanilla (3,92). Le déplacement lui-même y reste jugé par vanilla, qui en admet bien plus.
	 */
	public static double driftHeldSpeed = 4.0;
	/** Attente au plus comptée (ticks) quand une téléportation laisse au client sa vitesse : la poussée continue jusqu'à la confirmation. */
	public static int driftWaitTicks = 60;
	/** Vitesse (blocs/tick) admise pour un premier échantillon, quand la vitesse n'est pas connue : un vaisseau lancé, plus le jetpack. */
	public static double driftUnknownSpeed = 6.5;
	/** Distance (blocs) jusqu'à laquelle les amortisseurs suivent le vaisseau quitté (128 chez le client), marge comprise. */
	public static double driftFrameRange = 160.0;
	/**
	 * Déplacements acceptés par tick en régime établi (un par tick chez un client honnête), et rafale après un réseau figé : 20 s, plus que
	 * vanilla n'attend un client muet.
	 */
	public static double driftPacketsPerTick = 1.05;
	public static double driftPacketBurst = 400.0;
	/** Une ligne au journal par joueur au plus toutes les 30 s. */
	public static int driftLogTicks = 600;
	/**
	 * Poussée observée au-delà de la poussée payée (axes·ticks) avant que la différence soit brûlée ; avance au plus qu'un joueur garde quand
	 * il a payé plus que l'observé ; dette au plus quand le réservoir est vide.
	 */
	public static double driftThrustTolerance = 4.0;
	public static double driftThrustCredit = 40.0;
	public static double driftThrustDebt = 40.0;

	// --- Seuils et alertes -----------------------------------------------------------------------------

	/** Jauge basse (alerte ambre) et recharge automatique depuis les bouteilles en dessous. */
	public static double lowFraction = 0.25;
	/** Jauge critique (alerte rouge). */
	public static double criticalFraction = 0.10;

	// --- Respiration -----------------------------------------------------------------------------------

	/** Dégâts d'asphyxie, appliqués tous les {@link #asphyxiaInterval} ticks (comme la noyade vanilla). */
	public static float asphyxiaDamage = 2.0F;
	public static int asphyxiaInterval = 20;
	/** Densité d'atmosphère minimale pour respirer (overworld : jusqu'à y = 600 par défaut). */
	public static double breathableMinDensity = 0.5;
	/**
	 * L'End est respirable par défaut : irrespirable, il imposait la combinaison au combat du dragon vanilla (joueurs sans
	 * le mod en tête, carte d'aventure). Mettre à faux pour un End « air raréfié » (densité 0,3) façon SE.
	 */
	public static boolean endBreathable = true;
	/** Casque fermé sans oxygène dans un air respirable : il s'ouvre seul. */
	public static boolean autoOpenHelmetWhenEmpty = true;

	// --- Gravité ---------------------------------------------------------------------------------------

	/** Gravité des entités dans {@code spacecraft:space}, en fraction de la gravité vanilla (0 : apesanteur). */
	public static double spaceGravityFactor = 0.0;

	private SuitSettings() {
	}

	/** Réglages courants de la physique du jetpack. */
	public static JetpackMotion.Settings jetpack() {
		return new JetpackMotion.Settings(jetpackAcceleration, jetpackDampingTicks, jetpackMaxSpeed);
	}
}
