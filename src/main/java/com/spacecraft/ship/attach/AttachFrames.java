package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Conversions entre le repère local d'un vaisseau et le monde pour une entité attachée (commun client/serveur).
 *
 * <p>Ancrage à l'œil : {@code œilMonde = T(pieds + hŒil·ŷ)}, {@code posMonde = œilMonde − hŒil·ŷ}. L'œil est exact
 * (caméra, visée, portées serveur) ; les pieds monde ne le sont que sur un pont à plat, mais le modèle est rendu aux
 * vrais pieds. Angles : ceux de vanilla (lacet 0 = +Z, tangage positif vers le bas), dans le repère local ou monde.
 */
public final class AttachFrames {
	private AttachFrames() {
	}

	/** Œil monde d'une entité dont les pieds locaux sont {@code feet}. */
	public static Vec3 eyeWorld(ShipTransform pose, Vec3 feet, double eyeHeight) {
		return pose.toWorld(feet.add(0.0, eyeHeight, 0.0));
	}

	/** Position monde (ancrée à l'œil) d'une entité dont les pieds locaux sont {@code feet}. */
	public static Vec3 worldPosition(ShipTransform pose, Vec3 feet, double eyeHeight) {
		return eyeWorld(pose, feet, eyeHeight).subtract(0.0, eyeHeight, 0.0);
	}

	/**
	 * Hauteur d'ancrage d'une entité attachée au-dessus de ses pieds : l'œil pour un être vivant (joueur, créature), les
	 * pieds pour le reste (objet au sol, P8). Position monde = {@code T(pieds + h·ŷ) − h·ŷ}.
	 */
	public static double anchorHeight(Entity entity) {
		return entity instanceof LivingEntity ? entity.getEyeHeight() : 0.0;
	}

	/** Pieds locaux qui redonnent l'œil monde {@code eye} (attache, inverse de {@link #eyeWorld}). */
	public static Vec3 feetFromEye(ShipTransform pose, Vec3 eye, double eyeHeight) {
		return pose.toLocal(eye).subtract(0.0, eyeHeight, 0.0);
	}

	/**
	 * Pieds locaux d'une entité debout dans le monde qui se redresse sur le pont penché qu'elle touche : sous son œil, au bas de sa boîte
	 * monde. {@code anchored} : pieds ancrés à l'œil ({@link #feetFromEye}), de l'autre côté du pont si le vaisseau est sur le flanc ou
	 * retourné.
	 */
	public static Vec3 uprightFeet(Entity entity, ShipTransform pose, Vec3 anchored) {
		AABB world = localBox(entity, worldPosition(pose, anchored, entity.getEyeHeight()));
		return new Vec3(anchored.x, pose.toLocalAabb(world).minY, anchored.z);
	}

	/** Direction de regard vanilla ({@code Entity#calculateViewVector}) pour un lacet et un tangage en degrés. */
	public static Vec3 viewVector(float yaw, float pitch) {
		float pitchRad = pitch * Mth.DEG_TO_RAD;
		float yawRad = -yaw * Mth.DEG_TO_RAD;
		float yawCos = Mth.cos(yawRad);
		float yawSin = Mth.sin(yawRad);
		float pitchCos = Mth.cos(pitchRad);
		float pitchSin = Mth.sin(pitchRad);
		return new Vec3(yawSin * pitchCos, -pitchSin, yawCos * pitchCos);
	}

