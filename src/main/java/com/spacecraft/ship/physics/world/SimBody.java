package com.spacecraft.ship.physics.world;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.physics.RigidBodyState;
import java.util.List;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Unité simulée par {@code ShipSimulation} (P8_DESIGN §3.3) : un vaisseau seul ({@link SingleShipBody}, lot 0) ou un
 * groupe amarré simulé comme un seul corps rigide (lot B, {@code ClusterBody}). La simulation ne connaît que cette
 * interface : état cinématique, masse, collisions, forces et bornes d'accélération.
 *
 * <p>Les valeurs de masse et d'inertie sont figées pour le tick (lues une fois à la création du corps) ; l'état
 * ({@link #state()}) est modifié en place par la simulation, puis {@link #writeBack()} répercute le résultat sur les
 * membres (rien à faire pour un vaisseau seul, dont l'état est celui du vaisseau).
 */
public interface SimBody {
	/** Vaisseaux portés par ce corps ; le premier est le repère ({@link #frame()}). */
	List<ShipEntity> members();

	/**
	 * Vaisseau-repère : ses coordonnées locales sont celles du corps, ses écouteurs reçoivent les chocs. Null seulement
	 * pour un corps de test (JUnit) sans entité, qui ne doit alors produire aucun choc écouté.
	 */
	@Nullable ShipEntity frame();

	/** État cinématique du corps (centre de masse, orientation, vitesses), modifié en place par la simulation. */
	RigidBodyState state();

	/** 1/M ; 0 pour un corps de masse infinie. */
	double inverseMass();

	/** Inverse du tenseur d'inertie autour du centre de masse, repère local du repère. */
	Matrix3dc inverseInertiaLocal();

	/** Centre de masse, repère local du repère. */
	Vector3dc centerOfMassLocal();

	/** Distance maximale du centre de masse à un coin des blocs : vitesse des extrémités en rotation (sous-pas). */
	double boundingRadius();

	/** État de collision (coque, contacts, appui) du corps, stockage déjà associé. */
	CollisionBody collision();

	/** Monde contre lequel le corps entre en collision (lecture non chargeante). */
	CollisionWorld collisionWorld();

	/**
	 * Ajoute à {@code force} (N) et {@code torque} (N·m), repère monde, les forces du sous-pas de durée {@code h} (s) :
	 * somme des sources de forces ({@code ShipForces}) appliquées à chaque membre.
	 */
	void accumulateForces(Vector3d force, Vector3d torque, double h);

	/** Vrai si une source de forces d'un membre demande que le corps reste éveillé. */
	boolean keepsAwake();

	/** Borne de l'accélération linéaire (m/s²) pour le tick qui commence (marge de la phase large). */
	double maxLinearAcceleration();

	/** Borne de l'accélération angulaire (rad/s²), même usage. */
	double maxAngularAcceleration();

	/** Fin d'un tick simulé : l'état du corps est répercuté sur ses membres (poses dérivées d'un groupe, lot B). */
	void writeBack();
}
