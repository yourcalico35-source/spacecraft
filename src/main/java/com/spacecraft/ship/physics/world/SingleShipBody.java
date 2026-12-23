package com.spacecraft.ship.physics.world;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.wheel.WheelService;
import java.util.List;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Corps simulé d'un vaisseau seul (lot 0) : l'état est celui du vaisseau, la masse et l'inertie sont ses valeurs propres
 * (lues une fois, à la création du corps pour le tick), les forces sont celles de {@code ShipForces} appliquées au vaisseau.
 * Résultats identiques bit à bit à l'ancienne voie de {@code ShipSimulation} (JUnit {@code SimBodyParityTest}).
 */
public final class SingleShipBody implements SimBody {
	private final ShipEntity ship;
	private final RigidBodyState state;
	private final double inverseMass;
	private final Matrix3d inverseInertiaLocal;

	/**
	 * @param state état cinématique du vaisseau (le sien, modifié en place) : réservé à {@code ShipEntity#physicsBody()},
	 *              ou à un appelant qui simule un état à part (tests)
	 */
	public SingleShipBody(ShipEntity ship, RigidBodyState state) {
		this(ship, state, ship.getInverseMass(), ship.getInverseInertia(new Matrix3d()));
	}

	/** Masse et inertie imposées (ancienne signature de {@code ShipSimulation#tick}). */
	public SingleShipBody(ShipEntity ship, RigidBodyState state, double inverseMass, Matrix3dc inverseInertiaLocal) {
		this.ship = ship;
		this.state = state;
		this.inverseMass = inverseMass;
		this.inverseInertiaLocal = new Matrix3d(inverseInertiaLocal);
		ship.getCollisionBody().bindShip(ship, ship.getStorage());
		// Roues du vaisseau (WHEELS_DESIGN, lot R2) : jeu gardé tant qu'elles ne changent pas, avant toute boîte balayée.
		WheelService.configure(ship, ship.getCollisionBody());
	}

	@Override
	public List<ShipEntity> members() {
		return List.of(ship);
	}

	@Override
	public ShipEntity frame() {
		return ship;
	}

	@Override
	public RigidBodyState state() {
		return state;
	}

	@Override
	public double inverseMass() {
		return inverseMass;
	}

	@Override
	public Matrix3dc inverseInertiaLocal() {
		return inverseInertiaLocal;
	}

	@Override
	public Vector3dc centerOfMassLocal() {
		return ship.getCenterOfMass();
	}

	@Override
	public double boundingRadius() {
		return ship.getBoundingRadius();
	}

	@Override
	public CollisionBody collision() {
		return ship.getCollisionBody();
	}

	@Override
	public CollisionWorld collisionWorld() {
		return LevelCollisionWorld.forSimulation(ship.level());
	}

	@Override
	public void accumulateForces(Vector3d force, Vector3d torque, double h) {
		for (ShipForceProvider provider : ShipForces.providers()) {
			provider.accumulate(ship, state, force, torque, h);
		}
	}

	@Override
	public boolean keepsAwake() {
		return ShipSimulation.anyKeepsAwake(ship);
	}

	@Override
	public double maxLinearAcceleration() {
		return ShipSimulation.maxLinearAcceleration(ship);
	}

	@Override
	public double maxAngularAcceleration() {
		return ShipSimulation.maxAngularAcceleration(ship);
	}

	@Override
	public void writeBack() {
		// L'état simulé est celui du vaisseau : rien à recopier.
	}
}
