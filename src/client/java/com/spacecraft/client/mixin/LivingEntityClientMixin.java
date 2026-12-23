package com.spacecraft.client.mixin;

import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.WalkAnimationState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * K2 — vie à bord (P3), entités vivantes côté client.
 * <ul>
 *   <li>K2b {@code calculateEntityAnimation} (HEAD, annulable) : l'animation des jambes suit le déplacement local ; vanilla
 *       mesure le déplacement monde, vaisseau compris, et ferait courir un joueur (ou une créature embarquée, P8) immobile
 *       sur un vaisseau rapide.</li>
 * </ul>
 * K2a (saut d'une entité attachée) est devenu commun en P8 : C4b, {@code LivingEntityMixin}.
 * Aucun événement Fabric ne couvre ce point. Garde : attache non nulle.
 */
@Mixin(LivingEntity.class)
abstract class LivingEntityClientMixin {
	@Shadow
	@Final
	public WalkAnimationState walkAnimation;

	@Shadow
	protected abstract void updateWalkAnimation(float distance);

	@Inject(method = "calculateEntityAnimation", at = @At("HEAD"), cancellable = true)
	private void spacecraft$walkAnimationAboard(boolean useY, CallbackInfo ci) {
		LivingEntity self = (LivingEntity) (Object) this;
		ShipAttachment attachment = ShipAttachable.of(self);
		if (attachment == null) {
			return;
		}
		if (self.isAlive()) {
			updateWalkAnimation(attachment.walkDistance);
		} else {
			walkAnimation.stop();
		}
		ci.cancel();
	}
}
