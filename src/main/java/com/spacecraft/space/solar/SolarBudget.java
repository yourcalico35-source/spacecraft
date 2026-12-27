package com.spacecraft.space.solar;

import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.level.Level;

/**
 * Plafond de rayons solaires par niveau et par tick ({@value #MAX_RAYS_PER_TICK}, P6B_DESIGN §4.2), thread serveur : au-delà,
 * un panneau garde sa valeur et réessaie au tick suivant, où les panneaux jamais calculés passent d'abord, puis ceux dont le calcul est
 * le plus ancien ({@link RayQueue}). Avec l'étalement des recalculs, 1000 panneaux statiques d'une case dans l'espace coûtent ≈ 5 rayons
 * par tick. Un panneau de plusieurs cases réserve en une fois les rayons de toutes ses cellules (8 dans l'espace, 16 à bord) : sa
 * production ne mélange jamais deux instants.
 */
public final class SolarBudget {
	public static final int MAX_RAYS_PER_TICK = 128;

	private static final Map<Level, RayQueue> QUEUES = new WeakHashMap<>();
	/** Demandes refusées faute de budget (tests). */
	public static int refused;

	private SolarBudget() {
	}

	/**
	 * Réserve {@code rays} rayons pour ce tick ; faux si le plafond serait dépassé ou si des panneaux plus en retard attendent leur tour
	 * (rien n'est alors réservé).
	 *
	 * @param computedAt tick de jeu du dernier calcul du panneau, {@code Long.MIN_VALUE} s'il n'en a pas
	 */
	public static boolean tryConsume(Level level, int rays, long computedAt) {
		RayQueue queue = QUEUES.get(level);
		if (queue == null) {
			queue = new RayQueue(MAX_RAYS_PER_TICK);
			QUEUES.put(level, queue);
		}
		boolean granted = queue.request(level.getGameTime(), rays, computedAt);
		if (!granted) {
			refused++;
		}
		return granted;
	}

	/** Rayons déjà lancés ce tick dans le niveau (tests). */
	public static int used(Level level) {
		RayQueue queue = QUEUES.get(level);
		return queue == null ? 0 : queue.used(level.getGameTime());
	}
}
