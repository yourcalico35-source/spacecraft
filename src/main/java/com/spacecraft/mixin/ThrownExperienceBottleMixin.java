package com.spacecraft.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.projectile.ShipBlockHitResult;
import com.spacecraft.projectile.ShipProjectiles;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownExperienceBottle;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * C30 (projectiles vanilla contre les coques, docs/PROJECTILES_DESIGN.md, revue M6) : {@code ThrownExperienceBottle#onHit}, point
 * de naissance des orbes ({@code ExperienceOrb#awardWithDirection}, argument 1, les deux appels) : pour un impact sur un bloc de
 * vaisseau ({@link ShipBlockHitResult}), le point d'impact à la pose de fin de tick ({@link ShipProjectiles#settledLocation}), que
 * la coque ne vient pas recouvrir après la physique.
 */
@Mixin(ThrownExperienceBottle.class)
public abstract class ThrownExperienceBottleMixin {
	@ModifyArg(method = "onHit", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/ExperienceOrb;awardWithDirection(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;I)V"),
		index = 1)
	private Vec3 spacecraft$settleOrbs(Vec3 pos, @Local(argsOnly = true) HitResult hitResult) {
		return hitResult instanceof ShipBlockHitResult shipHit ? ShipProjectiles.settledLocation(shipHit) : pos;
	}
}
