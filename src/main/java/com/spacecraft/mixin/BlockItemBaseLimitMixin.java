package com.spacecraft.mixin;

import com.spacecraft.ship.interact.ShipPlaceContext;
import com.spacecraft.ship.limit.ShipLimits;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Limite de vaisseaux et de bases ({@link ShipLimits#baseRefusal}) pour l'objet de bloc vanilla (créatif, ou faux joueur d'un
 * autre mod), nouvelle base ou deuxième bloc d'une base d'un seul bloc : {@code BlockItem#canPlace}, appelé par {@code
 * getPlacementState} avant {@code placeBlock}. Refusé, {@code place} rend {@code FAIL} sans rien poser ni consommer. Côté serveur
 * seulement ; le joueur reçoit le message et son inventaire est renvoyé (le client a prédit la pose et retiré l'objet de sa
 * main), une fois par tick au plus. Les poses à bord ne passent pas par là ({@code ShipInteractionService}).
 */
@Mixin(BlockItem.class)
abstract class BlockItemBaseLimitMixin {
	@Inject(method = "canPlace", at = @At("RETURN"), cancellable = true)
	private void spacecraft$refuseNewBase(BlockPlaceContext context, BlockState state, CallbackInfoReturnable<Boolean> cir) {
		if (!cir.getReturnValueZ() || !(context.getLevel() instanceof ServerLevel level) || context instanceof ShipPlaceContext) {
			return;
		}
		Component refusal = ShipLimits.baseRefusal(level, context.getClickedPos(), state, context.getPlayer());
		if (refusal == null) {
			return;
		}
		cir.setReturnValue(false);
		if (context.getPlayer() instanceof ServerPlayer player) {
			// Une fois par tick au plus : un autre mod peut essayer la pose plusieurs fois (revue 3, m7).
			ShipLimits.notifyBaseRefusal(player, refusal);
		}
	}
}
