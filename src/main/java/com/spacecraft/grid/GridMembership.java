package com.spacecraft.grid;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Appartenance à une grille : un bloc est membre s'il porte le tag {@code spacecraft:grid_member}
 * (tous nos blocs fonctionnels et d'armure, plus des blocs vanilla décoratifs, jamais le terrain
 * naturel). Le même tag délimite l'assemblage des vaisseaux.
 */
public final class GridMembership {
	public static final TagKey<Block> GRID_MEMBER = TagKey.create(Registries.BLOCK, SpaceCraft.id("grid_member"));

	/** Plafond du parcours en largeur d'une grille (blocs). */
	public static final int MAX_GRID_BLOCKS = 32768;

	private GridMembership() {
	}

	public static boolean isMember(BlockState state) {
		return state.is(GRID_MEMBER);
	}
}
