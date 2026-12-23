package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.spacecraft.client.camera.OrbitCamera;
import net.minecraft.client.renderer.LevelEventHandler;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * M17b (caméra orbitale, revue du 2026-10-29) : les sons globaux vanilla (apparition du Wither, ouverture du portail de l'End,
 * mort du dragon : {@code LevelEventHandler#globalLevelEvent}, l. 63-75) sont joués à 2 blocs de la caméra, dans la direction de
 * l'événement, pour être entendus de partout. Avec l'écoute au pivot (M17), la caméra peut être à 80 blocs de l'auditeur : ils
 * seraient lointains. Ils sont donc placés par rapport à la position d'écoute (même direction, même distance de 2 blocs). Les
 * deux lectures de {@code Camera#position()} de la méthode sont remplacées. Garde : écoute au pivot active.
 */
@Mixin(LevelEventHandler.class)
abstract class LevelEventHandlerMixin {
	@ModifyExpressionValue(method = "globalLevelEvent", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/Camera;position()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 spacecraft$globalSoundNearListener(Vec3 original) {
		return OrbitCamera.listensAtTarget() ? OrbitCamera.listenerPosition() : original;
	}
}
