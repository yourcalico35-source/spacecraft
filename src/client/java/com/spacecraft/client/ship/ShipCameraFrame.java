package com.spacecraft.client.ship;

import com.spacecraft.camera.OrbitMath;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.remote.RemoteFrame;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Caméra liée à un vaisseau (client), commune au pilotage et à la vie à bord, et caméra du vol libre en jetpack :
 * orientation (roulis compris) et œil monde pour le mixin de caméra (M5). Quatre fournisseurs, le premier non nul
 * l'emporte :
 * <ul>
 *   <li>vue déportée ({@link RemoteFrame}, REMOTE_CONTROL_DESIGN lot 4) : session distante, la caméra regarde depuis la commande
 *       à distance du drone, même si le corps est assis ou en vol libre (son orientation libre est alors suspendue) ;</li>
 *   <li>siège ({@link PilotView}) : joueur assis à un poste ;</li>
 *   <li>marche : joueur attaché, orientation = pose de rendu du vaisseau ⊗ regard local (ou ⊗ orientation locale
 *       {@code q_local} en vol libre à bord, roulis compris), œil = pose de rendu · (pieds locaux interpolés + hauteur
 *       d'œil). C'est la même pose de rendu que celle du maillage du vaisseau : la caméra est immobile par rapport au pont,
 *       sans gigue, quelle que soit la rotation ;</li>
 *   <li>libre hors vaisseau ({@link FreeOrientation}, P6 point 7) : orientation 3 axes du joueur en jetpack en
 *       apesanteur, à l'œil vanilla (pas de fournisseur d'œil).</li>
 * </ul>
 * L'orientation libre est d'abord intégrée pour l'image ({@link FreeOrientation#frame}) : roulis, redressement et regard
 * vanilla dérivé sont à jour avant le lancer de rayon de visée.
 */
public final class ShipCameraFrame {
	/** Au-delà de cet écart angulaire (rad) depuis le dernier recalcul, le frustum des sections est recalculé. */
	private static final float FRUSTUM_ANGLE_THRESHOLD = (float) Math.toRadians(0.5);
	private static final Quaternionf lastFrustumRotation = new Quaternionf();

	private ShipCameraFrame() {
	}

	/**
	 * Orientation de la caméra, ou null si elle ne suit ni un pilote, ni un joueur attaché, ni un joueur en vol libre. {@code dest} :
	 * orientation vanilla en entrée, gardée au roulis près juste après un détachement en vol créatif ({@link HorizonEase}).
	 */
	public static @Nullable Quaternionf rotation(@Nullable Entity cameraEntity, float partialTicks, Quaternionf dest) {
		// Vue déportée : l'orientation libre du corps ne s'intègre pas (ni roulis par Q/E, qui roulent le drone, ni redressement).
		boolean remote = RemoteFrame.isActive();
		FreeOrientation.frame(remote ? null : cameraEntity, partialTicks);
		if (remote) {
			Quaternionf view = RemoteFrame.rotation(cameraEntity, partialTicks, dest);
			if (view != null) {
				return view;
			}
		}
		Quaternionf seat = PilotView.cameraRotation(cameraEntity, partialTicks, dest);
		if (seat != null) {
			return seat;
		}
		Walk walk = walk(cameraEntity, partialTicks);
		double ease = cameraEntity instanceof LocalPlayer player ? HorizonEase.at(player, player.tickCount + (double) partialTicks) : 0.0;
		if (walk == null) {
			Quaternionf free = FreeOrientation.worldRotation(cameraEntity, dest);
			return free != null || ease == 0.0 ? free : dest.rotateZ((float) ease);
		}
		// Le regard monde vanilla (visée, paquet de rotation) suit la caméra, à chaque image.
		ClientAttachment.applyWorldAngles(walk.player, walk.attachment, walk.pose.rotation());
		// Orientation libre à bord : q_local (roulis compris) ; sinon le regard local (lacet, tangage).
		Quaterniondc free = FreeOrientation.localRotation(walk.attachment.shipId);
		Quaterniond rotation = free != null ? AttachFrames.cameraRotation(walk.pose.rotation(), free, new Quaterniond())
			: AttachFrames.cameraRotation(walk.pose.rotation(), walk.attachment.yaw, walk.attachment.pitch, new Quaterniond()).rotateZ(ease);
		return dest.set((float) rotation.x, (float) rotation.y, (float) rotation.z, (float) rotation.w);
	}

