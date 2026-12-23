package com.spacecraft.ship.math;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Pose d'un vaisseau, immuable : {@code monde(p) = position + rotation·(p − centreDeMasse)}.
 *
 * <ul>
 *   <li>{@code position} : position monde du centre de masse (= position de l'entité) ;</li>
 *   <li>{@code rotation} : orientation (quaternion unitaire), repère local → monde ;</li>
 *   <li>{@code centerOfMass} : centre de masse dans le repère local des blocs
 *       (le bloc local {@code (x,y,z)} occupe le cube {@code [x,x+1]×[y,y+1]×[z,z+1]}).</li>
 * </ul>
 *
 * Les composantes sont copiées à la construction et exposées en lecture seule.
 */
public record ShipTransform(Vector3dc position, Quaterniondc rotation, Vector3dc centerOfMass) {
	public static final ShipTransform IDENTITY = new ShipTransform(new Vector3d(), new Quaterniond(), new Vector3d());

	public ShipTransform {
		position = new Vector3d(position);
		rotation = new Quaterniond(rotation).normalize();
		centerOfMass = new Vector3d(centerOfMass);
	}

	// --- Points -------------------------------------------------------------------------------

	/** Point local → monde. {@code dest} peut être réutilisé par l'appelant. */
	public Vector3d localToWorld(double x, double y, double z, Vector3d dest) {
		dest.set(x - centerOfMass.x(), y - centerOfMass.y(), z - centerOfMass.z());
		rotation.transform(dest);
		return dest.add(position);
	}

	public Vector3d localToWorld(Vector3dc local, Vector3d dest) {
		return localToWorld(local.x(), local.y(), local.z(), dest);
	}

	/** Point monde → local. */
	public Vector3d worldToLocal(double x, double y, double z, Vector3d dest) {
		dest.set(x - position.x(), y - position.y(), z - position.z());
		rotation.transformInverse(dest);
		return dest.add(centerOfMass);
	}

	public Vector3d worldToLocal(Vector3dc world, Vector3d dest) {
		return worldToLocal(world.x(), world.y(), world.z(), dest);
	}

	public Vec3 toWorld(Vec3 local) {
		Vector3d v = localToWorld(local.x, local.y, local.z, new Vector3d());
		return new Vec3(v.x, v.y, v.z);
	}

	public Vec3 toLocal(Vec3 world) {
		Vector3d v = worldToLocal(world.x, world.y, world.z, new Vector3d());
		return new Vec3(v.x, v.y, v.z);
	}

	// --- Directions (pas de translation) ------------------------------------------------------

	public Vector3d localDirToWorld(Vector3dc dir, Vector3d dest) {
		return rotation.transform(dest.set(dir));
	}

	public Vector3d worldDirToLocal(Vector3dc dir, Vector3d dest) {
		return rotation.transformInverse(dest.set(dir));
	}

	public Vec3 toWorldDir(Vec3 dir) {
		Vector3d v = rotation.transform(new Vector3d(dir.x, dir.y, dir.z));
		return new Vec3(v.x, v.y, v.z);
	}

	public Vec3 toLocalDir(Vec3 dir) {
		Vector3d v = rotation.transformInverse(new Vector3d(dir.x, dir.y, dir.z));
		return new Vec3(v.x, v.y, v.z);
	}

	// --- Boîtes -------------------------------------------------------------------------------

	/**
	 * AABB monde englobant une boîte locale tournée : centre transformé, demi-tailles {@code |R|·h}.
	 * Exacte pour une boîte (c'est l'AABB du parallélépipède tourné).
	 */
	public AABB toWorldAabb(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		Vector3d center = localToWorld((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5, new Vector3d());
		double hx = (maxX - minX) * 0.5;
		double hy = (maxY - minY) * 0.5;
		double hz = (maxZ - minZ) * 0.5;
		Matrix3d r = rotation.get(new Matrix3d());
		double ex = Math.abs(r.m00) * hx + Math.abs(r.m10) * hy + Math.abs(r.m20) * hz;
		double ey = Math.abs(r.m01) * hx + Math.abs(r.m11) * hy + Math.abs(r.m21) * hz;
		double ez = Math.abs(r.m02) * hx + Math.abs(r.m12) * hy + Math.abs(r.m22) * hz;
		return new AABB(center.x - ex, center.y - ey, center.z - ez, center.x + ex, center.y + ey, center.z + ez);
	}

	public AABB toWorldAabb(AABB local) {
		return toWorldAabb(local.minX, local.minY, local.minZ, local.maxX, local.maxY, local.maxZ);
	}

	/**
	 * AABB locale englobant une boîte monde (symétrique de {@link #toWorldAabb}) : centre ramené en local,
	 * demi-tailles {@code |Rᵀ|·h}. Conservatrice : elle contient la boîte monde tournée dans le repère du vaisseau.
	 */
	public AABB toLocalAabb(AABB world) {
		Vector3d center = worldToLocal((world.minX + world.maxX) * 0.5, (world.minY + world.maxY) * 0.5, (world.minZ + world.maxZ) * 0.5,
			new Vector3d());
		double hx = (world.maxX - world.minX) * 0.5;
		double hy = (world.maxY - world.minY) * 0.5;
		double hz = (world.maxZ - world.minZ) * 0.5;
		// R (local → monde) : la colonne j est l'image de l'axe local j ; Rᵀ a donc pour ligne j cette colonne.
		Matrix3d r = rotation.get(new Matrix3d());
		double ex = Math.abs(r.m00) * hx + Math.abs(r.m01) * hy + Math.abs(r.m02) * hz;
		double ey = Math.abs(r.m10) * hx + Math.abs(r.m11) * hy + Math.abs(r.m12) * hz;
		double ez = Math.abs(r.m20) * hx + Math.abs(r.m21) * hy + Math.abs(r.m22) * hz;
		return new AABB(center.x - ex, center.y - ey, center.z - ez, center.x + ex, center.y + ey, center.z + ez);
	}

	// --- Interpolation ------------------------------------------------------------------------

	/**
	 * Interpolation entre deux poses : position et centre de masse linéaires, orientation sphérique.
	 * Interpoler aussi le centre de masse garde les blocs immobiles quand il se déplace
	 * ({@code x' = x + R·(c' − c)}).
	 */
	public ShipTransform interpolate(ShipTransform to, double t) {
		if (t <= 0.0) {
			return this;
		}
		if (t >= 1.0) {
			return to;
		}
		Vector3d pos = new Vector3d(position).lerp(to.position, t);
		Quaterniond rot = new Quaterniond(rotation).slerp(to.rotation, t);
		Vector3d com = new Vector3d(centerOfMass).lerp(to.centerOfMass, t);
		return new ShipTransform(pos, rot, com);
	}
}
