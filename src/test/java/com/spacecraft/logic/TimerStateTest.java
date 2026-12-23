package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Minuterie (P9_DESIGN §6.2, étape L2.4) : démarrer sans effet quand elle tourne, arrêt, déclenchement au tick près, et
 * boucle sur elle-même par une action différée (file du tick suivant) d'exactement un délai de période.
 */
class TimerStateTest {
	@Test
	void startStopAndRestart() {
		TimerState timer = new TimerState(20);
		assertTrue(timer.start());
		assertFalse(timer.start(), "déjà lancée : start sans effet");
		assertEquals(20, timer.remaining());
		timer.tick();
		assertTrue(timer.stop());
		assertFalse(timer.running());
		assertEquals(0, timer.remaining());
		assertFalse(timer.stop(), "déjà arrêtée");
		assertFalse(timer.tick(), "arrêtée : aucun déclenchement");
		assertTrue(timer.start());
		assertEquals(20, timer.remaining(), "redémarrée : décompte complet");
	}

	/**
	 * Demande « démarrer » au tick T0 (différée) : exécutée au début de T0 + 1, avant le tick des blocs ; le déclenchement tombe
	 * exactement à T0 + délai.
	 */
	@Test
	void firesExactlyOneDelayAfterTheRequest() {
		int delay = 20;
		TimerState timer = new TimerState(delay);
		long requestTick = 100;
		long fired = -1;
		boolean pendingStart = true;
		for (long tick = requestTick + 1; tick <= requestTick + 60 && fired < 0; tick++) {
			if (pendingStart) {
				timer.start();
				pendingStart = false;
			}
			if (timer.tick()) {
				fired = tick;
			}
		}
		assertEquals(requestTick + delay, fired);
	}

	/** Boucle : la liste du déclenchement redémarre la minuterie (action différée) ; 10 déclenchements en 200 ticks à 1 Hz. */
	@Test
	void selfLoopRunsAtExactPeriod() {
		int delay = 20;
		TimerState timer = new TimerState(delay);
		List<Long> fires = new ArrayList<>();
		boolean pendingStart = true;
		long start = 0;
		for (long tick = start + 1; tick <= start + 200; tick++) {
			if (pendingStart) {
				timer.start();
				pendingStart = false;
			}
			if (timer.tick()) {
				fires.add(tick);
				pendingStart = true;
			}
		}
		assertEquals(10, fires.size(), "10 déclenchements en 200 ticks : " + fires);
		for (int i = 1; i < fires.size(); i++) {
			assertEquals(delay, fires.get(i) - fires.get(i - 1), "période exacte");
		}
	}

	@Test
	void restoreKeepsCountdown() {
		TimerState timer = new TimerState(5);
		timer.restore(400, 123, true);
		assertTrue(timer.running());
		assertEquals(123, timer.remaining());
		assertEquals(400, timer.delay());
		timer.restore(400, 0, true);
		assertFalse(timer.running(), "aucun tick restant : arrêtée");
		timer.restore(0, 0, false);
		assertEquals(1, timer.delay(), "délai d'au moins un tick");
	}
}
