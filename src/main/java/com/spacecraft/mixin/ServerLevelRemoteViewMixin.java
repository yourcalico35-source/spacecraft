package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.remote.RemoteView;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vue déportée, lot 3B (REMOTE_CONTROL_DESIGN ; {@link RemoteView}) :
 * <ul>
 *   <li>particules envoyées à un joueur ({@code sendParticles(ServerPlayer, boolean, double, double, double, Packet)}, passage de
 *       toutes les autres surcharges) : la case du joueur ({@code blockPosition}, seul appel) devient celle de l'œil de sa vue ;</li>
 *   <li>paquet d'une explosion ({@code explode}, distance au carré du joueur au centre, seul appel) : la plus courte de l'œil et du
 *       corps, le corps touché recevant toujours son recul ;</li>
 *   <li>fissures d'un bloc en cours de casse ({@code destroyBlockProgress}) : vues de l'œil comme du corps (revue du lot 3, I-B).</li>
 * </ul>
 * Garde : {@link RemoteView#ACTIVE} (aucune vue ouverte : une lecture de champ statique ; l'explosion, rare, passe par l'appel
 * d'origine).
 */
@Mixin(ServerLevel.class)
abstract class ServerLevelRemoteViewMixin {
	@ModifyExpressionValue(method = "sendParticles(Lnet/minecraft/server/level/ServerPlayer;ZDDDLnet/minecraft/network/protocol/Packet;)Z",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;blockPosition()Lnet/minecraft/core/BlockPos;"))
	private BlockPos spacecraft$seeParticlesFromView(BlockPos original, @Local(argsOnly = true) ServerPlayer player) {
		return RemoteView.ACTIVE ? RemoteView.particleOrigin(player, original) : original;
	}

	/**
	 * Fissures d'un bloc en cours de casse ({@code destroyBlockProgress}, 32 blocs autour du joueur ; foreuses et dégâts des vaisseaux :
	 * {@code VanillaBlockDamage}, {@code DrillEffects}) : vues aussi de l'œil de la vue (revue du lot 3, I-B). La borne au carré
	 * (constante 1024) devient infinie quand l'œil est à portée : le corps garde la sienne.
	 */
	@ModifyExpressionValue(method = "destroyBlockProgress", at = @At(value = "CONSTANT", args = "doubleValue=1024.0"))
	private double spacecraft$cracksSeenFromView(double original, @Local(argsOnly = true) BlockPos blockPos, @Local ServerPlayer player) {
		return RemoteView.ACTIVE && RemoteView.viewWithin(player, blockPos.getX(), blockPos.getY(), blockPos.getZ(), original)
			? Double.POSITIVE_INFINITY : original;
	}

	@WrapOperation(method = "explode", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerPlayer;distanceToSqr(Lnet/minecraft/world/phys/Vec3;)D"))
	private double spacecraft$explosionFromView(ServerPlayer player, Vec3 center, Operation<Double> original) {
		double body = original.call(player, center);
		return RemoteView.ACTIVE ? RemoteView.explosionDistanceSqr(player, center, body) : body;
	}
}
