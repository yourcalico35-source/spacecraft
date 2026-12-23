package com.spacecraft.content.block;

import com.spacecraft.grid.construction.BuildStage;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bloc constructible façon Space Engineers (P4) : il porte {@link BuildStage#PROPERTY}, se monte au squelette puis à la
 * soudeuse, se démonte à la meuleuse, est incassable à la main en survie et n'a pas de table de butin. Toutes les
 * sous-classes de {@link SEBlock} le sont ; les blocs qui héritent d'une classe vanilla (pente, fenêtre) implémentent cette
 * interface et délèguent à {@link ConstructibleBehaviour}.
 */
public interface Constructible {
	/** L'état est-il celui d'un bloc constructible ? */
	static boolean is(BlockState state) {
		return state.getBlock() instanceof Constructible && state.hasProperty(BuildStage.PROPERTY);
	}
}
