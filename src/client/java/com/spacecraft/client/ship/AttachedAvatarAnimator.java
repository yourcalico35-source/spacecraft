package com.spacecraft.client.ship;

import com.spacecraft.ship.attach.ShipAttachment;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Corps et tête d'un joueur attaché, dans le repère local du vaisseau : recopie de {@code LivingEntity#tick} (orientation
 * du corps selon la marche) et de {@code tickHeadTurn} (le corps rattrape la tête au-delà de 50°). Vanilla les calcule
 * sur le déplacement monde, qui comprend celui du vaisseau : le corps se tournerait vers la trajectoire du vaisseau.
 */
public final class AttachedAvatarAnimator {
	/** {@code LivingEntity#getMaxHeadRotationRelativeToBody} (joueur sans bouclier). */
	private static final float MAX_HEAD_ROTATION = 50.0F;

	private AttachedAvatarAnimator() {
	}

	/** Un tick d'animation : {@code headYaw} est le lacet local du regard ; les pieds du tick sont déjà dans prev/cur. */
	public static void tick(ShipAttachment attachment, float headYaw, float pitch) {
		attachment.bodyYawO = attachment.bodyYaw;
		attachment.headYawO = attachment.headYaw;
		attachment.pitchO = attachment.renderPitch;
		// Lacet de tête continu (pas de saut de 360° à l'interpolation).
		attachment.headYaw = attachment.headYawO + Mth.wrapDegrees(headYaw - attachment.headYawO);
		attachment.renderPitch = pitch;
		Vec3 moved = attachment.curFeet.subtract(attachment.prevFeet);
		attachment.walkDistance = (float) moved.horizontalDistance();
		float target = attachment.bodyYaw;
		if (moved.x * moved.x + moved.z * moved.z > 0.0025000002F) {
			float walkDirection = (float) Mth.atan2(moved.z, moved.x) * Mth.RAD_TO_DEG - 90.0F;
			float difference = Mth.abs(Mth.wrapDegrees(headYaw) - walkDirection);
			target = 95.0F < difference && difference < 265.0F ? walkDirection - 180.0F : walkDirection;
		}
		attachment.bodyYaw += Mth.wrapDegrees(target - attachment.bodyYaw) * 0.3F;
		float headDifference = Mth.wrapDegrees(attachment.headYaw - attachment.bodyYaw);
		if (Math.abs(headDifference) > MAX_HEAD_ROTATION) {
			attachment.bodyYaw += headDifference - Math.signum(headDifference) * MAX_HEAD_ROTATION;
		}
	}
}
