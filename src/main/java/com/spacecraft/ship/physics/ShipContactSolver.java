package com.spacecraft.ship.physics;

import com.spacecraft.ship.physics.world.SimBody;

/**
 * Résolution des contacts (collisions) d'un corps simulé ({@link SimBody} : vaisseau seul, ou groupe amarré au lot B),
 * appelée par {@link ShipSimulation} à chaque tick : {@link #beginTick} une fois, puis {@link #resolve} à chaque sous-pas,
 * entre l'intégration des vitesses et celle de la pose, puis {@link #endTick}.
 */
@FunctionalInterface
public interface ShipContactSolver {
	ShipContactSolver NONE = (body, dt) -> {
	};

	/**
	 * Début d'un tick de durée {@code dt}, avant toute intégration. Renvoie faux si le corps doit être gelé ce tick (monde
	 * indisponible là où il va) : ni forces, ni intégration, vitesses conservées.
	 */
	default boolean beginTick(SimBody body, double dt) {
		return true;
	}

	/**
	 * Corrige les vitesses de {@code body.state()} (impulsions) et, si besoin, sa pose (sortie des pénétrations) pour les
	 * contacts du sous-pas de durée {@code dt}. Les vitesses viennent d'être intégrées (forces comprises) ; la pose sera
	 * intégrée ensuite avec les vitesses corrigées. Masse et inertie : celles du corps ({@link SimBody#inverseMass()},
	 * {@link SimBody#inverseInertiaLocal()}).
	 */
	void resolve(SimBody body, double dt);

	/**
	 * La simulation vient de ramener les vitesses du corps dans leurs bornes, juste après {@link #resolve}
	 * ({@link ShipSimulation#boundSpeeds}) : le solveur refige ce qu'il avait retenu des vitesses d'après contacts.
	 */
	default void speedsBounded(SimBody body) {
	}

	/** Fin d'un tick simulé (après le dernier sous-pas). */
	default void endTick(SimBody body) {
	}
}
