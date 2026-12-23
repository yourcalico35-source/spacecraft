package com.spacecraft.ship.physics;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registre global des sources de forces et du solveur de contacts des vaisseaux.
 * Enregistrement à l'initialisation du mod (thread principal), lecture à chaque tick serveur.
 */
public final class ShipForces {
	private static final List<ShipForceProvider> PROVIDERS = new CopyOnWriteArrayList<>();
	private static volatile ShipContactSolver contactSolver = ShipContactSolver.NONE;

	private ShipForces() {
	}

	public static void register(ShipForceProvider provider) {
		PROVIDERS.add(provider);
	}

	public static List<ShipForceProvider> providers() {
		return PROVIDERS;
	}

	public static void setContactSolver(ShipContactSolver solver) {
		contactSolver = solver;
	}

	public static ShipContactSolver contactSolver() {
		return contactSolver;
	}
}
