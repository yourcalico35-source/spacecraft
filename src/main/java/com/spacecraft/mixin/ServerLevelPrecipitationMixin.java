package com.spacecraft.mixin;

import com.spacecraft.ship.weather.ShipRainShelter;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C23 — ni glace, ni neige, ni chaudron rempli sous un vaisseau. {@code ServerLevel#tickPrecipitation} lit directement la carte des
 * hauteurs, sans passer par {@code isRainingAt} (C22) : sans cette injection, il neigerait sous un vaisseau en vol stationnaire, et
 * une couche de neige posée sous la coque d'un vaisseau garé le réveillerait (M11). Si la colonne tirée est abritée par un vaisseau
 * au-dessus de la surface du monde ({@link ShipRainShelter#coversSurface}), la méthode s'arrête. Gardes : réglage, météo possible
 * dans la dimension (rien dans l'espace), vaisseaux présents et index, avant toute lecture de la carte des hauteurs.
 */
@Mixin(ServerLevel.class)
abstract class ServerLevelPrecipitationMixin {
	@Inject(method = "tickPrecipitation", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noPrecipitationUnderShips(BlockPos pos, CallbackInfo ci) {
		if (ShipRainShelter.coversSurface((ServerLevel) (Object) this, pos)) {
			ci.cancel();
		}
	}
}
