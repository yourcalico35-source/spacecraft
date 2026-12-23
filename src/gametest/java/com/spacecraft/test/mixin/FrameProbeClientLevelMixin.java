package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.spacecraft.test.client.FrameProbe;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;

/** Sonde du rythme des images ({@link FrameProbe}) : file des mises à jour de lumière du client (chunks reçus). */
@Mixin(ClientLevel.class)
abstract class FrameProbeClientLevelMixin {
	@WrapMethod(method = "update")
	private void spacecrafttest$light(Operation<Void> original) {
		long start = System.nanoTime();
		try {
			original.call();
		} finally {
			FrameProbe.segment(FrameProbe.LIGHT, System.nanoTime() - start);
		}
	}
}
