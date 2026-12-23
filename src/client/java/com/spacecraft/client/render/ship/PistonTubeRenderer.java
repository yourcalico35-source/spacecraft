package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.spacecraft.client.ship.ClientDocking;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.LocalTransform;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Tube d'un piston (P9_DESIGN §5.10) : dessiné par la <b>tête</b> (toujours un vaisseau, que la base soit à bord ou dans le
 * monde), dans son repère local, entre le centre de sa face arrière et la face avant de la base. À la valeur θ de rendu
 * (même horloge que la composition du groupe, {@link ClientDocking#renderValue}), la face de la base est
 * {@code Z⁻¹(O − θ·a)} dans le repère de la tête : le tube suit exactement la tête à toute fraction d'image. Modèle du bloc
 * interne {@code piston_tube_part} (colonne de 6/16 sur une case) étiré le long de l'axe ; pas de collision (limite, §5.12).
 */
public final class PistonTubeRenderer implements ShipPartRenderers.ShipPartRenderer<PistonTubeRenderer.Tube> {
	/** Extension sous laquelle rien n'est dessiné (blocs). */
	private static final double MIN_LENGTH = 0.01;

	/** Tube d'une image : extrémités (repère local de la tête) et lumière. */
	public record Tube(Vector3d start, Vector3d end, int light) {
	}

	@Override
	public @Nullable Tube extract(ShipEntity ship, ShipRenderState state, float partialTicks) {
		ClientDocking.PistonHead head = ClientDocking.pistonHead(ship.getId());
		if (head == null) {
			return null;
		}
		double value = ClientDocking.renderValue(head, partialTicks);
		if (value < MIN_LENGTH) {
			return null;
		}
		LocalTransform toHead = head.joint().zero().inverse();
		Vector3d origin = new Vector3d(head.joint().axis().origin());
		Vector3d start = toHead.apply(origin, new Vector3d());
		Vector3d end = toHead.apply(origin.fma(-value, head.joint().axis().axis()), new Vector3d());
		return new Tube(start, end, state.lightCoords);
	}

	@Override
	public void submit(Tube tube, ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		Vector3d direction = new Vector3d(tube.end()).sub(tube.start());
		double length = direction.length();
		if (length < MIN_LENGTH) {
			return;
		}
		direction.div(length);
		BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(ModBlocks.PISTON_TUBE_PART.defaultBlockState());
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(0L), parts);
		QuadInstance instance = new QuadInstance();
		instance.setColor(0xFFFFFFFF);
		instance.setLightCoords(tube.light());
		poseStack.pushPose();
		poseStack.translate(tube.start().x, tube.start().y, tube.start().z);
		poseStack.mulPose(new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) direction.x, (float) direction.y, (float) direction.z));
		poseStack.scale(1.0F, (float) length, 1.0F);
		poseStack.translate(-0.5F, 0.0F, -0.5F);
		collector.submitCustomGeometry(poseStack, RenderTypes.solidMovingBlock(), (pose, buffer) -> {
			for (BlockStateModelPart part : parts) {
				for (BakedQuad quad : part.getQuads(null)) {
					buffer.putBakedQuad(pose, quad, instance);
				}
				for (Direction face : Direction.values()) {
					for (BakedQuad quad : part.getQuads(face)) {
						buffer.putBakedQuad(pose, quad, instance);
					}
				}
			}
		});
		poseStack.popPose();
	}
}
