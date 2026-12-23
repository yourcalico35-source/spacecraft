package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.spacecraft.client.camera.OrbitCamera;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * M17 (caméra orbitale, {@code CAMERA_DESIGN.md} lot 6) : à la troisième personne du mod, l'auditeur des sons est placé au pivot
 * de la caméra (l'œil à pied, le centre du vaisseau au poste) au lieu de la caméra, jusqu'à 80 blocs derrière un grand vaisseau :
 * sinon ses propulseurs deviendraient inaudibles. L'orientation de l'écoute reste celle de la caméra (gauche et droite à
 * l'écran). Garde : caméra orbitale active et réglage {@code camera.listenerAtTarget}.
 */
@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
	@ModifyExpressionValue(method = "updateSource", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/Camera;position()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 spacecraft$listenAtOrbitTarget(Vec3 original) {
		return OrbitCamera.listensAtTarget() ? OrbitCamera.listenerPosition() : original;
	}
}
