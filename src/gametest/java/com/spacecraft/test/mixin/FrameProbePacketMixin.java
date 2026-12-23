package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.spacecraft.test.client.FrameProbe;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Sonde du rythme des images ({@link FrameProbe}) : paquets de chunks (réception, oubli) sur le thread de rendu (le premier
 * passage, sur le fil réseau, ne fait que reposter le paquet : il n'est pas compté).
 */
@Mixin(ClientPacketListener.class)
abstract class FrameProbePacketMixin {
	@WrapMethod(method = "handleLevelChunkWithLight")
	private void spacecrafttest$chunk(ClientboundLevelChunkWithLightPacket packet, Operation<Void> original) {
		if (!FrameProbe.onRenderThread()) {
			original.call(packet);
			return;
		}
		long start = System.nanoTime();
		try {
			original.call(packet);
		} finally {
			FrameProbe.chunkPacket(System.nanoTime() - start);
		}
	}

	@WrapMethod(method = "handleForgetLevelChunk")
	private void spacecrafttest$forget(ClientboundForgetLevelChunkPacket packet, Operation<Void> original) {
		if (!FrameProbe.onRenderThread()) {
			original.call(packet);
			return;
		}
		long start = System.nanoTime();
		try {
			original.call(packet);
		} finally {
			FrameProbe.chunkPacket(System.nanoTime() - start);
		}
	}
}
