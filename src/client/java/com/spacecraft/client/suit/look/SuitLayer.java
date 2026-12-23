package com.spacecraft.client.suit.look;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.suit.SeatedRendering;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;

/** Couche de la tenue sur le modèle du joueur : dessinée après la pose, donc avec elle (marche, siège, cockpit, orientation libre). */
final class SuitLayer extends RenderLayer<AvatarRenderState, PlayerModel> {
	SuitLayer(RenderLayerParent<AvatarRenderState, PlayerModel> parent) {
		super(parent);
	}

	@Override
	public void submit(PoseStack poseStack, SubmitNodeCollector collector, int light, AvatarRenderState state, float yRot, float xRot) {
		SuitRender.State suit = state.getData(SuitRender.KEY);
		if (suit != null) {
			if (state.getData(SeatedRendering.COCKPIT_POSE) != null) {
				suit = suit.inCockpit();
			}
			if (state.outlineColor != 0) {
				suit = suit.outlined(state.outlineColor);
			}
			poseStack.pushPose();
			getParentModel().root().translateAndRotate(poseStack);
			SuitRender.submitAll(SuitBones.of(getParentModel()), suit, poseStack, collector, light, LivingEntityRenderer.getOverlayCoords(state, 0.0F));
			poseStack.popPose();
		}
	}
}
