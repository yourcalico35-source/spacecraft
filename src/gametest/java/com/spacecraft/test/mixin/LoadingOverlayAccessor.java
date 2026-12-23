package com.spacecraft.test.mixin;

import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.server.packs.resources.ReloadInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur des tests (sans changement de comportement) : rechargement suivi par l'écran de chargement, pour mesurer la vraie cuisson
 * des ressources ({@code ReloadInstance#done}) sans les fondus de l'écran ({@code MultiCellBudget}).
 */
@Mixin(LoadingOverlay.class)
public interface LoadingOverlayAccessor {
	@Accessor("reload")
	ReloadInstance spacecrafttest$reload();
}
