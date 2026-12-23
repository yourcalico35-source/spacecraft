package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Règle « multijoueur » ({@link GridAgent#ownerRequired(boolean, boolean)}) : outils sans propriétaire, et attribution des dégâts
 * physiques du lot A de l'audit de sécurité du 2026-12-05, réservée au multijoueur (le solo garde les dégâts d'avant).
 */
class GridAgentTest {
	@Test
	void onlyMultiplayerRequiresAnOwner() {
		assertFalse(GridAgent.ownerRequired(false, false), "solo : ni propriétaire exigé, ni règles du lot A");
		assertTrue(GridAgent.ownerRequired(true, false), "serveur dédié");
		assertTrue(GridAgent.ownerRequired(false, true), "partie solo ouverte au réseau local");
		assertTrue(GridAgent.ownerRequired(true, true), "serveur dédié publié");
	}
}
