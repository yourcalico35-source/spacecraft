package com.spacecraft.ship.physics;

import com.spacecraft.ship.ShipEntity;
import org.joml.Vector3d;

/**
 * Source de forces appliquées à un vaisseau à chaque sous-pas (gravité, propulseurs, gyroscopes…).
 * Les fournisseurs sont enregistrés une fois pour toutes dans {@link ShipForces}.
 */
public interface ShipForceProvider {
	/**
	 * Ajoute à {@code force} (N) et {@code torque} (N·m), repère monde, ce que cette source applique
	 * pendant le sous-pas de durée {@code dt} (s). Ne modifie pas {@code state}.
	 */
	void accumulate(ShipEntity ship, RigidBodyState state, Vector3d force, Vector3d torque, double dt);

	/**
	 * Vrai si cette source doit empêcher le vaisseau de s'endormir (pilote aux commandes,
	 * gravité non compensée par un appui…). Évalué une fois par tick.
	 */
	default boolean keepsAwake(ShipEntity ship) {
		return false;
	}

	/**
	 * Borne de l'accélération linéaire (m/s²) que cette source peut donner au vaisseau pendant le tick qui commence :
	 * marge de la zone examinée par les collisions ({@code WorldContactGenerator}). Évalué une fois par tick simulé.
	 */
	default double maxLinearAcceleration(ShipEntity ship) {
		return 0.0;
	}

	/** Borne de l'accélération angulaire (rad/s²), même usage. */
	default double maxAngularAcceleration(ShipEntity ship) {
		return 0.0;
	}
}
