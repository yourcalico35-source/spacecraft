package com.spacecraft.client.space.ghost;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.render.LevelEntityExtraction;
import com.spacecraft.client.ship.AttachedRendering;
import com.spacecraft.client.suit.BodyRendering;
import com.spacecraft.client.suit.JetpackPose;
import com.spacecraft.client.suit.SeatedRendering;
import com.spacecraft.client.suit.look.SuitRender;
import com.spacecraft.network.payload.GhostPlayerPayload;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/**
 * Dessin des joueurs fantômes (P6c, étape 12), en deux temps comme les entités du niveau : à {@code END_EXTRACTION}, l'état de
 * rendu de chaque fantôme visible est extrait par {@code EntityRenderDispatcher#extractEntity} sur son {@link RemotePlayer} hors
 * niveau (peau, équipement, animation vanilla), puis ajusté : vaisseau porteur fantôme (vrais pieds sur son pont, corps et tête
 * locaux, modèle tourné par sa pose : donnée {@code SHIP_FRAME}, appliquée par K7), poste occupé (modèle assis, dans le repère du
 * poste si le vaisseau fantôme l'a : {@link SeatedRendering#sitAboard}), accroupi,
 * orientation libre (donnée {@code BODY} de {@link BodyRendering}, appliquée par K7) ; à {@code COLLECT_SUBMITS}, soumission par
 * {@code EntityRenderDispatcher#submit}, relative à la caméra, comme {@code LevelRenderer#submitEntities}. Pas d'ombre portée
 * (projetée sur un monde qui n'est pas le sien). Mesures : images, temps (tests).
 */
final class GhostPlayerRenderer {
	private static List<EntityRenderState> extracted = List.of();

	/** Mesures cumulées (tests) : images avec au moins un joueur fantôme, temps d'extraction (ns), joueurs extraits. */
	static long frames;
	static long extractNanos;
	static long extractedPlayers;
	/** Joueurs fantômes extraits avec l'orientation libre (tests). */
	static long freeOrientationApplied;
	/** Joueurs fantômes extraits assis dans un poste reconnu du vaisseau fantôme (tests). */
	static long seatedAtPost;

	private GhostPlayerRenderer() {
	}

	static void extract(LevelExtractionContext context) {
		// Hors de la fenêtre d'extraction du niveau, explicitement : K6 n'applique pas au RemotePlayer d'un fantôme (hors niveau,
		// dont l'identifiant d'entité peut être celui d'une vraie entité du client) les données de rendu du monde
		// (SHIP_FRAME, BODY) ; decorate() pose celles du fantôme. La fenêtre est aussi fermée par LevelEntityExtraction sur ce
		// même END_EXTRACTION, mais l'ordre entre écouteurs d'un même événement n'est que celui de leur inscription
		// (SpaceCraftClient) : la fermer ici ne dépend plus de cet ordre (sans effet sur le reste : elle est close après cet
		// événement de toute façon).
		LevelEntityExtraction.end();
		ClientLevel level = context.level();
		OptionalInt slice = level == null ? OptionalInt.empty() : SpaceSliceLevels.indexOf(level);
		if (slice.isEmpty() || ClientGhosts.players().isEmpty()) {
			extracted = List.of();
			return;
		}
		long start = System.nanoTime();
		int observerSlice = slice.getAsInt();
		EntityRenderDispatcher dispatcher = Minecraft.getInstance().getEntityRenderDispatcher();
		Camera camera = context.camera();
		Vec3 eye = camera.position();
		Frustum frustum = camera.getCullFrustum();
		float partialTicks = context.deltaTracker().getGameTimeDeltaPartialTick(level.tickRateManager().runsNormally());
		List<EntityRenderState> frame = new ArrayList<>();
		for (GhostPlayer ghost : ClientGhosts.players()) {
			if (!ghost.timeline.ready()) {
				continue;
			}
			RemotePlayer entity = ghost.entity(level);
			ghost.applyTo(entity, observerSlice);
			if (!dispatcher.shouldRender(entity, frustum, eye.x, eye.y, eye.z)) {
				continue;
			}
			EntityRenderState state = dispatcher.extractEntity(entity, partialTicks);
			decorate(ghost, entity, state, partialTicks, observerSlice);
			frame.add(state);
		}
		extracted = List.copyOf(frame);
		extractedPlayers += frame.size();
		extractNanos += System.nanoTime() - start;
	}

