package com.spacecraft.client.render.armor;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhases;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.feature.CustomFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.joml.Vector3f;

/**
 * Contours exacts des formes d'armure (ARMOR_SHAPES_DESIGN, décision 3, « contours ») : les arêtes du polyèdre, au lieu des
 * marches de la forme voxel que tracerait le contour vanilla. Dans le monde ({@code LevelRenderEvents.BEFORE_BLOCK_OUTLINE},
 * qui annule alors le contour vanilla), sur un vaisseau ({@code ShipOutlineRenderer}) et autour de l'aperçu fantôme de
 * l'outil de construction.
 */
public final class ArmorShapeOutlines {
	/** Couleurs et épaisseur du contour vanilla ({@code LevelRenderer#submitBlockOutline}). */
	private static final int OUTLINE_COLOR = ARGB.black(102);
	private static final int HIGH_CONTRAST_COLOR = -11010079;
	private static final int HIGH_CONTRAST_BACK = -16777216;
	private static final float HIGH_CONTRAST_WIDTH = 7.0F;

	private ArmorShapeOutlines() {
	}

	/** Arêtes (x1, y1, z1, x2, y2, z2 à la suite) de la forme orientée, sans doublon. */
	public static float[] edges(ArmorShape shape, ShapeOrientation orientation) {
		return Tables.EDGES[shape.ordinal()][orientation.ordinal()];
	}

	/** Arêtes exactes de l'état s'il est une forme d'armure, sinon null. */
	public static float @Nullable [] edges(BlockState state) {
		return state.getBlock() instanceof ArmorShapeBlock block ? edges(block.shape(), ArmorShapeBlock.orientation(state)) : null;
	}

	/** Écrit les arêtes en lignes ({@code RenderTypes.lines()}), la pile étant au coin du bloc. */
	public static void emit(PoseStack.Pose pose, VertexConsumer buffer, float[] edges, int color, float width) {
		Vector3f normal = new Vector3f();
		for (int i = 0; i < edges.length; i += 6) {
			normal.set(edges[i + 3] - edges[i], edges[i + 4] - edges[i + 1], edges[i + 5] - edges[i + 2]).normalize();
			buffer.addVertex(pose, edges[i], edges[i + 1], edges[i + 2]).setColor(color).setNormal(pose, normal).setLineWidth(width);
			buffer.addVertex(pose, edges[i + 3], edges[i + 4], edges[i + 5]).setColor(color).setNormal(pose, normal).setLineWidth(width);
		}
	}

	/**
	 * Contour du bloc visé dans le monde : pour une forme d'armure, ses arêtes exactes (contraste élevé compris) et faux pour
	 * annuler le contour vanilla ; vrai sinon. Dans la phase du contour vanilla en 26.2 ({@code submitShapeOutline} : contours de
	 * formes, ou après le terrain translucide pour un bloc translucide), les arêtes n'étant pas une forme voxel.
	 */
	public static boolean beforeBlockOutline(LevelRenderContext context, BlockOutlineRenderState outline) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null) {
			return true;
		}
		BlockPos pos = outline.pos();
		float[] edges = edges(minecraft.level.getBlockState(pos));
		if (edges == null) {
			return true;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		PoseStack poseStack = context.poseStack();
		poseStack.pushPose();
		poseStack.translate(pos.getX() - camera.x, pos.getY() - camera.y, pos.getZ() - camera.z);
		boolean afterTerrain = outline.isTranslucent();
		if (outline.highContrast()) {
			submit(context, poseStack, RenderTypes.secondaryBlockOutline(), edges, HIGH_CONTRAST_BACK, HIGH_CONTRAST_WIDTH, afterTerrain);
		}
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		submit(context, poseStack, RenderTypes.lines(), edges, outline.highContrast() ? HIGH_CONTRAST_COLOR : OUTLINE_COLOR, width, afterTerrain);
		poseStack.popPose();
		return false;
	}

	/** Arêtes soumises dans la phase où vanilla soumet ses contours de formes ({@code SubmitNodeCollection#submitShapeOutline}). */
	private static void submit(LevelRenderContext context, PoseStack poseStack, RenderType renderType, float[] edges, int color, float width,
		boolean afterTerrain) {
		context.submitNodeCollector().submitCustom(afterTerrain ? SubmitRenderPhases.AFTER_TERRAIN : SubmitRenderPhases.SHAPE_OUTLINES,
			new CustomFeatureRenderer.Submit(poseStack.last().copy(), renderType, (pose, buffer) -> emit(pose, buffer, edges, color, width)));
	}

	/** Tables calculées au premier accès. */
	private static final class Tables {
		static final float[][][] EDGES = new float[ArmorShape.values().length][ShapeOrientation.values().length][];

		static {
			for (ArmorShape shape : ArmorShape.values()) {
				for (ShapeOrientation orientation : ShapeOrientation.values()) {
					EDGES[shape.ordinal()][orientation.ordinal()] = compute(shape.geometry(orientation));
				}
			}
		}

		private static float[] compute(ShapeGeometry geometry) {
			Set<String> seen = new HashSet<>();
			List<double[]> edges = new ArrayList<>();
			for (ShapeGeometry.Face face : geometry.faces()) {
				double[][] v = face.vertices();
				for (int i = 0; i < v.length; i++) {
					double[] a = v[i];
					double[] b = v[(i + 1) % v.length];
					String ka = key(a);
					String kb = key(b);
					String edge = ka.compareTo(kb) < 0 ? ka + "|" + kb : kb + "|" + ka;
					if (seen.add(edge)) {
						edges.add(new double[] {a[0], a[1], a[2], b[0], b[1], b[2]});
					}
				}
			}
			float[] flat = new float[edges.size() * 6];
			for (int i = 0; i < edges.size(); i++) {
				for (int k = 0; k < 6; k++) {
					flat[i * 6 + k] = (float) edges.get(i)[k];
				}
			}
			return flat;
		}

		private static String key(double[] p) {
			return Math.round(p[0] * 1024) + "," + Math.round(p[1] * 1024) + "," + Math.round(p[2] * 1024);
		}
	}
}