	/**
	 * Repère de la marche à bord (caméra orbitale, CAMERA_DESIGN décision 1) : pose de rendu du vaisseau ⊗ {@code rotY(π)}, le
	 * regard local du joueur attaché (lacet, tangage) écrit dans {@code look} ; null s'il ne marche pas à bord. Avec ce repère et ce
	 * regard, la composition de la caméra orbitale redonne {@code AttachFrames.cameraRotation}.
	 */
	public static @Nullable Quaterniond walkFrame(@Nullable Entity cameraEntity, float partialTicks, Quaterniond dest, float[] look) {
		Walk walk = walk(cameraEntity, partialTicks);
		if (walk == null) {
			return null;
		}
		look[0] = walk.attachment.yaw;
		look[1] = walk.attachment.pitch;
		return dest.set(walk.pose.rotation()).mul(OrbitMath.REAR);
	}

	/** Œil monde de la caméra, ou null. {@code eyeHeight} : hauteur d'œil lissée de la caméra vanilla. */
	public static @Nullable Vec3 eyePosition(@Nullable Entity cameraEntity, float partialTicks, double eyeHeight) {
		if (RemoteFrame.isActive()) {
			Vec3 view = RemoteFrame.eyePosition(cameraEntity, partialTicks);
			if (view != null) {
				return view;
			}
		}
		Vec3 seat = PilotView.eyePosition(cameraEntity, partialTicks);
		if (seat != null) {
			return seat;
		}
		Walk walk = walk(cameraEntity, partialTicks);
		return walk == null ? null : walk.pose.toWorld(walk.attachment.renderFeet(partialTicks).add(0.0, eyeHeight, 0.0));
	}

	/**
	 * Vrai si la caméra du joueur local suit un vaisseau (pilotage, vue déportée ou marche à bord) ou l'orientation libre (roulis
	 * possible). Garde bon marché.
	 */
	public static boolean isActive() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player != null && (RemoteFrame.isActive() || PilotView.isPiloting() || ShipAttachable.isAttached(player) || FreeOrientation.isActive()
			|| HorizonEase.at(player, player.tickCount) != 0.0);
	}

	/**
	 * Vrai si l'orientation de la caméra a assez changé depuis le dernier recalcul du frustum des sections : vanilla ne le
	 * refait que si le lacet ou le tangage changent ({@code LevelExtractor#extract}), pas pour un roulis seul. Vaut aussi
	 * pour la caméra orbitale quand elle a du roulis hors de ces trois cas (CAMERA_DESIGN risque 2 : poste quitté à la troisième
	 * personne, le ressort de rotation ramène le roulis à zéro) ; sans roulis, le contrôle vanilla par paliers de 2° suffit.
	 */
	public static boolean consumeFrustumUpdate(Quaternionf cameraRotation) {
		if (!isActive() && !OrbitCamera.hasRoll()) {
			return false;
		}
		float dot = Math.min(1.0F, Math.abs(lastFrustumRotation.dot(cameraRotation)));
		if (2.0F * (float) Math.acos(dot) < FRUSTUM_ANGLE_THRESHOLD) {
			return false;
		}
		lastFrustumRotation.set(cameraRotation);
		return true;
	}

	private record Walk(LocalPlayer player, ShipAttachment attachment, ShipTransform pose) {
	}

	private static @Nullable Walk walk(@Nullable Entity cameraEntity, float partialTicks) {
		if (!(cameraEntity instanceof LocalPlayer player)) {
			return null;
		}
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment == null) {
			return null;
		}
		ShipEntity ship = ClientAttachment.shipOf(player);
		if (ship == null) {
			return null;
		}
		return new Walk(player, attachment, ((ClientShipState) ship.getClientExtension()).renderTransform(partialTicks));
	}
}
