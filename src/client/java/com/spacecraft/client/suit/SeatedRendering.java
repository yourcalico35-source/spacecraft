package com.spacecraft.client.suit;

import com.spacecraft.client.ship.AttachedRendering;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.ship.CockpitBlock;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.math.ShipTransform;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/**
 * Corps d'un joueur assis à un poste de commande rendu dans le repère du poste (COCKPIT_L_DESIGN §4.6, décision D3), au poste de
 * pilotage et au siège de pilotage, à bord d'un vaisseau ({@link ShipEntity}, poste connu du client par sa table des postes) comme
 * sur une grille du monde ({@link WorldSeatEntity}). Appelé par K6 ({@code EntityRendererMixin}), appliqué par K7 comme
 * l'orientation libre ({@link BodyRendering#applyResolved}) :
 * <ul>
 *   <li>corps = orientation de rendu du vaisseau (s'il y en a un) · {@link SeatFrame#rotation} du poste, pivot à l'œil : l'œil ne bouge
 *       pas, le corps suit le poste quelle que soit son orientation ou l'inclinaison du vaisseau ;</li>
 *   <li>à bord, les pieds sont tirés de l'œil du poste par la pose de rendu du vaisseau (comme la caméra du pilote,
 *       {@code PilotView}) : le corps reste dans son poste à toute fraction d'image ; pas d'ombre (elle tomberait sous le vaisseau) ;
 *       éclairage : le plus fort de la lumière du monde et de la lumière interne du vaisseau à l'œil, comme les joueurs qui marchent
 *       à bord ({@link AttachedRendering}) ;</li>
 *   <li>pivot et pieds à la hauteur d'œil debout : accroupi (touche de descente enfoncée, le joueur reste assis un instant), ni le
 *       corps ni le pivot ne bougent ; pas de pose accroupie, pas de joueur retourné (« Dinnerbone », « Grumm »), pas de tremblement
 *       du gel : le corps reste dans son poste ;</li>
 *   <li>tête : regard du joueur (lu sur l'entité) ramené dans le repère du poste (lacet et tangage relatifs). Au poste de pilotage
 *       seulement, son affichage est borné ({@link #clampCockpitHead}) ; la caméra ne l'est pas ;</li>
 *   <li>au poste de pilotage seulement, pose rentrée ({@link #COCKPIT_POSE}, appliquée par le mixin de {@code HumanoidModel}) : la pose
 *       assise vanilla sort du flanc (main à x = 0,25 px, sur la face extérieure des panneaux) ; le modèle et ses textures sont gelés,
 *       la pose est donc bornée pour que tout le corps reste à l'intérieur de la coque (test {@code CockpitBodyClientGameTest}).</li>
 * </ul>
 * Le siège de pilotage, ouvert, garde la pose et la tête vanilla ; seul son repère change (tourné vers le haut ou le bas, le corps
 * suit l'assise au lieu de rester droit dans le monde).
 */
public final class SeatedRendering {
	/** Présente (vraie) sur l'état de rendu d'un pilote assis au poste de pilotage : pose rentrée des bras, des jambes et de la tête. */
	public static final RenderStateDataKey<Boolean> COCKPIT_POSE = RenderStateDataKey.create(() -> "spacecraft:cockpit_pose");

	/** Tangage maximal de la tête affichée vers le haut (degrés). */
	public static final float COCKPIT_HEAD_PITCH_UP = 20.0F;
	/** Tangage maximal de la tête affichée vers le bas (degrés). */
	public static final float COCKPIT_HEAD_PITCH_DOWN = 60.0F;
	/**
	 * Lacet maximal de la tête selon son tangage (degrés, positif vers le bas), interpolé linéairement entre ces points : ±25° du regard
	 * presque droit devant jusqu'à 26° vers le bas, réduit aux extrêmes. Sans cette réduction, les coins de la tête traversent la vitre
	 * latérale (regard 25° de côté et 45° à 60° vers le bas) ou le flanc de la masse arrière (25° de côté et 10° à 20° vers le haut).
	 * Mesuré contre le modèle installé avec au moins 0,25 px de marge ({@code CockpitBodyClientGameTest}).
	 */
	private static final float[] YAW_LIMIT_PITCH = {-20.0F, -8.0F, -4.0F, 26.0F, 44.0F, 60.0F};
	private static final float[] YAW_LIMIT = {13.0F, 18.0F, 25.0F, 25.0F, 20.0F, 18.5F};

