package com.spacecraft.mixin;

import com.spacecraft.access.ContainerOwnership;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Entonnoirs et conteneurs possédés (docs/OWNERSHIP.md) :
 * <ul>
 *   <li>{@code suckInItems} (HEAD, entonnoir et wagonnet-entonnoir) : rien n'est aspiré d'un conteneur possédé par un
 *       non-allié du propriétaire de l'entonnoir ({@link ContainerOwnership#mayHopperTake}) ;</li>
 *   <li>{@code ejectItems} (HEAD) : un entonnoir possédé ne verse rien dans le conteneur d'un non-allié devant sa sortie
 *       ({@link ContainerOwnership#mayHopperGive}).</li>
 * </ul>
 * Les deux crochets annulent l'appel entier, en tête : rendre un conteneur nul ne suffirait pas, l'API de transfert de Fabric
 * ({@code fabric-transfer-api-v1}, son propre {@code HopperBlockEntityMixin}) passe alors par {@code ItemStorage.SIDED}, qui
 * retrouve le même conteneur. Garde : protection active (multijoueur) ; en solo, rien ne change.
 */
@Mixin(HopperBlockEntity.class)
abstract class HopperBlockEntityMixin {
	@Inject(method = "suckInItems", at = @At("HEAD"), cancellable = true)
	private static void spacecraft$ownedSource(Level level, Hopper hopper, CallbackInfoReturnable<Boolean> cir) {
		if (!ContainerOwnership.mayHopperTake(level, hopper)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "ejectItems", at = @At("HEAD"), cancellable = true)
	private static void spacecraft$ownedTarget(Level level, BlockPos pos, HopperBlockEntity self, CallbackInfoReturnable<Boolean> cir) {
		if (!ContainerOwnership.mayHopperGive(level, self)) {
			cir.setReturnValue(false);
		}
	}
}
