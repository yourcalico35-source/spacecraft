package com.spacecraft.ship.attach;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Tours des recherches d'une place libre ({@link SafeArrival}) : au plus {@code perTick} par tick, tous joueurs confondus. Un joueur refusé
 * passe avant ceux qui demandent après lui, aussi longtemps qu'il redemande à chaque tick : au-delà de ce que le budget sert, l'attente
 * s'allonge pour tous, mais personne n'est oublié.
 */
final class SearchTurns {
	private final int perTick;
	/** Joueurs refusés, du plus ancien au plus récent, et tick de leur dernière demande. */
	private final Map<UUID, Integer> waiting = new LinkedHashMap<>();
	private int tick = Integer.MIN_VALUE;
	private int taken;

	SearchTurns(int perTick) {
		this.perTick = perTick;
	}

	/** Le joueur {@code player} prend-il un tour au tick {@code now} ? Refusé, il attend le sien. */
	boolean take(UUID player, int now) {
		if (now != tick) {
			int last = tick;
			// Pas redemandé au dernier tick servi : dégagé, mort ou parti.
			waiting.values().removeIf(asked -> asked != last);
			tick = now;
			taken = 0;
		}
		int free = perTick - taken;
		int before = 0;
		for (UUID first : waiting.keySet()) {
			if (before == free || first.equals(player)) {
				break;
			}
			before++;
		}
		if (before >= free) {
			// Une demande déjà en attente garde son rang.
			waiting.put(player, now);
			return false;
		}
		waiting.remove(player);
		taken++;
		return true;
	}
}
