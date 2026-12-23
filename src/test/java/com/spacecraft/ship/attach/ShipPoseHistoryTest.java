package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.spacecraft.ship.math.ShipTransform;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Historique des poses : interpolation entre deux ticks, bornes, anneau plein, vitesse d'un point. */
class ShipPoseHistoryTest {
	private static ShipTransform pose(double x, double yaw) {
		return new ShipTransform(new Vector3d(x, 64, 0), new Quaterniond().rotationY(yaw), new Vector3d(1, 0.5, 1));
	}

	@Test
	void emptyHistoryHasNoPose() {
		ShipPoseHistory history = new ShipPoseHistory(8);
		assertNull(history.at(10.0));
		assertEquals(0.0, history.pointVelocity(10.0, new Vector3d(1, 2, 3), new Vector3d()).length());
	}

	@Test
	void interpolatesBetweenTicksAndClampsAtBounds() {
		ShipPoseHistory history = new ShipPoseHistory(8);
		ShipTransform a = pose(0, 0);
		ShipTransform b = pose(1, 0.2);
		history.record(100, a, new Vector3d(20, 0, 0), new Vector3d());
		history.record(101, b, new Vector3d(20, 0, 0), new Vector3d());
		assertSame(a, history.at(100.0));
		assertSame(b, history.at(101.0));
		assertSame(a, history.at(42.0), "avant l'historique : la plus ancienne pose");
		assertSame(b, history.at(1.0e9), "après l'historique : la plus récente pose");
		ShipTransform mid = history.at(100.25);
		assertEquals(0.25, mid.position().x(), 1.0e-12);
		assertEquals(0.0, new Quaterniond(mid.rotation()).difference(new Quaterniond().rotationY(0.05), new Quaterniond()).angle(), 1.0e-9);
	}

	@Test
	void ringKeepsOnlyTheLatestEntries() {
		ShipPoseHistory history = new ShipPoseHistory(4);
		for (int tick = 0; tick < 10; tick++) {
			history.record(tick, pose(tick, 0), new Vector3d(), new Vector3d());
		}
		assertEquals(4, history.size());
		assertEquals(6, history.oldest().tick());
		assertEquals(9, history.newest().tick());
		assertEquals(6.0, history.at(0.0).position().x(), 1.0e-12);
		assertEquals(7.5, history.at(7.5).position().x(), 1.0e-12);
		// Même tick : remplacé ; tick antérieur : l'historique repart de zéro.
		history.record(9, pose(42, 0), new Vector3d(), new Vector3d());
		assertEquals(42.0, history.at(9.0).position().x(), 1.0e-12);
		history.record(3, pose(3, 0), new Vector3d(), new Vector3d());
		assertEquals(1, history.size());
	}

	@Test
	void pointVelocityAddsRotation() {
		ShipPoseHistory history = new ShipPoseHistory(4);
		history.record(5, pose(0, 0), new Vector3d(10, 0, 0), new Vector3d(0, 1, 0));
		// Point à 2 m en +Z du centre de masse : ω × r = (0,1,0) × (0,0,2) = (2,0,0).
		Vector3d v = history.pointVelocity(5.0, new Vector3d(0, 64, 2), new Vector3d());
		assertEquals(12.0, v.x, 1.0e-12);
		assertEquals(0.0, v.y, 1.0e-12);
		assertEquals(0.0, v.z, 1.0e-12);
	}
}
