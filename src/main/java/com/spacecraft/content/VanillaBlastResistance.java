package com.spacecraft.content;

import com.spacecraft.mixin.BlockBehaviourAccessor;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Résistance aux explosions de quelques blocs vanilla ramenée à celle de la pierre de l'End (9), demande du joueur
 * (2026-10-21) : l'obsidienne, l'obsidienne pleureuse et le coffre de l'Ender (1 200 et 600 chez vanilla) se cassent comme la
 * pierre de l'End, <b>partout</b> : cratères des crashs de vaisseaux, TNT, creepers, Wither, explosions des armes du mod. La
 * dureté au minage ne change pas. Appliqué une fois à l'initialisation du mod, des deux côtés (les explosions sont calculées
 * par le serveur). Les balles des armes à feu, dont la résistance vient de la dureté ({@code VanillaBlockDamage}), les
 * traitent aussi comme de la pierre de l'End ({@link #weaponHardness}, demande du joueur du 2026-10-22).
 */
public final class VanillaBlastResistance {
	/** Blocs ramenés à la résistance de la pierre de l'End. */
	public static final List<Block> SOFTENED = List.of(Blocks.OBSIDIAN, Blocks.CRYING_OBSIDIAN, Blocks.ENDER_CHEST);

	private VanillaBlastResistance() {
	}

	/**
	 * Dureté retenue par les armes à feu pour {@code state} : celle de la pierre de l'End pour les blocs ramenés à sa résistance
	 * ({@link #SOFTENED}), sinon la dureté vanilla (temps de destruction à la main, inchangé pour le minage).
	 */
	public static float weaponHardness(BlockState state, BlockGetter getter, BlockPos pos) {
		if (SOFTENED.contains(state.getBlock())) {
			return Blocks.END_STONE.defaultBlockState().getDestroySpeed(getter, pos);
		}
		return state.getDestroySpeed(getter, pos);
	}

	public static void initialize() {
		float endStone = Blocks.END_STONE.getExplosionResistance();
		for (Block block : SOFTENED) {
			((BlockBehaviourAccessor) block).spacecraft$setExplosionResistance(endStone);
		}
	}
}
