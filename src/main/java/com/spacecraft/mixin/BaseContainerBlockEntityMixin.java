package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.access.ContainerOwnership;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Écran d'un conteneur vanilla possédé (docs/OWNERSHIP.md) : {@code BaseContainerBlockEntity#stillValid} (RETURN, appelé à chaque
 * tick par le menu ouvert) : le menu se ferme si le joueur perd l'accès (quitter l'équipe du propriétaire). Garde : réponse
 * vanilla positive, protection active (le reste est fait dans {@link ContainerOwnership#mayKeepOpen}).
 */
@Mixin(BaseContainerBlockEntity.class)
abstract class BaseContainerBlockEntityMixin {
	@ModifyReturnValue(method = "stillValid", at = @At("RETURN"))
	private boolean spacecraft$ownerStillAllows(boolean valid, @Local(argsOnly = true) Player player) {
		return valid && ContainerOwnership.mayKeepOpen((BaseContainerBlockEntity) (Object) this, player);
	}
}
