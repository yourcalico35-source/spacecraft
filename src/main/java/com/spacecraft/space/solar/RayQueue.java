package com.spacecraft.space.solar;

/**
 * Partage du plafond de rayons d'un niveau entre les panneaux qui le demandent dans un tick ({@link SolarBudget}) : les jamais calculés
 * d'abord, puis le calcul le plus ancien. Les demandes arrivent une à une, dans l'ordre de tick des panneaux, sans connaître les
 * suivantes ; un refus est donc noté, et sa part tenue au tick suivant contre toute demande plus récente. Sans attente, premier arrivé,
 * premier servi.
 *
 * <p>Seules sont gardées les demandes refusées les plus anciennes qui tiennent ensemble dans un tick : tableaux de taille fixe, rien
 * n'est alloué après la construction. Un panneau servi redevient le plus récent : aucun n'attend sans fin. Une part tenue pour un panneau
 * disparu n'est perdue que pour un tick.
 */
final class RayQueue {
	/** Refus d'un tick : âge (tick du dernier calcul, {@code Long.MIN_VALUE} : jamais) croissant, et rayons demandés. */
	private static final class Waiting {
		final long[] since;
		final int[] rays;
		int size;
		int total;

		Waiting(int max) {
			since = new long[max + 1];
			rays = new int[max + 1];
		}

		/** Note un refus s'il est parmi les plus anciens ; à âge égal, le premier venu garde sa place. */
		void add(int wanted, long computedAt, int max) {
			if (total + wanted > max && (size == 0 || computedAt >= since[size - 1])) {
				return;
			}
			int at = size++;
			for (; at > 0 && since[at - 1] > computedAt; at--) {
				since[at] = since[at - 1];
				rays[at] = rays[at - 1];
			}
			since[at] = computedAt;
			rays[at] = wanted;
			total += wanted;
			while (total > max) {
				total -= rays[--size];
			}
		}

		/** Rayons tenus pour des calculs plus anciens que {@code computedAt}. */
		int olderThan(long computedAt) {
			int held = 0;
			for (int i = 0; i < size && since[i] < computedAt; i++) {
				held += rays[i];
			}
			return held;
		}

		/** Une demande de cet âge est servie : sa part n'est plus tenue. */
		void serve(int granted, long computedAt) {
			for (int i = 0; i < size && since[i] <= computedAt && granted > 0; i++) {
				if (since[i] == computedAt) {
					int part = Math.min(granted, rays[i]);
					rays[i] -= part;
					granted -= part;
				}
			}
		}
	}

	private final int max;
	/** Refus du tick en cours, et ceux du tick précédent dont la part est tenue. Échangés à chaque tick. */
	private Waiting refused;
	private Waiting held;
	private long tick = Long.MIN_VALUE;
	private int used;

	RayQueue(int max) {
		this.max = max;
		this.refused = new Waiting(max);
		this.held = new Waiting(max);
	}

	/** Réserve {@code rays} (de 1 au plafond) au tick {@code now} pour un calcul dont le précédent date de {@code computedAt} ; faux : plus tard. */
	boolean request(long now, int rays, long computedAt) {
		if (tick != now) {
			begin(now);
		}
		if (used + rays > max || used + rays + held.olderThan(computedAt) > max) {
			refused.add(rays, computedAt, max);
			return false;
		}
		used += rays;
		held.serve(rays, computedAt);
		return true;
	}

	/** Rayons accordés au tick {@code now}. */
	int used(long now) {
		return tick == now ? used : 0;
	}

	private void begin(long now) {
		tick = now;
		used = 0;
		Waiting served = held;
		held = refused;
		refused = served;
		refused.size = 0;
		refused.total = 0;
	}
}
