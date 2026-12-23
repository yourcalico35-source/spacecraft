package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.render.armor.ArmorShapeOutlines;
import com.spacecraft.client.render.multicell.MultiCellOutlines;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ShipBreakController;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.math.ShipTransform;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3dc;

/**
 * Contour du bloc de vaisseau visé et fissures des blocs en cours de casse ({@code LevelRenderEvents.COLLECT_SUBMITS}) :
 * même pose de rendu que le maillage du vaisseau ({@link ClientShipState#renderTransform}), donc collés au bloc même s'il
 * tourne. Le contour vanilla n'est pas dessiné : la cible vanilla est un « raté » ({@link ShipTargeting}). Fissures dessinées à
 * moins de {@value #CRACK_RENDER_DISTANCE} blocs de la caméra seulement, vaisseaux les plus proches d'abord, au plus
 * {@value #MAX_RENDERED_CRACKS} par image (revue du chantier vanilla-armor, I1 : l'usure de bord ne s'efface jamais).
 */
public final class ShipOutlineRenderer {
	/** Couleur du contour vanilla (noir, alpha 0,4). */
	private static final int OUTLINE_COLOR = ARGB.black(102);
	/** Tirage des parties du modèle d'une fissure (thread de rendu). */
	private static final RandomSource CRACK_RANDOM = RandomSource.createThreadLocalInstance(0L);
	/** Distance de dessin d'une fissure (blocs) ; vanilla : 32. */
	private static final double CRACK_RENDER_DISTANCE = 48.0;
	/** Fissures soumises au plus par image. */
	private static final int MAX_RENDERED_CRACKS = 512;

	private ShipOutlineRenderer() {
	}

