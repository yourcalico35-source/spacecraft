package com.spacecraft.camera;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Hystérésis du halo : 2 ticks cachés pour allumer, 4 visibles pour éteindre, série remise à zéro par un tick contraire. */
class HaloHysteresisTest {
	@Test
	void showsAfterTwoHiddenTicks() {
		HaloHysteresis halo = new HaloHysteresis();
		assertFalse(halo.update(false), "un tick caché ne suffit pas");
		assertTrue(halo.update(false), "deux ticks cachés consécutifs allument");
	}

	@Test
	void hidesAfterFourVisibleTicks() {
		HaloHysteresis halo = shown();
		assertTrue(halo.update(true));
		assertTrue(halo.update(true));
		assertTrue(halo.update(true));
		assertFalse(halo.update(true), "quatre ticks visibles consécutifs éteignent");
	}

	@Test
	void contraryTickRestartsTheRun() {
		HaloHysteresis halo = new HaloHysteresis();
		halo.update(false);
		halo.update(true);
		assertFalse(halo.update(false), "série cachée interrompue : on repart de un");
		assertTrue(halo.update(false));

		halo.update(true);
		halo.update(true);
		halo.update(true);
		halo.update(false);
		assertTrue(halo.update(true), "série visible interrompue : toujours allumé");
		assertTrue(halo.update(true));
		assertTrue(halo.update(true));
		assertFalse(halo.update(true));
	}

	@Test
	void resetTurnsOff() {
		HaloHysteresis halo = shown();
		halo.reset();
		assertFalse(halo.shown());
		assertFalse(halo.update(false), "après remise à zéro, deux ticks cachés à nouveau");
		assertTrue(halo.update(false));
	}

	private static HaloHysteresis shown() {
		HaloHysteresis halo = new HaloHysteresis();
		halo.update(false);
		halo.update(false);
		assertTrue(halo.shown());
		return halo;
	}
}
