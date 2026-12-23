package com.spacecraft.grid.construction;

/**
 * Points d'intégrité retirés par une explosion à un bloc constructible : explosions vanilla (TNT, creeper… ; P9, lot 4, étape W7,
 * et crochet C5 pour les blocs de vaisseau ; P4_DESIGN §4.5) et explosions des blocs volatils du mod (réservoirs, lance-missiles,
 * réacteurs : {@code CrashBlasts}, {@code BlastJobs}, COLLISION_DAMAGE.md §2.7). Loi : {@code max(0, 1 − d/reach(r)) ×
 * pointsPerRadius × r}, d étant la distance du centre de l'explosion au centre du bloc et r son rayon. Une TNT (r = 4) retire 500
 * points au centre, plus rien à 6 blocs ; un creeper (r = 3), 375. Portée {@link #reach} (décision D7 de
 * docs/REACTOR_EXPLOSION_DESIGN.md) : {@code 1,5·r} jusqu'à r = 6, puis {@code 6 + 0,5·r}, pour que les grands rayons des
 * réacteurs ne rasent pas tout un vaisseau (un réacteur de rayon 16 retire 2 000 points au centre, plus rien à 14 blocs ; seul le
 * wither, r = 7, voit sa portée vanilla passer de 10,5 à 9,5). Pur.
 */
public final class ExplosionDamage {
	private ExplosionDamage() {
	}

	/**
	 * Portée des dégâts d'une explosion de rayon {@code radius} :
	 * {@code min(explosionReach·r ; explosionReachOffset + explosionReachSlope·r)} (6 pour une TNT, 9 pour r = 6, 14 pour r = 16).
	 */
	public static double reach(double radius) {
		return Math.min(radius * ConstructionSettings.explosionReach,
			ConstructionSettings.explosionReachOffset + ConstructionSettings.explosionReachSlope * radius);
	}

	/**
	 * Points retirés à {@code distance} blocs du centre d'une explosion de rayon {@code radius} : {@code (1 − d/reach) ×
	 * explosionPointsPerRadius × r}, 0 à la portée et au-delà (ou pour une portée nulle). Inverse, pour placer une cible à la
	 * distance qui reçoit un nombre de points donné : {@code d = reach × (1 − points / (explosionPointsPerRadius × r))}.
	 */
	public static float points(double distance, double radius) {
		double reach = reach(radius);
		if (!(reach > 0.0) || distance >= reach) {
			return 0.0F;
		}
		return (float) ((1.0 - distance / reach) * ConstructionSettings.explosionPointsPerRadius * radius);
	}
}
