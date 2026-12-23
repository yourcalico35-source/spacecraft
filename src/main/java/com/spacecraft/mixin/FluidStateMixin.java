package com.spacecraft.mixin;

import com.spacecraft.space.SpaceRules;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C18 — eau et lave figées dans l'espace ({@link SpaceRules#fluidsFrozen}).
 * <ul>
 *   <li><b>C18a {@code FluidState#tick(ServerLevel, BlockPos, BlockState)}</b> (HEAD, annulable) : passage unique des tics
 *       planifiés de tous les fluides, ceux des mods compris ({@code ServerLevel#tickFluid}, post-traitement des chunks) :
 *       écoulement, assèchement, création de source, lave qui coule sur l'eau.</li>
 *   <li><b>C18b {@code FluidState#randomTick}</b> (HEAD, annulable) : seule la lave en a un vanilla, le feu qu'elle allume
 *       autour d'elle (décision D1 : un fluide de l'espace ne fait plus rien de lui-même).</li>
 * </ul>
 * Garde : la clé de dimension est une tranche (une lecture de table). Hors de l'espace, vanilla inchangé.
 */
@Mixin(FluidState.class)
abstract class FluidStateMixin {
	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void spacecraft$frozenInSpace(ServerLevel level, BlockPos pos, BlockState blockState, CallbackInfo ci) {
		if (SpaceRules.fluidsFrozen(level)) {
			ci.cancel();
		}
	}

	@Inject(method = "randomTick", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noRandomTickInSpace(ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
		if (SpaceRules.fluidsFrozen(level)) {
			ci.cancel();
		}
	}
}
