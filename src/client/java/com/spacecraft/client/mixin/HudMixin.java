package com.spacecraft.client.mixin;

import com.spacecraft.client.ModUiScale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M23d (échelle des interfaces du mod, {@link ModUiScale}) : {@code Hud#extractSubtitleOverlay}. Devant un écran de jeu, vanilla remet
 * les sous-titres à plus tard ({@code deferredSubtitles}) et les dessine depuis l'écran, donc hors du HUD enveloppé par {@link GuiMixin} ;
 * Fabric dessine avec eux tous les éléments de HUD ajoutés en dernier ({@code HudElementRegistry#addLast} : la combinaison et ses alertes).
 * Le dessin remis à plus tard garde ici l'échelle de Minecraft. Envelopper {@code SubtitleOverlay#extractRenderState} ne suffirait pas :
 * Fabric enveloppe la même méthode, et l'ordre des deux enveloppes n'est pas garanti. Garde : un écran du mod est ouvert.
 */
@Mixin(Hud.class)
abstract class HudMixin {
	@Shadow
	private @Nullable Runnable deferredSubtitles;

	@Inject(method = "extractSubtitleOverlay", at = @At("TAIL"))
	private void spacecraft$deferredAtMinecraftScale(GuiGraphicsExtractor graphics, boolean deferRendering, CallbackInfo ci) {
		Runnable deferred = deferredSubtitles;
		if (deferred != null) {
			deferredSubtitles = () -> ModUiScale.atMinecraftScale(graphics, deferred);
		}
	}
}
