package com.spacecraft.shield;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.ShipCluster;
import org.jspecify.annotations.Nullable;

/**
 * Place du bouclier sur un vaisseau (docs/SHIELD_FIELD_DESIGN.md) : le générateur qui protège sa construction articulée, tenue par le
 * vaisseau qui la porte ({@link #root}). Lue à chaque coup : un champ du vaisseau, sans table globale. Thread serveur.
 */
public final class ShipShield {
	/** Générateur qui protège, ou le dernier à l'avoir fait ; null s'il a été retiré. */
	@Nullable ShieldGeneratorBlockEntity leader;
	/** Fin de la pause en cours (tick de jeu) : gardée ici, un second générateur ne l'évite pas en prenant le relais. */
	long pauseUntil;

	/**
	 * Vaisseau qui porte la construction articulée de {@code ship} : on remonte ses rotors, charnières et pistons. Un vaisseau amarré
	 * (connecteur, train, fusion en cours) garde son propre bouclier.
	 */
	static ShipEntity root(ShipEntity ship) {
		ShipCluster cluster = ship.dock().cluster();
		if (cluster == null) {
			return ship;
		}
		ShipEntity root = ship;
		ShipCluster.Parent parent = cluster.parentOf(root);
		while (parent != null && parent.joint() != null) {
			root = parent.parent();
			parent = cluster.parentOf(root);
		}
		return root;
	}
}
