package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.client.hud.SuitHudElement;
import com.spacecraft.test.client.UiScaleProbe;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.SubtitleOverlay;
import net.minecraft.client.gui.components.toasts.ToastManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Mesure des tests, sans changement de comportement : échelle de dessin de chaque élément ({@link UiScaleProbe}). */
@Mixin({Hud.class, ToastManager.class, SubtitleOverlay.class, DebugScreenOverlay.class, SuitHudElement.class})
abstract class UiScaleProbeMixin {
	@Inject(method = "extractRenderState", at = @At("HEAD"))
	private void spacecrafttest$scale(CallbackInfo ci, @Local(argsOnly = true) GuiGraphicsExtractor graphics) {
		UiScaleProbe.record(((Object) this).getClass(), graphics);
	}
}
