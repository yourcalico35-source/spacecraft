package com.spacecraft.client.camera;

import com.spacecraft.camera.OrbitLimits;
import com.spacecraft.camera.OrbitMath;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.remote.RemoteFrame;
import com.spacecraft.client.render.ship.ShipEntityRenderer;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.PassengerLook;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.ship.ShipCameraFrame;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.GravityField;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/**
 * Cible de la caméra orbitale, résolue à chaque image ({@code CAMERA_DESIGN.md} décision 1) :
 * <ul>
 *   <li>{@link Kind#VEHICLE} : assis à un poste (pilote ou passager) : pivot = centre des bornes de blocs, roues comprises,
 *       par la pose de rendu ; repère = pose ⊗ siège ; regard = celui du passager (0 pour le pilote) ; rayon = demi-diagonale.
 *       Assis à un siège d'une grille du monde (sans pilotage) : pivot = le siège et son occupant (la grille peut être une base
 *       entière), repère = cap du siège, regard = celui du joueur rapporté à ce cap (siège couché, à l'envers ou sur le flanc :
 *       repère vanilla et regard du joueur), rayon = siège et occupant (boîte {@link ControlSeat#occupantBox}) ;</li>
 *   <li>{@link Kind#REMOTE} (REMOTE_CONTROL_DESIGN, lot 4) : session distante, drone reçu : comme un poste, pivot = centre des bornes
 *       du drone par sa pose de rendu, repère = pose ⊗ orientation d'empreinte de la commande à distance, regard nul, rayon =
 *       demi-diagonale. Avant le corps, qu'il soit assis ou non ;</li>
 *   <li>{@link Kind#FREE} : orientation libre (jetpack en apesanteur), dans le monde ou à bord : pivot = œil ; repère =
 *       orientation de la première personne, roulis compris ; regard nul ;</li>
 *   <li>{@link Kind#DECK} : marche à bord : pivot = œil (pont) ; repère = pose ⊗ {@code rotY(π)} ; regard local ;</li>
 *   <li>{@link Kind#WORLD} : sinon : pivot = œil vanilla ; repère {@code rotY(π)} ; regard = lacet et tangage de la caméra.</li>
 * </ul>
 * Cible préallouée, remplie en place.
 */
final class OrbitTargets {
	enum Category {
		FOOT, VEHICLE
	}

	enum Kind {
		WORLD(Category.FOOT), DECK(Category.FOOT), FREE(Category.FOOT), VEHICLE(Category.VEHICLE), REMOTE(Category.VEHICLE);

		final Category category;

		Kind(Category category) {
			this.category = category;
		}
	}

	/** Cible d'une image. */
	static final class Target {
		Kind kind = Kind.WORLD;
		/** Pivot voulu (monde). */
		double x;
		double y;
		double z;
		/** Repère de référence et regard dans ce repère (degrés). */
		final org.joml.Quaterniond frame = new org.joml.Quaterniond();
		double yaw;
		double pitch;
		/** Véhicule : demi-diagonale des bornes (blocs) ; à pied : défaut vanilla du recul et échelle. */
		double radius;
		double vanillaDistance = OrbitLimits.FOOT_DEFAULT;
		double scale = 1.0;
		/** Gravité au pivot (m/s²), 0 si l'horizon de niveau est coupé ou hors véhicule. */
		double gravity;
		/** Vaisseau visé (véhicule) ou −1 ; vaisseau porteur du joueur (assis ou attaché) ou −1. */
		int shipId = -1;
		int carrierId = -1;
		/** Pose de rendu du vaisseau visé (véhicule), ou null. */
		@org.jspecify.annotations.Nullable ShipTransform pose;

		Category category() {
			return kind.category;
		}
	}

	private static final float[] LOOK = new float[2];
	private static final Vector3d CENTER = new Vector3d();

	private OrbitTargets() {
	}

