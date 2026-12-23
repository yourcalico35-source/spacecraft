package com.spacecraft.client.combat;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.spacecraft.client.render.ship.ShipPartRenderers;
import com.spacecraft.client.render.ship.ShipRenderState;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretBlock;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.WeaponKind;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.TurretStatePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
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
 * ({@link ClientTurrets}). Dans le monde, depuis {@code LevelRenderEvents.COLLECT_SUBMITS}
 * (tourelles à moins de {@value #WORLD_RANGE} blocs de la caméra) ; à bord, par le point d'accroche des pièces de vaisseau
 * ({@link ShipPartRenderers}, repère local du vaisseau déjà poussé, même pose que son maillage). Une tête n'est dessinée que
 * sur un socle présent et au-delà du squelette. Repère commun avec le serveur : {@link TurretAim.Frame} (face de pose et roulis du
 * socle, {@link #frame}).
 */
public final class TurretRenderer implements ShipPartRenderers.ShipPartRenderer<List<TurretRenderer.Head>> {
	private static final double WORLD_RANGE = 96.0;

	/** Une tête à dessiner : position de grille, repère de la monture, bloc interne du modèle, orientation, lumière. */
	public record Head(BlockPos pos, TurretAim.Frame frame, Block part, TurretAim.Angles angles, int light) {
	}

	TurretRenderer() {
	}

	/** Temps client en ticks fractionnaires (même horloge que la réception des états). */
	static double now(ClientLevel level, float partialTicks) {
		return level.getGameTime() + partialTicks;
	}

	/** La tête se dessine-t-elle sur ce bloc (socle de tourelle au-delà du squelette) ? Monture, ou null. */
	static @Nullable Direction mount(BlockState state) {
		if (!(state.getBlock() instanceof TurretBlock) || BuildStage.of(state) == BuildStage.FRAME) {
			return null;
		}
		return SEBlock.facing(state);
	}

	/** Repère de la monture d'un socle de tourelle : face de pose et roulis (comme {@code TurretBlockEntity#frame}). */
	static TurretAim.Frame frame(BlockState state) {
		return TurretAim.Frame.of(SEBlock.facing(state), FacingRollBlock.roll(state));
	}

	/** Bloc interne du modèle de la tête de ce socle de tourelle : tête gatling, ou caisson lance-missiles. */
	static Block headPart(BlockState state) {
		return state.getBlock() instanceof TurretBlock turret && turret.kind() == WeaponKind.MISSILE_TURRET ? ModBlocks.MISSILE_TURRET_HEAD_PART
			: ModBlocks.TURRET_HEAD_PART;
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
			Direction mount = mount(socle);
			if (mount == null) {
				continue;
			}
			BlockPos above = pos.relative(mount);
			int light = client != null ? client.sectionLight(SectionPos.asLong(SectionPos.blockToSectionCoord(above.getX()),
				SectionPos.blockToSectionCoord(above.getY()), SectionPos.blockToSectionCoord(above.getZ()))) : state.lightCoords;
			heads.add(new Head(pos, frame(socle), headPart(socle), entry.getValue().at(now), light));
		}
		return heads.isEmpty() ? null : List.copyOf(heads);
	}

	@Override
	public void submit(List<Head> heads, ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		HeadModels models = new HeadModels();
		for (Head head : heads) {
			poseStack.pushPose();
			poseStack.translate(head.pos().getX(), head.pos().getY(), head.pos().getZ());
			submitHead(poseStack, collector, models.of(head.part()), head.frame(), head.angles(), head.light());
			poseStack.popPose();
		}
	}

	/** Parties des deux modèles de tête, relues au plus une fois par image (rechargement des ressources suivi). */
	private static final class HeadModels {
		private @Nullable List<BlockStateModelPart> gatling;
		private @Nullable List<BlockStateModelPart> missile;

		List<BlockStateModelPart> of(Block part) {
			if (part == ModBlocks.MISSILE_TURRET_HEAD_PART) {
				if (missile == null) {
					missile = WeaponModels.parts(part);
				}
				return missile;
			}
			if (gatling == null) {
				gatling = WeaponModels.parts(ModBlocks.TURRET_HEAD_PART);
			}
			return gatling;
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
			Direction mount = mount(socle);
			if (mount == null) {
				continue;
			}
			int light = LightCoordsUtil.getLightCoords(level, pos.relative(mount));
			poseStack.pushPose();
			poseStack.translate(pos.getX() - camera.x, pos.getY() - camera.y, pos.getZ() - camera.z);
			submitHead(poseStack, context.submitNodeCollector(), models.of(headPart(socle)), frame(socle), entry.getValue().at(now), light);
			poseStack.popPose();
		}
	}

	// --- Commun ------------------------------------------------------------------------------------------------------

	/**
	 * Tête de la tourelle dont le coin du socle est à l'origine de la pile : centre du socle, rotation vers le repère de la
	 * monture, pivot à {@code 0,5 + PIVOT_HEIGHT} sur l'axe de la monture, lacet puis tangage, modèle ramené à son pivot
	 * (8, 5, 8)/16 (les deux modèles de tête ont le même pivot).
	 */
	static void submitHead(PoseStack poseStack, SubmitNodeCollector collector, List<BlockStateModelPart> parts, TurretAim.Frame frame,
		TurretAim.Angles angles, int light) {
		poseStack.pushPose();
		poseStack.translate(0.5F, 0.5F, 0.5F);
		poseStack.mulPose(mountRotation(frame));
		poseStack.translate(0.0F, (float) (0.5 + TurretBlockEntity.PIVOT_HEIGHT), 0.0F);
		poseStack.mulPose(Axis.YP.rotation((float) -angles.yaw()));
		poseStack.mulPose(Axis.XP.rotation((float) angles.pitch()));
		poseStack.translate(-0.5F, (float) -TurretBlockEntity.PIVOT_HEIGHT, -0.5F);
		WeaponModels.submit(poseStack, collector, parts, light);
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
