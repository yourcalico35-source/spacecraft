package com.spacecraft.camera;

import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Composition de l'orientation de la caméra orbitale ({@code CAMERA_DESIGN.md} décision 1), convention de
 * {@code Camera#setRotation} : {@code rotationYXZ(π − lacet, −tangage, 0)}, avant {@code −Z}, lacet 0 vers +Z, tangage
 * positif vers le bas. Une orientation est {@code Q = Q_repère ⊗ rotationYXZ(−rad(lacet + ψ), −rad(tangage + θ), 0)} :
 * avec le repère {@link #REAR} ({@code rotY(π)}), on retrouve la caméra vanilla ; avec {@code pose ⊗ rotY(π)}, la caméra d'un
 * joueur à bord ({@code AttachFrames.cameraRotation}). Vue de face : lacet + 180°, tangage en miroir (vanilla :
 * {@code setRotation(yRot + 180, −xRot)}), par un facteur de miroir lissé m ∈ [0 ; 1].
 *
 * <p>Horizon de niveau d'un véhicule en gravité : cap tiré de l'avant f et du haut u de la vue du siège, mélangé près de la
 * verticale avec la direction du haut (pas de singularité nez vertical), tangage borné.
 */
public final class OrbitMath {
	/** Tangage total maximal (degrés) d'une orientation composée. */
	public static final double MAX_PITCH = 89.0;
	/** Tangage de la vue du siège retenu pour l'horizon de niveau (degrés). */
	public static final double LEVEL_PITCH = 80.0;
	/** Tangage total maximal avec l'horizon de niveau (degrés). */
	public static final double LEVEL_TOTAL_PITCH = 85.0;
	/** Repère de référence vanilla : {@code rotY(π)}. */
	public static final Quaterniondc REAR = new Quaterniond().rotationYXZ(Math.PI, 0.0, 0.0);

	private OrbitMath() {
	}

	/** {@code Q = repère ⊗ rotationYXZ(−rad(lacet + ψ), −rad(clamp(tangage + θ, ±89)), 0)}. */
	public static Quaterniond compose(Quaterniondc frame, double yaw, double pitch, double psi, double theta, Quaterniond dest) {
		return orbit(frame, yaw, pitch, psi, theta, 0.0, MAX_PITCH, dest);
	}

	/**
	 * Orientation d'orbite avec vue de face partielle : lacet effectif {@code lacet + ψ + 180·m}, tangage effectif
	 * {@code clamp(tangage·(1 − 2m) + θ, ±maxPitch)}. m = 0 : vue de dos ; m = 1 : vue de face (miroir vanilla).
	 */
	public static Quaterniond orbit(Quaterniondc frame, double yaw, double pitch, double psi, double theta, double mirror, double maxPitch,
		Quaterniond dest) {
		double effectiveYaw = yaw + psi + 180.0 * mirror;
		double effectivePitch = clamp(pitch * (1.0 - 2.0 * mirror) + theta, -maxPitch, maxPitch);
		double fx = frame.x();
		double fy = frame.y();
		double fz = frame.z();
		double fw = frame.w();
		dest.rotationYXZ(-Math.toRadians(effectiveYaw), -Math.toRadians(effectivePitch), 0.0);
		// dest = frame ⊗ local, composantes du repère lues avant l'écriture (frame peut être dest).
		double lx = dest.x;
		double ly = dest.y;
		double lz = dest.z;
		double lw = dest.w;
		return dest.set(fw * lx + fx * lw + fy * lz - fz * ly, fw * ly - fx * lz + fy * lw + fz * lx, fw * lz + fx * ly - fy * lx + fz * lw,
			fw * lw - fx * lx - fy * ly - fz * lz);
	}

	/** Lacet (degrés, convention vanilla) d'une direction : {@code atan2(−x, z)}. */
	public static double yawOf(double x, double z) {
		return Math.toDegrees(Math.atan2(-x, z));
	}

	/** Tangage (degrés, positif vers le bas) d'une direction : {@code −asin(y / |d|)} ; 0 pour un vecteur nul. */
	public static double pitchOf(double x, double y, double z) {
		double length = Math.sqrt(x * x + y * y + z * z);
		return length < 1.0e-12 ? 0.0 : Math.toDegrees(-Math.asin(clamp(y / length, -1.0, 1.0)));
	}

	/**
	 * Cap de niveau (degrés) d'une vue d'avant {@code f} et de haut {@code u} : {@code h = normalise((1 − w)·ĥ(f) +
	 * w·ĥ(−signe(f.y)·u))}, {@code w = smoothstep(0,90 ; 0,995 ; |f.y|)}, {@code ĥ} = projection horizontale normée ; lacet
	 * {@code atan2(−h.x, h.z)}, déroulé à moins d'un demi-tour de {@code previous}. Nez vertical : le haut de la vue donne le
	 * cap (la tête pointe vers l'avant quand on regarde en bas). Jamais NaN.
	 */
	public static double levelYaw(Vector3dc f, Vector3dc u, double previous) {
		double w = smoothstep(0.90, 0.995, Math.abs(f.y()));
		double fl = Math.sqrt(f.x() * f.x() + f.z() * f.z());
		double sign = f.y() > 0.0 ? -1.0 : 1.0;
		double ux = sign * u.x();
		double uz = sign * u.z();
		double ul = Math.sqrt(ux * ux + uz * uz);
		double hx = 0.0;
		double hz = 0.0;
		if (fl > 1.0e-9) {
			hx += (1.0 - w) * f.x() / fl;
			hz += (1.0 - w) * f.z() / fl;
		}
		if (ul > 1.0e-9) {
			hx += w * ux / ul;
			hz += w * uz / ul;
		}
		if (hx * hx + hz * hz < 1.0e-18) {
			// Cas dégénéré (vue et haut tous deux verticaux : impossible pour une rotation) : cap précédent.
			return previous;
		}
		return unwrap(previous, yawOf(hx, hz));
	}

	/** Tangage de niveau (degrés) d'une vue d'avant {@code f} : {@code clamp(−asin(f.y), ±80)}. */
	public static double levelPitch(Vector3dc f) {
		return clamp(pitchOf(f.x(), f.y(), f.z()), -LEVEL_PITCH, LEVEL_PITCH);
	}

	/** Poids de l'horizon de niveau selon la gravité (m/s²) : {@code smoothstep(0,05 ; 0,35 ; g / 9,81)}. */
	public static double horizonWeight(double gravity) {
		return smoothstep(0.05, 0.35, gravity / 9.81);
	}

	/**
	 * Poids de l'horizon de niveau d'une vue de haut {@code upY} (composante verticale du haut du siège) : 1 tant que le siège
	 * n'est pas retourné, 0 sous {@code upY = −0,3}. Au-delà de la verticale (boucle, tonneau), le cap de niveau doit se
	 * retourner de 180° ; il le fait là où ce poids est nul : la caméra suit alors l'orientation 3 axes, sans saut.
	 */
	public static double uprightWeight(double upY) {
		return smoothstep(-0.30, 0.0, upY);
	}

	/**
	 * Orientation visée d'un véhicule ({@code CAMERA_DESIGN.md} décision 1) : sans niveau, {@code repère ⊗ regard ⊗ orbite}
	 * (3 axes, apesanteur) ; en gravité, mélange sphérique vers l'orientation de niveau (cap et tangage de la vue du siège,
	 * repère {@link #REAR}, tangage total borné à 85°), de poids {@code horizonWeight(g) · uprightWeight(haut.y)}. Garde le
	 * cap de niveau précédent pour le dérouler. Préalloué, sans allocation par appel.
	 */
	public static final class VehicleOrbit {
		private final Quaterniond view = new Quaterniond();
		private final Quaterniond level = new Quaterniond();
		private final Vector3d forward = new Vector3d();
		private final Vector3d up = new Vector3d();
		private double levelYaw;
		private boolean levelYawValid;
		private double weight;

		/** Oubli du cap précédent (nouvelle cible). */
		public void reset() {
			levelYawValid = false;
		}

		/** Poids de niveau de la dernière composition. */
		public double weight() {
			return weight;
		}

		public Quaterniond compose(Quaterniondc frame, double lookYaw, double lookPitch, double psi, double theta, double mirror, double gravity,
			Quaterniond dest) {
			orbit(frame, lookYaw, lookPitch, psi, theta, mirror, MAX_PITCH, dest);
			double horizon = horizonWeight(gravity);
			if (horizon <= 0.0) {
				weight = 0.0;
				return dest;
			}
			// Vue du siège (regard compris) : son avant et son haut donnent le cap et le tangage de niveau. Regard nul (pilote) : le
			// repère lui-même.
			if (lookYaw == 0.0 && lookPitch == 0.0) {
				view.set(frame);
			} else {
				orbit(frame, lookYaw, lookPitch, 0.0, 0.0, 0.0, MAX_PITCH, view);
			}
			view.transform(forward.set(0.0, 0.0, -1.0));
			view.transform(up.set(0.0, 1.0, 0.0));
			double yaw = levelYaw(forward, up, levelYawValid ? levelYaw : yawOf(forward.x, forward.z));
			levelYaw = yaw;
			levelYawValid = true;
			weight = horizon * uprightWeight(up.y);
			if (weight <= 0.0) {
				return dest;
			}
			orbit(REAR, yaw, levelPitch(forward), psi, theta, mirror, LEVEL_TOTAL_PITCH, level);
			return slerp(dest, level, weight, dest);
		}
	}

	/**
	 * Interpolation sphérique au plus court chemin de {@code from} vers {@code to} (poids {@code t} ∈ [0 ; 1]) dans {@code dest}
	 * ({@code dest} peut être {@code from}).
	 */
	public static Quaterniond slerp(Quaterniondc from, Quaterniondc to, double t, Quaterniond dest) {
		double ax = from.x();
		double ay = from.y();
		double az = from.z();
		double aw = from.w();
		double bx = to.x();
		double by = to.y();
		double bz = to.z();
		double bw = to.w();
		double dot = ax * bx + ay * by + az * bz + aw * bw;
		if (dot < 0.0) {
			bx = -bx;
			by = -by;
			bz = -bz;
			bw = -bw;
			dot = -dot;
		}
		double s0;
		double s1;
		if (dot > 0.9995) {
			s0 = 1.0 - t;
			s1 = t;
		} else {
			double theta = Math.acos(Math.min(1.0, dot));
			double sin = Math.sin(theta);
			s0 = Math.sin((1.0 - t) * theta) / sin;
			s1 = Math.sin(t * theta) / sin;
		}
		return dest.set(ax * s0 + bx * s1, ay * s0 + by * s1, az * s0 + bz * s1, aw * s0 + bw * s1).normalize();
	}

	/** Angle (degrés) ramené à moins d'un demi-tour de {@code previous}. */
	public static double unwrap(double previous, double angle) {
		return previous + wrapDegrees(angle - previous);
	}

	/** Angle ramené dans [−180 ; 180[. */
	public static double wrapDegrees(double degrees) {
		double wrapped = degrees % 360.0;
		if (wrapped >= 180.0) {
			wrapped -= 360.0;
		}
		if (wrapped < -180.0) {
			wrapped += 360.0;
		}
		return wrapped;
	}

	/** Raccord d'Hermite : 0 sous {@code edge0}, 1 au-delà de {@code edge1}. */
	public static double smoothstep(double edge0, double edge1, double x) {
		double t = clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
		return t * t * (3.0 - 2.0 * t);
	}

	public static double clamp(double value, double min, double max) {
		return value < min ? min : Math.min(value, max);
	}
}
