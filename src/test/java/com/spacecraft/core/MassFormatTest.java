package com.spacecraft.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Masses lisibles : kilogrammes entiers sous une tonne, tonnes sans zéro inutile au-delà. */
class MassFormatTest {
	@Test
	void kilogramsBelowOneTonne() {
		assertEquals("0 kg", MassFormat.kilograms(0.0));
		assertEquals("5 kg", MassFormat.kilograms(5.0));
		assertEquals("500 kg", MassFormat.kilograms(500.0));
		assertEquals("999 kg", MassFormat.kilograms(999.4));
	}

	@Test
	void tonnesWithoutUselessZeros() {
		assertEquals("1 t", MassFormat.kilograms(999.6));
		assertEquals("1 t", MassFormat.kilograms(1000.0));
		assertEquals("1.25 t", MassFormat.kilograms(1250.0));
		assertEquals("3.3 t", MassFormat.kilograms(3300.0));
		assertEquals("10 t", MassFormat.kilograms(10_000.0));
		assertEquals("100 t", MassFormat.kilograms(100_000.0));
	}
}
