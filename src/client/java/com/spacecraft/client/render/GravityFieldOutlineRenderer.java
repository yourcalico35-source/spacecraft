package com.spacecraft.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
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
import com.spacecraft.space.gravity.GravityPull;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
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
 *
 * <p>Avec elle, une flèche montre dans quel sens il tire (§22) : elle traverse le bloc par son centre, donc reste à l'écran quand on le
 * vise de près, et se voit en transparence là où un bloc la cache. Dans le monde, seule la part vers le bas agit : la flèche vive la
 * montre, le réglage est en gris.
 */
public final class GravityFieldOutlineRenderer {
	private static final int ACTIVE_COLOR = 0xFFB98CFF;
	private static final int INACTIVE_COLOR = 0xFF6B6F78;
	/** Flèche (blocs) : longueur totale, longueur de la pointe, demi-largeurs de la pointe et de la tige. */
	private static final double ARROW_LENGTH = 2.6;
	private static final double HEAD_LENGTH = 0.6;
	private static final double HEAD_HALF = 0.26;
	private static final double SHAFT_HALF = 0.08;
	/** Opacité de la flèche derrière un bloc. */
	private static final int HIDDEN_ALPHA = 0xC0;

	private GravityFieldOutlineRenderer() {
	}

	private record Preview(@Nullable ShipEntity ship, BlockPos pos, int hx, int hy, int hz, GravityPull pull, float strength, boolean active) {
	}

