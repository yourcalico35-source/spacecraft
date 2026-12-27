package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.client.linked.LinkedContainersPanel;
import com.spacecraft.client.preview.PreviewPanel;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * M25 : les panneaux posés à côté d'une fenêtre de conteneur (conteneurs reliés à gauche, aperçu de plan à droite) et l'espace qui les en
 * sépare ne sont pas « dehors ». Vanilla y jetterait la pile tenue au curseur : au clic dans cet espace, ou au relâchement sur le panneau
 * d'un appui fait dans la fenêtre. {@code mouseClicked} et {@code mouseReleased}, à l'appel de {@code hasClickedOutside} plutôt que dans la
 * méthode, qu'un écran peut redéfinir. Les clics commencés sur un panneau, eux, sont avalés par ses événements Fabric
 * ({@code ScreenMouseEvents}), qui ne peuvent pas changer la réponse d'un relâchement sans le perdre. Garde : clic hors de la fenêtre.
 */
@Mixin(AbstractContainerScreen.class)
abstract class AbstractContainerScreenMixin {
	@ModifyExpressionValue(method = {"mouseClicked", "mouseReleased"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;hasClickedOutside(DDII)Z"))
	private boolean spacecraft$sidePanelsAreNotOutside(boolean outside, @Local(argsOnly = true) MouseButtonEvent event) {
		AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
		return outside && !LinkedContainersPanel.shields(screen, event.x(), event.y()) && !PreviewPanel.shields(screen, event.x(), event.y());
	}
}
