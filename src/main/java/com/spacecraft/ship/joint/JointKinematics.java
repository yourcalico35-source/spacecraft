package com.spacecraft.ship.joint;

import com.spacecraft.ship.dock.LocalTransform;
import net.minecraft.core.BlockPos;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Cinématique d'une articulation (P9_DESIGN §5.2), logique pure (JUnit {@code JointKinematicsTest}). Conventions :
 * {@code Z} = repère local de la tête → repère local de la base à θ = 0 (« transformation zéro » portée par le lien), et
 * {@link JointAxis} dans le repère de la base.
 * <pre>
 * T(θ)       = J(θ) ∘ Z                          tête → base
 * p_base     = O + M(θ)·(Z(p_tête) − O)  (+ θ·a pour un piston)
 * u(p)       = θ̇·a × (p − O)    ω_rel = θ̇·a     rotor, charnière (repère de la base)
 * u(p)       = θ̇·a              ω_rel = 0       piston
 * </pre>
 */
public final class JointKinematics {
	private JointKinematics() {
	}

	/** {@code T(θ)} : repère local de la tête → repère local de la base. */
	public static LocalTransform headToBase(JointAxis axis, LocalTransform zero, double value) {
		return axis.motion(value).compose(zero);
	}

	/** {@code T(θ)⁻¹} : repère local de la base → repère local de la tête. */
	public static LocalTransform baseToHead(JointAxis axis, LocalTransform zero, double value) {
		return headToBase(axis, zero, value).inverse();
	}

	/**
	 * Transformation zéro d'une tête créée par sa base : la tête a les axes de la base et son bloc local {@code headLocal}
	 * occupe la case {@code headCell} du repère de la base (translation entière).
	 */
	public static LocalTransform spawnZero(BlockPos headCell, BlockPos headLocal) {
		return new LocalTransform(new Quaterniond(), new Vector3d(headCell.getX() - headLocal.getX(), headCell.getY() - headLocal.getY(),
			headCell.getZ() - headLocal.getZ()));
	}

	/** Vitesse relative (repère de la base) du point {@code point} (repère de la base) de la tête, à la vitesse articulaire {@code rate}. */
	public static Vector3d pointVelocity(JointAxis axis, double rate, Vector3dc point, Vector3d dest) {
		if (!axis.kind().rotates()) {
			return dest.set(axis.axis()).mul(rate);
		}
		Vector3d lever = new Vector3d(point).sub(axis.origin());
		return dest.set(axis.axis()).mul(rate).cross(lever);
	}

	/** Vitesse angulaire relative de la tête (repère de la base). */
	public static Vector3d angularVelocity(JointAxis axis, double rate, Vector3d dest) {
		return axis.kind().rotates() ? dest.set(axis.axis()).mul(rate) : dest.zero();
	}

	/**
	 * Valeur articulaire qui, sur la géométrie {@code axis}, mène le mieux la transformation zéro {@code zero} à la
	 * transformation tête → base observée {@code actual} (rattachement d'une tête libre, P9_DESIGN §5.3) : angle de la
	 * rotation résiduelle autour de l'axe (rotor, charnière), ou avance le long de l'axe (piston).
	 */
	public static double valueBetween(JointAxis axis, LocalTransform zero, LocalTransform actual) {
		// Résidu R = actual ∘ zero⁻¹ (repère de la base) : J(θ) idéalement.
		LocalTransform residual = actual.compose(zero.inverse());
		if (!axis.kind().rotates()) {
			return residual.translation().dot(axis.axis());
		}
		Quaterniond q = new Quaterniond(residual.rotation());
		// Projection sur l'axe (décomposition « swing-twist ») : angle du twist.
		double projection = q.x() * axis.axis().x() + q.y() * axis.axis().y() + q.z() * axis.axis().z();
		return wrapAngle(2.0 * Math.atan2(projection, q.w()));
	}

	/** Angle ramené dans {@code (−π, π]}. */
	public static double wrapAngle(double angle) {
		double wrapped = Math.IEEEremainder(angle, 2.0 * Math.PI);
		return wrapped <= -Math.PI ? wrapped + 2.0 * Math.PI : wrapped;
	}
}
