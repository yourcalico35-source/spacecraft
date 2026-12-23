package com.spacecraft.ship.collision;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.world.IslandSimulation;
import com.spacecraft.ship.physics.world.SimBody;
import java.util.List;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Corps simulé de test autour d'un {@link TestShip} (P8 lot A) : sa gravité comme seule force, aucun vaisseau-repère. Sert
 * aux îlots de JUnit ({@link IslandSimulation}).
 */
final class TestSimBody implements SimBody {
	final TestShip ship;
	/** Force monde supplémentaire (poussée de test), en plus de la gravité. */
	final Vector3d extraForce = new Vector3d();

	TestSimBody(TestShip ship) {
		this.ship = ship;
	}

	@Override
	public List<ShipEntity> members() {
		return List.of();
	}

	@Override
	public ShipEntity frame() {
		return null;
	}

	@Override
	public RigidBodyState state() {
		return ship.state;
	}

	@Override
	public double inverseMass() {
		return ship.inverseMass;
	}

	@Override
	public Matrix3dc inverseInertiaLocal() {
		return ship.inverseInertia;
	}

	@Override
	public Vector3dc centerOfMassLocal() {
		return ship.centerOfMass;
	}

	@Override
	public double boundingRadius() {
		BoundingBox bounds = ship.storage.bounds();
		if (bounds == null) {
			return 0.0;
		}
		Vector3d c = ship.centerOfMass;
		double dx = Math.max(Math.abs(bounds.minX() - c.x), Math.abs(bounds.maxX() + 1 - c.x));
		double dy = Math.max(Math.abs(bounds.minY() - c.y), Math.abs(bounds.maxY() + 1 - c.y));
		double dz = Math.max(Math.abs(bounds.minZ() - c.z), Math.abs(bounds.maxZ() + 1 - c.z));
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	@Override
	public CollisionBody collision() {
		return ship.body;
	}

	@Override
	public CollisionWorld collisionWorld() {
		return ship.world;
	}

	@Override
	public void accumulateForces(Vector3d force, Vector3d torque, double h) {
		force.add(0.0, -ship.gravity * ship.mass(), 0.0).add(extraForce);
	}

	@Override
	public boolean keepsAwake() {
		return false;
	}

	@Override
	public double maxLinearAcceleration() {
		return Math.abs(ship.gravity);
	}

	@Override
	public double maxAngularAcceleration() {
		return 0.0;
	}

	@Override
	public void writeBack() {
	}

	/** Obstacle immobile formé par un vaisseau de test (masse infinie ce tick). */
	static IslandSimulation.Obstacle obstacle(TestShip ship, int key) {
		return new IslandSimulation.Obstacle(ship.body, ship.state, ship.centerOfMass, null, key);
	}
}
