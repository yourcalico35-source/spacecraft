package com.spacecraft.space.solar;

import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.level.Level;

/**
 * Plafond de rayons solaires par niveau et par tick ({@value #MAX_RAYS_PER_TICK}, P6B_DESIGN §4.2), thread serveur : au-delà,
 * un panneau garde sa valeur et réessaie au tick suivant. Avec l'étalement des recalculs, 1000 panneaux statiques dans
 * l'espace coûtent ≈ 5 rayons par tick.
 */
public final class SolarBudget {
	public static final int MAX_RAYS_PER_TICK = 128;

	private static final class Counter {
		long tick = Long.MIN_VALUE;
		int used;
	}

	private static final Map<Level, Counter> COUNTERS = new WeakHashMap<>();
	/** Rayons refusés faute de budget (tests). */
	public static int refused;

	private SolarBudget() {
	}

	/** Réserve {@code rays} rayons pour ce tick ; faux si le plafond serait dépassé (rien n'est alors réservé). */
	public static boolean tryConsume(Level level, int rays) {
		Counter counter = COUNTERS.computeIfAbsent(level, key -> new Counter());
		long now = level.getGameTime();
		if (counter.tick != now) {
			counter.tick = now;
			counter.used = 0;
		}
		if (counter.used + rays > MAX_RAYS_PER_TICK) {
			refused++;
			return false;
		}
		counter.used += rays;
		return true;
	}

	/** Rayons déjà lancés ce tick dans le niveau (tests). */
	public static int used(Level level) {
		Counter counter = COUNTERS.get(level);
		return counter == null || counter.tick != level.getGameTime() ? 0 : counter.used;
	}
}
