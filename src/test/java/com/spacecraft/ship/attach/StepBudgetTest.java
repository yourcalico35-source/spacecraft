package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Seau de pas (audit de sécurité du 2026-12-05, 1.H2) : plein au départ, rien de plus dans le même tick quel que soit le nombre
 * de pas, remplissage par tick serveur ou par temps réel (le plus grand), plafond.
 */
class StepBudgetTest {
	private static final double PER_TICK = 2.0;
	private static final double CAPACITY = 64.0;
	private static final long TICK = StepBudget.TICK_NANOS;

	@Test
	void startsFullAndBoundsManyStepsInOneTick() {
		StepBudget budget = new StepBudget();
		int accepted = 0;
		for (int i = 0; i < 1000; i++) {
			if (budget.tryTake(1.5, 100, 0, PER_TICK, CAPACITY)) {
				accepted++;
			}
		}
		assertEquals(42, accepted, "64 blocs, pas de 1,5 : 42 pas acceptés dans le tick");
		assertEquals(1.0, budget.available(100, 0, PER_TICK, CAPACITY), 1.0e-12);
	}

	@Test
	void refusedStepTakesNothing() {
		StepBudget budget = new StepBudget();
		assertTrue(budget.tryTake(63.0, 0, 0, PER_TICK, CAPACITY));
		assertFalse(budget.tryTake(2.0, 0, 0, PER_TICK, CAPACITY));
		assertTrue(budget.tryTake(1.0, 0, 0, PER_TICK, CAPACITY), "le pas refusé n'a rien pris");
	}

	@Test
	void refillsPerServerTickUpToCapacity() {
		StepBudget budget = new StepBudget();
		assertTrue(budget.tryTake(64.0, 10, 0, PER_TICK, CAPACITY));
		assertEquals(6.0, budget.available(13, 0, PER_TICK, CAPACITY), 1.0e-12, "3 ticks serveur : 6 blocs");
		assertEquals(CAPACITY, budget.available(1000, 0, PER_TICK, CAPACITY), 1.0e-12, "plafonné à la contenance");
	}

	@Test
	void refillsWithRealTimeWhenServerLags() {
		StepBudget budget = new StepBudget();
		assertTrue(budget.tryTake(64.0, 10, 0, PER_TICK, CAPACITY));
		// Serveur en retard : un seul tick en 10 ticks de temps réel ; le client, lui, a avancé de 10 ticks.
		assertEquals(20.0, budget.available(11, 10 * TICK, PER_TICK, CAPACITY), 1.0e-9);
	}

	@Test
	void sustainedHonestPaceNeverRefused() {
		StepBudget budget = new StepBudget();
		// Jetpack à pleine vitesse (1 bloc/tick) puis pas maximal (2 blocs/tick) pendant 10 000 ticks, un pas par tick.
		for (long tick = 0; tick < 10_000; tick++) {
			assertTrue(budget.tryTake(tick < 5_000 ? 1.0 : 2.0, tick, tick * TICK, PER_TICK, CAPACITY), "tick " + tick);
		}
	}

	@Test
	void sustainedFloodBoundedByElapsedTime() {
		StepBudget budget = new StepBudget();
		double accepted = 0.0;
		for (long tick = 0; tick < 200; tick++) {
			for (int packet = 0; packet < 50; packet++) {
				if (budget.tryTake(1.9, tick, tick * TICK, PER_TICK, CAPACITY)) {
					accepted += 1.9;
				}
			}
		}
		assertTrue(accepted <= CAPACITY + PER_TICK * 199 + 1.0e-9, "distance acceptée " + accepted);
	}
}
