package com.spacecraft.combat;

/**
 * Résistance aux armes d'un bloc vanilla (pur, sans registres : JUnit), tirée de sa dureté vanilla (le temps de destruction à la
 * main) et calibrée contre l'armure du mod : {@link WeaponSettings#blockPointsPerHardness} points d'arme par point de dureté
 * jusqu'au coude {@link WeaponSettings#blockHardnessKnee}, puis {@link WeaponSettings#blockPointsBeyondKnee} par point au-delà
 * (les blocs très durs, débris antiques et netherite, restent à une dizaine de secondes de gatling au lieu d'une demi-minute),
 * au moins {@link WeaponSettings#blockMinPoints}. Ces valeurs sont celles des blocs du monde ; à bord d'un vaisseau, voir
 * {@link #shipPoints}.
 *
 * <table>
 *   <caption>Réglages par défaut ; gatling : 30 points par balle, 10 balles par seconde</caption>
 *   <tr><th>Bloc (dureté)</th><th>Points</th><th>Balles</th><th>Temps</th></tr>
 *   <tr><td>verre (0,3)</td><td>51</td><td>2</td><td>0,1 s</td></tr>
 *   <tr><td>terre (0,5)</td><td>85</td><td>3</td><td>0,2 s</td></tr>
 *   <tr><td>pierre (1,5)</td><td>255</td><td>9</td><td>0,8 s</td></tr>
 *   <tr><td>planches, bûche, pierre taillée (2)</td><td>340</td><td>12</td><td>1,1 s</td></tr>
 *   <tr><td>coffre (2,5)</td><td>425</td><td>15</td><td>1,4 s</td></tr>
 *   <tr><td>ardoise des abîmes (3)</td><td>510</td><td>17</td><td>1,6 s</td></tr>
 *   <tr><td>bloc de fer (5)</td><td>850</td><td>29</td><td>2,8 s</td></tr>
 *   <tr><td>débris antiques, netherite (30 / 50)</td><td>2 225 / 3 325</td><td>75 / 111</td><td>7,5 / 11 s</td></tr>
 *   <tr><td>obsidienne, obsidienne pleureuse, coffre de l'Ender : comptés comme la pierre de l'End ({@code VanillaBlastResistance})</td><td>510</td><td>17</td><td>1,6 s</td></tr>
 *   <tr><td>armure légère / lourde (intégrité)</td><td>200 / 660</td><td>7 / 22</td><td>0,6 / 2,1 s</td></tr>
 * </table>
 */
public final class VanillaResistance {
	private VanillaResistance() {
	}

	/** Points d'arme qu'encaisse un bloc de dureté {@code hardness} ; négatif pour une dureté négative (incassable). */
	public static float points(float hardness) {
		if (!(hardness >= 0.0F)) {
			return -1.0F;
		}
		double knee = WeaponSettings.blockHardnessKnee;
		double points = hardness <= knee ? WeaponSettings.blockPointsPerHardness * hardness
			: WeaponSettings.blockPointsPerHardness * knee + WeaponSettings.blockPointsBeyondKnee * (hardness - knee);
		return (float) Math.max(WeaponSettings.blockMinPoints, points);
	}

	/**
	 * Résistance d'un bloc vanilla <b>embarqué</b> sur un vaisseau : {@code min(points(hardness), cap, max(1, cap × massKg / referenceKg))}.
	 * À bord, un bloc vanilla ne protège jamais mieux que l'armure du mod à poids égal : le plafond {@code cap} (180 par défaut,
	 * {@link VanillaBlockSettings#SHIP_MAX_POINTS}) reste sous l'armure légère (200 points pour {@code referenceKg} = 500 kg), et un bloc
	 * plus léger que l'armure en reçoit d'autant moins (laine : 100 kg, 36 points au lieu de 136 dans le monde). Négatif pour un bloc
	 * incassable ; sans masse de référence valable, seul le plafond s'applique.
	 *
	 * <table>
	 *   <caption>Plafond de 180, référence de 500 kg</caption>
	 *   <tr><th>Bloc</th><th>Monde</th><th>Masse</th><th>À bord</th></tr>
	 *   <tr><td>planches</td><td>340</td><td>500 kg</td><td>180</td></tr>
	 *   <tr><td>pierre, obsidienne</td><td>255, 510</td><td>2 t</td><td>180</td></tr>
	 *   <tr><td>bloc de fer</td><td>850</td><td>4 t</td><td>180 (armure lourde : 660)</td></tr>
	 *   <tr><td>dalle de bois</td><td>340</td><td>250 kg</td><td>90</td></tr>
	 *   <tr><td>terre, verre</td><td>85, 51</td><td>1 t, 300 kg</td><td>85, 51</td></tr>
	 *   <tr><td>laine</td><td>136</td><td>100 kg</td><td>36</td></tr>
	 * </table>
	 */
	public static float shipPoints(float hardness, double massKg, double cap, double referenceKg) {
		float world = points(hardness);
		if (world < 0.0F) {
			return world;
		}
		double ceiling = Math.max(1.0, cap);
		if (referenceKg > 0.0 && massKg >= 0.0 && Double.isFinite(massKg)) {
			ceiling = Math.min(ceiling, Math.max(1.0, ceiling * massKg / referenceKg));
		}
		return (float) Math.min(world, ceiling);
	}

	/** Coups de {@code perShot} points nécessaires pour épuiser {@code resistance} points. */
	public static int shotsToBreak(float resistance, double perShot) {
		return Math.max(1, (int) Math.ceil(resistance / perShot - 1.0e-6));
	}
}
