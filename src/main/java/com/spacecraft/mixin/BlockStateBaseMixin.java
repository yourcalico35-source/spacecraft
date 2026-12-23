package com.spacecraft.mixin;

import com.spacecraft.space.SpaceGrowth;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C20 — dans l'espace, une plante ne pousse d'elle-même que dans une pièce respirable : {@code BlockStateBase#randomTick}
 * (HEAD, annulable), passage de tous les tics aléatoires de blocs (ceux de {@code ServerLevel#tickChunk}, et les
 * accélérateurs qui appellent l'état). Garde ({@link SpaceGrowth#blocksRandomTick}), du moins au plus coûteux, car c'est un
 * chemin chaud : tranche de l'espace (une lecture de table), puis classe du bloc (en cache), puis pièce de la case. Hors de
 * l'espace, et pour tout bloc qui n'est pas une plante, vanilla inchangé.
 */
@Mixin(BlockBehaviour.BlockStateBase.class)
abstract class BlockStateBaseMixin {
	@Inject(method = "randomTick", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noGrowthWithoutAir(ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
		if (SpaceGrowth.blocksRandomTick(level, pos, (BlockState) (Object) this)) {
			ci.cancel();
		}
	}
}
