package com.spacecraft.remote.autopilot;

import org.jspecify.annotations.Nullable;

/**
 * Parcours des points du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5), logique pure : point courant {@code index} sur
 * {@code size}, sens {@code direction} (+1 à l'aller, −1 au retour d'un aller-retour) et point suivant à l'arrivée
 * ({@link #next}).
 * <ul>
 *   <li>aller simple : jusqu'au dernier point, puis fin ;</li>
 *   <li>aller-retour : jusqu'au dernier point, puis retour au premier par le même chemin (les points dans l'ordre inverse), puis
 *       fin ; un seul point : fin à son arrivée ;</li>
 *   <li>patrouille : après le dernier point, le premier, sans fin (un seul point : le drone y reste).</li>
 * </ul>
 */
public record AutopilotPlan(AutopilotMode mode, int size, int index, int direction) {
	public AutopilotPlan {
		size = Math.max(0, size);
		index = size == 0 ? 0 : Math.clamp(index, 0, size - 1);
		direction = direction < 0 ? -1 : 1;
	}

	/** Parcours neuf : premier point, à l'aller. */
	public static AutopilotPlan start(AutopilotMode mode, int size) {
		return new AutopilotPlan(mode, size, 0, 1);
	}

	/** Aucun point : rien à parcourir. */
	public boolean isEmpty() {
		return size == 0;
	}

	/**
	 * Parcours après l'arrivée au point courant, ou null : parcours fini (aller simple au dernier point, aller-retour revenu au
	 * premier, aucun point, mode {@link AutopilotMode#TARGET} qui ne parcourt pas de points).
	 */
	public @Nullable AutopilotPlan next() {
		if (size == 0) {
			return null;
		}
		return switch (mode) {
			case ONE_WAY -> index + 1 < size ? new AutopilotPlan(mode, size, index + 1, 1) : null;
			case ROUND_TRIP -> {
				if (direction > 0) {
					if (index + 1 < size) {
						yield new AutopilotPlan(mode, size, index + 1, 1);
					}
					yield size > 1 ? new AutopilotPlan(mode, size, index - 1, -1) : null;
				}
				yield index > 0 ? new AutopilotPlan(mode, size, index - 1, -1) : null;
			}
			case PATROL -> new AutopilotPlan(mode, size, (index + 1) % size, 1);
			case TARGET -> null;
		};
	}
}
