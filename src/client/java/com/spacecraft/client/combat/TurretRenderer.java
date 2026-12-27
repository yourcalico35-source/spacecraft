package com.spacecraft.client.combat;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.spacecraft.client.render.ship.ShipPartRenderers;
import com.spacecraft.client.render.ship.ShipRenderState;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretGeometry;
import com.spacecraft.combat.WeaponHolder;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.network.payload.TurretStatePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Têtes de tourelle (P9_DESIGN §8.5, §8.13) : bloc interne {@code turret_head_part} (gatling) ou {@code missile_turret_head_part}
 * (caisson lance-missiles à six tubes) posé sur la face de la monture, tourné de son lacet et de son tangage interpolés
 * ({@link ClientTurrets}). Tourelle de 3 × 3 × 3 cases : deux pièces, la fourche qui ne suit que le lacet, puis les canons ou les paniers
 * qui suivent aussi le tangage ({@link HeadPieces}). Dans le monde, depuis {@code LevelRenderEvents.COLLECT_SUBMITS}
 * (tourelles à moins de {@value #WORLD_RANGE} blocs de la caméra) ; à bord, par le point d'accroche des pièces de vaisseau
 * ({@link ShipPartRenderers}, repère local du vaisseau déjà poussé, même pose que son maillage). Une tête n'est dessinée que
 * sur un socle présent et au-delà du squelette. Repère et pivot communs avec le serveur : {@link TurretGeometry}.
 */
public final class TurretRenderer implements ShipPartRenderers.ShipPartRenderer<List<TurretRenderer.Head>> {
	private static final double WORLD_RANGE = 96.0;

	/** Une tête à dessiner : position de grille et état du socle (case principale), orientation, lumière. */
	public record Head(BlockPos pos, BlockState socle, TurretAim.Angles angles, int light) {
	}

	/** Blocs internes d'une tête : pièce qui ne suit que le lacet (null : aucune), pièce qui suit le lacet et le tangage. */
	record HeadPieces(@Nullable Block yaw, Block pitch) {
		private static final HeadPieces GATLING = new HeadPieces(null, ModBlocks.TURRET_HEAD_PART);
		private static final HeadPieces MISSILE = new HeadPieces(null, ModBlocks.MISSILE_TURRET_HEAD_PART);
		private static final HeadPieces SIZED_GATLING = new HeadPieces(ModBlocks.GATLING_TURRET_YAW_PART, ModBlocks.GATLING_TURRET_PITCH_PART);
		private static final HeadPieces SIZED_MISSILE = new HeadPieces(ModBlocks.MISSILE_TURRET_YAW_PART, ModBlocks.MISSILE_TURRET_PITCH_PART);

		static HeadPieces of(BlockState socle) {
			boolean missile = socle.getBlock() instanceof WeaponHolder holder && holder.kind().firesMissiles();
			if (TurretGeometry.of(socle).sized()) {
				return missile ? SIZED_MISSILE : SIZED_GATLING;
			}
			return missile ? MISSILE : GATLING;
		}
	}

	TurretRenderer() {
	}

	/** Temps client en ticks fractionnaires (même horloge que la réception des états). */
	static double now(ClientLevel level, float partialTicks) {
		return level.getGameTime() + partialTicks;
	}

	/** La tête se dessine-t-elle sur ce bloc : socle de tourelle au-delà du squelette, case principale s'il en a plusieurs ? */
	static boolean carriesHead(BlockState state) {
		return state.getBlock() instanceof WeaponHolder holder && holder.kind().isTurret() && !MultiCellBlock.isSecondary(state)
			&& BuildStage.of(state) != BuildStage.FRAME;
	}

	/**
	 * Case où lire la lumière de la tête : devant la monture ; pour une tourelle de 3 × 3 × 3 cases, au-dessus de l'empreinte, dont les cases
	 * assombrissent un peu la lumière qu'elles laissent passer.
	 */
	static BlockPos lightCell(BlockPos pos, BlockState socle) {
		Vec3 up = TurretGeometry.frame(socle).up();
		return pos.relative(Direction.getApproximateNearest(up), TurretGeometry.of(socle).sized() ? 3 : 1);
	}

	// --- À bord ----------------------------------------------------------------------------------------------------

	@Override
	public @Nullable List<Head> extract(ShipEntity ship, ShipRenderState state, float partialTicks) {
		if (!(ship.level() instanceof ClientLevel level)) {
			return null;
		}
		List<Map.Entry<ClientTurrets.Key, ClientTurrets.State>> turrets = ClientTurrets.of(ship.getId());
		if (turrets.isEmpty()) {
			return null;
		}
		double now = now(level, partialTicks);
		ClientShipState client = ship.getClientExtension() instanceof ClientShipState found ? found : null;
		List<Head> heads = new ArrayList<>(turrets.size());
		for (Map.Entry<ClientTurrets.Key, ClientTurrets.State> entry : turrets) {
			BlockPos pos = entry.getKey().pos();
			BlockState socle = ship.getStorage().getBlockState(pos);
			if (!carriesHead(socle)) {
				continue;
			}
			BlockPos above = lightCell(pos, socle);
			int light = client != null ? client.sectionLight(SectionPos.asLong(SectionPos.blockToSectionCoord(above.getX()),
				SectionPos.blockToSectionCoord(above.getY()), SectionPos.blockToSectionCoord(above.getZ()))) : state.lightCoords;
			heads.add(new Head(pos, socle, entry.getValue().at(now), light));
		}
		return heads.isEmpty() ? null : List.copyOf(heads);
	}

	@Override
	public void submit(List<Head> heads, ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		HeadModels models = new HeadModels();
		for (Head head : heads) {
			poseStack.pushPose();
			poseStack.translate(head.pos().getX(), head.pos().getY(), head.pos().getZ());
			submitHead(poseStack, collector, models, head.socle(), head.angles(), head.light());
			poseStack.popPose();
		}
	}

	/** Modèles des pièces de tête, relus au plus une fois par image (rechargement des ressources suivi). */
	private static final class HeadModels {
		private final Map<Block, List<BlockStateModelPart>> parts = new IdentityHashMap<>();

		List<BlockStateModelPart> of(Block part) {
			return parts.computeIfAbsent(part, WeaponModels::parts);
		}
	}

	// --- Dans le monde ------------------------------------------------------------------------------------------------

	static void collectWorld(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		if (level == null) {
			return;
		}
		List<Map.Entry<ClientTurrets.Key, ClientTurrets.State>> turrets = ClientTurrets.of(TurretStatePayload.WORLD);
		if (turrets.isEmpty()) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		double now = now(level, minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true));
		HeadModels models = new HeadModels();
		PoseStack poseStack = context.poseStack();
		for (Map.Entry<ClientTurrets.Key, ClientTurrets.State> entry : turrets) {
			BlockPos pos = entry.getKey().pos();
			if (Vec3.atCenterOf(pos).distanceToSqr(camera) > WORLD_RANGE * WORLD_RANGE || !level.isLoaded(pos)) {
				continue;
			}
			BlockState socle = level.getBlockState(pos);
			if (!carriesHead(socle)) {
				continue;
			}
			int light = LightCoordsUtil.getLightCoords(level, lightCell(pos, socle));
			if (TurretGeometry.of(socle).sized()) {
				// Un plafond juste au-dessus ne doit pas la noircir : la lumière qui entre dans l'empreinte compte aussi.
				light = LightCoordsUtil.max(light, LightCoordsUtil.getLightCoords(level, pos));
			}
			poseStack.pushPose();
			poseStack.translate(pos.getX() - camera.x, pos.getY() - camera.y, pos.getZ() - camera.z);
			submitHead(poseStack, context.submitNodeCollector(), models, socle, entry.getValue().at(now), light);
			poseStack.popPose();
		}
	}

	// --- Commun ------------------------------------------------------------------------------------------------------

	/**
	 * Tête de la tourelle dont le coin de la case principale est à l'origine de la pile : centre de cette case, rotation vers le repère de
	 * la monture, pivot sur l'axe de la monture ({@link TurretGeometry#pivotHeight}), lacet, pièce de lacet, puis tangage et pièce de
	 * tangage. Modèles décrits dans la case qui suit la case principale, pivot au milieu de cette case en largeur et en profondeur.
	 */
	private static void submitHead(PoseStack poseStack, SubmitNodeCollector collector, HeadModels models, BlockState socle,
		TurretAim.Angles angles, int light) {
		HeadPieces pieces = HeadPieces.of(socle);
		double height = TurretGeometry.of(socle).pivotHeight();
		poseStack.pushPose();
		poseStack.translate(0.5F, 0.5F, 0.5F);
		poseStack.mulPose(mountRotation(TurretGeometry.frame(socle)));
		poseStack.translate(0.0F, (float) (0.5 + height), 0.0F);
		poseStack.mulPose(Axis.YP.rotation((float) -angles.yaw()));
		if (pieces.yaw() != null) {
			poseStack.pushPose();
			poseStack.translate(-0.5F, (float) -height, -0.5F);
			WeaponModels.submit(poseStack, collector, models.of(pieces.yaw()), light);
			poseStack.popPose();
		}
		poseStack.mulPose(Axis.XP.rotation((float) angles.pitch()));
		poseStack.translate(-0.5F, (float) -height, -0.5F);
		WeaponModels.submit(poseStack, collector, models.of(pieces.pitch()), light);
		poseStack.popPose();
	}

	/** Rotation qui amène les axes du modèle (x : droite, y : haut, −z : avant) sur ceux du repère de la monture. */
	static Quaternionf mountRotation(TurretAim.Frame frame) {
		Matrix3f matrix = new Matrix3f(
			(float) frame.right().x, (float) frame.right().y, (float) frame.right().z,
			(float) frame.up().x, (float) frame.up().y, (float) frame.up().z,
			(float) -frame.forward().x, (float) -frame.forward().y, (float) -frame.forward().z);
		return new Quaternionf().setFromNormalized(matrix);
	}
}
