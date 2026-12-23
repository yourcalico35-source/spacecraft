package com.spacecraft.projectile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Pose prédite de fin de tick (docs/PROJECTILES_DESIGN.md §2) : translation exacte, rotation autour d'un axe, identité au repos. */
class PosePredictionTest {
	private static final double DT = PosePrediction.TICK;

	private static ShipTransform pose(Vec3 position, double yaw) {
		return new ShipTransform(new Vector3d(position.x, position.y, position.z), new Quaterniond().rotationY(yaw), new Vector3d(2.5, 1.0, 2.5));
	}

	@Test
	void translationIsExact() {
		ShipTransform p = pose(new Vec3(10.0, 64.0, -3.0), 0.4);
		ShipTransform q = PosePrediction.predict(p, new Vector3d(20.0, -4.0, 6.0), new Vector3d(), DT);
		assertEquals(11.0, q.position().x(), 1.0e-12);
		assertEquals(63.8, q.position().y(), 1.0e-12);
		assertEquals(-2.7, q.position().z(), 1.0e-12);
		assertEquals(1.0, Math.abs(q.rotation().dot(p.rotation())), 1.0e-12, "orientation inchangée");
		Vec3 local = new Vec3(4.0, 2.0, 0.5);
		assertEquals(0.0, q.toWorld(local).subtract(p.toWorld(local)).subtract(1.0, -0.2, 0.3).length(), 1.0e-9, "chaque point avance de v·dt");
	}

	@Test
	void rotationTurnsAboutAxisAroundCenterOfMass() {
		ShipTransform p = pose(new Vec3(0.0, 70.0, 0.0), 0.0);
		double omega = 3.0;
		ShipTransform q = PosePrediction.predict(p, new Vector3d(), new Vector3d(0.0, omega, 0.0), DT);
		Quaterniond expected = new Quaterniond().rotationY(omega * DT);
		assertEquals(1.0, Math.abs(q.rotation().dot(expected)), 1.0e-12, "angle |ω|·dt autour de ω");
		assertEquals(0.0, q.toWorld(new Vec3(2.5, 1.0, 2.5)).subtract(p.toWorld(new Vec3(2.5, 1.0, 2.5))).length(), 1.0e-12,
			"le centre de masse ne bouge pas");
		// Point à 2 blocs du centre : il décrit un arc d'angle ω·dt.
		Vec3 a = p.toWorld(new Vec3(4.5, 1.0, 2.5));
		Vec3 b = q.toWorld(new Vec3(4.5, 1.0, 2.5));
		assertEquals(2.0 * 2.0 * Math.sin(omega * DT / 2.0), a.distanceTo(b), 1.0e-9, "corde de l'arc");
	}

	@Test
	void restingShipKeepsSameInstance() {
		ShipTransform p = pose(new Vec3(1.0, 2.0, 3.0), 1.0);
		assertSame(p, PosePrediction.predict(p, new Vector3d(), new Vector3d(), DT));
		assertSame(p, PosePrediction.predict(p, new Vector3d(5.0, 0.0, 0.0), new Vector3d(0.0, 1.0, 0.0), 0.0));
	}
}
