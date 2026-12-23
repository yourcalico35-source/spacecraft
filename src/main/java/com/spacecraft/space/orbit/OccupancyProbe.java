package com.spacecraft.space.orbit;

import net.minecraft.world.phys.AABB;

/**
 * Occupation d'une boîte monde à l'arrivée d'une transition orbitale ({@link ArrivalFinder}) : blocs du monde à forme
 * de collision, autres vaisseaux et entités. Lecture non chargeante : un chunk absent rend la réponse impossible.
 */
@FunctionalInterface
public interface OccupancyProbe {
	enum Occupancy {
		/** Rien dans la boîte. */
		FREE,
		/** Un bloc du monde, un vaisseau ou une entité recoupe la boîte. */
		BLOCKED,
		/** Un chunk de la boîte n'est pas complet : rien ne peut être décidé. */
		NOT_READY
	}

	Occupancy test(AABB box);
}
