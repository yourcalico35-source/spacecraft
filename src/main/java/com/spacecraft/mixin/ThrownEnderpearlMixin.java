package com.spacecraft.mixin;

import com.spacecraft.projectile.PearlLandings;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C27 (perle de l'Ender contre les vaisseaux, docs/PROJECTILES_DESIGN.md §5, faille M-8 du BACKLOG) : {@code ThrownEnderpearl#onHit}
 * (HEAD, annulable, serveur) : un impact sur un bloc de vaisseau, ou un impact vanilla dont l'arrivée recouperait des blocs de
 * vaisseau, passe par {@link PearlLandings} (place libre devant la face, en fin de tick) ; la perle est retirée et vanilla annulé.
 * La perle ne fait jamais entrer son lanceur dans une coque.
 */
@Mixin(ThrownEnderpearl.class)
public abstract class ThrownEnderpearlMixin {
	@Inject(method = "onHit", at = @At("HEAD"), cancellable = true)
	private void spacecraft$landBesideShips(HitResult hitResult, CallbackInfo ci) {
		if (PearlLandings.intercept((ThrownEnderpearl) (Object) this, hitResult)) {
			ci.cancel();
		}
	}
}
