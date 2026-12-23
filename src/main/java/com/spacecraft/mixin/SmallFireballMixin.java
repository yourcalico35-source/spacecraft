package com.spacecraft.mixin;

import com.spacecraft.projectile.ShipBlockHitResult;
import net.minecraft.world.entity.projectile.hurtingprojectile.SmallFireball;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C28 (projectiles vanilla contre les coques, docs/PROJECTILES_DESIGN.md) : {@code SmallFireball#onHitBlock} (HEAD, annulable) :
 * une boule de feu de blaze qui touche un bloc de vaisseau ({@link ShipBlockHitResult}) ne pose pas de feu dans la case monde
 * voisine (le feu vanilla n'a pas de sens sur un bloc de vaisseau) ; elle se brise (son {@code onHit} la retire).
 */
@Mixin(SmallFireball.class)
public abstract class SmallFireballMixin {
	@Inject(method = "onHitBlock", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noFireOnShips(BlockHitResult hitResult, CallbackInfo ci) {
		if (hitResult instanceof ShipBlockHitResult) {
			ci.cancel();
		}
	}
}