	/**
	 * Remplit {@code out}. {@code eye} : position de la première personne (œil vanilla, du siège ou du pont) ;
	 * {@code firstPerson} : orientation de la première personne ; {@code cameraYaw}/{@code cameraPitch} : angles vanilla de la
	 * caméra (regard du joueur).
	 */
	static void resolve(LocalPlayer player, Level level, float partialTicks, Vec3 eye, Quaternionf firstPerson, float cameraYaw, float cameraPitch,
		Target out) {
		out.shipId = -1;
		out.carrierId = -1;
		out.pose = null;
		out.gravity = 0.0;
		out.radius = 0.0;
		footDistance(player, out);
		if (remote(partialTicks, level, out) || vehicle(player, level, partialTicks, out) || worldSeat(player, level, partialTicks, out)) {
			return;
		}
		out.x = eye.x;
		out.y = eye.y;
		out.z = eye.z;
		ShipAttachment attachment = ShipAttachable.of(player);
		out.carrierId = attachment == null ? -1 : attachment.shipId;
		if (FreeOrientation.isActive()) {
			out.kind = Kind.FREE;
			out.frame.set(firstPerson.x, firstPerson.y, firstPerson.z, firstPerson.w);
			out.yaw = 0.0;
			out.pitch = 0.0;
		} else if (ShipCameraFrame.walkFrame(player, partialTicks, out.frame, LOOK) != null) {
			out.kind = Kind.DECK;
			out.yaw = LOOK[0];
			out.pitch = LOOK[1];
		} else {
			out.kind = Kind.WORLD;
			out.frame.set(OrbitMath.REAR);
			out.yaw = cameraYaw;
			out.pitch = cameraPitch;
		}
	}

	/**
	 * Session distante (lot 4) : cible véhicule autour du drone, repère de sa commande à distance, regard nul (la souris pilote le
	 * drone). Faux hors session, ou tant que le drone n'est pas reçu (sans état client ni blocs) : la cible reste celle du corps.
	 */
	private static boolean remote(float partialTicks, Level level, Target out) {
		ShipEntity drone = ClientRemoteView.drone();
		if (drone == null || !(drone.getClientExtension() instanceof ClientShipState state)) {
			return false;
		}
		BoundingBox blocks = drone.getStorage().bounds();
		if (blocks == null) {
			return false;
		}
		ShipTransform pose = state.renderTransform(partialTicks);
		RemoteFrame.frame(drone, ClientRemoteView.remotePos(), pose, out.frame);
		center(drone, blocks, pose, out);
		out.kind = Kind.REMOTE;
		out.yaw = 0.0;
		out.pitch = 0.0;
		out.gravity = CameraSettings.levelHorizon() ? GravityField.magnitude(level, CENTER.y) : 0.0;
		out.shipId = drone.getId();
		// Le corps n'est pas à bord du drone.
		out.carrierId = -1;
		out.pose = pose;
		return true;
	}

	/** Pivot (centre des bornes de blocs, roues comprises, par la pose donnée, aussi dans {@link #CENTER}) et rayon du vaisseau. */
	private static void center(ShipEntity ship, BoundingBox blocks, ShipTransform pose, Target out) {
		BoundingBox bounds = ShipEntityRenderer.withWheels(ship, blocks);
		double dx = bounds.maxX() + 1 - bounds.minX();
		double dy = bounds.maxY() + 1 - bounds.minY();
		double dz = bounds.maxZ() + 1 - bounds.minZ();
		pose.localToWorld(bounds.minX() + dx * 0.5, bounds.minY() + dy * 0.5, bounds.minZ() + dz * 0.5, CENTER);
		out.x = CENTER.x;
		out.y = CENTER.y;
		out.z = CENTER.z;
		out.radius = OrbitLimits.radius(dx, dy, dz);
	}

