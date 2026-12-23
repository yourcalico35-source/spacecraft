package com.spacecraft.projectile;

/**
 * Projectiles vanilla contre les vaisseaux (docs/PROJECTILES_DESIGN.md) : inscription des services serveur. La détection passe par
 * les mixins C24 à C30 ({@link ShipProjectiles}) ; ici, les événements des flèches plantées ({@link StuckProjectiles}) et des
 * arrivées des perles ({@link PearlLandings}), élan hérité des projectiles tirés depuis un vaisseau ({@link ShipLaunch}).
 */
public final class ProjectileServices {
	private ProjectileServices() {
	}

	/** Initialisation du mod (après le réseau : les flèches plantées sont diffusées par {@code EntityShipAttachPayload}). */
	public static void initialize() {
		StuckProjectiles.register();
		PearlLandings.register();
		ShipLaunch.register();
	}
}
