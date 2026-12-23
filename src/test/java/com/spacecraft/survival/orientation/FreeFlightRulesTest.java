package com.spacecraft.survival.orientation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Hystérésis du vol libre (P6, point 7) : entrée sous 0,004 bloc/tick², sortie au-delà de 0,008. */
class FreeFlightRulesTest {
	@Test
	void entryNeedsNearWeightlessness() {
		assertTrue(FreeFlightRules.nextFree(false, true, true, 0.0));
		assertTrue(FreeFlightRules.nextFree(false, true, true, 0.004));
		assertFalse(FreeFlightRules.nextFree(false, true, true, 0.0041), "au-dessus du seuil d'entrée");
		assertFalse(FreeFlightRules.nextFree(false, true, true, 0.006));
	}

	@Test
	void exitHasHysteresis() {
		assertTrue(FreeFlightRules.nextFree(true, true, true, 0.006), "entre les deux seuils : on reste libre");
		assertTrue(FreeFlightRules.nextFree(true, true, true, 0.008));
		assertFalse(FreeFlightRules.nextFree(true, true, true, 0.0081), "au-delà du seuil de sortie");
		assertFalse(FreeFlightRules.nextFree(true, true, true, 0.08), "gravité vanilla");
	}

	@Test
	void jetpackAndEligibilityAreRequired() {
		assertFalse(FreeFlightRules.nextFree(true, false, true, 0.0), "jetpack inutilisable");
		assertFalse(FreeFlightRules.nextFree(false, true, false, 0.0), "joueur non éligible");
		assertFalse(FreeFlightRules.nextFree(true, true, true, Double.NaN), "gravité invalide");
	}
}
