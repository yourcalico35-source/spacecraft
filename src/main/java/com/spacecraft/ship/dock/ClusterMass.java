package com.spacecraft.ship.dock;

import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.List;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Masse d'un groupe amarré et dérivation des membres (P8_DESIGN §5.3), logique pure (JUnit {@code ClusterMassTest}).
 * Repère : celui du membre-repère.
 * <pre>
 * C = Σ m_i (R_i c_i + t_i) / M
 * I = Σ [ R_i I_i R_iᵀ + m_i ((d_i·d_i) E − d_i d_iᵀ) ],  d_i = R_i c_i + t_i − C
 * </pre>
 * Formation (conservation de la quantité de mouvement) : {@code v_c = Σ m_i v_i / M},
 * {@code L = Σ [I_i^monde ω_i + m_i (x_i − x_c) × v_i]}, {@code ω_c = (R_F I R_Fᵀ)⁻¹ L}.
 * Dérivation : {@code q_i = q_c ⊗ q(R_i)}, {@code x_i = x_c + R_c (R_i c_i + t_i − C)},
 * {@code v_i = v_c + ω_c × (x_i − x_c)}, {@code ω_i = ω_c}.
 */
public final class ClusterMass {
	private ClusterMass() {
	}

	/**
	 * Masse d'un membre.
	 *
	 * @param centerOfMass centre de masse, repère local du membre
	 * @param inertia      tenseur d'inertie autour de son centre de masse, repère local du membre
	 * @param transform    {@code T_i} : repère local du membre → repère du groupe
	 */
	public record Member(double mass, Vector3dc centerOfMass, Matrix3dc inertia, LocalTransform transform) {
	}

	/** Masse, centre de masse et inertie (autour du centre de masse) du groupe, repère du membre-repère. */
	public record Composite(double mass, Vector3d centerOfMass, Matrix3d inertia) {
		/** 1/M ; 0 pour un groupe sans masse. */
		public double inverseMass() {
			return mass > 0.0 ? 1.0 / mass : 0.0;
		}

		public Matrix3d inverseInertia(Matrix3d dest) {
			return ShipPhysics.invertInertia(inertia, dest);
		}
	}

	/** Composition des masses (formules de la classe). */
	public static Composite compose(List<Member> members) {
		double total = 0.0;
		Vector3d weighted = new Vector3d();
		Vector3d center = new Vector3d();
		for (Member member : members) {
			member.transform().apply(member.centerOfMass(), center);
			weighted.fma(member.mass(), center);
			total += member.mass();
		}
		Vector3d composite = total > 0.0 ? weighted.div(total) : weighted.zero();
		Matrix3d inertia = new Matrix3d().zero();
		Matrix3d rotation = new Matrix3d();
		Matrix3d term = new Matrix3d();
		Vector3d d = new Vector3d();
		for (Member member : members) {
			member.transform().rotationMatrix(rotation);
			// R I Rᵀ
			term.set(rotation).mul(member.inertia()).mul(new Matrix3d(rotation).transpose());
			inertia.add(term);
			member.transform().apply(member.centerOfMass(), d).sub(composite);
			double m = member.mass();
			double dd = d.lengthSquared();
			// m ((d·d) E − d dᵀ), colonne par colonne (JOML : mCL = colonne C, ligne L).
			inertia.m00 += m * (dd - d.x * d.x);
			inertia.m11 += m * (dd - d.y * d.y);
			inertia.m22 += m * (dd - d.z * d.z);
			inertia.m01 -= m * d.x * d.y;
			inertia.m10 -= m * d.x * d.y;
			inertia.m02 -= m * d.x * d.z;
			inertia.m20 -= m * d.x * d.z;
			inertia.m12 -= m * d.y * d.z;
			inertia.m21 -= m * d.y * d.z;
		}
		return new Composite(total, composite, inertia);
	}

	/** État d'un membre pour la conservation de la quantité de mouvement (repère monde). */
	public record MemberMotion(double mass, Vector3dc position, Quaterniondc rotation, Matrix3dc inertiaLocal, Vector3dc velocity,
			Vector3dc angularVelocity) {
	}

	/**
	 * Vitesses du groupe à sa formation (quantité de mouvement et moment cinétique conservés), centre de masse du groupe
	 * en {@code center} (monde), orientation du repère {@code frameRotation}. Écrit {@code velocity} et
	 * {@code angularVelocity}.
	 */
	public static void formationVelocity(List<MemberMotion> members, Composite composite, Vector3dc center, Quaterniondc frameRotation,
			Vector3d velocity, Vector3d angularVelocity) {
		velocity.zero();
		Vector3d momentum = new Vector3d();
		Matrix3d rotation = new Matrix3d();
		Matrix3d world = new Matrix3d();
		Vector3d lever = new Vector3d();
		Vector3d spin = new Vector3d();
		for (MemberMotion member : members) {
			velocity.fma(member.mass(), member.velocity());
			member.rotation().get(rotation);
			world.set(rotation).mul(member.inertiaLocal()).mul(new Matrix3d(rotation).transpose());
			world.transform(member.angularVelocity(), spin);
			momentum.add(spin);
			lever.set(member.position()).sub(center).cross(member.velocity()).mul(member.mass());
			momentum.add(lever);
		}
		if (composite.mass() > 0.0) {
			velocity.div(composite.mass());
		}
		frameRotation.get(rotation);
		Matrix3d inertiaWorld = new Matrix3d(rotation).mul(composite.inertia()).mul(new Matrix3d(rotation).transpose());
		Matrix3d inverse = ShipPhysics.invertInertia(inertiaWorld, new Matrix3d());
		inverse.transform(momentum, angularVelocity);
	}

	/** Centre de masse monde du groupe : {@code x_c = x_F + R_F (C − c_F)}. */
	public static Vector3d centerWorld(Vector3dc framePosition, Quaterniondc frameRotation, Vector3dc frameCenter, Vector3dc compositeCenter,
			Vector3d dest) {
		dest.set(compositeCenter).sub(frameCenter);
		frameRotation.transform(dest);
		return dest.add(framePosition);
	}

	/**
	 * Pose et vitesses d'un membre dérivées de l'état du groupe ({@code group} : centre de masse, orientation du repère,
	 * vitesses), son centre de masse local {@code memberCenter} et sa transformation {@code T_i}. Écrit dans {@code dest}.
	 */
	public static RigidBodyState deriveMember(RigidBodyState group, Vector3dc compositeCenter, Vector3dc memberCenter, LocalTransform transform,
			RigidBodyState dest) {
		Vector3d offset = transform.apply(memberCenter, new Vector3d()).sub(compositeCenter);
		group.rotation.transform(offset);
		dest.position.set(group.position).add(offset);
		dest.rotation.set(group.rotation).mul(transform.rotation()).normalize();
		dest.angularVelocity.set(group.angularVelocity);
		dest.velocity.set(group.angularVelocity).cross(offset).add(group.velocity);
		return dest;
	}

	/** Orientation monde d'un membre : {@code q_c ⊗ q(R_i)}. */
	public static Quaterniond memberRotation(Quaterniondc groupRotation, LocalTransform transform, Quaterniond dest) {
		return dest.set(groupRotation).mul(transform.rotation()).normalize();
	}
}
