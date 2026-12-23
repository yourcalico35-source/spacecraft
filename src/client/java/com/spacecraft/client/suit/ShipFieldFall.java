package com.spacecraft.client.suit;

import com.spacecraft.ship.attach.ShipLocalMotion;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.gravity.FieldFallMotion;
import com.spacecraft.survival.FieldFallRules;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;

/**
 * Chute du joueur local dans le champ de gravité d'un vaisseau, hors de ce vaisseau et sans jetpack : vers le bas du générateur, que le
 * vaisseau soit penché, sur le flanc ou retourné, et en suivant un vaisseau lancé ({@link FieldFallMotion}). Vanilla ne tombe que vers
 * le bas du monde ; elle garde la main quand c'est la direction de la gravité et que le vaisseau est immobile
 * ({@link FieldFallRules#frame}).
 *
 * <p>Un {@code move} vanilla, que le serveur rejoue pour l'anticheat : collisions avec le monde et les vaisseaux, contact du pont qui
 * attache. L'image reste droite par rapport au monde jusqu'à l'attache.
 */
public final class ShipFieldFall {
	private ShipFieldFall() {
	}

	/** Vrai si la chute a déplacé le joueur (vanilla annulé), faux pour laisser vanilla. */
	public static boolean travel(LocalPlayer local) {
		Vec3 gravity = EntityGravity.felt(local);
		Vec3 frame = FieldFallRules.frame(local, gravity);
		if (frame == null) {
			return false;
		}
		if (local.onGround()) {
			// Debout sur un sol du monde : marche vanilla, plus la part de côté ou vers le haut que l'adhérence ne retient pas.
			EntityGravity.pullAside(local);
			return false;
		}
		Vec3 input = ShipLocalMotion.inputVector(local.xxa, local.zza, local.isSprinting() ? 0.025999999F : 0.02F, local.getYRot());
		local.setDeltaMovement(FieldFallMotion.steer(local.getDeltaMovement(), input, gravity));
		local.move(MoverType.SELF, local.getDeltaMovement());
		Vec3 velocity = local.getDeltaMovement();
		if (local.hasEffect(MobEffects.SLOW_FALLING)) {
			gravity = FieldFallMotion.slowed(gravity, velocity.subtract(frame));
		}
		local.setDeltaMovement(FieldFallMotion.fall(velocity, gravity, frame));
		return true;
	}
}