	/**
	 * Pose rentrée du poste de pilotage, en px du modèle (avant l'échelle 0,9375 du joueur) et en radians. Bras : épaules rapprochées du
	 * torse de 1,5 px par rapport à leur place de repos (le haut du bras touchait l'appui de vitre et le montant arrière, à 0,25 px du
	 * bord du bloc), bras tendus vers le pupitre et les genoux (−0,75 rad au lieu de −π/5), sans balancement latéral ; le balancement
	 * avant-arrière vanilla reste.
	 */
	public static final float ARM_INSET_PX = 1.5F;
	public static final float ARM_PITCH = -0.75F;
	/** Écart des jambes : π/20 au lieu de π/10 (pointes des pieds à x 0,5 px, dans la coque basse). */
	public static final float LEG_SPLAY = (float) (Math.PI / 20.0);
	/** Tête abaissée de 0,5 px (0,47 px à l'échelle) : son coin avant-haut frôlait le montant du pare-brise, regard 10° de côté et 20° vers le bas. */
	public static final float HEAD_DROP_PX = 0.5F;

	private static final float RIDING_LEG_PITCH = -1.4137167F;
	private static final float RIDING_LEG_ROLL = 0.07853982F;

	private SeatedRendering() {
	}

	/** Garde bon marché (K6) : un joueur assis à un poste d'un vaisseau ou d'une grille du monde. */
	public static boolean has(Entity entity) {
		if (!(entity instanceof Player)) {
			return false;
		}
		Entity vehicle = entity.getVehicle();
		return vehicle instanceof WorldSeatEntity || vehicle instanceof ShipEntity ship && ship.seats().seatOf(entity.getId()) != null;
	}

	public static void apply(Entity entity, EntityRenderState state, float partialTicks) {
		if (!(state instanceof LivingEntityRenderState living)) {
			return;
		}
		Entity vehicle = entity.getVehicle();
		float standingEye = entity.getEyeHeight(Pose.STANDING);
		float yaw = entity.getViewYRot(partialTicks);
		float pitch = entity.getViewXRot(partialTicks);
		if (vehicle instanceof ShipEntity ship) {
			BlockPos seat = ship.seats().seatOf(entity.getId());
			if (seat == null || !(ship.getClientExtension() instanceof ClientShipState shipState) || Double.isNaN(shipState.playbackTick())) {
				return;
			}
			BlockState seatState = ship.getBlockState(seat);
			if (ControlSeat.of(seatState) == null) {
				// Poste retiré sous le joueur (table des postes en retard) : rendu vanilla jusqu'à sa sortie.
				return;
			}
			Vector3d eyeLocal = sitAboard(living, seat, seatState, shipState.renderTransform(partialTicks), yaw, pitch, standingEye);
			int internal = shipState.mesh().blockLight(Mth.floor(eyeLocal.x), Mth.floor(eyeLocal.y), Mth.floor(eyeLocal.z));
			if (internal > 0) {
				state.lightCoords = LightCoordsUtil.max(state.lightCoords, LightCoordsUtil.pack(internal, 0));
			}
		} else if (vehicle instanceof WorldSeatEntity mount && !mount.isRemoved()) {
			BlockState seatState = entity.level().getBlockState(mount.seatPos());
			if (ControlSeat.of(seatState) == null) {
				return;
			}
			// La monture tient l'œil au poste avec la hauteur d'œil courante : accroupi, les pieds montent. Le corps garde sa place.
			state.y += entity.getEyeHeight() - standingEye;
			sit(living, seatState, SeatFrame.rotation(SeatFrame.orientation(seatState), new Quaterniond()), yaw, pitch, standingEye);
		}
	}

	/**
	 * Corps au poste {@code seat} d'un vaisseau en {@code pose} (pose de rendu) : pieds tirés de l'œil du poste, puis {@link #sit}. Sert
	 * aussi aux joueurs fantômes de la tranche voisine, dont le vaisseau n'est pas une entité.
	 *
	 * @param yaw   lacet du regard dans le monde (degrés)
	 * @param pitch tangage du regard dans le monde (degrés)
	 * @return œil du poste, repère du vaisseau
	 */
	public static Vector3d sitAboard(LivingEntityRenderState living, BlockPos seat, BlockState seatState, ShipTransform pose, float yaw, float pitch,
		float standingEye) {
		Vector3d eyeLocal = SeatFrame.eyeLocal(seat, seatState, new Vector3d());
		Vector3d eye = pose.localToWorld(eyeLocal, new Vector3d());
		living.x = eye.x;
		living.y = eye.y - standingEye;
		living.z = eye.z;
		living.shadowPieces.clear();
		sit(living, seatState, SeatFrame.rotation(SeatFrame.orientation(seatState), new Quaterniond()).premul(pose.rotation()), yaw, pitch, standingEye);
		return eyeLocal;
	}

	/** Corps, tête et pose dans le repère {@code frame} (poste → monde) du poste d'état {@code seatState}. */
	private static void sit(LivingEntityRenderState living, BlockState seatState, Quaterniond frame, float yaw, float pitch, float standingEye) {
		// Le corps est déjà dans le repère de rendu (pose du vaisseau comprise) : pas de seconde rotation par le vaisseau.
		living.setData(AttachedRendering.SHIP_FRAME, null);
		living.isUpsideDown = false;
		living.isFullyFrozen = false;
		if (living instanceof HumanoidRenderState humanoid) {
			humanoid.isCrouching = false;
		}
		boolean cockpit = seatState.getBlock() instanceof CockpitBlock;
		float[] head = headInSeat(frame, yaw, pitch);
		if (cockpit) {
			clampCockpitHead(head);
			living.setData(COCKPIT_POSE, Boolean.TRUE);
		}
		Quaternionf body = new Quaternionf((float) frame.x, (float) frame.y, (float) frame.z, (float) frame.w);
		BodyRendering.applyResolved(living, body, head[0], head[1], standingEye);
	}

