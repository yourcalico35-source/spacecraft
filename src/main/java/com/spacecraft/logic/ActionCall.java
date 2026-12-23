package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import org.jspecify.annotations.Nullable;

/**
 * Appel d'une action côté serveur : contexte de la grille de la cible (membre de la construction), block entity visée
 * (null pour une action de grille), argument déjà validé contre le type déclaré, auteur.
 */
public record ActionCall(GridContext context, @Nullable SEBlockEntity target, ActionArg arg, Agent agent) {
	/** Cible d'une action de bloc (jamais null pour elle). */
	public SEBlockEntity block() {
		if (target == null) {
			throw new IllegalStateException("action de grille : pas de bloc cible");
		}
		return target;
	}
}
