package com.spacecraft.pressure;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Bloc qui déclare lui-même ses faces étanches, au lieu de laisser {@link Airtightness} les déduire de sa forme de
 * collision (porte coulissante : paroi fermée, vide dès qu'elle s'entrouvre ; formes d'armure : leurs faces exactes, pas
 * l'escalier de leur collision). La règle du palier de construction s'applique avant : un squelette ou un bloc partiel
 * n'est jamais étanche.
 */
public interface AirtightBlock {
	/** Toutes les faces. */
	int ALL_FACES = AirtightProfile.ALL_FACES;

	/** Masque des faces étanches de cet état : bit {@code 1 << Direction#get3DDataValue()} par face. */
	int airtightFaces(BlockState state);

	/**
	 * Partie pleine d'une face absente du masque, ou null si elle est ouverte : elle ferme le passage quand la case d'en face
	 * bouche le reste ({@link AirtightFace#closesWith}).
	 */
	default @Nullable AirtightFace partialFace(BlockState state, Direction direction) {
		return null;
	}

	/** Bit d'une face dans un masque d'étanchéité. */
	static int bit(Direction direction) {
		return 1 << direction.get3DDataValue();
	}
}
