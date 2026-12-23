package com.spacecraft.ship.attach;

import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

/**
 * Paramètres du pas local d'une créature embarquée (P8, lot D, P8_DESIGN §7.4) : ce que {@code LivingEntity#travelInAir}
 * et {@code jumpFromGround} lisent sur l'entité, pour {@link ShipLocalMotion} (la même physique que les joueurs
 * attachés). Lecture ({@link #read}) séparée de la construction ({@link #params}, pure) pour les tests.
 *
 * <p>Écarts à vanilla : la vitesse en l'air est celle d'une créature sans cavalier (0,02, {@code getFlyingSpeed}) ; la
 * force de saut est l'attribut {@code jump_strength} × facteur de saut du bloc du vaisseau + bonus des effets, comme
 * {@code LivingEntity#getJumpPower} — les rares redéfinitions (lapin, slime) ne sont pas suivies à bord.
 */
public final class MobMotionParams {
	/** {@code LivingEntity#getFlyingSpeed} d'une créature sans cavalier joueur. */
	public static final float FLYING_SPEED = 0.02F;

	private MobMotionParams() {
	}

	/**
	 * Valeurs lues sur la créature.
	 *
	 * @param speed      {@code getSpeed()} (fixée par l'IA : contrôle de déplacement)
	 * @param levitation amplificateur de lévitation, ou −1
	 */
	public record Values(float width, float height, float maxUpStep, float speed, float jumpStrength, float jumpBoost, boolean sprinting,
		boolean shiftKeyDown, float movementEfficiency, int levitation, boolean slowFalling) {
	}

	/** Valeurs courantes de la créature. */
	public static Values read(LivingEntity mob) {
		MobEffectInstance levitation = mob.getEffect(MobEffects.LEVITATION);
		return new Values(mob.getBbWidth(), mob.getBbHeight(), mob.maxUpStep(), mob.getSpeed(), (float) mob.getAttributeValue(Attributes.JUMP_STRENGTH),
			mob.getJumpBoostPower(), mob.isSprinting(), mob.isShiftKeyDown(), (float) mob.getAttributeValue(Attributes.MOVEMENT_EFFICIENCY),
			levitation == null ? -1 : levitation.getAmplifier(), mob.hasEffect(MobEffects.SLOW_FALLING));
	}

	/** Paramètres du pas local : jamais en vol créatif, sans jetpack ; {@code gravity} est la gravité locale du tick. */
	public static ShipLocalMotion.Params params(Values values, Vec3 gravity) {
		return new ShipLocalMotion.Params(values.width(), values.height(), values.maxUpStep(), gravity, values.speed(), FLYING_SPEED, 0.0F,
			values.jumpStrength(), values.jumpBoost(), values.sprinting(), values.shiftKeyDown(), false, values.movementEfficiency(),
			values.levitation(), values.slowFalling(), null);
	}

	/**
	 * Entrées du tick : celles que {@code LivingEntity#aiStep} passe à {@code travel} ({@code xxa}, {@code zza}, déjà
	 * multipliées par 0,98) et le saut tenu (escalade).
	 */
	public static ShipLocalMotion.Input input(Vec3 travelInput, boolean jumping) {
		return new ShipLocalMotion.Input((float) travelInput.x, (float) travelInput.z, jumping, 0);
	}
}