	/** Assis à un poste : cible véhicule. Faux si le joueur n'est pas assis (ou vaisseau sans état client ni blocs). */
	private static boolean vehicle(LocalPlayer player, Level level, float partialTicks, Target out) {
		if (!(player.getVehicle() instanceof ShipEntity ship) || !(ship.getClientExtension() instanceof ClientShipState state)) {
			return false;
		}
		BlockPos cockpit = ship.seats().seatOf(player.getId());
		BoundingBox blocks = ship.getStorage().bounds();
		if (cockpit == null || blocks == null) {
			return false;
		}
		ShipTransform pose = state.renderTransform(partialTicks);
		PilotView.seatFrame(ship, cockpit, pose, out.frame);
		center(ship, blocks, pose, out);
		out.kind = Kind.VEHICLE;
		boolean controlling = ship.seats().controllerId() == player.getId();
		out.yaw = controlling ? 0.0 : PassengerLook.yaw();
		out.pitch = controlling ? 0.0 : PassengerLook.pitch();
		out.gravity = CameraSettings.levelHorizon() ? GravityField.magnitude(level, CENTER.y) : 0.0;
		out.shipId = ship.getId();
		out.carrierId = ship.getId();
		out.pose = pose;
		return true;
	}

	/**
	 * Assis à un siège de commande de la grille du monde : cible véhicule centrée sur le poste et son occupant
	 * ({@link ControlSeat#occupantBox} : la case du siège et celle du dessus pour un siège d'une case, les 6 cases du poste de
	 * pilotage), rayon de cette boîte, repère = cap du siège, regard = celui du joueur (libre, la monture borne la tête) rapporté à
	 * ce cap. Siège dont le haut n'est pas le haut du monde : repère vanilla {@link OrbitMath#REAR} et regard du joueur, comme à pied
	 * (seul le cap horizontal du regard compte, jamais l'inclinaison du siège). Faux sinon.
	 */
	private static boolean worldSeat(LocalPlayer player, Level level, float partialTicks, Target out) {
		if (!(player.getVehicle() instanceof WorldSeatEntity mount)) {
			return false;
		}
		BlockPos seat = mount.seatPos();
		BlockState state = level.getBlockState(seat);
		ControlSeat control = ControlSeat.of(state);
		if (control == null) {
			return false;
		}
		ShapeOrientation orientation = control.seatOrientation(state);
		AABB box = control.occupantBox(seat, state);
		out.kind = Kind.VEHICLE;
		out.x = (box.minX + box.maxX) * 0.5;
		out.y = (box.minY + box.maxY) * 0.5;
		out.z = (box.minZ + box.maxZ) * 0.5;
		if (orientation.up() == Direction.UP) {
			// Siège debout : repère du siège (son cap), lacet rapporté à ce cap.
			SeatFrame.rotation(orientation, out.frame);
			out.yaw = Mth.wrapDegrees(player.getViewYRot(partialTicks) - orientation.north().toYRot());
		} else {
			// Couché, à l'envers ou sur le flanc : le repère du siège serait penché ou retourné (caméra à l'envers, cap inversé), alors
			// que le regard du joueur reste celui de vanilla (la monture ne le borne pas). Repère vanilla, regard du joueur tel quel.
			out.frame.set(OrbitMath.REAR);
			out.yaw = player.getViewYRot(partialTicks);
		}
		out.pitch = player.getViewXRot(partialTicks);
		out.radius = OrbitLimits.radius(box.getXsize(), box.getYsize(), box.getZsize());
		out.gravity = CameraSettings.levelHorizon() ? GravityField.magnitude(level, out.y) : 0.0;
		return true;
	}

	/** Défaut vanilla du recul ({@code Camera#alignWithEntity}) : max(échelle·attribut, échelle monture·attribut monture). */
	private static void footDistance(LocalPlayer player, Target out) {
		float scale = player.getScale();
		float distance = (float) player.getAttributeValue(Attributes.CAMERA_DISTANCE);
		float mountScale = scale;
		float mountDistance = distance;
		if (player.isPassenger() && player.getVehicle() instanceof LivingEntity mount) {
			mountScale = mount.getScale();
			mountDistance = (float) mount.getAttributeValue(Attributes.CAMERA_DISTANCE);
		}
		out.scale = scale;
		out.vanillaDistance = Math.max(scale * distance, mountScale * mountDistance);
	}
}
