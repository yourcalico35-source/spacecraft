package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.projectile.ShipProjectiles;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * C24 (projectiles vanilla contre les coques, docs/PROJECTILES_DESIGN.md) : les blocs des vaisseaux arrêtent le lancer de rayon
 * des projectiles ({@link ShipProjectiles}), seulement si la source est un projectile (hors missiles du mod).
 * <ul>
 *   <li>C24a {@code getHitResult} (privée statique, seul appel de {@code Level#clipIncludingBorder}, vérifié au bytecode) : chemin
 *       de {@code getHitResultOnMoveVector}, celui des objets lancés (boule de neige, œuf, perle, potions), des boules de feu et
 *       charges de vent, du feu d'artifice, du bouchon de pêche, du crachat de lama et de la balle de shulker. Vaisseaux en
 *       mouvement pendant le tick ; la recherche d'entités qui suit s'arrête à l'impact rendu.</li>
 *   <li>C24b {@code getManyEntityHitResult} (surcharge à 9 arguments, seul appel) : ligne de vue d'une touche en marge des flèches
 *       (de la marge au centre de la cible), à la pose courante : la marge ne touche pas un joueur à travers une coque.</li>
 * </ul>
 */
@Mixin(ProjectileUtil.class)
public abstract class ProjectileUtilMixin {
	@WrapOperation(method = "getHitResult", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;clipIncludingBorder(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
	private static BlockHitResult spacecraft$clipShips(Level level, ClipContext context, Operation<BlockHitResult> original,
		@Local(argsOnly = true) Entity source) {
		return ShipProjectiles.clip(level, context, source, original.call(level, context));
	}

	@WrapOperation(method = "getManyEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;FLnet/minecraft/world/level/ClipContext$Block;Z)Ljava/util/Collection;",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/level/Level;clipIncludingBorder(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
	private static BlockHitResult spacecraft$marginSightShips(Level level, ClipContext context, Operation<BlockHitResult> original,
		@Local(argsOnly = true) Entity source) {
		return ShipProjectiles.clipStatic(level, context, source, original.call(level, context));
	}
}
