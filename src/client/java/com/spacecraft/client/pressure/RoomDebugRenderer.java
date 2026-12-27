package com.spacecraft.client.pressure;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.client.render.ship.ShipOutlineRenderer;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.network.payload.RoomDebugPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Dessin de la superposition de débogage des pièces (P7_DESIGN §11.2) :
 * <ul>
 *   <li>faces translucides dans {@code LevelRenderEvents.COLLECT_SUBMITS}, par {@code submitCustomGeometry} et
 *       {@code RenderTypes.debugQuads()} (position et couleur, mélange translucide, sans écriture de profondeur ni élimination
 *       des faces arrière) ; monde : relatif à la caméra ; vaisseau : même pose de rendu que son maillage
 *       ({@link ShipOutlineRenderer#pushBlockFrame}), sommets en coordonnées locales, donc collés aux blocs même en rotation ;</li>
 *   <li>étiquettes « #12 · 87 % · 312 m³ » par {@link Gizmos#billboardText} dans {@code BEFORE_GIZMOS} ;</li>
 *   <li>brèches : cube orange et « Brèche : x y z → x y z » (case intérieure, case extérieure, en coordonnées du monde même à
 *       bord, celles du F3), au même endroit. Étiquettes et brèches sont toujours au premier plan : elles se voient à travers
 *       les parois, une brèche étant le plus souvent derrière l'une d'elles.</li>
 * </ul>
 */
public final class RoomDebugRenderer {
	private static final double BREACH_HALF = 0.22;
	private static final int BREACH_COLOR = 0xFFFF6A1A;
	private static final int BREACH_TEXT_COLOR = 0xFFFFE6D0;
	private static final GizmoStyle BREACH_STYLE = GizmoStyle.strokeAndFill(BREACH_COLOR, 2.5F, 0xA0FF6A1A);

	private RoomDebugRenderer() {
	}

	public static void collect(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		if (ClientRoomDebug.isEmpty() || minecraft.level == null) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		PoseStack poseStack = context.poseStack();
		for (Int2ObjectMap.Entry<Int2ObjectOpenHashMap<ClientRoomDebug.ClientRoom>> host : ClientRoomDebug.hosts()) {
			if (host.getIntKey() == RoomDebugPayload.WORLD) {
				poseStack.pushPose();
				poseStack.translate(-camera.x, -camera.y, -camera.z);
			} else {
				ShipEntity ship = ShipManager.get(minecraft.level).byId(host.getIntKey());
				if (ship == null || ship.isRemoved() || !ShipOutlineRenderer.pushBlockFrame(poseStack, ship, BlockPos.ZERO, camera, partialTicks)) {
					continue;
				}
			}
			Int2ObjectOpenHashMap<ClientRoomDebug.ClientRoom> rooms = host.getValue();
			context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.debugQuads(), (pose, buffer) -> {
				for (ClientRoomDebug.ClientRoom room : rooms.values()) {
					emit(pose, buffer, room.faces(), room.color());
				}
			});
			poseStack.popPose();
		}
	}

	private static void emit(PoseStack.Pose pose, VertexConsumer buffer, float[] vertices, int color) {
		for (int i = 0; i + 2 < vertices.length; i += 3) {
			buffer.addVertex(pose, vertices[i], vertices[i + 1], vertices[i + 2]).setColor(color);
		}
	}

	/** Étiquettes des pièces, au-dessus de leur boîte, et brèches (collecteur de gizmos de l'image). */
	public static void labels(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		if (ClientRoomDebug.isEmpty() || minecraft.level == null) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		for (Int2ObjectMap.Entry<Int2ObjectOpenHashMap<ClientRoomDebug.ClientRoom>> host : ClientRoomDebug.hosts()) {
			ClientShipState ship = null;
			if (host.getIntKey() != RoomDebugPayload.WORLD) {
				ShipEntity entity = ShipManager.get(minecraft.level).byId(host.getIntKey());
				if (entity == null || !(entity.getClientExtension() instanceof ClientShipState state)) {
					continue;
				}
				ship = state;
			}
			for (ClientRoomDebug.ClientRoom room : host.getValue().values()) {
				Vec3 position = position(room.center(), ship, partialTicks);
				Gizmos.billboardText(label(room), position, TextGizmo.Style.forColorAndCentered(ClientRoomDebug.labelColor(room)).withScale(0.75F))
					.setAlwaysOnTop();
				for (ClientRoomDebug.Breach breach : room.breaches()) {
					Vec3 inside = position(breach.inside(), ship, partialTicks);
					Vec3 outside = position(breach.outside(), ship, partialTicks);
					Vec3 middle = inside.lerp(outside, 0.5);
					Gizmos.cuboid(AABB.ofSize(middle, 2.0 * BREACH_HALF, 2.0 * BREACH_HALF, 2.0 * BREACH_HALF), BREACH_STYLE).setAlwaysOnTop();
					// Taille constante à l'écran au-delà de quelques blocs : la position se lit aussi de loin.
					float scale = (float) Math.max(0.4, middle.distanceTo(camera) * 0.08);
					Gizmos.billboardText(I18n.get("pressure.spacecraft.breach", coordinates(inside), coordinates(outside)),
						middle.add(0.0, BREACH_HALF + 0.5 * scale, 0.0), TextGizmo.Style.forColorAndCentered(BREACH_TEXT_COLOR).withScale(scale)).setAlwaysOnTop();
				}
			}
		}
	}

	private static Vec3 position(Vec3 local, @Nullable ClientShipState ship, float partialTicks) {
		return ship == null ? local : ship.renderTransform(partialTicks).toWorld(local);
	}

	private static String coordinates(Vec3 center) {
		BlockPos pos = BlockPos.containing(center);
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	/** « #12 · 87 % · 312 m³ », « #12 · fuite · 40 m³ », « #12 · attente ». */
	static String label(ClientRoomDebug.ClientRoom room) {
		RoomDebugPayload.RoomView view = room.view();
		String state = switch (room.status()) {
			case SEALED -> PowerFormat.percent(view.level());
			case LEAKING -> "!";
			case PENDING -> "…";
		};
		return String.format(Locale.ROOT, "#%d · %s · %d m³", view.id(), state, view.volume());
	}
}