	/** Lacet (degrés) d'une direction. */
	public static float yawOf(Vec3 direction) {
		return (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
	}

	/** Tangage (degrés) d'une direction. */
	public static float pitchOf(Vec3 direction) {
		double length = direction.length();
		return length < 1.0e-12 ? 0.0F : (float) Math.toDegrees(-Math.asin(Mth.clamp(direction.y / length, -1.0, 1.0)));
	}

	/** Regard monde d'un regard local. */
	public static Vec3 worldView(Quaterniondc rotation, float localYaw, float localPitch) {
		Vector3d v = rotation.transform(toVector(viewVector(localYaw, localPitch)), new Vector3d());
		return new Vec3(v.x, v.y, v.z);
	}

	/** Regard local d'un regard monde. */
	public static Vec3 localView(Quaterniondc rotation, Vec3 worldView) {
		Vector3d v = rotation.transformInverse(toVector(worldView), new Vector3d());
		return new Vec3(v.x, v.y, v.z);
	}

	/**
	 * Lacet monde continu : l'angle dérivé, ramené à moins d'un demi-tour du précédent (pas de saut de 360° à
	 * l'interpolation vanilla).
	 */
	public static float continuousYaw(float previous, float derived) {
		return previous + Mth.wrapDegrees(derived - previous);
	}

	/**
	 * Orientation de la caméra d'un joueur attaché : pose du vaisseau ⊗ regard local, avec la convention de
	 * {@code Camera#setRotation} ({@code rotationYXZ(π − lacet, −tangage, 0)}).
	 */
	public static Quaterniond cameraRotation(Quaterniondc shipRotation, float localYaw, float localPitch, Quaterniond dest) {
		Quaterniond local = new Quaterniond().rotationYXZ(Math.PI - Math.toRadians(localYaw), -Math.toRadians(localPitch), 0.0);
		return dest.set(shipRotation).mul(local);
	}

	/**
	 * Orientation de la caméra d'un joueur attaché en orientation libre (P6, point 7) : pose du vaisseau ⊗ orientation
	 * locale {@code q_local} (roulis compris), même convention.
	 */
	public static Quaterniond cameraRotation(Quaterniondc shipRotation, Quaterniondc local, Quaterniond dest) {
		return dest.set(shipRotation).mul(local);
	}

	/**
	 * Vitesse (blocs/tick, monde) du point monde {@code point} porté par le vaisseau, avec ses vitesses courantes
	 * (serveur : état physique ; client : vitesses interpolées de la pose courante).
	 */
	public static Vec3 pointVelocityPerTick(ShipEntity ship, ShipTransform pose, Vec3 point) {
		Vector3d v = ShipPoseHistory.pointVelocity(pose, ship.getVelocity(), ship.getAngularVelocity(), toVector(point), new Vector3d());
		return new Vec3(v.x, v.y, v.z).scale(ShipPhysics.TICK_SECONDS);
	}

	/** Vitesse (blocs/tick, monde) du point {@code point} pour une pose et des vitesses données (m/s, rad/s). */
	public static Vec3 pointVelocityPerTick(ShipTransform pose, Vec3 velocity, Vec3 angularVelocity, Vec3 point) {
		Vector3d v = ShipPoseHistory.pointVelocity(pose, toVector(velocity), toVector(angularVelocity), toVector(point), new Vector3d());
		return new Vec3(v.x, v.y, v.z).scale(ShipPhysics.TICK_SECONDS);
	}

	/** Limites des blocs du vaisseau dans le repère local (bornes réelles), ou null s'il est vide. */
	public static @Nullable AABB localBounds(ShipEntity ship) {
		BoundingBox b = ship.getStorage().bounds();
		return b == null ? null : new AABB(b.minX(), b.minY(), b.minZ(), b.maxX() + 1, b.maxY() + 1, b.maxZ() + 1);
	}

	/** Boîte locale d'une entité aux dimensions de sa pose courante, pieds en {@code feet}. */
	public static AABB localBox(Entity entity, Vec3 feet) {
		return box(entity.getBbWidth(), entity.getBbHeight(), feet);
	}

	/** Boîte aux dimensions données, pieds en {@code feet} (comme {@code EntityDimensions#makeBoundingBox}). */
	public static AABB box(float width, float height, Vec3 feet) {
		double half = width / 2.0F;
		return new AABB(feet.x - half, feet.y, feet.z - half, feet.x + half, feet.y + height, feet.z + half);
	}

	private static Vector3d toVector(Vec3 v) {
		return new Vector3d(v.x, v.y, v.z);
	}

	/** Copie d'un vecteur JOML. */
	public static Vec3 toVec3(Vector3dc v) {
		return new Vec3(v.x(), v.y(), v.z());
	}
}
