package com.spacecraft.pressure;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bloc qui déclare lui-même ses faces étanches, au lieu de laisser {@link Airtightness} les déduire de sa forme de
 * collision (porte coulissante : paroi fermée, vide dès qu'elle s'entrouvre). La règle du palier de construction
 * s'applique avant : un squelette ou un bloc partiel n'est jamais étanche.
 */
public interface AirtightBlock {
	/** Toutes les faces. */
	int ALL_FACES = AirtightProfile.ALL_FACES;

	/** Masque des faces étanches de cet état : bit {@code 1 << Direction#get3DDataValue()} par face. */
	int airtightFaces(BlockState state);

	/** Bit d'une face dans un masque d'étanchéité. */
	static int bit(Direction direction) {
		return 1 << direction.get3DDataValue();
	}
}
