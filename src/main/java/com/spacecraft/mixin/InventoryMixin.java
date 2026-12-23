package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.spacecraft.content.item.ConstructionShortcuts;
import net.minecraft.world.entity.player.Inventory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * C17 — raccourcis de construction ({@link ConstructionShortcuts}) : {@code Inventory#getSuitableHotbarSlot}
 * ({@code @ModifyReturnValue}), seul choix de l'emplacement de la copie de bloc (clic molette : {@code pickSlot} en survie,
 * {@code addAndPickItem} en créatif). Vanilla chasse l'objet de cet emplacement vers l'inventaire, ce qui supprimerait un
 * raccourci : tant qu'un emplacement de la barre n'en est pas un, il est choisi à la place
 * ({@link ConstructionShortcuts#suitableHotbarSlot}). Garde : l'emplacement choisi par vanilla porte un raccourci.
 */
@Mixin(Inventory.class)
abstract class InventoryMixin {
	@ModifyReturnValue(method = "getSuitableHotbarSlot", at = @At("RETURN"))
	private int spacecraft$spareShortcuts(int original) {
		return ConstructionShortcuts.suitableHotbarSlot((Inventory) (Object) this, original);
	}
}
