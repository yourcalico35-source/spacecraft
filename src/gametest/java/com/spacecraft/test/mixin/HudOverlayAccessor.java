package com.spacecraft.test.mixin;

import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur des tests (sans changement de comportement) : message d'action en cours au-dessus de la barre ({@code ModHudClientGameTest}).
 * Porté par le {@code Hud} depuis 26.2 ({@code Gui} avant).
 */
@Mixin(Hud.class)
public interface HudOverlayAccessor {
	@Accessor("overlayMessageString")
	@Nullable Component spacecrafttest$overlayMessage();
}
