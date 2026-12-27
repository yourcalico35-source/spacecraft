package com.spacecraft.client.mixin;

import com.spacecraft.client.logic.screen.ClientScreens;
import net.minecraft.client.gui.font.FontManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Écrans des programmes (SCREENS_DESIGN §4) : leurs pages gardent des glyphes déjà placés, qui pointent vers les textures de la police.
 * Celles-ci sont refaites au rechargement des ressources (F3+T, langue) et au changement d'une option de police : les pages le sont aussi.
 */
@Mixin(FontManager.class)
abstract class FontManagerMixin {
	@Inject(method = {"apply", "updateOptions"}, at = @At("RETURN"))
	private void spacecraft$forgetScreenLayouts(CallbackInfo info) {
		ClientScreens.forgetLayouts();
	}
}
