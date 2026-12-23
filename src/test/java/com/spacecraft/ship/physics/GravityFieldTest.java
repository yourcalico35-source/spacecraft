package com.spacecraft.ship.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class GravityFieldTest {
	@Test
	void altitudeFactorIsFullThenLinearThenZero() {
		assertEquals(1.0, GravityField.altitudeFactor(-64, 320, 1200), 1e-12);
		assertEquals(1.0, GravityField.altitudeFactor(320, 320, 1200), 1e-12);
		assertEquals(0.5, GravityField.altitudeFactor(760, 320, 1200), 1e-12);
		assertEquals(0.0, GravityField.altitudeFactor(1200, 320, 1200), 1e-12);
		assertEquals(0.0, GravityField.altitudeFactor(5000, 320, 1200), 1e-12);
	}
}