	public static void collect(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null || ShipManager.get(minecraft.level).size() == 0) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		ShipRaycast.Hit hit = ShipTargeting.current();
		if (hit != null && !minecraft.gui.hud.isHidden()) {
			submitOutline(context, hit.ship(), hit.localPos(), camera, partialTicks, minecraft);
		}
		submitCracks(context, camera, partialTicks, minecraft);
	}

	/** Fissures proches de la caméra : vaisseaux fissurés à portée, du plus proche au plus lointain, jusqu'au plafond de l'image. */
	private static void submitCracks(LevelRenderContext context, Vec3 camera, float partialTicks, Minecraft minecraft) {
		IntSet cracked = ShipBreakController.crackedShips();
		if (cracked.isEmpty()) {
			return;
		}
		double maxSqr = CRACK_RENDER_DISTANCE * CRACK_RENDER_DISTANCE;
		ShipManager ships = ShipManager.get(minecraft.level);
		List<ShipEntity> near = new ArrayList<>();
		for (int shipId : cracked) {
			ShipEntity ship = ships.byId(shipId);
			if (ship != null && !ship.isRemoved() && ship.getWorldBounds().distanceToSqr(camera) <= maxSqr) {
				near.add(ship);
			}
		}
		near.sort(Comparator.comparingDouble(ship -> ship.getWorldBounds().distanceToSqr(camera)));
		int[] budget = {MAX_RENDERED_CRACKS};
		for (ShipEntity ship : near) {
			if (budget[0] <= 0) {
				return;
			}
			Vec3 cameraLocal = ship.getTransform().toLocal(camera);
			ShipBreakController.forEachCrack(ship.getId(), (local, stage) -> {
				if (budget[0] > 0 && local.distToCenterSqr(cameraLocal) <= maxSqr) {
					budget[0]--;
					submitCrack(context, ship, local, stage, camera, partialTicks, minecraft);
				}
			});
		}
	}

	/**
	 * Pile de transformation du bloc local {@code local} : pose de rendu, relative à la caméra (aussi l'aperçu fantôme de
	 * l'outil de construction, P4). Faux, et rien d'empilé, si le vaisseau n'a pas encore de pose client.
	 */
	public static boolean pushBlockFrame(PoseStack poseStack, ShipEntity ship, BlockPos local, Vec3 camera, float partialTicks) {
		if (!(ship.getClientExtension() instanceof ClientShipState state)) {
			return false;
		}
		ShipTransform pose = state.renderTransform(partialTicks);
		Vector3dc position = pose.position();
		Quaterniondc rotation = pose.rotation();
		Vector3dc center = pose.centerOfMass();
		poseStack.pushPose();
		poseStack.translate(position.x() - camera.x, position.y() - camera.y, position.z() - camera.z);
		poseStack.mulPose(new Quaternionf((float) rotation.x(), (float) rotation.y(), (float) rotation.z(), (float) rotation.w()));
		poseStack.translate(local.getX() - center.x(), local.getY() - center.y(), local.getZ() - center.z());
		return true;
	}

	private static void submitOutline(LevelRenderContext context, ShipEntity ship, BlockPos local, Vec3 camera, float partialTicks, Minecraft minecraft) {
		BlockState state = ship.getBlockState(local);
		VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, local);
		if (shape.isEmpty()) {
			return;
		}
		PoseStack poseStack = context.poseStack();
		VoxelShape union = MultiCellOutlines.union(state);
		if (union != null) {
			// Bloc à empreinte (MULTICELL_DESIGN) : contour d'un seul tenant, union de ses cases, repère de sa case principale.
			if (!pushBlockFrame(poseStack, ship, MultiCellOutlines.main(state, local), camera, partialTicks)) {
				return;
			}
			float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
			context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) ->
				MultiCellOutlines.emit(pose, buffer, union, OUTLINE_COLOR, width));
			poseStack.popPose();
			return;
		}
		if (!pushBlockFrame(poseStack, ship, local, camera, partialTicks)) {
			return;
		}
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		float[] exact = ArmorShapeOutlines.edges(state);
		if (exact != null) {
			// Forme d'armure : arêtes exactes du polyèdre, pas les marches de sa forme voxel.
			context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) ->
				ArmorShapeOutlines.emit(pose, buffer, exact, OUTLINE_COLOR, width));
			poseStack.popPose();
			return;
		}
		context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) ->
			shape.forAllEdges((x1, y1, z1, x2, y2, z2) -> {
				Vector3f normal = new Vector3f((float) (x2 - x1), (float) (y2 - y1), (float) (z2 - z1)).normalize();
				buffer.addVertex(pose, (float) x1, (float) y1, (float) z1).setColor(OUTLINE_COLOR).setNormal(pose, normal).setLineWidth(width);
				buffer.addVertex(pose, (float) x2, (float) y2, (float) z2).setColor(OUTLINE_COLOR).setNormal(pose, normal).setLineWidth(width);
			}));
		poseStack.popPose();
	}

	private static void submitCrack(LevelRenderContext context, ShipEntity ship, BlockPos local, int stage, Vec3 camera, float partialTicks,
		Minecraft minecraft) {
		BlockState state = ship.getBlockState(local);
		if (state.isAir() || state.getRenderShape() != RenderShape.MODEL) {
			return;
		}
		PoseStack poseStack = context.poseStack();
		if (!pushBlockFrame(poseStack, ship, local, camera, partialTicks)) {
			return;
		}
		BlockStateModel model = minecraft.getModelManager().getBlockStateModelSet().get(state);
		long seed = state.getSeed(ship.getSeedOrigin().offset(local));
		// 26.2 : les parties du modèle sont tirées avant la soumission (comme LevelRenderer#submitBlockDestroyAnimation), avec la même
		// graine que le tirage fait en 26.1 par BlockFeatureRenderer. Liste locale (la soumission en fait sa copie) : rien ne reste
		// d'un tirage interrompu pour la fissure suivante.
		CRACK_RANDOM.setSeed(seed);
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(CRACK_RANDOM, parts);
		context.submitNodeCollector().submitBreakingBlockModel(poseStack, parts, stage);
		poseStack.popPose();
	}
}
