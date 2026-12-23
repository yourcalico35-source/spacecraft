package com.spacecraft.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Distances de la caméra orbitale (CAMERA_DESIGN décision 1). */
class OrbitLimitsTest {
	@Test
	void vehicleDistancesAreOrderedAndMonotonic() {
		double previousMin = 0.0;
		double previousDefault = 0.0;
		double previousMax = 0.0;
		for (double r = 0.5; r < 200.0; r += 0.5) {
			double min = OrbitLimits.vehicleMin(r);
			double def = OrbitLimits.vehicleDefault(r);
			double max = OrbitLimits.vehicleMax(r);
			assertTrue(min < def || min == def && r > 150.0, "d_min < d_défaut pour r = " + r);
			assertTrue(def <= max, "d_défaut ≤ d_max pour r = " + r);
			assertTrue(min >= previousMin && def >= previousDefault && max >= previousMax, "monotones en r = " + r);
			previousMin = min;
			previousDefault = def;
			previousMax = max;
		}
	}

	@Test
	void documentedExamples() {
		// Petit vaisseau de pilotage (r ≈ 3,3) et grand vaisseau 30 × 10 × 60 (r ≈ 34).
		assertEquals(4.8, OrbitLimits.vehicleMin(3.3), 1.0e-9);
		assertEquals(9.26, OrbitLimits.vehicleDefault(3.3), 1.0e-9);
		assertEquals(24.5, OrbitLimits.vehicleMax(3.3), 1.0e-9);
		double r = OrbitLimits.radius(30, 10, 60);
		assertEquals(34.0, r, 0.1);
		assertEquals(r + 1.5, OrbitLimits.vehicleMin(r), 1.0e-9);
		assertEquals(2.2 * r + 2.0, OrbitLimits.vehicleDefault(r), 1.0e-9);
		assertEquals(5.0 * r + 8.0, OrbitLimits.vehicleMax(r), 1.0e-9);
	}

	@Test
	void zoomFactorAndBounds() {
		assertEquals(4.0 * Math.pow(1.15, 3.0), OrbitLimits.zoomFoot(4.0, -3.0), 1.0e-9, "molette vers soi : éloigner");
		assertEquals(4.0 / 1.15, OrbitLimits.zoomFoot(4.0, 1.0), 1.0e-9, "molette vers l'avant : rapprocher");
		assertEquals(OrbitLimits.FOOT_MIN, OrbitLimits.zoomFoot(2.0, 30.0), 0.0);
		assertEquals(OrbitLimits.FOOT_MAX, OrbitLimits.zoomFoot(10.0, -30.0), 0.0);
		assertEquals(4.0, OrbitLimits.footDistance(4.0, 4.0, 1.0), 1.0e-12, "réglage par défaut : distance vanilla");
		assertEquals(8.0, OrbitLimits.footDistance(4.0, 8.0, 2.0), 1.0e-12, "géant : à l'échelle du défaut vanilla");
		assertEquals(0.75 * 1.5, OrbitLimits.footDistance(1.5, 2.0, 0.75), 1.0e-12, "petit : borné à 1,5·échelle");
		double r = 3.3;
		double zoom = OrbitLimits.zoomVehicle(1.0, -100.0, r);
		assertEquals(OrbitLimits.vehicleMax(r), OrbitLimits.vehicleDistance(r, zoom), 1.0e-9, "zoom borné à d_max");
		zoom = OrbitLimits.zoomVehicle(1.0, 100.0, r);
		assertEquals(OrbitLimits.vehicleMin(r), OrbitLimits.vehicleDistance(r, zoom), 1.0e-9, "zoom borné à d_min");
	}
}
