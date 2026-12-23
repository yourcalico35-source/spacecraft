package com.spacecraft.ship.physics;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/** Poids du vaisseau : {@code m·g} au centre de masse (aucun couple), plus les champs des générateurs ({@link VehicleGravity}). */
public final class GravityForce implements ShipForceProvider {
	private final Vector3d g = new Vector3d();

	@Override
	public void accumulate(ShipEntity ship, RigidBodyState state, Vector3d force, Vector3d torque, double dt) {
		if (!ShipSettings.gravityEnabled) {
			return;
		}
		GravityField.at(ship.level(), state.position.x, state.position.y, state.position.z, g);
		force.fma(ship.getMass(), g);
		ship.vehicleGravity().accumulate(force, torque);
	}

	@Override
	public double maxLinearAcceleration(ShipEntity ship) {
		if (!ShipSettings.gravityEnabled) {
			return 0.0;
		}
		double natural = GravityField.magnitude(ship.level(), ship.getY());
		Vector3dc field = ship.vehicleGravity().field();
		return (field.lengthSquared() == 0.0 ? natural : Vector3d.length(field.x(), field.y() - natural, field.z()))
			+ ship.vehicleGravity().reactionAcceleration();
	}

	/**
	 * Seul un vaisseau non supporté est tenu éveillé par la gravité : un vaisseau posé (en contact avec le monde
	 * au dernier tick simulé, ou garé) peut s'endormir. Il est réveillé si le monde change sous lui
	 * ({@code ShipManager#onWorldBlockChanged}), si ses blocs changent, ou si le champ d'un générateur change.
	 */
	@Override
	public boolean keepsAwake(ShipEntity ship) {
		if (!ShipSettings.gravityEnabled || ship.getMass() <= 0.0) {
			return false;
		}
		VehicleGravity artificial = ship.vehicleGravity();
		boolean changed = artificial.changedAtRest();
		return changed || !ship.isSupported() && (GravityField.magnitude(ship.level(), ship.getY()) > 0.0 || artificial.isPulled());
	}
}
