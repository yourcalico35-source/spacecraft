package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.client.ship.ShipCameraFrame;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * M5 (frustum) — vanilla ne recalcule les sections visibles que si le lacet ou le tangage de la caméra changent de
 * plus de 2° ({@code LevelExtractor#extract} ; {@code LevelRenderer#cullTerrain} avant 26.2) : un roulis seul laisserait des
 * trous dans le terrain. Pendant le pilotage ou la marche à bord, on force ce recalcul dès que l'orientation a tourné d'un
 * demi-degré.
 *
 * <p>Non appliqué avec Sodium ({@link SpaceCraftClientMixinPlugin}) : il remplace ce calcul et suit déjà le roulis.
 */
@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
	@ModifyExpressionValue(method = "extract", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;consumeFrustumUpdate()Z"))
	private boolean spacecraft$frustumFollowsRoll(boolean original, @Local(argsOnly = true) Camera camera) {
		return ShipCameraFrame.consumeFrustumUpdate(camera.rotation()) || original;
	}
}
