package com.spacecraft.ship;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Version de l'occupation des vaisseaux (audit de sécurité du 2026-12-05, 5.H1 et 5.M3) : augmente à chaque changement de ce qui
 * décide qu'un vaisseau est occupé, c'est-à-dire un poste pris ou quitté ({@code ShipSeats}), un joueur attaché ou détaché (mixin
 * des entités), un joueur qui arrive dans un niveau ou le quitte, un vaisseau retiré. Les calculs d'occupation mis en cache
 * ({@code AttachedShips}, {@code ShipCluster#anyOccupied}) se refont quand elle change, et au plus une fois par tick sinon.
 * Atomique : les postes du client (solo, autre fil) la font aussi avancer, ce qui ne coûte qu'un calcul de plus côté serveur.
 */
public final class Occupancy {
	private static final AtomicLong CHANGES = new AtomicLong();

	private Occupancy() {
	}

	/** L'occupation d'un vaisseau a pu changer. */
	public static void changed() {
		CHANGES.incrementAndGet();
	}

	/** Version courante : différente de toute version lue avant un changement. */
	public static long version() {
		return CHANGES.get();
	}
}
