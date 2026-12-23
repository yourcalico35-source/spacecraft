package com.spacecraft.mixin;

import com.spacecraft.content.item.ConstructionShortcuts;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * C16 — raccourcis de construction ({@link ConstructionShortcuts}) : un raccourci n'entre dans aucun conteneur de bloc vanilla.
 * {@code setItem(int, ItemStack)} (HEAD, argument remplacé par {@link ConstructionShortcuts#admit}) de
 * {@code BaseContainerBlockEntity} (coffres, tonneaux, distributeurs, alambics, boîtes de Shulker, fabricateur : ils appellent
 * la classe mère) et des deux classes qui la redéfinissent sans l'appeler (fours, entonnoirs). Un raccourci qui y serait écrit
 * (maj-clic, clic dans un menu, chemin inconnu) est supprimé à l'écriture, avant tout entonnoir ou convoyeur. Étagère et pot
 * décoré, hors de cette famille : {@code ShelfBlockEntityMixin}, {@code DecoratedPotBlockEntityMixin}. Garde : comparaison
 * d'objet.
 */
@Mixin({BaseContainerBlockEntity.class, AbstractFurnaceBlockEntity.class, HopperBlockEntity.class})
abstract class ContainerSetItemMixin {
	@ModifyVariable(method = "setItem(ILnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"), argsOnly = true)
	private ItemStack spacecraft$noShortcutInside(ItemStack stack) {
		return ConstructionShortcuts.admit(stack);
	}
}
