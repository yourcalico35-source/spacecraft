package com.spacecraft.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Limiteur commun des actions sociales (docs/SOCIAL_DESIGN.md) : fenêtres fixes cumulées (« 8 par seconde et 60 par
 * minute »), clés indépendantes, fenêtre repartie après sa durée ou si l'horloge recule, oubli par filtre.
 */
class RateLimiterTest {
	private static int accepted(RateLimiter limiter, Object key, long now, int tries) {
		int ok = 0;
		for (int i = 0; i < tries; i++) {
			if (limiter.tryAcquire(key, now)) {
				ok++;
			}
		}
		return ok;
	}

	@Test
	void secondAndMinuteWindowsBothApply() {
		RateLimiter limiter = new RateLimiter(RateLimiter.Window.perSecond(8), RateLimiter.Window.perMinute(60));
		UUID player = UUID.randomUUID();
		long start = 98_765_432L;
		assertEquals(8, accepted(limiter, player, start, 20), "8 par seconde");
		assertEquals(0, accepted(limiter, player, start + 19, 5), "même seconde");
		int total = 8;
		// Seconde après seconde, la fenêtre de la minute finit par bloquer : 60 au plus sur la minute.
		for (long t = start + 20; t < start + 1_200; t += 20) {
			total += accepted(limiter, player, t, 8);
		}
		assertEquals(60, total, "60 par minute");
		assertEquals(8, accepted(limiter, player, start + 1_200, 8), "minute suivante");
	}

	@Test
	void keysAreIndependentAndForgettable() {
		RateLimiter limiter = new RateLimiter(new RateLimiter.Window(600L, 1));
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		assertTrue(limiter.tryAcquire(a, 0L));
		assertFalse(limiter.tryAcquire(a, 599L), "une création par 30 s");
		assertFalse(limiter.wouldAllow(a, 300L));
		assertTrue(limiter.wouldAllow(b, 300L), "autre joueur");
		assertTrue(limiter.tryAcquire(b, 300L));
		assertTrue(limiter.tryAcquire(a, 600L), "30 s plus tard");
		assertEquals(2, limiter.size());
		limiter.forget(a::equals);
		assertEquals(1, limiter.size());
		assertTrue(limiter.tryAcquire(a, 601L), "clé oubliée : fenêtre neuve");
	}

	@Test
	void onlyExpiredKeysArePurged() {
		RateLimiter limiter = new RateLimiter(RateLimiter.Window.perMinute(3));
		assertTrue(limiter.tryAcquire("vieux", 0L));
		for (int i = 0; i < 3; i++) {
			assertTrue(limiter.tryAcquire("récent", 1_000L));
		}
		limiter.purgeExpired(1_500L);
		assertEquals(1, limiter.size(), "« vieux » échu : oublié ; « récent » gardé");
		assertFalse(limiter.tryAcquire("récent", 1_500L), "débit épuisé gardé malgré la purge (une reconnexion ne le remet pas à zéro)");
		limiter.purgeExpired(2_200L);
		assertEquals(0, limiter.size(), "toutes les fenêtres échues : oublié");
	}

	@Test
	void clockGoingBackRestartsTheWindow() {
		RateLimiter limiter = new RateLimiter(RateLimiter.Window.perSecond(2));
		assertEquals(2, accepted(limiter, "k", 1_000L, 5));
		assertEquals(2, accepted(limiter, "k", 10L, 5), "horloge repartie (serveur relancé)");
		assertEquals(2, accepted(limiter, "k", Long.MAX_VALUE - 1, 5), "très loin, sans débordement");
	}

	@Test
	void invalidWindowsAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> new RateLimiter());
		assertThrows(IllegalArgumentException.class, () -> new RateLimiter.Window(0L, 1));
		RateLimiter closed = new RateLimiter(new RateLimiter.Window(20L, 0));
		assertFalse(closed.wouldAllow("k", 0L));
		assertFalse(closed.tryAcquire("k", 0L));
	}
}
