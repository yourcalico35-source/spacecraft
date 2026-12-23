package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.spacecraft.test.client.FrameProbe;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;

/** Sonde du rythme des images ({@link FrameProbe}) : extraction et rendu de l'image. */
@Mixin(GameRenderer.class)
abstract class FrameProbeRenderMixin {
	@WrapMethod(method = "extract")
	private void spacecrafttest$extract(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		long start = System.nanoTime();
		try {
			original.call(deltaTracker, advanceGameTime);
		} finally {
			FrameProbe.segment(FrameProbe.EXTRACT, System.nanoTime() - start);
		}
	}

	@WrapMethod(method = "render")
	private void spacecrafttest$render(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		long start = System.nanoTime();
		try {
			original.call(deltaTracker, advanceGameTime);
		} finally {
			FrameProbe.segment(FrameProbe.RENDER, System.nanoTime() - start);
		}
	}
}
