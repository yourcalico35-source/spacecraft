package com.spacecraft.ship.collision;

import com.spacecraft.ship.ShipEntity;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Écouteur des chocs vaisseau↔monde, appelé une fois par tick (serveur) pour chaque vaisseau qui en a subi.
 * Point d'entrée des dégâts de collision (P4) ; pour l'instant seule une journalisation de débogage est branchée.
 */
@FunctionalInterface
public interface ShipImpactListener {
	void onImpacts(ShipEntity ship, List<ShipImpact> impacts);

	/** Écouteurs enregistrés à l'initialisation du mod. */
	List<ShipImpactListener> LISTENERS = new CopyOnWriteArrayList<>();

	static void register(ShipImpactListener listener) {
		LISTENERS.add(listener);
	}
}
