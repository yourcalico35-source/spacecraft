package com.spacecraft.mixin;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.ShipExplosions;
import net.minecraft.world.level.ServerExplosion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * C5 (P9_DESIGN §13, lot 4) : à la fin de {@code ServerExplosion#explode()} (blocs du monde déjà traités), dégâts
 * d'intégrité aux blocs des vaisseaux dans la sphère ({@link ShipExplosions}). Les vaisseaux ignorent les explosions vanilla
 * ({@code ShipEntity#ignoreExplosion}) ; seule cette injection leur en fait subir. Gardes au début de
 * {@link ShipExplosions#afterExplosion} : sans vaisseau dans le niveau, coût nul. Revue finale : une erreur de notre code
 * est journalisée (une fois) et n'interrompt jamais l'explosion vanilla en cours.
 */
@Mixin(ServerExplosion.class)
public abstract class ServerExplosionMixin {
	@Unique
	private static boolean spacecraft$failureLogged;

	@Inject(method = "explode()I", at = @At("RETURN"))
	private void spacecraft$damageShipBlocks(CallbackInfoReturnable<Integer> cir) {
		try {
			ShipExplosions.afterExplosion((ServerExplosion) (Object) this);
		} catch (RuntimeException e) {
			if (!spacecraft$failureLogged) {
				spacecraft$failureLogged = true;
				SpaceCraft.LOGGER.error("Dégâts d'explosion aux vaisseaux impossibles (signalé une fois)", e);
			}
		}
	}
}
