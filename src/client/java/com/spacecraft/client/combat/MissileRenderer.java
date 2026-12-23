package com.spacecraft.client.combat;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.combat.MissileEntity;
import com.spacecraft.registry.ModBlocks;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Quaternionf;

/**
 * Missile en vol (P9_DESIGN §8.4) : bloc interne {@code missile_part} (fuselage, ogive, ailerons ; modèle dont l'ogive regarde +Y)
 * tourné vers sa vitesse et centré sur l'entité. La traînée de fumée vient du tick client du missile.
 */
public class MissileRenderer extends EntityRenderer<MissileEntity, MissileRenderer.State> {
	/** État d'une image : direction de vol. */
	public static class State extends EntityRenderState {
		float dx;
		float dy = 1.0F;
		float dz;
	}

	public MissileRenderer(EntityRendererProvider.Context context) {
		super(context);
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	@Override
	public void extractRenderState(MissileEntity entity, State state, float partialTicks) {
		super.extractRenderState(entity, state, partialTicks);
		var velocity = entity.getDeltaMovement();
		double length = velocity.length();
		if (length > 1.0e-6) {
			state.dx = (float) (velocity.x / length);
			state.dy = (float) (velocity.y / length);
			state.dz = (float) (velocity.z / length);
		}
	}

	@Override
	public void submit(State state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
		poseStack.pushPose();
		poseStack.translate(0.0F, 0.15F, 0.0F);
		poseStack.mulPose(new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, state.dx, state.dy, state.dz));
		// Modèle de 17,5/16 de long, centré sur l'entité.
		poseStack.translate(-0.5F, -0.55F, -0.5F);
		WeaponModels.submit(poseStack, collector, WeaponModels.parts(ModBlocks.MISSILE_PART), state.lightCoords);
		poseStack.popPose();
		super.submit(state, poseStack, collector, camera);
	}
}
