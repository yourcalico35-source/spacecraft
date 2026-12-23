package com.spacecraft.ship.physics;

import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Intégration du corps rigide d'un vaisseau (code commun, sans dépendance serveur ni client,
 * pour pouvoir servir plus tard à la prédiction côté client).
 *
 * <p>Euler semi-implicite : les vitesses sont mises à jour d'abord, puis la pose avec les nouvelles vitesses.
 * L'orientation est intégrée par l'application exponentielle ({@code q ← exp(½·ω·dt) ⊗ q}), exacte pour une
 * vitesse angulaire constante, puis renormalisée.
 */
public final class ShipPhysics {
	/** Durée d'un tick serveur (s). */
	public static final double TICK_SECONDS = 0.05;

	private ShipPhysics() {
	}

	/** Paramètres d'intégration (bornes et amortissements, en 1/s). */
	public record Settings(double maxLinearSpeed, double maxAngularSpeed, double linearDamping, double angularDamping) {
		public static final Settings DEFAULT = new Settings(100.0, Math.PI, 0.0, 0.0);
	}

	/** Mouvement libre (aucune force) pendant {@code dt} secondes. */
	public static void integrate(RigidBodyState state, Settings settings, double dt) {
		step(state, 0.0, null, null, null, settings, dt);
	}

	/**
	 * Un pas d'intégration.
	 *
	 * @param inverseMass      1/M (0 = masse infinie)
	 * @param inverseInertiaLocal inverse du tenseur d'inertie autour du centre de masse, repère local (null = pas de couple)
	 * @param force            force monde appliquée au centre de masse (N), ou null
	 * @param torque           couple monde (N·m), ou null
	 */
	public static void step(RigidBodyState state, double inverseMass, Matrix3dc inverseInertiaLocal,
			Vector3dc force, Vector3dc torque, Settings settings, double dt) {
		integrateVelocity(state, inverseMass, inverseInertiaLocal, force, torque, settings, dt);
		integratePose(state, dt);
	}

	/**
	 * Première moitié d'un pas : vitesses (forces, couple, amortissements, bornes). Les contacts se résolvent
	 * entre cette moitié et {@link #integratePose}, pour que la pose avance avec des vitesses déjà corrigées.
	 */
	public static void integrateVelocity(RigidBodyState state, double inverseMass, Matrix3dc inverseInertiaLocal,
			Vector3dc force, Vector3dc torque, Settings settings, double dt) {
		if (force != null && inverseMass > 0.0) {
			state.velocity.fma(inverseMass * dt, force);
		}
		if (torque != null && inverseInertiaLocal != null) {
			// I_monde⁻¹ = R·I_local⁻¹·Rᵀ, appliqué sans construire la matrice monde.
			Vector3d t = state.rotation.transformInverse(new Vector3d(torque));
			inverseInertiaLocal.transform(t);
			state.rotation.transform(t);
			state.angularVelocity.fma(dt, t);
		}
		applyDamping(state.velocity, settings.linearDamping(), dt);
		applyDamping(state.angularVelocity, settings.angularDamping(), dt);
		clampLength(state.velocity, settings.maxLinearSpeed());
		clampLength(state.angularVelocity, settings.maxAngularSpeed());
	}

	/** Seconde moitié d'un pas : la pose avance avec les vitesses courantes. */
	public static void integratePose(RigidBodyState state, double dt) {
		state.position.fma(dt, state.velocity);
		rotate(state.rotation, state.angularVelocity, dt);
	}

	/** {@code q ← exp(½·ω·dt) ⊗ q} : rotation d'angle |ω|·dt autour de ω (repère monde), puis renormalisation. */
	public static void rotate(Quaterniond rotation, Vector3dc angularVelocity, double dt) {
		double speed = angularVelocity.length();
		if (speed < 1.0e-12) {
			return;
		}
		double angle = speed * dt;
		Quaterniond delta = new Quaterniond().rotationAxis(angle,
			angularVelocity.x() / speed, angularVelocity.y() / speed, angularVelocity.z() / speed);
		delta.mul(rotation, rotation);
		rotation.normalize();
	}

	/** Nombre de sous-pas pour qu'un point ne parcoure pas plus de 0,45 bloc par sous-pas (utile aux collisions). */
	public static int substeps(Vector3dc velocity, double dt) {
		return substeps(velocity.length(), dt);
	}

	/**
	 * Même règle pour la vitesse maximale d'un point du corps ({@code |v| + |ω|·rayon}) : la rotation d'un grand
	 * vaisseau déplace ses extrémités bien plus vite que son centre de masse.
	 */
	public static int substeps(double pointSpeed, double dt) {
		int n = (int) Math.ceil(pointSpeed * dt / 0.45);
		return Math.clamp(n, 1, 12);
	}

	/** Inverse d'un tenseur d'inertie ; nul (pas de rotation possible) s'il est singulier. */
	public static Matrix3d invertInertia(Matrix3dc inertia, Matrix3d dest) {
		double det = inertia.determinant();
		if (Math.abs(det) < 1.0e-9) {
			return dest.zero();
		}
		return inertia.invert(dest);
	}

	private static void applyDamping(Vector3d v, double damping, double dt) {
		if (damping > 0.0) {
			v.mul(Math.max(0.0, 1.0 - damping * dt));
		}
	}

	/**
	 * Ramène les vitesses du corps dans leurs bornes ; vrai s'il a fallu en réduire une. Après la résolution des contacts de
	 * chaque sous-pas : {@link ShipSimulation#boundSpeeds}.
	 */
	public static boolean clampSpeeds(RigidBodyState state, Settings settings) {
		boolean linear = clampLength(state.velocity, settings.maxLinearSpeed());
		boolean angular = clampLength(state.angularVelocity, settings.maxAngularSpeed());
		return linear || angular;
	}

	/** Ramène {@code v} à une norme d'au plus {@code max} (même direction) ; vrai s'il a fallu le réduire. */
	public static boolean clampLength(Vector3d v, double max) {
		double lengthSquared = v.lengthSquared();
		if (lengthSquared > max * max) {
			v.mul(max / Math.sqrt(lengthSquared));
			return true;
		}
		return false;
	}
}
