package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.item.ConstructionShortcuts;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Pot décoré possédé (docs/OWNERSHIP.md) : {@code DecoratedPotBlockEntity#getUpdateTag} (RETURN) n'envoie plus l'objet contenu
 * ({@code item}) aux clients quand la protection est active ; le rendu n'en a pas besoin (motifs et balancement seulement).
 * Même méthode pour le paquet de la block entity et pour les données de chunk. Garde : pot possédé, protection active.
 *
 * <p>C16 (pot) — raccourcis de construction : {@code setTheItem} (HEAD, argument remplacé par
 * {@link ConstructionShortcuts#admit}), seule écriture de l'objet du pot (clic droit, conteneur) : un raccourci n'y entre pas.
 * Garde : comparaison d'objet.
 */
@Mixin(DecoratedPotBlockEntity.class)
abstract class DecoratedPotBlockEntityMixin {
	@ModifyReturnValue(method = "getUpdateTag", at = @At("RETURN"))
	private CompoundTag spacecraft$hideOwnedItem(CompoundTag tag) {
		if (ContainerOwnership.hidesContents((DecoratedPotBlockEntity) (Object) this)) {
			tag.remove("item");
		}
		return tag;
	}

	@ModifyVariable(method = "setTheItem", at = @At("HEAD"), argsOnly = true)
	private ItemStack spacecraft$noShortcutInPot(ItemStack stack) {
		return ConstructionShortcuts.admit(stack);
	}
}
