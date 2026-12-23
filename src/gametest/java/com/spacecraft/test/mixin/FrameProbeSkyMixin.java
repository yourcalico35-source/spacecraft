package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.client.render.space.SpaceSkyRenderer;
import com.spacecraft.test.client.FrameProbe;
import org.spongepowered.asm.mixin.Mixin;

/** Sonde du rythme des images ({@link FrameProbe}) : ciel de l'espace complet, Voie lactée comprise ({@link GalaxySky}). */
@Mixin(SpaceSkyRenderer.class)
abstract class FrameProbeSkyMixin {
	@WrapMethod(method = "render")
	private static void spacecrafttest$sky(Operation<Void> original) {
		long start = System.nanoTime();
		try {
			original.call();
		} finally {
			FrameProbe.segment(FrameProbe.SKY, System.nanoTime() - start);
		}
	}
}
