package com.spacecraft.content.block.ship;

import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Bloc de propulseur : sa famille ({@link ThrusterType}), lue par la block entity, et les points d'ancrage de ses effets de poussée
 * ({@link #visual}, THRUSTER_EFFECTS_DESIGN §5.1). Tous les propulseurs sont des blocs à empreinte
 * ({@link FootprintThrusterBlock} : atmosphérique, fiche 07 ; ionique, fiche 08 ; hydrogène, fiche 09).
 */
public interface ThrusterTypeBlock {
	ThrusterType type();

	/** Poussée, puissance et masse de ce bloc : celles de sa famille, ou celles d'une taille propre (grands propulseurs). */
	default BlockDefinitions.ThrusterDefinition definition() {
		return type().definition();
	}

	/**
	 * Bouches et hélice, coordonnées de la maquette ({@link ThrusterVisuals}), validées contre l'empreinte à l'enregistrement du bloc.
	 * Exigé de chaque propulseur (pas de repli) : un propulseur sans visuel déclaré ne compile pas, au lieu de rendre faux en silence
	 * (bouche au mauvais endroit, hélice sautée du maillage sans être redessinée).
	 */
	ThrusterVisual visual();
}
