package com.spacecraft.ship;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Règle d'activation de la protection des vaisseaux ({@link ShipOwnership#protectionActive(boolean, boolean)}). */
class ShipOwnershipTest {
	@Test
	void autoProtectsOnlyMultiplayer() {
		ShipSettings.Protection before = ShipSettings.shipProtection;
		try {
			ShipSettings.shipProtection = ShipSettings.Protection.AUTO;
			assertFalse(ShipOwnership.protectionActive(false, false), "solo : inactive");
			assertTrue(ShipOwnership.protectionActive(true, false), "serveur dédié : active");
			assertTrue(ShipOwnership.protectionActive(false, true), "partie ouverte au réseau local : active");
			ShipSettings.shipProtection = ShipSettings.Protection.ON;
			assertTrue(ShipOwnership.protectionActive(false, false), "forcée en solo");
			ShipSettings.shipProtection = ShipSettings.Protection.OFF;
			assertFalse(ShipOwnership.protectionActive(true, true), "coupée en multijoueur");
		} finally {
			ShipSettings.shipProtection = before;
		}
	}
}
