package com.spacecraft.test.mixin;

import com.spacecraft.test.client.FrameProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sonde du rythme des images ({@link FrameProbe}) : attente du harnais des tests client (barrière de phases du serveur
 * intégré et du fil du test), retirée du temps net des images.
 */
@Mixin(targets = "net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl")
abstract class FrameProbeHarnessMixin {
	@Inject(method = "enterPhase", at = @At("HEAD"))
	private static void spacecrafttest$enter(int phase, CallbackInfo ci) {
		FrameProbe.harnessEnter(phase);
	}

	@Inject(method = "enterPhase", at = @At("RETURN"))
	private static void spacecrafttest$exit(int phase, CallbackInfo ci) {
		FrameProbe.harnessExit(phase);
	}
}
