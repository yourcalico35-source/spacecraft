package com.spacecraft.client.mixin;

import com.spacecraft.client.suit.SeatedRendering;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * K9 — pilote assis au poste de pilotage (COCKPIT_L_DESIGN, lot 5) : en fin de {@code HumanoidModel#setupAnim} (descripteur
 * effacé : la méthode pont générique a le même nom), la pose assise vanilla est remplacée par la pose rentrée de
 * {@link SeatedRendering#poseCockpit}, qui garde tout le corps à l'intérieur de la coque. Le modèle du joueur
 * ({@code PlayerModel#setupAnim} appelle cette méthode en dernier), ceux de l'armure et l'objet tenu ({@code translateToHand})
 * relisent les mêmes parties. Garde : donnée {@link SeatedRendering#COCKPIT_POSE} sur l'état de rendu, posée par K6 pendant
 * l'extraction du niveau seulement.
 */
@Mixin(HumanoidModel.class)
abstract class HumanoidModelMixin {
	@Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)V", at = @At("TAIL"))
	private void spacecraft$cockpitPose(HumanoidRenderState state, CallbackInfo ci) {
		if (state.getData(SeatedRendering.COCKPIT_POSE) != null) {
			SeatedRendering.poseCockpit((HumanoidModel<?>) (Object) this, state);
		}
	}
}
