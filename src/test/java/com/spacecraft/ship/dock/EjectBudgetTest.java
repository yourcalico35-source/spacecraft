package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.definition.BlockDefinitions;
import org.junit.jupiter.api.Test;

/**
 * Réserve de débit du connecteur en mode Éjecter ({@link EjectBudget}) : pleine au départ, remplie au débit jusqu'à la réserve,
 * jamais négative, sûre si l'heure de jeu recule ; débit et réserve par défaut.
 */
class EjectBudgetTest {
	@Test
	void startsFull() {
		EjectBudget budget = new EjectBudget(64.0, 32.0);
		assertEquals(32, budget.available(1000L), "réserve pleine au premier appel");
		assertEquals(32, budget.available(1000L), "lecture sans effet");
	}

	@Test
	void refillsAtRateUpToBurst() {
		EjectBudget budget = new EjectBudget(64.0, 32.0);
		budget.consume(32, 0L);
		assertEquals(0, budget.available(0L), "vidée");
		assertEquals(3, budget.available(1L), "3,2 objets par tick");
		assertEquals(32, budget.available(10L), "10 ticks : 32 objets");
		assertEquals(32, budget.available(1000L), "plafonnée à la réserve");
		// Sur 100 ticks, au plus la réserve plus le débit de 5 s.
		EjectBudget drained = new EjectBudget(64.0, 32.0);
		int total = 0;
		for (long tick = 0; tick < 100; tick++) {
			int now = drained.available(tick);
			drained.consume(now, tick);
			total += now;
		}
		assertTrue(total <= 32 + 64 * 5 && total >= 32 + 64 * 5 - 8, "débit sur 100 ticks : " + total);
	}

	@Test
	void neverNegative() {
		EjectBudget budget = new EjectBudget(64.0, 32.0);
		budget.consume(500, 0L);
		assertEquals(0, budget.available(0L), "jamais négative");
		assertEquals(3, budget.available(1L), "repart de zéro, pas d'une dette");
		budget.consume(-5, 1L);
		assertEquals(3, budget.available(1L), "consommation négative ignorée");
	}

	@Test
	void clockBackwardsIsSafe() {
		EjectBudget budget = new EjectBudget(64.0, 32.0);
		budget.consume(32, 500L);
		assertEquals(0, budget.available(100L), "heure qui recule : rien de plus");
		assertEquals(3, budget.available(101L), "reprise au débit depuis la nouvelle heure");
		assertEquals(32, budget.available(Long.MAX_VALUE), "saut énorme : réserve pleine, sans débordement");
	}

	/** Une pile par tick ; la réserve couvre exactement un cycle de trieur (10 ticks), qui atteint donc le débit entier. */
	@Test
	void defaultRateIsOneStackPerTick() {
		assertEquals(ConnectorEject.BURST, ConnectorEject.burstFor((int) ConnectorEject.ITEMS_PER_SECOND));
		assertEquals(64.0 * BlockDefinitions.CONVEYOR_INTERVAL, ConnectorEject.BURST);
		EjectBudget budget = new EjectBudget(ConnectorEject.ITEMS_PER_SECOND, ConnectorEject.BURST);
		for (long tick = 0; tick < 1_000; tick += BlockDefinitions.CONVEYOR_INTERVAL) {
			assertEquals(640, budget.available(tick), "cycle du tick " + tick);
			budget.consume(640, tick);
		}
	}
}
