package com.spacecraft.test.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.test.client.GalaxyUploads;
import java.nio.ByteBuffer;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Relevé de ce que la Voie lactée envoie au GPU ({@link GalaxyUploads}) : chaque image et le tampon des sommets, à l'octet près. */
@Mixin(GalaxySky.class)
abstract class GalaxyUploadMixin {
	@WrapOperation(method = {"installStars", "uploadStep"}, at = @At(value = "INVOKE", target =
		"Lcom/mojang/blaze3d/systems/CommandEncoder;writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIII)V"))
	private static void spacecrafttest$image(CommandEncoder encoder, GpuTexture texture, NativeImage image, int level, int layer, int x, int y,
		Operation<Void> original) {
		GalaxyUploads.add("niveau " + level + " en (" + x + ", " + y + "), " + image.getWidth() + " × " + image.getHeight(), image.getPixelBytes());
		original.call(encoder, texture, image, level, layer, x, y);
	}

	@WrapOperation(method = "installStars", at = @At(value = "INVOKE", target =
		"Lcom/mojang/blaze3d/systems/GpuDevice;createBuffer(Ljava/util/function/Supplier;ILjava/nio/ByteBuffer;)Lcom/mojang/blaze3d/buffers/GpuBuffer;"))
	private static GpuBuffer spacecrafttest$vertices(GpuDevice device, Supplier<String> label, int usage, ByteBuffer data, Operation<GpuBuffer> original) {
		GalaxyUploads.add("sommets", data);
		return original.call(device, label, usage, data);
	}
}
