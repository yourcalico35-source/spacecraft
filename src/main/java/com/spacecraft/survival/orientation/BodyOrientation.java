package com.spacecraft.survival.orientation;

import com.spacecraft.survival.jetpack.JetpackMotion;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Orientation 3 axes du corps d'un joueur en vol libre (P6, point 7), en mathématiques pures (ni {@code Level} ni
 * entité). Un quaternion {@code q} en double précision, avec la convention de {@code Camera#setRotation}
 * ({@code rotationYXZ(π − lacet, −tangage, roulis)}) : avant = {@code q·(0, 0, −1)}, haut = {@code q·(0, 1, 0)},
 * gauche = {@code q·(−1, 0, 0)}. Angles en degrés, conventions vanilla : lacet 0 = +Z, tangage positif vers le bas ;
 * roulis positif = tête vers la gauche (même sens que le roulis à gauche d'un poste de pilotage).
 *
 * <p>Le regard vanilla (lacet, tangage) se déduit de l'avant ; au pôle (regard vertical), le lacet n'y est plus lisible
 * et l'on garde le précédent, le roulis absorbant la différence : la recomposition redonne alors {@code q} exactement.
 *
 * <p>Les opérations qui modifient un quaternion le font sur place et le renormalisent : des milliers de petites rotations
 * successives gardent {@code |q| = 1}.
 */
public final class BodyOrientation {
	/** Au-delà ({@code |avant.y|}), le regard est au pôle : le lacet se garde au lieu de se lire sur l'avant. */
	public static final double POLE = 1.0 - 1.0E-6;
	/** Échelle de la souris vanilla ({@code Entity#turn}) : degrés par unité de déplacement. */
	public static final double MOUSE_DEGREES = 0.15;
	/** Norme au carré acceptée d'un quaternion reçu du réseau, avant normalisation (|q| ∈ [0,9 ; 1,1]). */
	public static final double MIN_NORM_SQUARED = 0.81;
	public static final double MAX_NORM_SQUARED = 1.21;

	/**
	 * Angles d'une orientation, en degrés.
	 *
	 * @param yaw   lacet vanilla, dans ]−180, 180] (ou le lacet précédent au pôle)
	 * @param pitch tangage vanilla, dans [−90, 90]
	 * @param roll  roulis autour de l'avant, dans ]−180, 180], positif tête vers la gauche
	 */
	public record Angles(double yaw, double pitch, double roll) {
	}

	private BodyOrientation() {
	}

	/** Orientation d'un regard vanilla et d'un roulis (degrés), écrite dans {@code dest}. */
	public static Quaterniond fromLook(double yaw, double pitch, double roll, Quaterniond dest) {
		return dest.rotationYXZ(Math.PI - Math.toRadians(yaw), -Math.toRadians(pitch), Math.toRadians(roll));
	}

	public static Vec3 forward(Quaterniondc q) {
		return transform(q, 0.0, 0.0, -1.0);
	}

	public static Vec3 up(Quaterniondc q) {
		return transform(q, 0.0, 1.0, 0.0);
	}

	public static Vec3 left(Quaterniondc q) {
		return transform(q, -1.0, 0.0, 0.0);
	}

	/**
	 * Lacet, tangage et roulis de {@code q} (Euler YXZ). Tangage lu par {@code atan2} (précis près du pôle) ; au pôle
	 * ({@code |avant.y| > }{@link #POLE}), lacet = {@code previousYaw}. Le roulis est l'angle, autour de l'avant, entre le
	 * haut de {@code q} et le haut sans roulis de ce lacet et de ce tangage.
	 */
	public static Angles decompose(Quaterniondc q, double previousYaw) {
		Vector3d f = q.transform(new Vector3d(0.0, 0.0, -1.0));
		Vector3d u = q.transform(new Vector3d(0.0, 1.0, 0.0));
		double horizontal = Math.sqrt(f.x * f.x + f.z * f.z);
		double pitch = Math.toDegrees(Math.atan2(-f.y, horizontal));
		double yaw = Math.abs(f.y) > POLE ? previousYaw : Math.toDegrees(Math.atan2(-f.x, f.z));
		double yawRad = Math.toRadians(yaw);
		double pitchRad = Math.toRadians(pitch);
		double sinYaw = Math.sin(yawRad);
		double cosYaw = Math.cos(yawRad);
		double sinPitch = Math.sin(pitchRad);
		// Sans roulis : gauche (cos lacet, 0, sin lacet), haut (−sin t·sin l, cos t, sin t·cos l).
		double alongLeft = u.x * cosYaw + u.z * sinYaw;
		double alongUp = -u.x * sinPitch * sinYaw + u.y * Math.cos(pitchRad) + u.z * sinPitch * cosYaw;
		double roll = Math.toDegrees(Math.atan2(alongLeft, alongUp));
		return new Angles(yaw, pitch, roll);
	}

	/**
	 * Souris dans le repère du corps, sans butée : lacet autour du haut du corps puis tangage autour de sa gauche, à
	 * l'échelle de {@code Entity#turn} ({@code q ← q·rotY(−xo·0,15°)·rotX(−yo·0,15°)}). Un déplacement vers la droite
	 * tourne vers la droite du corps, même tête en bas ; vers le bas, le regard descend et passe le pôle.
	 */
	public static Quaterniond turn(Quaterniond q, double xo, double yo) {
		return q.rotateY(-Math.toRadians(xo * MOUSE_DEGREES)).rotateX(-Math.toRadians(yo * MOUSE_DEGREES)).normalize();
	}

	/** Roulis de {@code degrees} autour de l'avant (positif : tête vers la gauche) ; l'avant ne bouge pas. */
	public static Quaterniond roll(Quaterniond q, double degrees) {
		return q.rotateZ(Math.toRadians(degrees)).normalize();
	}

	/** Même avant que {@code q}, sans roulis : {@code rotationYXZ(π − lacet, −tangage, 0)}, écrit dans {@code dest}. */
	public static Quaterniond upright(Quaterniondc q, double previousYaw, Quaterniond dest) {
		Angles angles = decompose(q, previousYaw);
		return fromLook(angles.yaw(), angles.pitch(), 0.0, dest);
	}

	/**
	 * {@code q} ramené, par la plus petite rotation du repère, à un tangage d'au plus {@code limit} degrés en valeur absolue,
	 * même cap (au pôle exact, celui de {@code previousYaw}) ; inchangé s'il y est déjà. Écrit dans {@code dest}.
	 */
	public static Quaterniond limitPitch(Quaterniondc q, double previousYaw, double limit, Quaterniond dest) {
		Vector3d f = q.transform(new Vector3d(0.0, 0.0, -1.0));
		double horizontal = Math.sqrt(f.x * f.x + f.z * f.z);
		double pitch = Math.toDegrees(Math.atan2(-f.y, horizontal));
		if (Math.abs(pitch) <= limit) {
			return dest.set(q);
		}
		double hx;
		double hz;
		if (horizontal > 1.0E-9) {
			hx = f.x / horizontal;
			hz = f.z / horizontal;
		} else {
			double yaw = Math.toRadians(previousYaw);
			hx = -Math.sin(yaw);
			hz = Math.cos(yaw);
		}
		double limited = Math.toRadians(Math.copySign(limit, pitch));
		Vector3d target = new Vector3d(hx * Math.cos(limited), -Math.sin(limited), hz * Math.cos(limited));
		// Correction appliquée à gauche (repère), calculée avant d'écrire dest (dest peut être q).
		Quaterniond corrected = new Quaterniond().rotationTo(f, target).mul(q);
		return dest.set(corrected).normalize();
	}

	/** Tangage (degrés) de l'avant de {@code q}, lu par {@code atan2}. */
	public static double pitch(Quaterniondc q) {
		Vector3d f = q.transform(new Vector3d(0.0, 0.0, -1.0));
		return Math.toDegrees(Math.atan2(-f.y, Math.sqrt(f.x * f.x + f.z * f.z)));
	}

	/** Angle (degrés, dans [0, 180]) de la rotation qui mène de {@code a} à {@code b}, au signe des quaternions près. */
	public static double angle(Quaterniondc a, Quaterniondc b) {
		Quaterniond delta = new Quaterniond(a).conjugate().mul(b);
		double vector = Math.sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z);
		return Math.toDegrees(2.0 * Math.atan2(vector, Math.abs(delta.w)));
	}

	/** Rapproche {@code q} de {@code target} d'une fraction de l'écart (interpolation sphérique, plus court chemin). */
	public static Quaterniond approach(Quaterniond q, Quaterniondc target, double fraction) {
		return q.slerp(target, Math.clamp(fraction, 0.0, 1.0)).normalize();
	}

	/**
	 * Orientation du corps (modèle) pour une part de tête {@code headShare} ∈ [0, 1] : {@code rotationYXZ(π − a,
	 * −(1 − h)·b, c)} avec (a, b, c) = {@link #decompose}. À h = 0 le corps entier suit le regard (= {@code q}) ; à h = 1
	 * il est debout (seul le roulis reste) et la tête porte tout le tangage ({@link #headPitch}).
	 */
	public static Quaterniond modelBody(Quaterniondc q, double previousYaw, double headShare, Quaterniond dest) {
		Angles angles = decompose(q, previousYaw);
		double h = Math.clamp(headShare, 0.0, 1.0);
		return dest.rotationYXZ(Math.PI - Math.toRadians(angles.yaw()), -(1.0 - h) * Math.toRadians(angles.pitch()),
			Math.toRadians(angles.roll()));
	}

	/** Tangage de la tête par rapport au corps (degrés) pour une part de tête {@code headShare} : {@code h·tangage}. */
	public static double headPitch(Quaterniondc q, double previousYaw, double headShare) {
		return Math.clamp(headShare, 0.0, 1.0) * decompose(q, previousYaw).pitch();
	}

	/** Base des axes de poussée du jetpack tournée par {@code q} : avant, gauche et haut du corps. */
	public static JetpackMotion.Basis basis(Quaterniondc q) {
		return new JetpackMotion.Basis(forward(q), left(q), up(q));
	}

	/**
	 * Quaternion reçu du réseau : composantes finies et {@code |q|²} dans [{@link #MIN_NORM_SQUARED},
	 * {@link #MAX_NORM_SQUARED}], écrit normalisé dans {@code dest} ; null sinon ({@code dest} inchangé).
	 */
	public static @Nullable Quaterniond sanitize(double x, double y, double z, double w, Quaterniond dest) {
		if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || !Double.isFinite(w)) {
			return null;
		}
		double norm = x * x + y * y + z * z + w * w;
		if (norm < MIN_NORM_SQUARED || norm > MAX_NORM_SQUARED) {
			return null;
		}
		return dest.set(x, y, z, w).normalize();
	}

	private static Vec3 transform(Quaterniondc q, double x, double y, double z) {
		Vector3d v = q.transform(new Vector3d(x, y, z));
		return new Vec3(v.x, v.y, v.z);
	}
}
