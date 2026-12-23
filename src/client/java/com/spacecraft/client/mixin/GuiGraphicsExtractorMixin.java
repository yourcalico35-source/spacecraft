package com.spacecraft.client.mixin;

import com.spacecraft.client.construction.ShortcutMarker;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M18 (raccourcis de construction) : {@code GuiGraphicsExtractor#itemDecorations(Font, ItemStack, int, int, String)} (TAIL),
 * seul passage commun des décorations d'emplacement (barre d'action, écrans de conteneur, créatif, palette) : un raccourci y
 * reçoit son petit repère ambre ({@link ShortcutMarker}), par-dessus l'icône comme la barre d'usure. Fabric n'a pas d'événement
 * de décoration d'objet. Garde : comparaison d'objet.
 */
@Mixin(GuiGraphicsExtractor.class)
abstract class GuiGraphicsExtractorMixin {
	@Inject(method = "itemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", at = @At("TAIL"))
	private void spacecraft$shortcutMarker(Font font, ItemStack stack, int x, int y, @Nullable String countText, CallbackInfo ci) {
		ShortcutMarker.draw((GuiGraphicsExtractor) (Object) this, stack, x, y);
	}
}
