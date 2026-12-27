package com.spacecraft.content.block.ship;

import com.spacecraft.content.block.SEBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bloc à patin (train d'atterrissage, plaque magnétique), à l'une ou l'autre taille : il porte le vaisseau garé et se verrouille au
 * contact par la face avant ({@link SEBlock#facing}) de ses cases de patin.
 */
public interface LandingPad {
	/** La case de cet état est-elle un patin ? Toujours pour un bloc d'une case. */
	default boolean isPad(BlockState state) {
		return true;
	}

	/** Cet état est-il celui d'une case de patin ? */
	static boolean at(BlockState state) {
		return state.getBlock() instanceof LandingPad pad && pad.isPad(state);
	}
}
