package com.spacecraft.paint;

import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.registry.ModBlocks;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Set;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Blocs qui se peignent : armure légère, armure lourde et vitre blindée, cubes et formes ({@link ModBlocks#ARMOR}). Ce sont aussi les
 * blocs à textures connectées. Un palier de construction ne change rien : la peinture reste, visible une fois le bloc complet ou endommagé.
 */
public final class Paintable {
	private static final Set<Block> BLOCKS = new ReferenceOpenHashSet<>(ModBlocks.ARMOR);

	private Paintable() {
	}

	public static boolean accepts(BlockState state) {
		return BLOCKS.contains(state.getBlock());
	}

	/** Vitre blindée : elle prend la couleur, jamais la finition, qui cacherait le verre. */
	public static boolean isGlass(BlockState state) {
		return state.is(ModBlocks.WINDOW_BLOCK) || state.getBlock() instanceof ArmorShapeBlock shape && shape.material() == ArmorMaterial.WINDOW;
	}

	/** Peinture que prend vraiment ce bloc pour {@code paint} : aucune s'il ne se peint pas, la couleur seule pour une vitre. */
	public static int fit(BlockState state, int paint) {
		if (!Paint.isPainted(paint) || !accepts(state)) {
			return Paint.NONE;
		}
		return isGlass(state) ? Paint.of(Paint.rgb(paint), PaintFinish.STANDARD) : paint;
	}
}
