package com.spacecraft.client.suit;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.ship.AttachedRendering;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.survival.look.SuitStatus;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Pose de vol au jetpack, avec ou sans tenue (docs/SUIT_LOOK_DESIGN.md §5), d'après l'addon SpaceCraft Suit de Maxou : le corps penche
 * dans le sens du mouvement et se balance doucement à l'arrêt, les jambes pendent, les bras s'écartent, les jambes se tendent avant de se
 * poser. Affichage seulement : ni la vitesse, ni les commandes, ni la caméra, ni la boîte de collision ne changent.
 *
 * <ul>
 *   <li>K6 ({@link #apply}) : pendant l'extraction du niveau seulement (jamais la poupée d'inventaire ni l'aperçu des tenues), après
 *       l'orientation du vaisseau et l'orientation libre. La vitesse est celle du repère où le modèle est dessiné : à bord, celle
 *       du joueur par rapport au vaisseau.</li>
 *   <li>K10 ({@link #lean}) : tout le modèle penche autour du milieu du corps, donc la tenue, l'armure et les objets tenus avec lui.</li>
 *   <li>K9 ({@link #pose}) : bras, jambes et tête, par-dessus la pose de Minecraft.</li>
 * </ul>
 * En orientation libre, le corps entier est déjà orienté ({@link BodyRendering#BODY}) : seuls les bras et les jambes bougent, moins fort.
 * Thread de rendu.
 */
public final class JetpackPose {
	/** Pose de vol de l'image, absente d'un joueur qui ne vole pas. */
	public static final RenderStateDataKey<FlightMotion.Pose> KEY = RenderStateDataKey.create(() -> "spacecraft:jetpack_pose");

	/** Hauteur à partir de laquelle on se prépare à se poser, en blocs. */
	private static final double LANDING_HEIGHT = 2.5;
	/** Hauteur du point autour duquel le corps penche : le milieu du joueur, en blocs. */
	private static final float PIVOT = 0.9F;
	/** Inclinaison (degrés) à partir de laquelle le corps ne se balance plus. */
	private static final float CALM_LEAN = 16.0F;
	/** Ticks sans être dessiné avant d'oublier un joueur (parti, trop loin, hors de la vue). */
	private static final int FORGET_AFTER = 100;

	/**
	 * Ticks en l'air avant de prendre la pose : posé avec le jetpack allumé, le joueur quitte et retouche le sol d'un tick à l'autre (le jetpack
	 * annule la gravité dès qu'il ne le touche plus).
	 */
	private static final int GROUND_MEMORY = 4;

	private static final Map<UUID, Flight> FLIGHTS = new HashMap<>();
	private static int tick;
	/** Dernier tick où le joueur local touchait le sol. */
	private static int groundedAt;
	/** Recherches du sol (tests : une par tick et par joueur qui descend, au plus). */
	public static int groundChecks;

	private JetpackPose() {
	}

	/** Un joueur en vol, ou qui vient de se poser. */
	private static final class Flight {
		private final FlightMotion motion;
		private long last = System.nanoTime();
		private int seen;
		private int groundTick = -1;
		private float ground;

		Flight(boolean free) {
			motion = new FlightMotion(free);
		}
	}

	public static void initialize() {
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			tick++;
			if (client.player != null && client.player.onGround()) {
				groundedAt = tick;
			}
			if (tick % FORGET_AFTER == 0) {
				FLIGHTS.values().removeIf(flight -> tick - flight.seen > FORGET_AFTER);
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(FLIGHTS::clear));
	}

	// --- Extraction ----------------------------------------------------------------------------------

	/** Pose de vol de ce joueur du niveau, posée sur son état de rendu s'il vole ou vient de se poser. */
	public static void apply(Player player, EntityRenderState state) {
		boolean flying = flying(player);
		if (!flying && !known(player.getUUID()) || !(state instanceof HumanoidRenderState humanoid)) {
			return;
		}
		if (player.isPassenger() || player.isFallFlying() || player.isSwimming() || player.isVisuallySwimming() || player.isAutoSpinAttack()
			|| player.isSleeping() || player.isSpectator() || !player.isAlive()) {
			// Une autre pose prend le corps (ramper compris, qui n'est nager qu'à l'écran) : celle du vol s'efface d'un coup.
			forget(player.getUUID());
			return;
		}
		boolean free = state.getData(BodyRendering.BODY) != null;
		Flight flight = flight(player.getUUID(), free);
		ShipAttachment attachment = ShipAttachable.of(player);
		if (flying && !free && flight.motion.descending() && flight.groundTick != player.tickCount) {
			flight.groundTick = player.tickCount;
			flight.ground = groundCloseness(player, attachment);
		} else if (!flight.motion.descending()) {
			flight.ground = 0.0F;
		}
		double x = 0.0;
		double y = 0.0;
		double z = 0.0;
		if (attachment == null) {
			x = player.getX() - player.xo;
			y = player.getY() - player.yo;
			z = player.getZ() - player.zo;
		} else if (state.getData(AttachedRendering.SHIP_FRAME) != null) {
			x = attachment.curFeet.x - attachment.prevFeet.x;
			y = attachment.curFeet.y - attachment.prevFeet.y;
			z = attachment.curFeet.z - attachment.prevFeet.z;
		}
		follow(flight, player.getUUID(), humanoid, flying, x, y, z, attachment == null ? -1 : attachment.shipId);
	}

	/**
	 * Le même calcul pour un joueur fantôme de la tranche voisine, qui n'est pas une entité du niveau : ni recherche du sol, ni attache.
	 *
	 * @param moved   déplacement du dernier tick, dans le repère où le modèle est dessiné
	 * @param inFrame repère de ce déplacement : −1 pour le monde, sinon un nombre propre au vaisseau
	 */
	public static void applyGhost(UUID id, HumanoidRenderState state, boolean flying, Vec3 moved, int inFrame) {
		if (flying || known(id)) {
			follow(flight(id, state.getData(BodyRendering.BODY) != null), id, state, flying, moved.x, moved.y, moved.z, inFrame);
		}
	}

	/** Une autre pose prend le corps de ce joueur : rien du vol n'en reste. */
	public static void forget(UUID id) {
		if (!FLIGHTS.isEmpty()) {
			FLIGHTS.remove(id);
		}
	}

	/** Ce joueur vole, ou son vol n'est pas encore effacé. */
	public static boolean known(UUID id) {
		return !FLIGHTS.isEmpty() && FLIGHTS.containsKey(id);
	}

	private static Flight flight(UUID id, boolean free) {
		Flight flight = FLIGHTS.computeIfAbsent(id, unknown -> new Flight(free));
		flight.seen = tick;
		return flight;
	}

	/** Pour soi, sans attendre le serveur ; pour les autres, d'après lui ({@code SuitService#jetpackFlying}). */
	private static boolean flying(Player player) {
		if (player instanceof LocalPlayer local) {
			return ClientSuit.jetpackUsable(local) && (tick - groundedAt > GROUND_MEMORY || FreeOrientation.isFree());
		}
		Byte status = player.getAttached(ModAttachments.SUIT_STATUS);
		return status != null && SuitStatus.flying(status);
	}

	/** Avance le mouvement d'une image avec ce déplacement (blocs par tick, repère de rendu), puis pose le résultat sur l'état. */
	private static void follow(Flight flight, UUID id, HumanoidRenderState state, boolean flying, double x, double y, double z, int inFrame) {
		long now = System.nanoTime();
		float seconds = (now - flight.last) / 1.0E9F;
		flight.last = now;
		BodyRendering.BodyRender body = state.getData(BodyRendering.BODY);
		if (body != null) {
			// Repère du modèle : l'avant en +z, la droite en −x.
			Vector3f moved = body.rotation().transformInverse(new Vector3f((float) x, (float) y, (float) z));
			flight.motion.advance(flying, true, moved.z, moved.y, -moved.x, 0.0F, inFrame, 0.0F, seconds);
		} else {
			float yaw = state.bodyRot * Mth.DEG_TO_RAD;
			float forward = (float) (-x * Mth.sin(yaw) + z * Mth.cos(yaw));
			float right = (float) (-x * Mth.cos(yaw) - z * Mth.sin(yaw));
			flight.motion.advance(flying, false, forward, (float) y, right, state.bodyRot, inFrame, flight.ground, seconds);
		}
		if (!flying && flight.motion.settled()) {
			FLIGHTS.remove(id);
			return;
		}
		// Chacun son balancement : deux joueurs côte à côte ne bougent pas ensemble.
		FlightMotion.Pose pose = flight.motion.pose(state.ageInTicks / 20.0F + (id.hashCode() & 63) * 0.37F);
		state.setData(KEY, pose);
		// En vol, on ne marche pas.
		state.walkAnimationSpeed *= 1.0F - pose.limbs();
		if (body == null && pose.body() > 0.0F && state.nameTagAttachment != null) {
			state.nameTagAttachment = leanTag(state.nameTagAttachment, pose, state);
		}
	}

	/** 0 loin du sol, 1 pieds presque posés : pont du vaisseau à bord, sinon le monde. */
	private static float groundCloseness(Player player, @Nullable ShipAttachment attachment) {
		groundChecks++;
		double distance;
		if (attachment != null) {
			ShipEntity ship = ShipManager.get(player.level()).byId(attachment.shipId);
			distance = ship == null ? LANDING_HEIGHT
				: ShipLocalCollider.supportDistance(ship.getStorage(), AttachFrames.localBox(player, attachment.curFeet), LANDING_HEIGHT);
		} else {
			Vec3 feet = player.position();
			HitResult hit = player.level().clip(new ClipContext(feet, feet.add(0.0, -LANDING_HEIGHT, 0.0), ClipContext.Block.COLLIDER,
				ClipContext.Fluid.NONE, player));
			distance = hit.getType() == HitResult.Type.MISS ? LANDING_HEIGHT : feet.distanceTo(hit.getLocation());
		}
		return (float) Mth.clamp(1.0 - distance / LANDING_HEIGHT, 0.0, 1.0);
	}

	// --- Modèle --------------------------------------------------------------------------------------

	/** Part du balancement : il s'efface dès qu'on se déplace. */
	private static float calm(FlightMotion.Pose pose) {
		return (1.0F - Math.min(1.0F, Math.abs(pose.lean()) / CALM_LEAN)) * (1.0F - Math.abs(pose.climb()) * 0.7F) * (1.0F - pose.landing());
	}

	/** Inclinaison du corps, balancement compris : l'avant du joueur est vers −z et sa droite vers +x. */
	private static Quaternionf tilt(FlightMotion.Pose pose) {
		float calm = calm(pose);
		float pitch = pose.lean() + Mth.sin(pose.time() * Mth.TWO_PI * 0.42F) * 1.6F * calm;
		float roll = pose.bank() + Mth.sin(pose.time() * Mth.TWO_PI * 0.29F + 1.3F) * 2.4F * calm;
		return new Quaternionf().rotationX(-pitch * pose.body() * Mth.DEG_TO_RAD).rotateZ(-roll * pose.body() * Mth.DEG_TO_RAD);
	}

	private static float bob(FlightMotion.Pose pose) {
		return Mth.sin(pose.time() * Mth.TWO_PI * 0.5F) * 0.025F * calm(pose) * pose.body();
	}

	/** Penche tout le modèle autour du milieu du corps ; après l'orientation et l'échelle du joueur. */
	public static void lean(FlightMotion.Pose pose, PoseStack poseStack) {
		if (pose.body() > 0.0F) {
			poseStack.translate(0.0F, PIVOT + bob(pose), 0.0F);
			poseStack.mulPose(tilt(pose));
			poseStack.translate(0.0F, -PIVOT, 0.0F);
		}
	}

	/** Point d'attache de l'étiquette, qui reste au-dessus de la tête penchée (dans le repère du vaisseau, s'il en porte un). */
	private static Vec3 leanTag(Vec3 attachment, FlightMotion.Pose pose, HumanoidRenderState state) {
		Quaternionf frame = new Quaternionf();
		Quaternionf ship = state.getData(AttachedRendering.SHIP_FRAME);
		if (ship != null) {
			frame.set(ship);
		}
		frame.rotateY((180.0F - state.bodyRot) * Mth.DEG_TO_RAD);
		float pivot = PIVOT * state.scale;
		Vector3f point = frame.transformInverse(attachment.toVector3f()).sub(0.0F, pivot, 0.0F);
		tilt(pose).transform(point).add(0.0F, pivot + bob(pose) * state.scale, 0.0F);
		return new Vec3(frame.transform(point));
	}

	/**
	 * Jambes, bras et tête selon le vol : en montée le corps s'étire, jambes serrées ; en descente bras et jambes s'écartent ; près du sol
	 * les jambes se tendent vers l'avant. Fin de {@code HumanoidModel#setupAnim} : le corps, l'armure et la tenue relisent les mêmes parties.
	 */
	public static void pose(HumanoidModel<?> model, HumanoidRenderState state, FlightMotion.Pose pose) {
		float w = pose.limbs();
		float leanRad = pose.lean() * Mth.DEG_TO_RAD;
		float up = Math.max(0.0F, pose.climb());
		float down = Math.max(0.0F, -pose.climb());
		float land = pose.landing();
		float loose = (1.0F - pose.effort() * 0.6F) * (1.0F - up * 0.8F) * (1.0F - land);
		float kick = Mth.sin(pose.time() * 1.9F) * 0.13F * loose;

		float rightX = Mth.lerp(land, Mth.lerp(up, 0.10F, 0.04F) - 0.12F * down, -0.20F);
		float leftX = Mth.lerp(land, Mth.lerp(up, 0.22F * loose, 0.05F) - 0.04F * down, -0.14F);
		float spread = Mth.lerp(land, Mth.lerp(up, 0.05F + 0.06F * loose, 0.015F) + 0.10F * down, 0.09F);
		setLeg(model.rightLeg, w, rightX + leanRad * 0.6F + kick, spread);
		setLeg(model.leftLeg, w, leftX + leanRad * 0.6F - kick, -spread);

		// Arc bandé, arbalète chargée ou qu'on charge : les deux bras tiennent l'arme, même celui dont la main est vide.
		if (!state.rightArmPose.isTwoHanded() && !state.leftArmPose.isTwoHanded()) {
			float apart = (0.12F + Mth.sin(pose.time() * 1.3F) * 0.025F - 0.06F * up + 0.38F * down + 0.15F * land) * w;
			float trail = 0.08F + leanRad * 0.8F + 0.12F * up - 0.15F * land;
			boolean striking = state.attackTime > 0.0F;
			setArm(model.rightArm, state.rightArmPose, striking && state.attackArm == HumanoidArm.RIGHT, w, trail, apart);
			setArm(model.leftArm, state.leftArmPose, striking && state.attackArm == HumanoidArm.LEFT, w, trail, -apart);
		}

		// Le corps penche, pas le regard.
		model.head.xRot -= leanRad * pose.body();
		model.head.zRot += pose.bank() * Mth.DEG_TO_RAD * pose.body() * 0.7F;
	}

	private static void setLeg(ModelPart leg, float w, float xRot, float zRot) {
		leg.xRot = Mth.lerp(w, leg.xRot, xRot);
		leg.yRot = Mth.lerp(w, leg.yRot, 0.0F);
		leg.zRot = Mth.lerp(w, leg.zRot, zRot);
	}

	/** Seule une main vide suit le vol ; un objet tenu s'écarte avec le bras, un objet qui sert (bouclier, trident, longue-vue) n'en bouge pas. */
	private static void setArm(ModelPart arm, HumanoidModel.ArmPose held, boolean striking, float w, float trail, float apart) {
		if (held != HumanoidModel.ArmPose.EMPTY && held != HumanoidModel.ArmPose.ITEM) {
			return;
		}
		arm.zRot += apart;
		if (held == HumanoidModel.ArmPose.EMPTY && !striking) {
			arm.xRot = Mth.lerp(w, arm.xRot, trail);
		}
	}
}