	/**
	 * Regard monde (lacet et tangage vanilla, degrés) ramené dans le repère du poste de rotation {@code frame} (poste → monde ; avant
	 * {@code −Z}, droite {@code +X}) : {@code {lacet, tangage}}, lacet positif vers la droite, tangage positif vers le bas, comme
	 * {@code LivingEntityRenderState#yRot} et {@code xRot}.
	 */
	public static float[] headInSeat(Quaterniond frame, float worldYaw, float worldPitch) {
		double yaw = Math.toRadians(worldYaw);
		double pitch = Math.toRadians(worldPitch);
		Vector3d look = new Vector3d(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
		new Quaterniond(frame).conjugate().transform(look);
		float relativeYaw = (float) Math.toDegrees(Math.atan2(look.x, -look.z));
		float relativePitch = (float) Math.toDegrees(-Math.asin(Mth.clamp(look.y, -1.0, 1.0)));
		return new float[] {relativeYaw, relativePitch};
	}

	/** Borne l'affichage de la tête au poste de pilotage ({@code head = {lacet, tangage}}, modifié) : tangage, puis lacet selon le tangage. */
	public static void clampCockpitHead(float[] head) {
		float pitch = Mth.clamp(head[1], -COCKPIT_HEAD_PITCH_UP, COCKPIT_HEAD_PITCH_DOWN);
		float limit = cockpitYawLimit(pitch);
		head[0] = Mth.clamp(head[0], -limit, limit);
		head[1] = pitch;
	}

	/** Lacet maximal de la tête affichée au poste de pilotage pour le tangage {@code pitch} (degrés, borné à [−20°, 60°]). */
	public static float cockpitYawLimit(float pitch) {
		float p = Mth.clamp(pitch, YAW_LIMIT_PITCH[0], YAW_LIMIT_PITCH[YAW_LIMIT_PITCH.length - 1]);
		for (int i = 1; i < YAW_LIMIT_PITCH.length; i++) {
			if (p <= YAW_LIMIT_PITCH[i]) {
				float t = (p - YAW_LIMIT_PITCH[i - 1]) / (YAW_LIMIT_PITCH[i] - YAW_LIMIT_PITCH[i - 1]);
				return Mth.lerp(t, YAW_LIMIT[i - 1], YAW_LIMIT[i]);
			}
		}
		return YAW_LIMIT[YAW_LIMIT.length - 1];
	}

	/**
	 * Pose rentrée du poste de pilotage (fin de {@code HumanoidModel#setupAnim}, corps, armure et objet tenu compris, puisque tous
	 * relisent ces parties) : remplace la pose des bras et leur place, resserre les jambes et abaisse la tête. Un objet utilisé (arc,
	 * bouclier...) et le coup de bras ({@code setupAttackAnimation} : torsion du torse, épaules avancées ou reculées) n'ont aucun effet
	 * visible au poste : torse droit, épaules à leur place de repos rentrée, mains vers les commandes. Garde : donnée
	 * {@link #COCKPIT_POSE}.
	 */
	public static void poseCockpit(HumanoidModel<?> model, HumanoidRenderState state) {
		float bob = Mth.sin(state.ageInTicks * 0.067F) * 0.05F;
		model.body.yRot = 0.0F;
		placeArm(model.rightArm, ARM_INSET_PX);
		placeArm(model.leftArm, -ARM_INSET_PX);
		model.rightArm.xRot = ARM_PITCH + bob;
		model.leftArm.xRot = ARM_PITCH - bob;
		model.rightArm.yRot = 0.0F;
		model.leftArm.yRot = 0.0F;
		model.rightArm.zRot = 0.0F;
		model.leftArm.zRot = 0.0F;
		model.rightLeg.xRot = RIDING_LEG_PITCH;
		model.leftLeg.xRot = RIDING_LEG_PITCH;
		model.rightLeg.yRot = LEG_SPLAY;
		model.leftLeg.yRot = -LEG_SPLAY;
		model.rightLeg.zRot = RIDING_LEG_ROLL;
		model.leftLeg.zRot = -RIDING_LEG_ROLL;
		model.head.y += HEAD_DROP_PX;
	}

	/** Épaule à sa place de repos (pose initiale de la partie), rapprochée du torse de {@code inset} px vers {@code +x}. */
	private static void placeArm(ModelPart arm, float inset) {
		arm.x = arm.getInitialPose().x() + inset;
		arm.z = arm.getInitialPose().z();
	}
}
