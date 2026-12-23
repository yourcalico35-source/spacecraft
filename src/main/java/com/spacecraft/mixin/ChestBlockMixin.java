package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.access.ContainerOwnership;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Double coffre entre non-alliés (docs/OWNERSHIP.md) : {@code ChestBlock#getStateForPlacement} (RETURN, aussi par les coffres de
 * cuivre, qui appellent la classe mère) : un coffre posé contre celui d'un non-allié reste simple
 * ({@link ContainerOwnership#joinable}) ; sinon la règle de la moitié la plus stricte priverait le propriétaire de son propre
 * coffre (sabotage). Garde : protection active, coffre double proposé.
 */
@Mixin(ChestBlock.class)
abstract class ChestBlockMixin {
	@ModifyReturnValue(method = "getStateForPlacement", at = @At("RETURN"))
	private BlockState spacecraft$noJoinWithStrangers(BlockState state, @Local(argsOnly = true) BlockPlaceContext context) {
		return ContainerOwnership.joinable(state, context);
	}
}
