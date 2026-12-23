package com.spacecraft.mixin;

import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.ship.dock.ConnectorEject;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C15 — raccourcis de construction ({@link ConstructionShortcuts}), dernier filet : {@code ItemEntity#setItem} (HEAD,
 * argument remplacé) reçoit une pile vide à la place d'un raccourci, et l'entité vide se retire à son premier tick (vanilla).
 * Couvre tout chemin qui créerait une entité d'objet sans passer par {@code LivingEntity#drop} (C4d) : contenu répandu d'un
 * conteneur, objet d'un cadre cassé, entité chargée d'une sauvegarde. Constructeurs, copie et lecture passent tous par
 * {@code setItem}. Garde : comparaison d'objet.
 *
 * <p>Objets éjectés par un connecteur ({@link ConnectorEject}) : {@code ItemEntity#tick} (HEAD, serveur, une fois par seconde
 * de l'entité) retire l'objet {@value ConnectorEject#LIFETIME_TICKS} ticks après l'heure de jeu de son étiquette d'éjection
 * ({@link ConnectorEject#expired}) ; l'âge vanilla n'y joue pas (la fusion de deux entités le remet au plus petit). Garde : une
 * entité sans étiquette s'arrête au test d'ensemble vide.
 */
@Mixin(ItemEntity.class)
abstract class ItemEntityMixin {
	@ModifyVariable(method = "setItem", at = @At("HEAD"), argsOnly = true)
	private ItemStack spacecraft$noShortcutEntity(ItemStack stack) {
		return ConstructionShortcuts.isShortcut(stack) ? ItemStack.EMPTY : stack;
	}

	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void spacecraft$ejectedItemExpires(CallbackInfo ci) {
		ItemEntity self = (ItemEntity) (Object) this;
		if (self.tickCount % 20 != 0 || self.entityTags().isEmpty() || self.level().isClientSide()) {
			return;
		}
		if (ConnectorEject.expired(self, self.level().getGameTime())) {
			self.discard();
			ci.cancel();
		}
	}
}
