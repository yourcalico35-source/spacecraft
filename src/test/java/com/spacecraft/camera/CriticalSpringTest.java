package com.spacecraft.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Ressort critique exact de la caméra orbitale (CAMERA_DESIGN décision 2). */
class CriticalSpringTest {
	private static final double OMEGA = 12.0;

	@Test
	void stepResponseHasNoOvershootAndSettles() {
		CriticalSpring spring = new CriticalSpring();
		spring.reset(0.0);
		double dt = 1.0 / 60.0;
		double t = 0.0;
		double atSettle = Double.NaN;
		for (int i = 0; i < 600; i++) {
			spring.step(1.0, OMEGA, dt);
			t += dt;
			assertTrue(spring.value() <= 1.0 + 1.0e-9, "dépassement à t = " + t + " : " + spring.value());
			assertTrue(spring.value() >= -1.0e-9, "valeur sous le départ à t = " + t);
			if (Double.isNaN(atSettle) && t >= 6.7 / OMEGA) {
				atSettle = spring.value();
			}
		}
		// (1 + ωt)·e^(−ωt) = 1 % pour ωt ≈ 6,64 (6,6 dans la conception : 1,03 %).
		assertTrue(1.0 - atSettle < 0.01, "moins de 1 % d'écart à t = 6,7/ω : " + (1.0 - atSettle));
	}

	@Test
	void trajectoryDoesNotDependOnFrameRate() {
		// Mêmes instants communs (toutes les 1/30 s) à 30, 60, 144 (approché par 150), 240 Hz : cible fixe.
		int[] rates = {30, 60, 150, 240};
		double[][] samples = new double[rates.length][];
		for (int r = 0; r < rates.length; r++) {
			CriticalSpring spring = new CriticalSpring();
			spring.set(-3.0, 4.0);
			int perSample = rates[r] / 30;
			double dt = 1.0 / rates[r];
			samples[r] = new double[60];
			for (int s = 0; s < 60; s++) {
				for (int i = 0; i < perSample; i++) {
					spring.step(2.0, OMEGA, dt);
				}
				samples[r][s] = spring.value();
			}
		}
		for (int r = 1; r < rates.length; r++) {
			for (int s = 0; s < 60; s++) {
				assertEquals(samples[0][s], samples[r][s], 1.0e-9, "écart entre 30 et " + rates[r] + " Hz à l'échantillon " + s);
			}
		}
		// 144 Hz exact : comparaison au même instant final (1 s) que 30 Hz.
		CriticalSpring at144 = new CriticalSpring();
		at144.set(-3.0, 4.0);
		for (int i = 0; i < 144; i++) {
			at144.step(2.0, OMEGA, 1.0 / 144.0);
		}
		CriticalSpring at30 = new CriticalSpring();
		at30.set(-3.0, 4.0);
		for (int i = 0; i < 30; i++) {
			at30.step(2.0, OMEGA, 1.0 / 30.0);
		}
		assertEquals(at30.value(), at144.value(), 1.0e-9, "30 Hz et 144 Hz à t = 1 s");
	}

	@Test
	void zeroStepIsNeutralAndLargeStepIsBounded() {
		CriticalSpring spring = new CriticalSpring();
		spring.set(5.0, -2.0);
		spring.step(0.0, OMEGA, 0.0);
		assertEquals(5.0, spring.value(), 0.0);
		assertEquals(-2.0, spring.velocity(), 0.0);
		spring.step(0.0, OMEGA, Double.NaN);
		assertEquals(5.0, spring.value(), 0.0, "dt NaN traité comme nul");

		CriticalSpring big = new CriticalSpring();
		big.reset(10.0);
		big.step(0.0, OMEGA, 30.0);
		CriticalSpring bounded = new CriticalSpring();
		bounded.reset(10.0);
		bounded.step(0.0, OMEGA, CriticalSpring.MAX_DT);
		assertEquals(bounded.value(), big.value(), 0.0, "un grand pas est borné à MAX_DT");
	}

	@Test
	void neverProducesNaN() {
		CriticalSpring spring = new CriticalSpring();
		spring.reset(1.0e9);
		for (int i = 0; i < 1000; i++) {
			spring.step(i % 2 == 0 ? -1.0e9 : 1.0e9, 1000.0, 0.1);
			assertTrue(Double.isFinite(spring.value()) && Double.isFinite(spring.velocity()), "valeur non finie");
		}
		spring.step(Double.NaN, OMEGA, 0.016);
		assertTrue(Double.isFinite(spring.value()), "cible NaN ignorée");
	}

	@Test
	void zeroSmoothingIsRigidAndLimitIsImmediate() {
		CriticalSpring spring = new CriticalSpring();
		spring.reset(0.0);
		spring.step(7.0, CriticalSpring.omega(12.0, 0.0), 0.016);
		assertEquals(7.0, spring.value(), 0.0, "lissage nul : rigide");
		assertEquals(6.0, CriticalSpring.omega(12.0, 2.0), 1.0e-12, "lissage 2 : ω/2");
		spring.set(10.0, 3.0);
		spring.limit(4.0);
		assertEquals(4.0, spring.value(), 0.0);
		assertEquals(0.0, spring.velocity(), 0.0, "ramené : repart du repos");
		spring.limit(8.0);
		assertEquals(4.0, spring.value(), 0.0, "limite plus lointaine : sans effet");
	}
}
