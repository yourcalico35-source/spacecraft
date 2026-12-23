package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.access.ContainerOwnership;
import net.minecraft.world.entity.ai.behavior.TransportItemsBetweenContainers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Golems de cuivre et conteneurs possédés (docs/OWNERSHIP.md) : {@code isContainerLocked} (RETURN) répond aussi « verrouillé »
 * pour un conteneur qui a un propriétaire, protection active ({@link ContainerOwnership#lockedForMobs}) : une créature sans
 * propriétaire n'y prend ni n'y dépose rien.
 */
@Mixin(TransportItemsBetweenContainers.class)
abstract class TransportItemsBetweenContainersMixin {
	@ModifyReturnValue(method = "isContainerLocked", at = @At("RETURN"))
	private boolean spacecraft$ownedIsLocked(boolean locked,
		@Local(argsOnly = true) TransportItemsBetweenContainers.TransportItemTarget target) {
		return locked || ContainerOwnership.lockedForMobs(target.blockEntity());
	}
}
