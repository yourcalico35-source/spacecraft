package com.spacecraft.ship.joint;

import com.spacecraft.ship.physics.ShipPhysics;
import java.util.List;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Conservation de la quantité de mouvement d'un groupe simulé quand une articulation bouge (P9_DESIGN §5.4, D2), logique
 * pure (JUnit {@code JointMomentumTest}).
 *
 * <p>État du groupe : centre de masse {@code x_c} (monde), vitesse {@code v_c}, vitesse angulaire {@code ω_c} du repère ;
 * chaque membre {@code i} a, en plus du mouvement rigide du repère, une vitesse interne {@code u_i} (de son centre de masse)
 * et une vitesse angulaire interne {@code ω_rel,i}, dues aux articulations entre lui et le membre-repère (repère monde).
 * <ul>
 *   <li><b>Quantité de mouvement</b> : la recomposition garde {@code x_c} (le repère se décale de {@code −R·(C' − C)}),
 *       donc {@code P = M·v_c} exactement ; {@code v_c} n'est pas modifiée. La vitesse réelle d'un membre est
 *       {@code v_c + ω_c × (x_i − x_c) + u_i − P_int/M} ({@link #memberVelocity}).</li>
 *   <li><b>Moment cinétique</b> (autour de {@code x_c}) : {@code L = I·ω_c + L_int}, avec
 *       {@code L_int = Σ [I_i ω_rel,i + m_i (x_i − x_c) × u_i]} ; d'où
 *       {@code ω_c' = I'⁻¹ (I ω_c + L_int − L_int')} ({@link #angularVelocityAfter}).</li>
 * </ul>
 */
public final class JointMomentum {
	private JointMomentum() {
	}

	/**
	 * Membre du groupe (repère monde).
	 *
	 * @param position        centre de masse du membre
	 * @param inertiaWorld    tenseur d'inertie autour de son centre de masse, axes monde
	 * @param internalVelocity vitesse interne {@code u_i} de son centre de masse
	 * @param internalSpin    vitesse angulaire interne {@code ω_rel,i}
	 */
	public record Member(double mass, Vector3dc position, Matrix3dc inertiaWorld, Vector3dc internalVelocity, Vector3dc internalSpin) {
	}

	/** {@code P_int = Σ m_i u_i}. */
	public static Vector3d internalMomentum(List<Member> members, Vector3d dest) {
		dest.zero();
		for (Member member : members) {
			dest.fma(member.mass(), member.internalVelocity());
		}
		return dest;
	}

	/** {@code L_int = Σ [I_i ω_rel,i + m_i (x_i − x_c) × u_i]} autour de {@code center}. */
	public static Vector3d internalAngularMomentum(List<Member> members, Vector3dc center, Vector3d dest) {
		dest.zero();
		Vector3d spin = new Vector3d();
		Vector3d lever = new Vector3d();
		for (Member member : members) {
			member.inertiaWorld().transform(member.internalSpin(), spin);
			dest.add(spin);
			lever.set(member.position()).sub(center).cross(member.internalVelocity()).mul(member.mass());
			dest.add(lever);
		}
		return dest;
	}

	/**
	 * Vitesse angulaire du repère après le pas articulaire : {@code ω' = I'⁻¹ (I ω + L_int − L_int')} (inerties du groupe
	 * autour de {@code x_c}, axes monde, avant et après).
	 */
	public static Vector3d angularVelocityAfter(Matrix3dc inertiaBefore, Vector3dc angularVelocity, Vector3dc internalBefore,
			Matrix3dc inertiaAfter, Vector3dc internalAfter, Vector3d dest) {
		Vector3d momentum = inertiaBefore.transform(angularVelocity, new Vector3d()).add(internalBefore).sub(internalAfter);
		Matrix3d inverse = ShipPhysics.invertInertia(new Matrix3d(inertiaAfter), new Matrix3d());
		return inverse.transform(momentum, dest);
	}

	/** Vitesse réelle du centre de masse d'un membre : {@code v_c + ω_c × (x_i − x_c) + u_i − P_int/M}. */
	public static Vector3d memberVelocity(Vector3dc groupVelocity, Vector3dc angularVelocity, Vector3dc center, Vector3dc memberPosition,
			Vector3dc internalVelocity, Vector3dc internalMomentum, double totalMass, Vector3d dest) {
		Vector3d lever = new Vector3d(memberPosition).sub(center);
		dest.set(angularVelocity).cross(lever).add(groupVelocity).add(internalVelocity);
		if (totalMass > 0.0) {
			dest.fma(-1.0 / totalMass, internalMomentum);
		}
		return dest;
	}

	/** Quantité de mouvement totale {@code Σ m_i v_i} (vérification). */
	public static Vector3d totalMomentum(List<Double> masses, List<? extends Vector3dc> velocities, Vector3d dest) {
		dest.zero();
		for (int i = 0; i < masses.size(); i++) {
			dest.fma(masses.get(i), velocities.get(i));
		}
		return dest;
	}

	/** Moment cinétique total autour de {@code center} : {@code Σ [I_i ω_i + m_i (x_i − c) × v_i]} (vérification). */
	public static Vector3d totalAngularMomentum(List<Double> masses, List<? extends Vector3dc> positions, List<? extends Matrix3dc> inertias,
			List<? extends Vector3dc> velocities, List<? extends Vector3dc> spins, Vector3dc center, Vector3d dest) {
		dest.zero();
		Vector3d term = new Vector3d();
		for (int i = 0; i < masses.size(); i++) {
			inertias.get(i).transform(spins.get(i), term);
			dest.add(term);
			term.set(positions.get(i)).sub(center).cross(velocities.get(i)).mul(masses.get(i));
			dest.add(term);
		}
		return dest;
	}
}
