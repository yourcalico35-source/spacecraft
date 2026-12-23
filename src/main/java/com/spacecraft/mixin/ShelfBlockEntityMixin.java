package com.spacecraft.mixin;

import com.spacecraft.content.item.ConstructionShortcuts;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.ShelfBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * C16 (étagère) — raccourcis de construction ({@link ConstructionShortcuts}) : {@code ShelfBlockEntity#swapItemNoUpdate} (HEAD,
 * argument remplacé par {@link ConstructionShortcuts#admit}), point commun de l'échange simple (objet tenu) et de l'échange de
 * rangée d'une étagère alimentée (jusqu'à 9 emplacements de la barre avec 1 à 3 étagères reliées). Le raccourci est supprimé, l'objet
 * de l'étagère prend sa place dans la barre : aucun raccourci ne reste dans une étagère, voisine comprise. Garde : comparaison
 * d'objet.
 */
@Mixin(ShelfBlockEntity.class)
abstract class ShelfBlockEntityMixin {
	@ModifyVariable(method = "swapItemNoUpdate", at = @At("HEAD"), argsOnly = true)
	private ItemStack spacecraft$noShortcutOnShelf(ItemStack stack) {
		return ConstructionShortcuts.admit(stack);
	}
}
