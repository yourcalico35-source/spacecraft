package com.spacecraft.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.render.ship.ShipOutlineRenderer;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.menu.GravityGeneratorMenu;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.space.gravity.GravityFieldSpec;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Aperçu de la boîte du champ d'un générateur de gravité ({@code LevelRenderEvents.COLLECT_SUBMITS}, P6B_DESIGN §6.4) :
 * tant que son menu est ouvert (cible donnée à l'ouverture, dimensions lues dans le menu), ou quand on vise le bloc avec
 * l'outil de construction en main (spécification connue du client : donnée de mise à jour dans le monde, champs du
 * vaisseau à bord). Lignes ({@code RenderTypes.lines}) dans le repère de la grille : monde, ou pose de rendu du vaisseau.
 */
public final class GravityFieldOutlineRenderer {
	private static final int ACTIVE_COLOR = 0xFFB98CFF;
	private static final int INACTIVE_COLOR = 0xFF6B6F78;

	private GravityFieldOutlineRenderer() {
	}

	private record Preview(@Nullable ShipEntity ship, BlockPos pos, int hx, int hy, int hz, boolean active) {
	}

	public static void collect(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null || minecraft.player == null) {
			return;
		}
		Preview preview = fromMenu(minecraft);
		if (preview == null) {
			preview = fromTarget(minecraft);
		}
		if (preview == null) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		PoseStack poseStack = context.poseStack();
		if (preview.ship() != null) {
			if (!ShipOutlineRenderer.pushBlockFrame(poseStack, preview.ship(), preview.pos(), camera, partialTicks)) {
				return;
			}
		} else {
			poseStack.pushPose();
			poseStack.translate(preview.pos().getX() - camera.x, preview.pos().getY() - camera.y, preview.pos().getZ() - camera.z);
		}
		VoxelShape box = Shapes.create(new AABB(-preview.hx(), -preview.hy(), -preview.hz(), preview.hx() + 1, preview.hy() + 1, preview.hz() + 1));
		int color = preview.active() ? ACTIVE_COLOR : INACTIVE_COLOR;
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) ->
			box.forAllEdges((x1, y1, z1, x2, y2, z2) -> {
				Vector3f normal = new Vector3f((float) (x2 - x1), (float) (y2 - y1), (float) (z2 - z1)).normalize();
				buffer.addVertex(pose, (float) x1, (float) y1, (float) z1).setColor(color).setNormal(pose, normal).setLineWidth(width);
				buffer.addVertex(pose, (float) x2, (float) y2, (float) z2).setColor(color).setNormal(pose, normal).setLineWidth(width);
			}));
		poseStack.popPose();
	}

	/** Menu du générateur ouvert : sa cible et les dimensions réglées (mises à jour à chaque clic). */
	private static @Nullable Preview fromMenu(Minecraft minecraft) {
		if (!(minecraft.player.containerMenu instanceof GravityGeneratorMenu menu)) {
			return null;
		}
		GravityGeneratorMenu.Target target = menu.target();
		ShipEntity ship = null;
		if (target.shipId() >= 0) {
			ship = ShipManager.get(minecraft.level).byId(target.shipId());
			if (ship == null) {
				return null;
			}
		}
		GravityGeneratorBlockEntity.Status status = menu.status();
		// Alimenté et en marche, même sans effet : même couleur que le générateur visé à l'outil ({@code spec.active()}).
		boolean active = switch (status) {
			case ACTIVE, ATTENUATED, CANCELLED, NO_EFFECT_OUTSIDE_SHIP -> true;
			case OFF, UNPOWERED, NOT_FUNCTIONAL, TOO_MANY_FIELDS -> false;
		};
		return new Preview(ship, target.pos(), menu.halfX(), menu.halfY(), menu.halfZ(), active);
	}

	/** Générateur visé avec l'outil de construction en main (ou un raccourci de construction, qui se comporte comme lui). */
	private static @Nullable Preview fromTarget(Minecraft minecraft) {
		if (!(minecraft.player.getMainHandItem().getItem() instanceof ConstructionToolItem)) {
			return null;
		}
		ShipRaycast.Hit hit = ShipTargeting.current();
		if (hit != null) {
			if (!hit.ship().getBlockState(hit.localPos()).is(ModBlocks.GRAVITY_GENERATOR)) {
				return null;
			}
			for (GravityFieldSpec spec : hit.ship().gravityFields().specs()) {
				if (spec.center().equals(hit.localPos())) {
					return new Preview(hit.ship(), hit.localPos(), spec.hx(), spec.hy(), spec.hz(), spec.active());
				}
			}
			return null;
		}
		if (minecraft.hitResult instanceof BlockHitResult blockHit && blockHit.getType() == HitResult.Type.BLOCK
			&& minecraft.level.getBlockEntity(blockHit.getBlockPos()) instanceof GravityGeneratorBlockEntity generator) {
			GravityFieldSpec spec = generator.spec();
			return new Preview(null, blockHit.getBlockPos(), spec.hx(), spec.hy(), spec.hz(), spec.active());
		}
		return null;
	}
}
