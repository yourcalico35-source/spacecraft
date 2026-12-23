package com.spacecraft.grid.power;

/** Consommateur d'un réseau, servi selon sa {@link PowerPriority}. */
public interface PowerConsumer {
	PowerPriority priority();

	/** Puissance demandée pour ce tick, en MW (0 si inactif). */
	double demand();

	/**
	 * Puissance demandée au plus avec les réglages actuels, le bloc en marche et à pleine charge, en MW ; ne dépend ni de la
	 * marche/arrêt, ni de l'état, ni de l'activité du moment (terminal de grille : « au plus », 2026-12-22). Sans défaut, pour que
	 * chaque nouveau consommateur dise la sienne.
	 */
	double maxDemand();

	/**
	 * Ce bloc consomme-t-il de l'électricité avec au moins un de ses réglages ? Faux seulement pour un bloc qui n'en consomme jamais
	 * (propulseur à hydrogène). Un maximum nul ne suffit pas : un propulseur réglé à 0 % reste un appareil de la grille (terminal).
	 */
	default boolean usesPower() {
		return true;
	}

	/**
	 * Résultat de la résolution : fraction de la demande effectivement fournie, dans [0, 1].
	 * Une machine rationnée à 0,5 avance à mi-vitesse.
	 */
	void onPowerSupplied(double satisfaction);
}
