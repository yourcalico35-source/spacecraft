package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Mémoire des cibles masquées d'une tourelle (P9_DESIGN §8.12) : attente d'une recherche par 200 m (une au moins : rien ne change
 * jusqu'à 200 m), échéances passées oubliées, échéance plus lointaine que l'attente maximale (temps revenu en arrière) ignorée,
 * taille bornée.
 */
class TurretSightMemoryTest {
	/** {@code TurretTargeting} lit les registres : sans amorçage, cette classe jouée la première les casse pour toutes les suivantes. */
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void recheckDelayGrowsWithDistance() {
		int interval = WeaponSettings.turretSearchInterval;
		assertEquals(interval, TurretTargeting.recheckDelay(16.0), "de près : à la recherche suivante");
		assertEquals(interval, TurretTargeting.recheckDelay(200.0), "jusqu'à 200 m : inchangé");
		assertEquals(Math.ceil(interval * 4.5), TurretTargeting.recheckDelay(900.0), 0.0, "900 m : 4,5 recherches");
		assertEquals(interval * 5L, TurretTargeting.recheckDelay(TurretBlockEntity.MAX_RANGE), "1 000 m : 5 recherches");
	}

	@Test
	void maskedUntilItsDeadline() {
		TurretTargeting.SightMemory memory = new TurretTargeting.SightMemory();
		Object near = new Object();
		Object far = new Object();
		memory.remember(near, 100L + TurretTargeting.recheckDelay(50.0));
		memory.remember(far, 100L + TurretTargeting.recheckDelay(900.0));
		assertTrue(memory.masked(near, 101L) && memory.masked(far, 101L));
		long nextSearch = 100L + WeaponSettings.turretSearchInterval;
		assertFalse(memory.masked(near, nextSearch), "cible proche revérifiée à la recherche suivante");
		assertTrue(memory.masked(far, nextSearch), "cible lointaine encore écartée");
		memory.prune(nextSearch);
		assertEquals(1, memory.size(), "échéance passée oubliée");
		assertFalse(memory.masked(far, 100L + TurretTargeting.recheckDelay(900.0)), "revérifiée à son échéance");

		// Temps revenu en arrière : une échéance plus lointaine que l'attente maximale ne masque rien et s'oublie.
		memory.clear();
		memory.remember(far, 10_000L);
		assertFalse(memory.masked(far, 100L));
		memory.prune(100L);
		assertEquals(0, memory.size());
	}

	@Test
	void sizeIsBounded() {
		TurretTargeting.SightMemory memory = new TurretTargeting.SightMemory();
		for (int i = 0; i < TurretTargeting.SightMemory.MAX_REMEMBERED * 3; i++) {
			memory.remember(new Object(), 50L);
		}
		assertTrue(memory.size() <= TurretTargeting.SightMemory.MAX_REMEMBERED, "au plus " + TurretTargeting.SightMemory.MAX_REMEMBERED);
	}
}
