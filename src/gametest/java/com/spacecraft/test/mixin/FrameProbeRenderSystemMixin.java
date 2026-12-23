package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.spacecraft.test.client.FrameProbe;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Sonde du rythme des images ({@link FrameProbe}) : tâches GPU en attente. L'échange des tampons ({@code RenderSystem#flipFrame}
 * jusqu'en 26.1) est relevé par {@link FrameProbeMinecraftMixin} depuis 26.2.
 */
@Mixin(RenderSystem.class)
abstract class FrameProbeRenderSystemMixin {
	@WrapMethod(method = "executePendingTasks")
	private static void spacecrafttest$pending(Operation<Void> original) {
		long start = System.nanoTime();
		try {
			original.call();
		} finally {
			FrameProbe.segment(FrameProbe.PENDING, System.nanoTime() - start);
		}
	}
}
