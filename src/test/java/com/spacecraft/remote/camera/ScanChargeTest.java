package com.spacecraft.remote.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Charge de balayage d'une caméra (REMOTE_CONTROL_DESIGN, D9, lot 6) : 2 000 m/s (100 m par tick) tant que la caméra marche, au plus
 * le plafond ({@code cameras.max_scan_range}) ; rien quand elle est arrêtée ; un seul pas par tick ; {@code consume} rend la longueur
 * réellement balayée ; un plafond abaissé borne la charge ; valeurs non finies ou négatives ignorées.
 */
class ScanChargeTest {
	private static final double CAP = 2000.0;
	private static final double EPS = 1.0e-9;

	@Test
	void rechargesAt2000MetersPerSecondWhileWorking() {
		ScanCharge charge = new ScanCharge();
		assertEquals(0.0, charge.available(CAP), EPS, "neuve : vide");
		for (long tick = 1; tick <= 10; tick++) {
			charge.tick(tick, true, CAP);
		}
		assertEquals(1000.0, charge.available(CAP), EPS, "10 ticks (0,5 s) : 1 000 m");
		assertEquals(ScanCharge.RATE_PER_SECOND / 20.0, ScanCharge.PER_TICK, EPS, "100 m par tick");
	}

	@Test
	void cappedAtMaxRange() {
		ScanCharge charge = new ScanCharge();
		for (long tick = 1; tick <= 100; tick++) {
			charge.tick(tick, true, CAP);
		}
		assertEquals(CAP, charge.available(CAP), EPS, "plafonnée à 2 000 m");
		assertEquals(20, ScanCharge.ticksToFull(0.0, CAP), "vide → pleine : 20 ticks (1 s)");
		assertEquals(0, ScanCharge.ticksToFull(CAP, CAP), "pleine : 0 tick");
	}

	@Test
	void noRechargeWhenNotWorking() {
		ScanCharge charge = new ScanCharge();
		charge.tick(1, true, CAP);
		for (long tick = 2; tick <= 40; tick++) {
			charge.tick(tick, false, CAP);
		}
		assertEquals(100.0, charge.available(CAP), EPS, "arrêtée : la charge ne monte pas (ni ne fond)");
	}

	@Test
	void oneStepPerTick() {
		ScanCharge charge = new ScanCharge();
		charge.tick(5, true, CAP);
		charge.tick(5, true, CAP);
		charge.tick(5, true, CAP);
		assertEquals(100.0, charge.available(CAP), EPS, "trois résolutions dans le même tick : un seul pas");
	}

	@Test
	void consumeReturnsLengthActuallyScanned() {
		ScanCharge charge = new ScanCharge(1500.0);
		assertEquals(400.0, charge.consume(400.0, CAP), EPS, "400 m demandés, 400 m balayés");
		assertEquals(1100.0, charge.available(CAP), EPS, "reste 1 100 m");
		assertEquals(1100.0, charge.consume(2000.0, CAP), EPS, "plus que la charge : seulement la charge");
		assertEquals(0.0, charge.available(CAP), EPS, "vide");
		assertEquals(0.0, charge.consume(10.0, CAP), EPS, "vide : rien");
	}

	@Test
	void badRequestsScanNothing() {
		ScanCharge charge = new ScanCharge(500.0);
		assertEquals(0.0, charge.consume(-5.0, CAP), EPS, "négatif");
		assertEquals(0.0, charge.consume(Double.NaN, CAP), EPS, "NaN");
		assertEquals(500.0, charge.consume(Double.POSITIVE_INFINITY, CAP), EPS, "infini : toute la charge");
		assertEquals(0.0, new ScanCharge(Double.NaN).available(CAP), EPS, "charge relue non finie : vide");
		assertEquals(0.0, new ScanCharge(-3.0).available(CAP), EPS, "charge relue négative : vide");
	}

	@Test
	void loweredCapBoundsCharge() {
		ScanCharge charge = new ScanCharge(1800.0);
		assertEquals(500.0, charge.available(500.0), EPS, "plafond abaissé à 500 m : 500 m disponibles");
		assertEquals(500.0, charge.consume(900.0, 500.0), EPS, "balayage borné par le plafond");
		assertEquals(0.0, charge.available(500.0), EPS, "le reste au-dessus du plafond est perdu");
		charge.tick(1, true, 500.0);
		assertEquals(100.0, charge.available(500.0), EPS, "recharge reprise sous le nouveau plafond");
		assertEquals(0.0, new ScanCharge(100.0).available(0.0), EPS, "plafond nul : rien");
	}
}
