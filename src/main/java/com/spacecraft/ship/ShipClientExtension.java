package com.spacecraft.ship;

/**
 * Données propres au client attachées à une {@link ShipEntity} (pose interpolée, maillage…).
 * Le code commun ne connaît que cette interface ; l'implémentation vit dans le source set client
 * et est attachée au chargement de l'entité dans le {@code ClientLevel}.
 */
public interface ShipClientExtension {
	/** Appelé à chaque tick client de l'entité. */
	void tick(ShipEntity ship);

	/** Le contenu a été entièrement remplacé. */
	void onContentsReplaced(ShipEntity ship);

	/** Un bloc local a changé. */
	void onBlockChanged(ShipEntity ship, int x, int y, int z);

	/** L'entité quitte le niveau client : libérer les ressources. */
	void onRemoved(ShipEntity ship);
}
