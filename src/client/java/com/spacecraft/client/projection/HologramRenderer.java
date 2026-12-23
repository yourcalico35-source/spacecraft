package com.spacecraft.client.projection;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.render.ship.ShipOutlineRenderer;
import com.spacecraft.ship.ShipEntity;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3f;

/**
 * Rendu des hologrammes de projection (P9_DESIGN §9.4), dans {@code LevelRenderEvents.COLLECT_SUBMITS} : maillage de chaque
 * projection ({@link HologramMesh}) en translucide ({@code entityTranslucent} sur l'atlas des blocs, comme l'aperçu fantôme
 * de P4 : géométrie d'entité ordinaire, compatible Sodium et Iris), puis arêtes des conflits et des blocs en trop, et contour
 * de la case visée par la soudeuse. Repère de la grille : le monde, ou la pose de rendu du vaisseau porteur
 * ({@link ShipOutlineRenderer#pushBlockFrame}, la même que son maillage : l'hologramme suit un vaisseau en vol à toute fraction
 * d'image). Dessiné aussi interface masquée : c'est un objet du monde.
 */
public final class HologramRenderer {
	private static final int TARGET_EDGE = 0xFFFFFFFF;
	/** Mesures (tests) : images collectées, temps et quads émis par les rappels de géométrie des hologrammes. */
	private static long frames;
	private static long emitNanos;
	private static long emittedQuads;

	private HologramRenderer() {
	}

	/** Mesures cumulées depuis le lancement : {images, temps d'émission (ns), quads émis} (tests). */
	public static long[] stats() {
		return new long[] {frames, emitNanos, emittedQuads};
	}

	public static void collect(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		ProjectionTargeting.Hit target = ProjectionTargeting.current();
		PoseStack poseStack = context.poseStack();
		frames++;
		for (ClientProjections.Projection projection : ClientProjections.current()) {
			HologramMesh mesh = projection.mesh();
			if (mesh == null || mesh.isEmpty()) {
				continue;
			}
			ShipEntity ship = projection.ship(minecraft.level);
			if (!projection.isWorld() && ship == null) {
				continue;
			}
			BlockPos origin = mesh.origin;
			if (ship != null) {
				if (!ShipOutlineRenderer.pushBlockFrame(poseStack, ship, origin, camera, partialTicks)) {
					continue;
				}
			} else {
				poseStack.pushPose();
				poseStack.translate(origin.getX() - camera.x, origin.getY() - camera.y, origin.getZ() - camera.z);
			}
			if (mesh.quadCount() > 0) {
				context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.entityTranslucent(TextureAtlas.LOCATION_BLOCKS), (pose, buffer) -> {
					long start = System.nanoTime();
					emittedQuads += mesh.emit(pose, buffer);
					emitNanos += System.nanoTime() - start;
				});
			}
			if (mesh.lineCount() > 0) {
				context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) -> mesh.emitLines(pose, buffer, width));
			}
			if (target != null && target.projection() == projection) {
				BlockPos cell = target.cell().subtract(origin);
				VoxelShape box = Shapes.block().move(cell.getX(), cell.getY(), cell.getZ());
				context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) ->
					box.forAllEdges((x1, y1, z1, x2, y2, z2) -> {
						Vector3f normal = new Vector3f((float) (x2 - x1), (float) (y2 - y1), (float) (z2 - z1)).normalize();
						buffer.addVertex(pose, (float) x1, (float) y1, (float) z1).setColor(TARGET_EDGE).setNormal(pose, normal).setLineWidth(width);
						buffer.addVertex(pose, (float) x2, (float) y2, (float) z2).setColor(TARGET_EDGE).setNormal(pose, normal).setLineWidth(width);
					}));
			}
			poseStack.popPose();
		}
	}
}
