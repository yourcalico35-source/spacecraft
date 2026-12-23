package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.remote.RemoteView;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vue déportée (REMOTE_CONTROL_DESIGN, D5 et lot 3, étape 3 ; {@link RemoteView}) dans le suivi des entités de vanilla
 * ({@code ChunkMap.TrackedEntity#updatePlayer} : l'entité est-elle vue par ce joueur ?) :
 * <ul>
 *   <li>position du joueur ({@code ServerPlayer#position}, seul appel de la méthode) : l'œil de sa vue, d'où se mesure la portée de
 *       suivi de l'entité ; sauf pour sa monture et ce qui y est monté, mesurées depuis le corps ({@link RemoteView#trackingOrigin}) ;</li>
 *   <li>chunk suivi ({@code ChunkMap#isChunkTracked} sur le chunk de l'entité) : vrai aussi pour la monture du corps
 *       ({@link RemoteView#followsBody}), dont le chunk n'est plus dans la vue : le client garde le corps assis sur son véhicule.</li>
 * </ul>
 * Garde : {@link RemoteView#ACTIVE} (aucune vue ouverte : une lecture de champ statique ; la valeur de vanilla passe telle quelle).
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
abstract class ChunkMapTrackedEntityRemoteViewMixin {
	@Shadow
	@Final
	private Entity entity;

	@ModifyExpressionValue(method = "updatePlayer", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerPlayer;position()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 spacecraft$measureFromView(Vec3 original, @Local(argsOnly = true) ServerPlayer player) {
		return RemoteView.ACTIVE ? RemoteView.trackingOrigin(player, entity, original) : original;
	}

	@ModifyExpressionValue(method = "updatePlayer", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ChunkMap;isChunkTracked(Lnet/minecraft/server/level/ServerPlayer;II)Z"))
	private boolean spacecraft$keepBodyVehicle(boolean original, @Local(argsOnly = true) ServerPlayer player) {
		return original || RemoteView.ACTIVE && RemoteView.followsBody(player, entity);
	}
}
