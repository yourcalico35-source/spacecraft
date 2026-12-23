package com.spacecraft.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.ship.AttachedRendering;
import com.spacecraft.client.suit.BodyRendering;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * K7 — vie à bord (P3) : dans {@code LivingEntityRenderer#submit} (descripteur complet : la méthode pont générique a le
 * même nom), juste après son {@code pushPose}, le modèle d'une entité attachée est tourné par l'orientation de rendu du
 * vaisseau autour de ses pieds. La rotation s'arrête au {@code popPose} correspondant : l'étiquette de nom, dessinée
 * ensuite face à la caméra (qui porte déjà le roulis), ne la subit pas deux fois ; son point d'attache est tourné par
 * K6. Aucun événement Fabric ne transforme le modèle. Garde : donnée {@code SHIP_FRAME} présente sur l'état de rendu.
 *
 * <p>P6 (point 7), même injection : ensuite, l'orientation libre d'un joueur (donnée {@code BODY} de {@link BodyRendering})
 * tourne le modèle autour de l'œil ({@code translate(0, pivot, 0)·rotation·translate(0, −pivot, 0)}), avant l'échelle et
 * les rotations vanilla, dans le même {@code pushPose} : l'étiquette n'est pas tournée deux fois. Garde : donnée présente.
 */
@Mixin(LivingEntityRenderer.class)
abstract class LivingEntityRendererMixin {
	@Inject(method = "submit(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;"
		+ "Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V", ordinal = 0, shift = At.Shift.AFTER))
	private void spacecraft$rotateWithShip(LivingEntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera,
		CallbackInfo ci) {
		Quaternionf frame = state.getData(AttachedRendering.SHIP_FRAME);
		if (frame != null) {
			poseStack.mulPose(frame);
		}
		BodyRendering.BodyRender body = state.getData(BodyRendering.BODY);
		if (body != null) {
			poseStack.translate(0.0F, body.pivot(), 0.0F);
			poseStack.mulPose(body.rotation());
			poseStack.translate(0.0F, -body.pivot(), 0.0F);
		}
	}
}
