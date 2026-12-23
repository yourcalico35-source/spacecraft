package com.spacecraft.client.render.multicell;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.content.block.multicell.FootprintBlock;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Contour d'un seul tenant des blocs à empreinte (MULTICELL_DESIGN, décision 6, « contour ») : l'union des formes de toutes les
 * cases ({@code MultiCellSpec#union}, en cache par orientation), dans le repère de la case principale, au lieu du contour de la seule
 * case visée. Dans le monde ({@code LevelRenderEvents.BEFORE_BLOCK_OUTLINE}, qui annule alors le contour vanilla), sur un vaisseau
 * ({@code ShipOutlineRenderer}) et autour de l'aperçu de l'outil de construction.
 */
public final class MultiCellOutlines {
	/** Couleurs et épaisseur du contour vanilla ({@code LevelRenderer#submitBlockOutline}). */
	private static final int OUTLINE_COLOR = ARGB.black(102);
	private static final int HIGH_CONTRAST_COLOR = -11010079;
	private static final int HIGH_CONTRAST_BACK = -16777216;
	private static final float HIGH_CONTRAST_WIDTH = 7.0F;
	/** Contours d'empreinte dessinés dans le monde depuis le lancement (contrôle des tests client). */
	private static final java.util.concurrent.atomic.AtomicInteger DRAWN = new java.util.concurrent.atomic.AtomicInteger();

	private MultiCellOutlines() {
	}

	/** Nombre de contours d'empreinte dessinés dans le monde depuis le lancement (tests client). */
	public static int outlinesDrawn() {
		return DRAWN.get();
	}

	/** Contour (union des cases, repère de la case principale) d'un état de bloc à empreinte, sinon null. */
	public static @Nullable VoxelShape union(BlockState state) {
		return state.getBlock() instanceof FootprintBlock block ? block.spec().union(FootprintBlock.orientation(state)) : null;
	}

	/** Case principale du bloc à empreinte dont l'état {@code state} occupe {@code pos} ({@code pos} pour un autre bloc). */
	public static BlockPos main(BlockState state, BlockPos pos) {
		return state.getBlock() instanceof FootprintBlock block ? block.mainCell(state, pos) : pos;
	}

	/** Écrit les arêtes de {@code shape} en lignes ({@code RenderTypes.lines()}), la pile étant au coin de la case principale. */
	public static void emit(PoseStack.Pose pose, VertexConsumer buffer, VoxelShape shape, int color, float width) {
		Vector3f normal = new Vector3f();
		shape.forAllEdges((x1, y1, z1, x2, y2, z2) -> {
			normal.set((float) (x2 - x1), (float) (y2 - y1), (float) (z2 - z1)).normalize();
			buffer.addVertex(pose, (float) x1, (float) y1, (float) z1).setColor(color).setNormal(pose, normal).setLineWidth(width);
			buffer.addVertex(pose, (float) x2, (float) y2, (float) z2).setColor(color).setNormal(pose, normal).setLineWidth(width);
		});
	}

	/**
	 * Contour du bloc visé dans le monde : pour un bloc à empreinte, l'union de ses cases (contraste élevé compris) et faux pour
	 * annuler le contour vanilla ; vrai sinon. Soumis comme le contour vanilla en 26.2 ({@code submitShapeOutline}) : même phase,
	 * avant ou après le terrain translucide selon le bloc visé.
	 */
	public static boolean beforeBlockOutline(LevelRenderContext context, BlockOutlineRenderState outline) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null) {
			return true;
		}
		BlockPos pos = outline.pos();
		BlockState state = minecraft.level.getBlockState(pos);
		VoxelShape shape = union(state);
		if (shape == null) {
			return true;
		}
		BlockPos main = main(state, pos);
		Vec3 camera = context.levelState().cameraRenderState.pos;
		PoseStack poseStack = context.poseStack();
		poseStack.pushPose();
		poseStack.translate(main.getX() - camera.x, main.getY() - camera.y, main.getZ() - camera.z);
		boolean afterTerrain = outline.isTranslucent();
		if (outline.highContrast()) {
			context.submitNodeCollector().submitShapeOutline(poseStack, shape, RenderTypes.secondaryBlockOutline(), HIGH_CONTRAST_BACK, HIGH_CONTRAST_WIDTH,
				afterTerrain);
		}
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		context.submitNodeCollector().submitShapeOutline(poseStack, shape, RenderTypes.lines(), outline.highContrast() ? HIGH_CONTRAST_COLOR : OUTLINE_COLOR,
			width, afterTerrain);
		poseStack.popPose();
		DRAWN.incrementAndGet();
		return false;
	}
}
