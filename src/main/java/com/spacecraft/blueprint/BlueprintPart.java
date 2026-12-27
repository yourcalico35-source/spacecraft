package com.spacecraft.blueprint;

import net.minecraft.core.BlockPos;

/**
 * Partie mobile d'un plan (P9_DESIGN §9.12) : la tête d'un rotor, d'une charnière ou d'un piston, et tout ce qui est construit dessus. C'est
 * une petite grille de plus, rattachée à la base qui la porte dans sa grille parente.
 *
 * <p>Enregistrée <b>au repos</b> (angle nul, piston rentré), avec les axes de la grille parente : sa place dans le plan est une simple
 * translation ({@link BlueprintData#restOffset}). Nature, face et roulis de l'articulation se lisent sur l'état de la base ; la tête a la même
 * orientation qu'elle.
 *
 * <p>Une partie d'un plan est toujours cohérente ({@link BlueprintParts#admit}) : la base est la case principale d'une vraie base
 * d'articulation, qui n'en porte pas d'autre, et la tête est de sa nature.
 *
 * @param parent grille qui porte la base : 0 pour la grille principale, k pour la k-ième partie ; toujours avant celle-ci dans le plan
 * @param base   case de la base, dans le repère de la grille parente
 * @param head   case de la tête, dans le repère de {@code grid}
 * @param value  angle (radians) ou extension (blocs) au moment de la capture : une information, qui ne place rien
 * @param grid   blocs et peintures de la partie, tête comprise
 */
public record BlueprintPart(int parent, BlockPos base, BlockPos head, double value, PlanGrid grid) {
	public BlueprintPart {
		base = base.immutable();
		head = head.immutable();
	}

	/** Même partie, aux critères de {@link BlueprintData#sameAs}. */
	boolean sameAs(BlueprintPart other) {
		return parent == other.parent && base.equals(other.base) && head.equals(other.head) && Double.compare(value, other.value) == 0
			&& grid.sameAs(other.grid);
	}
}