	/** Ajustements propres aux fantômes, après l'extraction vanilla. */
	private static void decorate(GhostPlayer ghost, RemotePlayer entity, EntityRenderState state, float partialTicks, int observerSlice) {
		state.shadowPieces.clear();
		GhostPlayer.Pose pose = ghost.timeline.render(partialTicks);
		if (!(state instanceof LivingEntityRenderState living)) {
			return;
		}
		boolean crouching = pose.has(GhostPlayerPayload.CROUCHING);
		if (state instanceof HumanoidRenderState humanoid) {
			humanoid.isCrouching = crouching;
			humanoid.isPassenger = pose.has(GhostPlayerPayload.SEATED);
		}
		if (crouching) {
			living.pose = Pose.CROUCHING;
			living.isDiscrete = true;
		}
		ghost.flight = null;
		if (pose.has(GhostPlayerPayload.SEATED)) {
			JetpackPose.forget(ghost.id);
			living.walkAnimationSpeed = 0.0F;
			// Le fantôme n'a pas de monture : son siège n'est connu que par sa pose, la tenue l'apprend ici (ni sac ni accessoires).
			SuitRender.State suit = state.getData(SuitRender.KEY);
			if (suit != null) {
				state.setData(SuitRender.KEY, suit.seen(suit.cape(), suit.detail(), true));
			}
		}
		boolean framed = false;
		if (pose.has(GhostPlayerPayload.FRAMED) && pose.frame() != null) {
			GhostShip ship = ClientGhosts.ship(pose.frame());
			if (ship != null && ship.timeline.ready()) {
				// Pont du vaisseau fantôme : vrais pieds et modèle tourné par sa pose de rendu (celle de son maillage).
				ShipTransform shipPose = ship.renderPose(partialTicks, observerSlice);
				if (pose.has(GhostPlayerPayload.SEATED) && sitAtPost(entity, living, pose, ship, shipPose)) {
					return;
				}
				Vec3 feet = shipPose.toWorld(new Vec3(pose.localX(), pose.localY(), pose.localZ()));
				state.x = feet.x;
				state.y = feet.y;
				state.z = feet.z;
				living.bodyRot = pose.localYaw();
				living.yRot = 0.0F;
				living.xRot = pose.localPitch();
				if (state.nameTagAttachment != null) {
					state.nameTagAttachment = shipPose.toWorldDir(state.nameTagAttachment);
				}
				Quaterniondc rotation = shipPose.rotation();
				state.setData(AttachedRendering.SHIP_FRAME, new Quaternionf((float) rotation.x(), (float) rotation.y(), (float) rotation.z(),
					(float) rotation.w()));
				framed = true;
			}
		}
		if (pose.has(GhostPlayerPayload.FREE_ORIENTATION) && pose.body() != null && (framed || !pose.has(GhostPlayerPayload.FRAMED))) {
			// Orientation dans le repère où K7 l'applique : celui du vaisseau porteur s'il est dessiné, sinon le monde.
			BodyRendering.applyResolved(living, pose.body(), Mth.clamp(pose.headPitch(), -90.0F, 90.0F), entity.getEyeHeight());
			freeOrientationApplied++;
		}
		if (state instanceof HumanoidRenderState humanoid && !pose.has(GhostPlayerPayload.SEATED)) {
			JetpackPose.applyGhost(ghost.id, humanoid, ghost.flying(), ghost.moved(framed), framed ? pose.frame().hashCode() : -1);
			ghost.flight = state.getData(JetpackPose.KEY);
		}
	}

	/**
	 * Assied le fantôme à son poste comme un vrai pilote ({@link SeatedRendering#sitAboard}) : corps dans le repère du poste et, au poste
	 * de pilotage fermé, pose rentrée et tenue tassée. Faux si aucun poste du vaisseau fantôme n'est à sa place (bloc pas encore reçu).
	 */
	private static boolean sitAtPost(RemotePlayer entity, LivingEntityRenderState living, GhostPlayer.Pose pose, GhostShip ship, ShipTransform shipPose) {
		// Le serveur envoie les pieds, placés sous l'œil du poste à la verticale du monde : on remonte à l'œil.
		float eyeHeight = entity.getEyeHeight(pose.has(GhostPlayerPayload.CROUCHING) ? Pose.CROUCHING : Pose.STANDING);
		Vector3d eye = shipPose.worldDirToLocal(new Vector3d(0.0, eyeHeight, 0.0), new Vector3d()).add(pose.localX(), pose.localY(), pose.localZ());
		BlockPos seat = ship.seatAt(eye);
		if (seat == null) {
			return false;
		}
		SeatedRendering.sitAboard(living, seat, ship.storage.getBlockState(seat), shipPose, pose.yaw(), pose.pitch(), entity.getEyeHeight(Pose.STANDING));
		seatedAtPost++;
		return true;
	}

	static void submit(LevelRenderContext context) {
		List<EntityRenderState> current = extracted;
		if (current.isEmpty()) {
			return;
		}
		frames++;
		EntityRenderDispatcher dispatcher = Minecraft.getInstance().getEntityRenderDispatcher();
		CameraRenderState camera = context.levelState().cameraRenderState;
		Vec3 eye = camera.pos;
		PoseStack poseStack = context.poseStack();
		for (EntityRenderState state : current) {
			dispatcher.submit(state, camera, state.x - eye.x, state.y - eye.y, state.z - eye.z, poseStack, context.submitNodeCollector());
		}
	}
}
