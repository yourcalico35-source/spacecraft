package com.spacecraft.combat;

import com.spacecraft.ship.thrust.ThrusterFlame;

/**
 * Réglages des dégâts des flammes de propulseur (THRUSTER_DAMAGE_DESIGN §3.3), statiques comme {@link WeaponSettings}, sans
 * persistance : la règle de jeu {@link ThrusterFlames#RULE} active ou coupe le tout, ces valeurs le règlent.
 * <ul>
 *   <li><b>Blocs</b> : {@code blockPointsPerSecond × h × Δt} points par évaluation (intégrité des blocs du mod, points de
 *       {@link VanillaResistance} pour les blocs vanilla, ×{@link #flammableMultiplier} si {@code ignitedByLava}) ;</li>
 *   <li><b>entités</b> : {@code entityDamagePerSecond × h × Δt} par bouche, chaleur totale d'une entité plafonnée à
 *       {@link #maxEntityHeat}, en impulsions toutes les {@link #pulseTicks} ticks ;</li>
 *   <li><b>chaleur</b> (D5) : {@code h = heatFloor + (1 − heatFloor)·clamp((D' − d') / referenceLength, 0, 1)} si {@code d' < D'},
 *       distances depuis la face avant ;
 *       plancher et longueur de référence initialisés depuis {@link ThrusterFlame} (une seule valeur dans le code) ;</li>
 *   <li><b>coût</b> : rayons toutes les {@link #rayIntervalTicks} ticks par propulseur (étalés), entités toutes les
 *       {@link #entityIntervalTicks} ticks, au plus {@link #maxCellVisitsPerTick} lectures de case et {@link #maxGridBreaksPerTick}
 *       destructions de blocs du mod par niveau et par tick.</li>
 * </ul>
 */
public final class ThrusterDamageSettings {
	/** Dégâts aux entités à pleine chaleur (PV/s, D6) : 4 PV par impulsion de 10 ticks. */
	public static double entityDamagePerSecond = 8.0;
	/** Points d'intégrité (blocs du mod) ou de résistance (blocs vanilla) par seconde à pleine chaleur (D9, D10). */
	public static double blockPointsPerSecond = 60.0;
	/** Multiplicateur des blocs vanilla inflammables ({@code ignitedByLava}, D10). */
	public static double flammableMultiplier = 2.0;
	/** Longueur de référence de la chaleur (blocs, D5). */
	public static double referenceLength = ThrusterFlame.HEAT_REFERENCE_LENGTH;
	/** Plancher de chaleur sur toute la zone dangereuse (D5). */
	public static double heatFloor = ThrusterFlame.HEAT_FLOOR;
	/** Évaluation des rayons d'un propulseur toutes les {@code rayIntervalTicks} ticks, phases étalées par case principale. */
	public static int rayIntervalTicks = 4;
	/** Test des entités toutes les {@code entityIntervalTicks} ticks. */
	public static int entityIntervalTicks = 2;
	/** Une impulsion de dégâts au plus toutes les {@code pulseTicks} ticks par entité (comme la lave vanilla). */
	public static int pulseTicks = 10;
	/** Ticks rattrapés au plus par une évaluation de blocs (trois intervalles). */
	public static int maxCatchUpTicks = 12;
	/** Lectures de case au plus par niveau et par tick ; au-delà, les propulseurs restants passent au tick suivant. */
	public static int maxCellVisitsPerTick = 6_144;
	/** Destructions de blocs du mod au plus par niveau et par tick (borne les scissions) ; au-delà, le coup est remis. */
	public static int maxGridBreaksPerTick = 16;
	/** Durée du crédit de mort donné au pilote (ticks, {@code setLastHurtByPlayer}). */
	public static int killCreditTicks = 100;
	/** Chaleur totale d'une entité au plus, toutes bouches confondues. */
	public static double maxEntityHeat = 2.0;
	/** Dégâts en attente d'une entité au plus (PV) entre deux impulsions. */
	public static double maxPendingDamage = 8.0;
	/** Une entité non vue dans une flamme depuis ce délai (ticks) est oubliée de la table des impulsions. */
	public static int forgetTicks = 20;
	/** Durée de vie du responsable mis en cache par vaisseau (ticks) ; recréé tout de suite si le pilote change. */
	public static int shooterCacheTicks = 20;

	private ThrusterDamageSettings() {
	}

	/**
	 * Chaleur (D5) à la distance {@code d'} de la face avant ({@code d − s0}) pour une zone dangereuse {@code dangerLength} ({@code D'},
	 * depuis la face avant), avec les réglages courants.
	 */
	public static double heat(double dangerLength, double d) {
		return ThrusterFlame.heat(dangerLength, d, heatFloor, referenceLength);
	}
}
