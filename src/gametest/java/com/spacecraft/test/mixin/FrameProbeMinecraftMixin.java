package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.spacecraft.test.client.FrameProbe;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sonde du rythme des images ({@link FrameProbe}) : une image ({@code runTick}), le tick client et l'échange des tampons.
 *
 * <p>Échange des tampons : 26.2 a retiré {@code RenderSystem#flipFrame} ; son contenu est écrit dans {@code Minecraft#renderFrame},
 * de l'envoi des commandes ({@code CommandEncoder#submit}, qui attend aussi l'avant-dernière image) jusqu'à
 * {@code LevelRenderer#endFrame} compris (présentation, fin d'image Tracy, remise des uniformes dynamiques). Le segment couvre
 * cette même suite.
 */
@Mixin(Minecraft.class)
abstract class FrameProbeMinecraftMixin {
	@Unique
	private long spacecrafttest$flipStart;

	@WrapMethod(method = "runTick")
	private void spacecrafttest$frame(boolean advanceGameTime, Operation<Void> original) {
		FrameProbe.frameBegin();
		try {
			original.call(advanceGameTime);
		} finally {
			FrameProbe.frameEnd();
		}
	}

	@WrapMethod(method = "tick")
	private void spacecrafttest$tick(Operation<Void> original) {
		long start = System.nanoTime();
		try {
			original.call();
		} finally {
			FrameProbe.segment(FrameProbe.TICK, System.nanoTime() - start);
		}
	}

	@Inject(method = "renderFrame", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/CommandEncoder;submit()V"))
	private void spacecrafttest$flipBegin(boolean advanceGameTime, CallbackInfo ci) {
		spacecrafttest$flipStart = System.nanoTime();
	}

	@Inject(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;endFrame()V",
		shift = At.Shift.AFTER))
	private void spacecrafttest$flipEnd(boolean advanceGameTime, CallbackInfo ci) {
		FrameProbe.segment(FrameProbe.FLIP, System.nanoTime() - spacecrafttest$flipStart);
	}
}
