package com.spacecraft.test.mixin;

import com.spacecraft.test.client.Shots;
import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures comparables d'un passage à l'autre ({@link Shots#steadyBlockLight}, comparaison avant/après de
 * docs/MULTICELL_L2_DESIGN.md §9) : le scintillement de la lumière de bloc, tiré à chaque tick d'un {@code RandomSource} sans
 * graine, est remis à zéro ; sinon les pixels éclairés par la lumière de bloc varient d'un ou deux niveaux d'un passage à l'autre.
 * Rien ne change dans le mod lui-même.
 */
@Mixin(LightmapRenderStateExtractor.class)
abstract class SteadyBlockLightMixin {
	@Shadow
	private float blockLightFlicker;

	@Inject(method = "tick", at = @At("TAIL"))
	private void spacecrafttest$steady(CallbackInfo ci) {
		if (Shots.steadyBlockLight) {
			this.blockLightFlicker = 0.0F;
		}
	}
}