	public static void collect(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null || minecraft.player == null) {
			return;
		}
		Preview preview = preview(minecraft);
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
		for (Arrow arrow : arrows(preview)) {
			arrow(context, poseStack, arrow, arrow.acts() ? color : INACTIVE_COLOR, width);
		}
		poseStack.popPose();
	}

	/** Générateur montré : celui du menu ouvert, sinon celui que vise l'outil de construction. */
	private static @Nullable Preview preview(Minecraft minecraft) {
		Preview preview = fromMenu(minecraft);
		return preview != null ? preview : fromTarget(minecraft);
	}

	/**
	 * Flèche à travers le centre du bloc, de sa queue à sa pointe (axes de la grille, depuis le coin du bloc). {@code acts} : ce qui agit
	 * vraiment, en couleur ; sinon le réglage, en gris.
	 */
	public record Arrow(Vec3 tail, Vec3 tip, boolean acts) {
		private static Arrow toward(Vec3 way, boolean acts) {
			Vec3 middle = new Vec3(0.5, 0.5, 0.5);
			Vec3 half = way.scale(ARROW_LENGTH / 2.0);
			return new Arrow(middle.subtract(half), middle.add(half), acts);
		}
	}

	/** Flèches du générateur montré en ce moment ; aucune s'il n'y en a pas. */
	public static List<Arrow> shownArrows() {
		Minecraft minecraft = Minecraft.getInstance();
		Preview preview = minecraft.level != null && minecraft.player != null ? preview(minecraft) : null;
		return preview == null ? List.of() : arrows(preview);
	}

	/** Flèches de l'attraction : à bord, le réglage ; dans le monde, ce qui agit (droit vers le bas), et le réglage en gris s'il en diffère. */
	private static List<Arrow> arrows(Preview preview) {
		Vec3 set = preview.pull().vector().scale(preview.strength() < 0.0F ? -1.0 : 1.0);
		boolean acts = preview.strength() != 0.0F;
		if (preview.ship() != null || set.y == -1.0) {
			return List.of(Arrow.toward(set, acts));
		}
		Arrow setting = Arrow.toward(set, false);
		return set.y >= 0.0 ? List.of(setting) : List.of(setting, Arrow.toward(new Vec3(0.0, -1.0, 0.0), acts));
	}

	/** Tige carrée, pointe en pyramide, arêtes sombres. */
	private static void arrow(LevelRenderContext context, PoseStack poseStack, Arrow arrow, int color, float width) {
		Vec3 tail = arrow.tail();
		Vec3 tip = arrow.tip();
		Vec3 way = tip.subtract(tail).normalize();
		Vec3 side = (Math.abs(way.y) < 0.9 ? new Vec3(0.0, 1.0, 0.0) : new Vec3(1.0, 0.0, 0.0)).cross(way).normalize();
		Vec3 other = way.cross(side);
		Vec3 neck = tip.subtract(way.scale(HEAD_LENGTH));
		Vec3[] back = square(tail, side, other, SHAFT_HALF);
		Vec3[] front = square(neck, side, other, SHAFT_HALF);
		Vec3[] base = square(neck, side, other, HEAD_HALF);
		// Sans test de profondeur d'abord, puis la partie visible par-dessus.
		int hidden = ARGB.color(HIDDEN_ALPHA, color);
		context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.textBackgroundSeeThrough(),
			(pose, buffer) -> faces(pose, buffer, hidden, back, front, base, tip));
		context.submitNodeCollector().order(1).submitCustomGeometry(poseStack, RenderTypes.debugQuads(),
			(pose, buffer) -> faces(pose, buffer, color, back, front, base, tip));
		int edge = ARGB.scaleRGB(color, 0.45F);
		context.submitNodeCollector().order(2).submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) -> {
			for (int i = 0; i < 4; i++) {
				int next = (i + 1) % 4;
				line(pose, buffer, edge, width, back[i], back[next]);
				line(pose, buffer, edge, width, back[i], front[i]);
				line(pose, buffer, edge, width, base[i], base[next]);
				line(pose, buffer, edge, width, base[i], tip);
			}
		});
	}

	/** Faces de la flèche, tournées vers l'extérieur (le type sans profondeur élimine les faces arrière). */
	private static void faces(PoseStack.Pose pose, VertexConsumer buffer, int color, Vec3[] back, Vec3[] front, Vec3[] base, Vec3 tip) {
		quad(pose, buffer, color, back[0], back[1], back[2], back[3]);
		quad(pose, buffer, color, base[0], base[1], base[2], base[3]);
		for (int i = 0; i < 4; i++) {
			int next = (i + 1) % 4;
			quad(pose, buffer, color, back[i], front[i], front[next], back[next]);
			quad(pose, buffer, color, base[i], tip, tip, base[next]);
		}
	}

	private static Vec3[] square(Vec3 center, Vec3 side, Vec3 other, double half) {
		Vec3 a = side.scale(half);
		Vec3 b = other.scale(half);
		return new Vec3[] {center.add(a).add(b), center.add(a).subtract(b), center.subtract(a).subtract(b), center.subtract(a).add(b)};
	}

	private static void quad(PoseStack.Pose pose, VertexConsumer buffer, int color, Vec3... corners) {
		for (Vec3 corner : corners) {
			buffer.addVertex(pose, (float) corner.x, (float) corner.y, (float) corner.z).setColor(color);
		}
	}

	private static void line(PoseStack.Pose pose, VertexConsumer buffer, int color, float width, Vec3 from, Vec3 to) {
		Vector3f normal = to.subtract(from).toVector3f().normalize();
		buffer.addVertex(pose, (float) from.x, (float) from.y, (float) from.z).setColor(color).setNormal(pose, normal).setLineWidth(width);
		buffer.addVertex(pose, (float) to.x, (float) to.y, (float) to.z).setColor(color).setNormal(pose, normal).setLineWidth(width);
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
			case ACTIVE, ATTENUATED, CANCELLED, NO_EFFECT_OUTSIDE_SHIP, PARTIAL_OUTSIDE_SHIP, PARTIAL_ATTENUATED -> true;
			case OFF, UNPOWERED, NOT_FUNCTIONAL, TOO_MANY_FIELDS -> false;
		};
		return new Preview(ship, target.pos(), menu.halfX(), menu.halfY(), menu.halfZ(), menu.pull(), menu.strength(), active);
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
					return new Preview(hit.ship(), hit.localPos(), spec.hx(), spec.hy(), spec.hz(), spec.pull(), spec.strength(), spec.active());
				}
			}
			return null;
		}
		if (minecraft.hitResult instanceof BlockHitResult blockHit && blockHit.getType() == HitResult.Type.BLOCK
			&& minecraft.level.getBlockEntity(blockHit.getBlockPos()) instanceof GravityGeneratorBlockEntity generator) {
			GravityFieldSpec spec = generator.spec();
			return new Preview(null, blockHit.getBlockPos(), spec.hx(), spec.hy(), spec.hz(), spec.pull(), spec.strength(), spec.active());
		}
		return null;
	}
}
