package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacecraft.client.ModUiScale;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.toasts.ToastManager;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M23 (échelle des interfaces du mod, {@link ModUiScale}).
 * <ul>
 *   <li>M23a {@code setScreen}, juste après l'écriture du champ {@code screen} : l'échelle de la fenêtre devient celle du nouvel écran,
 *       avant son {@code init}, qui reçoit la largeur et la hauteur. Seul endroit qui change l'écran : ouverture, fermeture, retour
 *       au parent et passage à un écran de Minecraft y passent tous. {@code ScreenEvents.BEFORE_INIT} de Fabric arrive trop tard, la
 *       taille est déjà passée à {@code init}.</li>
 *   <li>M23b {@code extractRenderState} : HUD, indicateur de sauvegarde, notifications et F3 dessinés à l'échelle de Minecraft même
 *       quand un écran du mod en a une autre. Le graphique du profileur (F3 + 1) est une image dans l'image, qui ignore la
 *       transformation : tant qu'il est affiché, F3 reste à l'échelle de l'écran. Garde : un écran du mod est ouvert.</li>
 * </ul>
 * Le redimensionnement est couvert par M23c ({@link MinecraftMixin}), les sous-titres par M23d ({@link HudMixin}).
 */
@Mixin(Gui.class)
abstract class GuiMixin {
	@Shadow
	@Final
	private Minecraft minecraft;
	@Shadow
	private @Nullable Screen screen;

	@Inject(method = "setScreen", at = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/Gui;screen:Lnet/minecraft/client/gui/screens/Screen;",
		opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
	private void spacecraft$scaleOfScreen(@Nullable Screen next, CallbackInfo ci) {
		ModUiScale.onScreenSet(minecraft, screen);
	}

	@WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/Hud;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
	private void spacecraft$hudScale(Hud hud, GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, Operation<Void> original) {
		ModUiScale.atMinecraftScale(graphics, () -> original.call(hud, graphics, deltaTracker));
	}

	@WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/Hud;extractSavingIndicator(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
	private void spacecraft$savingIndicatorScale(Hud hud, GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, Operation<Void> original) {
		ModUiScale.atMinecraftScale(graphics, () -> original.call(hud, graphics, deltaTracker));
	}

	@WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/components/toasts/ToastManager;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"))
	private void spacecraft$toastScale(ToastManager toasts, GuiGraphicsExtractor graphics, Operation<Void> original) {
		ModUiScale.atMinecraftScale(graphics, () -> original.call(toasts, graphics));
	}

	@WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/Hud;extractDebugOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"))
	private void spacecraft$debugOverlayScale(Hud hud, GuiGraphicsExtractor graphics, Operation<Void> original) {
		if (minecraft.getDebugOverlay().showProfilerChart()) {
			original.call(hud, graphics);
		} else {
			ModUiScale.atMinecraftScale(graphics, () -> original.call(hud, graphics));
		}
	}
}
