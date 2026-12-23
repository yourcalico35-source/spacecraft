package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Fenêtre de débit des payloads (lot 2, corrigée au lot 6) : {@code perSecond} unités par fenêtre de 20 ticks, puis la
 * fenêtre repart, y compris loin du temps zéro (une fenêtre qui partait de {@code Long.MIN_VALUE} ne repartait jamais).
 */
class RateLimitsTest {
	private static int accepted(long[] window, long now, int tries, int perSecond) {
		int ok = 0;
		for (int i = 0; i < tries; i++) {
			if (RateLimits.consume(window, now, perSecond)) {
				ok++;
			}
		}
		return ok;
	}

	@Test
	void windowRestartsEverySecond() {
		long start = 12_345_678L;
		long[] window = RateLimits.newWindow(start);
		assertEquals(2, accepted(window, start, 5, 2), "2 par seconde");
		assertEquals(0, accepted(window, start + 19, 3, 2), "même fenêtre");
		assertEquals(2, accepted(window, start + 20, 3, 2), "fenêtre suivante");
		assertEquals(10, accepted(window, start + 1_000_000, 12, 10), "bien plus tard");
		assertEquals(1, accepted(window, start, 1, 2), "temps reculé : fenêtre repartie");
	}

	@Test
	void oldMinValueWindowWouldNeverRestart() {
		// Le défaut corrigé : now - Long.MIN_VALUE déborde en négatif, la condition « 20 ticks passés » reste fausse.
		long now = 1_000L;
		assertEquals(true, now - Long.MIN_VALUE < 20L, "débordement : la fenêtre d'origine ne repartait jamais");
		long[] window = RateLimits.newWindow(now);
		assertEquals(3, accepted(window, now, 3, 3));
		assertEquals(3, accepted(window, now + 25, 3, 3), "la fenêtre neuve repart bien");
	}
}
