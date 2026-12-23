package com.spacecraft.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Unités lisibles : kW/kWh sous 1 MW(h), trois chiffres significatifs. */
class PowerFormatTest {
	@Test
	void powerUsesKilowattsBelowOneMegawatt() {
		assertEquals("0 kW", PowerFormat.megawatts(0));
		assertEquals("4.50 kW", PowerFormat.megawatts(0.0045));
		assertEquals("40.0 kW", PowerFormat.megawatts(0.04));
		assertEquals("280 kW", PowerFormat.megawatts(0.28));
		assertEquals("1.00 MW", PowerFormat.megawatts(0.99996));
		assertEquals("1.25 MW", PowerFormat.megawatts(1.25));
		assertEquals("12.5 MW", PowerFormat.megawatts(12.5));
		assertEquals("-280 kW", PowerFormat.megawatts(-0.28));
	}

	@Test
	void energyUsesKilowattHoursBelowOneMegawattHour() {
		assertEquals("3.70 kWh", PowerFormat.megawattHours(0.0037));
		assertEquals("40.0 kWh", PowerFormat.megawattHours(0.04));
		assertEquals("120 kWh", PowerFormat.megawattHours(0.12));
		assertEquals("1.20 MWh", PowerFormat.megawattHours(1.2));
	}

	@Test
	void storedAndCapacityShareTheCapacityUnit() {
		assertEquals("14.0 / 40.0 kWh", PowerFormat.megawattHoursOf(0.014, 0.04));
		assertEquals("0.0 / 40.0 kWh", PowerFormat.megawattHoursOf(0, 0.04));
		assertEquals("37 / 120 kWh", PowerFormat.megawattHoursOf(0.037, 0.12));
		assertEquals("0.45 / 1.20 MWh", PowerFormat.megawattHoursOf(0.45, 1.2));
	}

	@Test
	void percentRoundsToInteger() {
		assertEquals("35%", PowerFormat.percent(0.35));
		assertEquals("100%", PowerFormat.percent(0.9996));
	}
}
