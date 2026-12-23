package com.spacecraft.camera;

import org.joml.Quaterniond;
import org.joml.Quaterniondc;

/**
 * Ressort critique d'une orientation ({@code CAMERA_DESIGN.md} décision 2) : l'écart à la cible est le vecteur de rotation
 * {@code e = log(Q ⊗ Q_cible⁻¹)} par le plus court chemin (repère monde), amorti composante par composante par un ressort
 * critique exact ; {@code Q = exp(e') ⊗ Q_cible}. Au-delà de {@value #SNAP_DEGREES}° d'écart (ambiguïté du demi-tour), saut
 * direct sur la cible. Sans allocation.
 */
public final class RotationSpring {
	public static final double SNAP_DEGREES = 170.0;
	private static final double SNAP_ANGLE = Math.toRadians(SNAP_DEGREES);

	private final Quaterniond rotation = new Quaterniond();
	private final Quaterniond delta = new Quaterniond();
	private final CriticalSpring errorX = new CriticalSpring();
	private final CriticalSpring errorY = new CriticalSpring();
	private final CriticalSpring errorZ = new CriticalSpring();
	private boolean initialized;
	/** Sauts directs (écart de plus de 170°), pour les tests et les statistiques. */
	public int snaps;

	public Quaterniondc rotation() {
		return rotation;
	}

	public boolean initialized() {
		return initialized;
	}

	/** Départ sur la cible, au repos. */
	public void reset(Quaterniondc target) {
		rotation.set(target).normalize();
		errorX.reset(0.0);
		errorY.reset(0.0);
		errorZ.reset(0.0);
		initialized = true;
	}

	/** Écart angulaire courant à {@code target} (radians, plus court chemin). */
	public double angleTo(Quaterniondc target) {
		target.conjugate(delta).premul(rotation);
		double w = Math.abs(delta.w);
		double v = Math.sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z);
		return 2.0 * Math.atan2(v, w);
	}

	/** Une image de {@code dt} secondes vers {@code target} ; pulsation infinie : rigide. */
	public Quaterniondc step(Quaterniondc target, double omega, double dt) {
		if (!initialized || CriticalSpring.isRigid(omega)) {
			reset(target);
			return rotation;
		}
		// delta = Q ⊗ cible⁻¹, au signe près (plus court chemin : w ≥ 0).
		target.conjugate(delta).premul(rotation);
		double len = Math.sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z + delta.w * delta.w);
		if (!(len > 1.0e-12)) {
			reset(target);
			return rotation;
		}
		double sign = delta.w < 0.0 ? -1.0 / len : 1.0 / len;
		double x = delta.x * sign;
		double y = delta.y * sign;
		double z = delta.z * sign;
		double w = delta.w * sign;
		double v = Math.sqrt(x * x + y * y + z * z);
		double angle = 2.0 * Math.atan2(v, w);
		if (angle > SNAP_ANGLE) {
			snaps++;
			reset(target);
			return rotation;
		}
		// log : vecteur de rotation (axe × angle) ; près de l'identité, 2·v.
		double scale = v < 1.0e-9 ? 2.0 : angle / v;
		errorX.set(x * scale, errorX.velocity());
		errorY.set(y * scale, errorY.velocity());
		errorZ.set(z * scale, errorZ.velocity());
		double ex = errorX.step(0.0, omega, dt);
		double ey = errorY.step(0.0, omega, dt);
		double ez = errorZ.step(0.0, omega, dt);
		// exp, puis Q = exp(e') ⊗ cible.
		double a = Math.sqrt(ex * ex + ey * ey + ez * ez);
		double half = a * 0.5;
		double s = a < 1.0e-12 ? 0.5 : Math.sin(half) / a;
		delta.set(ex * s, ey * s, ez * s, Math.cos(half));
		rotation.set(delta).mul(target).normalize();
		return rotation;
	}
}
