package com.spacecraft.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.access.ContainerOwnership;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Poseur des conteneurs vanilla (docs/OWNERSHIP.md) : {@code BlockItem#place}, juste après {@code Block#setPlacedBy} (bloc posé,
 * données et composants de l'objet déjà appliqués). Fabric n'a pas d'événement de pose ; {@code setPlacedBy} est redéfini sans
 * appel à la classe mère par bien des blocs. Garde : conteneur protégeable ({@link ContainerOwnership#onPlaced}).
 */
@Mixin(BlockItem.class)
abstract class BlockItemMixin {
	@Inject(method = "place", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
		target = "Lnet/minecraft/world/level/block/Block;setPlacedBy(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)V"))
	private void spacecraft$rememberPlacer(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir, @Local BlockPos pos, @Local Level level,
		@Local Player player) {
		ContainerOwnership.onPlaced(level, pos, player);
	}
}
