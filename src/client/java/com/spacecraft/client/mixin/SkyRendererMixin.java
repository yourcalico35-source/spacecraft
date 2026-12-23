package com.spacecraft.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.render.space.SpaceSkyRenderer;
import com.spacecraft.space.SpaceDimensions;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.world.level.MoonPhase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * M13 — ciel étoilé dans toutes les directions. Le ciel de type overworld dessine un disque noir sous
 * l'horizon dès que la caméra passe sous y = 63 (ou le fond d'un monde plat) : dans l'espace, il masquerait
 * toutes les étoiles de l'hémisphère inférieur. Le reste du ciel (noir, étoiles vives, soleil fixe, ni
 * nuages ni lever de soleil) est piloté par les attributs du type de dimension. Garde : dimension du niveau.
 *
 * <p>M13b et M13c (P6C_DESIGN §H) — Soleil et Terre de l'espace ({@link SpaceSkyRenderer}). Fabric 26.1 n'a pas d'API de
 * ciel ; gardes : le niveau de l'image est une tranche de l'espace ({@code SpaceSkyState}, relevé à
 * {@code END_EXTRACTION}).
 * <ul>
 *   <li>M13b : {@code renderSun} et {@code renderMoon} (privées), HEAD annulables : ni le disque du soleil vanilla ni la
 *       lune (nouvelle lune, contour visible) ne sont dessinés dans l'espace ;</li>
 *   <li>M13c : {@code renderSunMoonAndStars} (publique), TAIL : la Voie lactée (fond et étoiles), le Soleil cube puis la
 *       Terre ;</li>
 *   <li>M13d (Voie lactée, 2026-10-15) : {@code renderStars} (privée), HEAD annulable : les étoiles vanilla ne sont plus
 *       dessinées dans l'espace dès que celles de la Voie lactée sont prêtes (avant, elles restent : jamais de ciel vide).</li>
 * </ul>
 */
@Mixin(SkyRenderer.class)
abstract class SkyRendererMixin {
	@Inject(method = "shouldRenderDarkDisc", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noDarkDiscInSpace(float partialTicks, ClientLevel level, CallbackInfoReturnable<Boolean> cir) {
		if (SpaceDimensions.isSpace(level)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "renderSun", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noVanillaSunInSpace(float rainBrightness, PoseStack poseStack, CallbackInfo ci) {
		if (SpaceSkyRenderer.replacesVanillaSun()) {
			ci.cancel();
		}
	}

	@Inject(method = "renderMoon", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noMoonInSpace(MoonPhase moonPhase, float rainBrightness, PoseStack poseStack, CallbackInfo ci) {
		if (SpaceSkyRenderer.replacesVanillaSun()) {
			ci.cancel();
		}
	}

	@Inject(method = "renderStars", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noVanillaStarsInSpace(float starBrightness, PoseStack poseStack, CallbackInfo ci) {
		if (SpaceSkyRenderer.replacesVanillaStars()) {
			ci.cancel();
		}
	}

	@Inject(method = "renderSunMoonAndStars", at = @At("TAIL"))
	private void spacecraft$spaceSky(PoseStack poseStack, float sunAngle, float moonAngle, float starAngle, MoonPhase moonPhase, float rainBrightness,
		float starBrightness, CallbackInfo ci) {
		SpaceSkyRenderer.renderInSkyPass();
	}
}
