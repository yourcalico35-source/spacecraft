package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.projectile.ShipBlockHitResult;
import com.spacecraft.projectile.ShipProjectiles;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * C31 (projectiles vanilla contre les coques, docs/PROJECTILES_DESIGN.md §4, contre-revue mineur 3) :
 * {@code ThrownSplashPotion#onHitAsPotion}, centre de l'éclaboussure ({@code HitResult#getLocation}, seul appel) : pour un impact
 * sur un bloc de vaisseau ({@link ShipBlockHitResult}), le point d'impact à la pose de fin de tick
 * ({@link ShipProjectiles#settledLocation}) et non à la pose du début du tick, où la coque n'est plus. La potion persistante
 * (nuage à {@code getX()}) et la potion d'eau (boîte de la potion) partent déjà de la position posée en tête de {@code onHitBlock}
 * (C26c).
 */
@Mixin(ThrownSplashPotion.class)
public abstract class ThrownSplashPotionMixin {
	@ModifyExpressionValue(method = "onHitAsPotion", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/phys/HitResult;getLocation()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 spacecraft$settleSplash(Vec3 location, @Local(argsOnly = true) HitResult hitResult) {
		return hitResult instanceof ShipBlockHitResult shipHit ? ShipProjectiles.settledLocation(shipHit) : location;
	}
}
