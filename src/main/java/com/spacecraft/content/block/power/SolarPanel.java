package com.spacecraft.content.block.power;

import com.spacecraft.core.definition.BlockDefinitions;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/** Panneau solaire, à l'une ou l'autre taille ({@link SolarPanelBlock}, {@link LargeSolarPanelBlock}) : puissance crête et face active. */
public interface SolarPanel {
	/** Puissance crête du panneau entier. */
	BlockDefinitions.PowerSourceDefinition definition();

	/** Face des cellules pour cet état : la seule qui produit. */
	Direction cellFace(BlockState state);

	/**
	 * Cases dont la face {@link #cellFace} porte des cellules, pour un panneau d'état {@code state} dont la block entity est en {@code pos}.
	 * La puissance crête se répartit également entre elles ({@code SolarPanelBlockEntity}).
	 */
	default List<BlockPos> cellBlocks(BlockState state, BlockPos pos) {
		return List.of(pos);
	}

	/** Face des cellules d'un état quelconque ; vers le haut si ce n'est pas un panneau, par prudence. */
	static Direction faceOf(BlockState state) {
		return state.getBlock() instanceof SolarPanel panel ? panel.cellFace(state) : Direction.UP;
	}

	/** Cases à cellules d'un état quelconque ({@link #cellBlocks}) ; {@code pos} seule si ce n'est pas un panneau, par prudence. */
	static List<BlockPos> cellBlocksOf(BlockState state, BlockPos pos) {
		return state.getBlock() instanceof SolarPanel panel ? panel.cellBlocks(state, pos) : List.of(pos);
	}
}
