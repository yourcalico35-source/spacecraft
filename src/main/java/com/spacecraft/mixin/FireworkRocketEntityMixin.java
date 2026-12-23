package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacecraft.projectile.ShipProjectiles;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * C29 (projectiles vanilla contre les coques, docs/PROJECTILES_DESIGN.md) : {@code FireworkRocketEntity#dealExplosionDamage}
 * (privée, seul appel de {@code Level#clip}, vérifié au bytecode), ligne de vue du souffle vers chaque créature : les blocs des
 * vaisseaux à leur pose courante la coupent ({@link ShipProjectiles#clipStatic}). Une fusée qui explose sur une coque épargne
 * l'équipage derrière.
 */
@Mixin(FireworkRocketEntity.class)
public abstract class FireworkRocketEntityMixin {
	@WrapOperation(method = "dealExplosionDamage", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;clip(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
	private BlockHitResult spacecraft$sightThroughShips(Level level, ClipContext context, Operation<BlockHitResult> original) {
		return ShipProjectiles.clipStatic(level, context, (FireworkRocketEntity) (Object) this, original.call(level, context));
	}
}
