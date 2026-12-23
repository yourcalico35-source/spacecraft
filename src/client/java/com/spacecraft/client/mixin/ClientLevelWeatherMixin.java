package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import com.spacecraft.client.weather.ClientRainShelter;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M20 (chantier « weather ») — éclaboussures et son de la pluie sous les vaisseaux ({@code ClientLevel#tickWeatherEffects}).
 * Vanilla tire des colonnes autour de la caméra, lit la case de la carte des hauteurs ({@code getHeightmapPos(MOTION_BLOCKING)}) et y
 * pose une éclaboussure ; la dernière retenue place le son, étouffé ({@code WEATHER_RAIN_ABOVE}) si la carte des hauteurs de la
 * colonne de la caméra la dépasse. Les deux lectures de la carte sont remontées au-dessus du toit d'un vaisseau
 * ({@link ClientRainShelter#heightmapPos}, pose du tick) : plus d'éclaboussure dans la cabine ni sous la coque, et le son d'une pluie
 * sur le toit. L'éclaboussure d'une case remontée n'est pas créée ({@link ClientRainShelter#keepParticle}) : vanilla la poserait sur
 * le bloc du monde à cet endroit. Gardes : réglage {@code spacecraft.shipWeather}, pluie en cours, vaisseau proche de la caméra.
 * Aucun événement Fabric ; ni Sodium 0.9.2 ni Iris 1.11.4 ne visent cette méthode (vérifié par {@code javap}).
 */
@Mixin(ClientLevel.class)
abstract class ClientLevelWeatherMixin {
	@Inject(method = "tickWeatherEffects", at = @At("HEAD"))
	private void spacecraft$beginShipShelter(CallbackInfo ci) {
		ClientRainShelter.beginTick((ClientLevel) (Object) this);
	}

	@Inject(method = "tickWeatherEffects", at = @At("RETURN"))
	private void spacecraft$endShipShelter(CallbackInfo ci) {
		ClientRainShelter.endTick();
	}

	@WrapOperation(method = "tickWeatherEffects", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/ClientLevel;getHeightmapPos(Lnet/minecraft/world/level/levelgen/Heightmap$Types;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/BlockPos;"))
	private BlockPos spacecraft$stopAtShipRoofs(ClientLevel level, Heightmap.Types type, BlockPos pos, Operation<BlockPos> original,
		@Share("shipRoof") LocalBooleanRef shipRoof) {
		BlockPos vanilla = original.call(level, type, pos);
		BlockPos result = ClientRainShelter.heightmapPos(vanilla);
		shipRoof.set(result != vanilla);
		return result;
	}

	@WrapOperation(method = "tickWeatherEffects", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/ClientLevel;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
	private void spacecraft$noSplashOnShipRoofs(ClientLevel level, ParticleOptions particle, double x, double y, double z, double xd, double yd,
		double zd, Operation<Void> original, @Share("shipRoof") LocalBooleanRef shipRoof) {
		if (ClientRainShelter.keepParticle(shipRoof.get(), x, y, z)) {
			original.call(level, particle, x, y, z, xd, yd, zd);
		}
	}
}
