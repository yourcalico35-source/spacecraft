package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.ship.attach.ShipAttachable;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * K1 — vie à bord (P3), joueur local attaché à un vaisseau.
 * <ul>
 *   <li>K1a {@code aiStep} (HEAD) : une impulsion reçue depuis le dernier tick (recul, explosion, charge de vent :
 *       écart entre {@code deltaMovement} et la dernière valeur écrite) entre dans la vitesse locale.</li>
 *   <li>K1b {@code sendPosition} (HEAD, annulable) : attaché, le client envoie sa position locale
 *       ({@code ShipLocalMovePayload}), le sprint et la rotation monde dérivée (paquet {@code Rot}) au lieu de sa
 *       position monde ; au tick d'un détachement, le payload de détachement part avant la position vanilla.</li>
 *   <li>K1c {@code moveTowardsClosestSpace} (HEAD, annulable) : pas de poussée hors des blocs du monde que la position
 *       monde du joueur attaché traverse.</li>
 *   <li>K1d {@code aiStep} ({@code onGround} de la fin) : frôler une coque penchée ne coupe pas le vol créatif.</li>
 * </ul>
 * Aucun événement Fabric ne couvre ces points. Garde : attache non nulle (ou détachement du tick pour K1b), sauf K1d.
 */
@Mixin(LocalPlayer.class)
abstract class LocalPlayerMixin {
	@Shadow
	private float yRotLast;
	@Shadow
	private float xRotLast;

	@Shadow
	private void sendIsSprintingIfNeeded() {
		throw new AssertionError();
	}

	@Inject(method = "aiStep", at = @At("HEAD"))
	private void spacecraft$absorbImpulses(CallbackInfo ci) {
		LocalPlayer self = (LocalPlayer) (Object) this;
		if (ShipAttachable.isAttached(self)) {
			ClientAttachment.absorbImpulses(self);
		}
	}

	@ModifyExpressionValue(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;onGround()Z", ordinal = 1))
	private boolean spacecraft$hullSideIsNoGround(boolean onGround) {
		return onGround && !ClientAttachment.brushesHull((LocalPlayer) (Object) this);
	}

	@Inject(method = "sendPosition", at = @At("HEAD"), cancellable = true)
	private void spacecraft$sendLocalPosition(CallbackInfo ci) {
		LocalPlayer self = (LocalPlayer) (Object) this;
		if (ClientAttachment.sendPosition(self) != ClientAttachment.Send.ATTACHED) {
			return;
		}
		sendIsSprintingIfNeeded();
		float yRot = self.getYRot();
		float xRot = self.getXRot();
		if (yRot != yRotLast || xRot != xRotLast) {
			self.connection.send(new ServerboundMovePlayerPacket.Rot(yRot, xRot, self.onGround(), self.horizontalCollision));
			yRotLast = yRot;
			xRotLast = xRot;
		}
		ci.cancel();
	}

	@Inject(method = "moveTowardsClosestSpace", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noWorldPushAboard(double x, double z, CallbackInfo ci) {
		if (ShipAttachable.isAttached((LocalPlayer) (Object) this)) {
			ci.cancel();
		}
	}
}
