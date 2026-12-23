package com.spacecraft.grid.power;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Règle « satisfaction périmée = 0 » : une valeur ne vaut que le tick de sa résolution et le suivant. */
class SuppliedPowerTest {
	@Test
	void neverResolvedIsZero() {
		assertEquals(0.0, new SuppliedPower().get(100));
	}

	@Test
	void validDuringResolutionTickAndTheNext() {
		SuppliedPower power = new SuppliedPower();
		power.set(0.7, 100);

		assertEquals(0.7, power.get(100), "tick de la résolution (début de tick)");
		assertEquals(0.7, power.get(101), "tick suivant (la machine travaille après la résolution)");
	}

	@Test
	void staleValueIsZero() {
		SuppliedPower power = new SuppliedPower();
		power.set(1.0, 100);

		// Plus aucun réseau ne résout le nœud (grille perdue, chunk inaccessible) : rien de gratuit.
		assertEquals(0.0, power.get(102));
		assertEquals(0.0, power.get(10_000));
	}

	@Test
	void valueFromTheFutureIsIgnored() {
		SuppliedPower power = new SuppliedPower();
		power.set(1.0, 100);

		assertEquals(0.0, power.get(99));
	}

	@Test
	void newResolutionReplacesTheOldOne() {
		SuppliedPower power = new SuppliedPower();
		power.set(1.0, 100);
		power.set(0.25, 200);

		assertEquals(0.25, power.get(201));
		assertEquals(0.0, power.get(202));
	}
}
