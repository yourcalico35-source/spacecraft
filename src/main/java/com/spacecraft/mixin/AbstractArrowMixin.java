package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.projectile.ShipBlockHitResult;
import com.spacecraft.projectile.ShipLaunch;
import com.spacecraft.projectile.ShipProjectiles;
import com.spacecraft.projectile.StuckProjectiles;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C25 (projectiles vanilla contre les coques, docs/PROJECTILES_DESIGN.md) : flèches et tridents.
 * <ul>
 *   <li>C25a {@code tick}, appel {@code Level#clipIncludingBorder} (seul appel, vérifié au bytecode) : les blocs des vaisseaux
 *       arrêtent la flèche ({@link ShipProjectiles#clip}, vaisseaux en mouvement pendant le tick) ; la recherche d'entités de
 *       {@code stepMoveAndHit} s'arrête à l'impact rendu.</li>
 *   <li>C25b {@code shouldFall} (privée, retour) : faux pour une flèche tenue par un vaisseau, ou ancrée en attente du sien
 *       ({@link StuckProjectiles#holds}) : vanilla la ferait tomber dès que le bloc du monde de sa case change (le vaisseau
 *       l'emporte dans d'autres cases), {@link StuckProjectiles} la relâche lui-même.</li>
 *   <li>C25c {@code onHitBlock} (TAIL, serveur) : une flèche plantée par vanilla dans un bloc de vaisseau
 *       ({@link ShipBlockHitResult}) est tenue par lui ({@link StuckProjectiles#plant}).</li>
 *   <li>C25d {@code onHitEntity}, valeur de {@code Vec3#length} (seul appel, la vitesse de la flèche) : vitesse relative au vaisseau
 *       qui porte la cible ({@link ShipLaunch#impactSpeed}) ; les dégâts ne comptent pas l'élan hérité du vaisseau commun.</li>
 * </ul>
 */
@Mixin(AbstractArrow.class)
public abstract class AbstractArrowMixin {
	@WrapOperation(method = "tick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;clipIncludingBorder(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
	private BlockHitResult spacecraft$clipShips(Level level, ClipContext context, Operation<BlockHitResult> original) {
		return ShipProjectiles.clip(level, context, (AbstractArrow) (Object) this, original.call(level, context));
	}

	@ModifyReturnValue(method = "shouldFall", at = @At("RETURN"))
	private boolean spacecraft$heldByShip(boolean fall) {
		return fall && !StuckProjectiles.holds((AbstractArrow) (Object) this);
	}

	@ModifyExpressionValue(method = "onHitEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;length()D"))
	private double spacecraft$relativeImpactSpeed(double worldSpeed, @Local(argsOnly = true) EntityHitResult hitResult) {
		return ShipLaunch.impactSpeed((AbstractArrow) (Object) this, hitResult.getEntity(), worldSpeed);
	}

	@Inject(method = "onHitBlock", at = @At("TAIL"))
	private void spacecraft$stickToShip(BlockHitResult hitResult, CallbackInfo ci) {
		if (hitResult instanceof ShipBlockHitResult shipHit) {
			StuckProjectiles.plant((AbstractArrow) (Object) this, shipHit);
		}
	}
}
