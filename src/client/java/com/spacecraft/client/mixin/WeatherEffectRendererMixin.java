package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacecraft.client.weather.ClientRainShelter;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M19 (chantier « weather ») — les colonnes de pluie et de neige ne traversent plus les vaisseaux. Vanilla dessine chaque colonne
 * à partir de la hauteur du terrain ({@code getHeight(MOTION_BLOCKING)}), qui ignore les vaisseaux : la pluie tombait dans les
 * cabines. Au début de l'extraction, {@link ClientRainShelter#beginFrame} retient les vaisseaux proches et leur pose de rendu ;
 * chaque hauteur lue est remontée au toit d'un vaisseau s'il est plus haut ({@link ClientRainShelter#columnHeight}) ; à la fin,
 * les vaisseaux retenus sont oubliés. Gardes : réglage {@code spacecraft.shipWeather}, pluie en cours, vaisseau proche de la
 * caméra (sinon la valeur de vanilla telle quelle, après une lecture de liste). Aucun événement Fabric pour ces colonnes. Compatibilité vérifiée par {@code javap} : Iris
 * 1.11.4 enveloppe {@code render} ({@code @WrapMethod}) et redirige un appel dans {@code render}, Sodium 0.9.2 ne touche pas ce
 * moteur ; aucun ne vise {@code extractRenderState}.
 */
@Mixin(WeatherEffectRenderer.class)
abstract class WeatherEffectRendererMixin {
	@Inject(method = "extractRenderState", at = @At("HEAD"))
	private void spacecraft$beginShipShelter(ClientLevel level, float partialTicks, Vec3 cameraPos, WeatherRenderState renderState,
		CallbackInfo ci) {
		ClientRainShelter.beginFrame(level, partialTicks, cameraPos);
	}

	@Inject(method = "extractRenderState", at = @At("RETURN"))
	private void spacecraft$endShipShelter(ClientLevel level, float partialTicks, Vec3 cameraPos, WeatherRenderState renderState,
		CallbackInfo ci) {
		ClientRainShelter.endFrame();
	}

	@WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/ClientLevel;getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I"))
	private int spacecraft$stopAtShipRoofs(ClientLevel level, Heightmap.Types type, int x, int z, Operation<Integer> original) {
		return ClientRainShelter.columnHeight(x, z, original.call(level, type, x, z));
	}
}
