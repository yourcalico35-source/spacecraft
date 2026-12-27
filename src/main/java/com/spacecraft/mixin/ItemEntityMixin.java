package com.spacecraft.mixin;

import com.spacecraft.content.item.ConstructionShortcuts;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * C15 — raccourcis de construction ({@link ConstructionShortcuts}), dernier filet : {@code ItemEntity#setItem} (HEAD,
 * argument remplacé) reçoit une pile vide à la place d'un raccourci, et l'entité vide se retire à son premier tick (vanilla).
 * Couvre tout chemin qui créerait une entité d'objet sans passer par {@code LivingEntity#drop} (C4d) : contenu répandu d'un
 * conteneur, objet d'un cadre cassé, entité chargée d'une sauvegarde. Constructeurs, copie et lecture passent tous par
 * {@code setItem}. Garde : comparaison d'objet.
 */
@Mixin(ItemEntity.class)
abstract class ItemEntityMixin {
	@ModifyVariable(method = "setItem", at = @At("HEAD"), argsOnly = true)
	private ItemStack spacecraft$noShortcutEntity(ItemStack stack) {
		return ConstructionShortcuts.isShortcut(stack) ? ItemStack.EMPTY : stack;
	}
}
