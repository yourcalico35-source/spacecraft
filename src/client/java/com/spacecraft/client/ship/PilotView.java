package com.spacecraft.client.ship;

import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Vue d'un joueur assis à un poste (client) : orientation de la caméra = orientation de rendu interpolée du vaisseau ⊗
 * orientation du siège (roulis compris), œil = œil du siège transformé par cette même pose. Fournisseur « siège » de
 * {@link ShipCameraFrame}.
 *
 * <p>Le pilote aux commandes (premier assis) regarde dans l'axe du siège : sa souris pilote le vaisseau. Un passager
 * (autre poste) a un regard libre dans le repère du siège ({@link PassengerLook}) ; son regard monde vanilla (visée,
 * lancers de rayon) en est dérivé à chaque image, comme pour un joueur attaché.
 */
public final class PilotView {
	private PilotView() {
	}

	/** Vaisseau dont le joueur local occupe un poste (pilote ou passager), ou null. Garde bon marché pour les mixins. */
	public static @Nullable ShipEntity pilotedShip() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player == null ? null : seatedShip(player);
	}

	/** Le joueur local occupe un poste (pilote ou passager). */
	public static boolean isPiloting() {
		return pilotedShip() != null;
	}

	/** Le joueur local est le pilote aux commandes : clavier et souris commandent le vaisseau. */
	public static boolean isControlling() {
		LocalPlayer player = Minecraft.getInstance().player;
		ShipEntity ship = player == null ? null : seatedShip(player);
		return ship != null && ship.seats().controllerId() == player.getId();
	}

	/**
	 * Vaisseau commandé par le joueur local (REMOTE_CONTROL_DESIGN, lot 4) : pendant une session distante, le drone (null tant qu'il
	 * n'est pas reçu, jamais le vaisseau où le corps est assis) ; sinon celui de {@link #pilotedShip()} (poste occupé, pilote ou
	 * passager). C'est le vaisseau du HUD, de la barre d'outils et de l'entrée du pilote ; {@link #pilotedShip()} reste le siège.
	 */
	public static @Nullable ShipEntity commandedShip() {
		return ClientRemoteView.hasSession() ? ClientRemoteView.drone() : pilotedShip();
	}

	/**
	 * Le joueur local commande un vaisseau au clavier et à la souris (lot 4) : session distante, ou pilote aux commandes
	 * ({@link #isControlling()}, qui reste le siège seul).
	 */
	public static boolean isCommanding() {
		return ClientRemoteView.hasSession() || isControlling();
	}

	private static @Nullable ShipEntity seatedShip(Entity entity) {
		return entity.getVehicle() instanceof ShipEntity ship && ship.seats().seatOf(entity.getId()) != null ? ship : null;
	}

	/** Orientation de la caméra du joueur local assis, ou null s'il n'est pas assis (ou si la caméra suit autre chose). */
	public static @Nullable Quaternionf cameraRotation(@Nullable Entity cameraEntity, float partialTicks, Quaternionf dest) {
		Seat seat = seat(cameraEntity, partialTicks);
		if (seat == null) {
			return null;
		}
		Quaterniond rotation = new Quaterniond(seat.pose.rotation()).mul(SeatFrame.rotation(seat.orientation, new Quaterniond()));
		if (!seat.controlling) {
			rotation.mul(PassengerLook.rotation(new Quaterniond()));
			applyWorldAngles(seat.player, rotation);
		}
		return dest.set((float) rotation.x, (float) rotation.y, (float) rotation.z, (float) rotation.w);
	}

	/**
	 * Repère d'un siège (caméra orbitale, CAMERA_DESIGN décision 1) : orientation de la pose donnée du vaisseau ⊗ orientation du
	 * poste {@code cockpit}, sans le regard d'un passager. La pose est celle de rendu de l'image, calculée une seule fois par
	 * l'appelant (elle sert aussi au pivot).
	 */
	public static Quaterniond seatFrame(ShipEntity ship, BlockPos cockpit, ShipTransform pose, Quaterniond dest) {
		return SeatFrame.rotation(SeatFrame.orientation(ship.getBlockState(cockpit)), dest).premul(pose.rotation());
	}

	/** Œil du joueur assis dans le monde (pose de rendu interpolée), ou null. */
	public static @Nullable Vec3 eyePosition(@Nullable Entity cameraEntity, float partialTicks) {
		Seat seat = seat(cameraEntity, partialTicks);
		if (seat == null) {
			return null;
		}
		Vector3d eye = seat.pose.localToWorld(SeatFrame.eyeLocal(seat.cockpit, seat.state, new Vector3d()), new Vector3d());
		return new Vec3(eye.x, eye.y, eye.z);
	}

	/**
	 * Regard monde vanilla (lacet, tangage, tête) d'un passager, dérivé de l'orientation de sa caméra : la visée et les
	 * lancers de rayon vanilla suivent son regard libre ({@code positionRider} le remet dans l'axe du siège à chaque tick,
	 * il est recalculé à chaque image avant la visée).
	 */
	private static void applyWorldAngles(LocalPlayer player, Quaterniond cameraRotation) {
		Vector3d forward = cameraRotation.transform(new Vector3d(0.0, 0.0, -1.0));
		Vec3 view = new Vec3(forward.x, forward.y, forward.z);
		float yaw = AttachFrames.continuousYaw(player.getYRot(), AttachFrames.yawOf(view));
		player.setYRot(yaw);
		player.setXRot(AttachFrames.pitchOf(view));
		player.setYHeadRot(yaw);
	}

	private record Seat(LocalPlayer player, ShipTransform pose, BlockPos cockpit, BlockState state, ShapeOrientation orientation,
			boolean controlling) {
	}

	private static @Nullable Seat seat(@Nullable Entity cameraEntity, float partialTicks) {
		if (!(cameraEntity instanceof LocalPlayer player)) {
			return null;
		}
		ShipEntity ship = seatedShip(player);
		if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state)) {
			return null;
		}
		BlockPos cockpit = ship.seats().seatOf(player.getId());
		boolean controlling = ship.seats().controllerId() == player.getId();
		PassengerLook.track(ship.getId(), cockpit, controlling);
		BlockState seatState = ship.getBlockState(cockpit);
		return new Seat(player, state.renderTransform(partialTicks), cockpit, seatState, SeatFrame.orientation(seatState), controlling);
	}
}
