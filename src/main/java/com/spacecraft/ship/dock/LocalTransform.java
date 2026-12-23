package com.spacecraft.ship.dock;

import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Transformation rigide entre deux repères locaux de blocs (P8_DESIGN §5.2, §5.3) : {@code p' = R·p + t}, rotation
 * unitaire {@code R} et translation {@code t}, en coordonnées de blocs (le bloc local {@code (x, y, z)} occupe le cube
 * {@code [x, x+1]×…}). Immuable ; composants copiés à la construction. Logique pure (JUnit).
 *
 * <p>Conventions : un lien porté par le vaisseau {@code s} vers {@code o} donne {@code T(s→o)} ; un membre {@code i} d'un
 * groupe a {@code T_i = T(i→repère)}. Composition {@code b.compose(a)} = « a puis b ».
 */
public record LocalTransform(Quaterniondc rotation, Vector3dc translation) {
	public static final LocalTransform IDENTITY = new LocalTransform(new Quaterniond(), new Vector3d());

	public LocalTransform {
		rotation = new Quaterniond(rotation).normalize();
		translation = new Vector3d(translation);
	}

	/**
	 * Transformation du repère local d'un vaisseau vers celui d'un autre, d'après leurs poses
	 * ({@code monde(p) = x + R·(p − c)}) : {@code p_b = R_bᵀ·(x_a + R_a·(p − c_a) − x_b) + c_b}.
	 */
	public static LocalTransform between(Vector3dc positionA, Quaterniondc rotationA, Vector3dc centerA, Vector3dc positionB,
			Quaterniondc rotationB, Vector3dc centerB) {
		Quaterniond rotation = new Quaterniond(rotationB).conjugate().mul(rotationA);
		// t = R_bᵀ·(x_a − R_a·c_a − x_b) + c_b
		Vector3d t = new Vector3d(centerA).negate();
		rotationA.transform(t);
		t.add(positionA).sub(positionB);
		rotationB.transformInverse(t);
		t.add(centerB);
		return new LocalTransform(rotation, t);
	}

	/** Image d'un point. */
	public Vector3d apply(Vector3dc point, Vector3d dest) {
		return rotation.transform(dest.set(point)).add(translation);
	}

	public Vector3d apply(double x, double y, double z, Vector3d dest) {
		return rotation.transform(dest.set(x, y, z)).add(translation);
	}

	/** Image d'une direction (rotation seule). */
	public Vector3d applyDirection(Vector3dc direction, Vector3d dest) {
		return rotation.transform(dest.set(direction));
	}

	/** « {@code first} puis {@code this} » : {@code p ↦ this(first(p))}. */
	public LocalTransform compose(LocalTransform first) {
		Quaterniond r = new Quaterniond(rotation).mul(first.rotation);
		Vector3d t = rotation.transform(new Vector3d(first.translation)).add(translation);
		return new LocalTransform(r, t);
	}

	/** Transformation réciproque : {@code p = Rᵀ·(p' − t)}. */
	public LocalTransform inverse() {
		Quaterniond r = new Quaterniond(rotation).conjugate();
		Vector3d t = r.transform(new Vector3d(translation)).negate();
		return new LocalTransform(r, t);
	}

	/** Matrice de rotation. */
	public Matrix3d rotationMatrix(Matrix3d dest) {
		return rotation.get(dest);
	}

	/** Angle (radians) de la rotation qui mène de cette transformation à {@code other}. */
	public double angleTo(LocalTransform other) {
		double dot = Math.abs(new Quaterniond(rotation).dot(other.rotation));
		return 2.0 * Math.acos(Math.min(1.0, dot));
	}

	/** Écart maximal (blocs) entre les images des huit coins de la boîte {@code [min, max]} par les deux transformations. */
	public double maxDeviation(LocalTransform other, Vector3dc min, Vector3dc max) {
		double worst = 0.0;
		Vector3d a = new Vector3d();
		Vector3d b = new Vector3d();
		for (int corner = 0; corner < 8; corner++) {
			double x = (corner & 1) == 0 ? min.x() : max.x();
			double y = (corner & 2) == 0 ? min.y() : max.y();
			double z = (corner & 4) == 0 ? min.z() : max.z();
			apply(x, y, z, a);
			other.apply(x, y, z, b);
			worst = Math.max(worst, a.distance(b));
		}
		return worst;
	}

	/** Toutes les composantes sont finies. */
	public boolean isFinite() {
		return Double.isFinite(rotation.x()) && Double.isFinite(rotation.y()) && Double.isFinite(rotation.z()) && Double.isFinite(rotation.w())
			&& Double.isFinite(translation.x()) && Double.isFinite(translation.y()) && Double.isFinite(translation.z());
	}
}
