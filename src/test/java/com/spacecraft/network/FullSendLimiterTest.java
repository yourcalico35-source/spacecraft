package com.spacecraft.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Audit de sécurité du 2026-12-05, 5.C1 et 1.B3 : limite des envois complets du contenu des vaisseaux ({@link FullSendLimiter}). */
class FullSendLimiterTest {
	private static final UUID SHIP = new UUID(0L, 1L);
	private static final UUID OTHER = new UUID(0L, 2L);

	private static FullSendLimiter limiter() {
		return new FullSendLimiter(1_200L, 3, 20L, 1_000L, 10L);
	}

	/** Décide puis enregistre l'envoi s'il est permis ; vrai s'il part. */
	private static boolean trySend(FullSendLimiter limiter, UUID ship, long now, int size) {
		FullSendLimiter.Decision decision = limiter.decide(ship, now);
		if (decision == FullSendLimiter.Decision.DEFER) {
			return false;
		}
		limiter.sent(ship, now, size, decision);
		return true;
	}

	@Test
	void firstSendIsImmediateAndFree() {
		FullSendLimiter limiter = limiter();
		assertEquals(FullSendLimiter.Decision.FIRST, limiter.decide(SHIP, 0L));
		limiter.sent(SHIP, 0L, 900, FullSendLimiter.Decision.FIRST);
		assertEquals(1_000L, limiter.bytes(0L), "un premier envoi ne consomme pas d'octets");
		// Un autre vaisseau, jamais reçu : premier envoi lui aussi, même au même tick.
		assertEquals(FullSendLimiter.Decision.FIRST, limiter.decide(OTHER, 0L));
	}

	@Test
	void flipsWithinOneTickSendAtMostOnePlusBurst() {
		FullSendLimiter limiter = limiter();
		int sends = 0;
		for (int i = 0; i < 400; i++) {
			sends += trySend(limiter, SHIP, 5L, 10) ? 1 : 0;
		}
		assertEquals(1 + 3, sends, "premier envoi, puis les jetons du couple");
	}

	@Test
	void pairTokensRefillOnePerInterval() {
		FullSendLimiter limiter = limiter();
		for (int i = 0; i < 4; i++) {
			assertTrue(trySend(limiter, SHIP, 0L, 1));
		}
		assertEquals(FullSendLimiter.Decision.DEFER, limiter.decide(SHIP, 19L));
		assertEquals(FullSendLimiter.Decision.RESEND, limiter.decide(SHIP, 20L));
		limiter.sent(SHIP, 20L, 1, FullSendLimiter.Decision.RESEND);
		assertEquals(FullSendLimiter.Decision.DEFER, limiter.decide(SHIP, 39L));
		// Un client qui oscille à chaque tick pendant 10 s : un renvoi par intervalle de 20 ticks, pas plus.
		int sends = 0;
		for (long t = 40L; t < 240L; t++) {
			sends += trySend(limiter, SHIP, t, 1) ? 1 : 0;
		}
		assertEquals(10, sends);
	}

	@Test
	void byteBucketBoundsResendsOfEveryShip() {
		FullSendLimiter limiter = limiter();
		// Dix vaisseaux de 400 octets reçus, puis renvoyés : le seau de 1 000 octets permet trois renvois (le dernier le rend négatif).
		for (int i = 0; i < 10; i++) {
			assertTrue(trySend(limiter, new UUID(1L, i), 0L, 400));
		}
		int resends = 0;
		for (int i = 0; i < 10; i++) {
			resends += trySend(limiter, new UUID(1L, i), 1L, 400) ? 1 : 0;
		}
		assertEquals(3, resends);
		assertTrue(limiter.bytes(1L) < 0, "un renvoi part dès que le solde est positif, quitte à le rendre négatif");
		// Solde de -200 au tick 1, 10 octets regagnés par tick : encore négatif au tick 19 (-20), positif au tick 22 (10).
		assertEquals(FullSendLimiter.Decision.DEFER, limiter.decide(new UUID(1L, 9), 19L));
		assertEquals(FullSendLimiter.Decision.DEFER, limiter.decide(new UUID(1L, 9), 21L), "solde nul : pas encore");
		assertEquals(FullSendLimiter.Decision.RESEND, limiter.decide(new UUID(1L, 9), 22L));
	}

	@Test
	void oldSendCountsAsFirstAgain() {
		FullSendLimiter limiter = limiter();
		for (int i = 0; i < 4; i++) {
			trySend(limiter, SHIP, 0L, 1);
		}
		assertEquals(FullSendLimiter.Decision.DEFER, limiter.decide(SHIP, 1L));
		assertEquals(FullSendLimiter.Decision.FIRST, limiter.decide(SHIP, 1_200L), "rien de récent : premier envoi");
	}

	@Test
	void clockGoingBackwardsNeverBlocks() {
		FullSendLimiter limiter = limiter();
		for (int i = 0; i < 4; i++) {
			trySend(limiter, SHIP, 1_000L, 1);
		}
		// Compteur de ticks remis à zéro (serveur relancé) : premier envoi, jamais un refus définitif.
		assertEquals(FullSendLimiter.Decision.FIRST, limiter.decide(SHIP, 3L));
		assertTrue(limiter.bytes(3L) > 0);
	}

	@Test
	void hugeRefillDoesNotOverflow() {
		FullSendLimiter limiter = new FullSendLimiter(1_200L, 3, 20L, Long.MAX_VALUE / 2, Long.MAX_VALUE / 4);
		trySend(limiter, SHIP, 0L, 1);
		trySend(limiter, SHIP, 0L, Integer.MAX_VALUE);
		assertEquals(Long.MAX_VALUE / 2, limiter.bytes(1_000_000L));
	}

	@Test
	void pruneForgetsOldPairsButKeepsPendingOnes() {
		FullSendLimiter limiter = limiter();
		trySend(limiter, SHIP, 0L, 1);
		trySend(limiter, OTHER, 0L, 1);
		trySend(limiter, new UUID(0L, 3L), 1_000L, 1);
		limiter.prune(1_300L, OTHER::equals);
		assertEquals(2, limiter.pairCount(), "SHIP oublié, OTHER gardé (en attente), le récent gardé");
	}

	/** Revue du lot D : un envoi ne prend pas plus de sa part plafonnée dans le seau ; un très gros vaisseau ne bloque pas tout. */
	@Test
	void sendChargeIsCapped() {
		FullSendLimiter limiter = new FullSendLimiter(1_200L, 3, 20L, 1_000L, 10L, 100L);
		assertTrue(trySend(limiter, SHIP, 0L, 50_000));
		assertTrue(trySend(limiter, SHIP, 0L, 50_000), "renvoi");
		assertEquals(900L, limiter.bytes(0L), "un renvoi de 50 000 octets ne prend que 100 octets du seau");
	}

	/**
	 * Contre-revue du lot D (BL1) : la priorité (joueur à bord) ne passe que le seau vide, jamais le jeton du couple ; elle compte dans
	 * le seau, et la dette se rembourse au rythme normal.
	 */
	@Test
	void priorityNeedsAPairTokenButSkipsTheBucket() {
		FullSendLimiter limiter = limiter();
		for (int i = 0; i < 4; i++) {
			assertTrue(trySend(limiter, SHIP, 0L, 400));
		}
		assertEquals(FullSendLimiter.Decision.DEFER, limiter.decide(SHIP, 0L, () -> true), "jetons épuisés : la priorité ne passe pas le jeton");
		assertEquals(FullSendLimiter.Decision.DEFER, limiter.decide(SHIP, 20L), "un jeton regagné, seau vide : refusé sans priorité");
		assertEquals(FullSendLimiter.Decision.PRIORITY, limiter.decide(SHIP, 20L, () -> true), "un jeton regagné : la priorité passe le seau vide");
		limiter.sent(SHIP, 20L, 400, FullSendLimiter.Decision.PRIORITY);
		assertEquals(1_000L - 3 * 400L + 20 * 10L - 400L, limiter.bytes(20L), "l'envoi prioritaire compte dans le seau");
		assertEquals(FullSendLimiter.Decision.DEFER, limiter.decide(SHIP, 20L, () -> true), "jeton de nouveau épuisé");
		assertEquals(1_000L - 3 * 400L + 40 * 10L - 400L, limiter.bytes(40L), "la dette se rembourse au rythme du seau");
	}

	/** Contre-revue du lot D (BL1) : la priorité s'arrête à une dette bornée (capacité du seau plus une part d'envoi). */
	@Test
	void priorityStopsAtTheDebtFloor() {
		FullSendLimiter limiter = new FullSendLimiter(1_200L, 100, 20L, 1_000L, 10L, 300L);
		assertTrue(trySend(limiter, SHIP, 0L, 300), "premier envoi");
		int resends = 0;
		while (limiter.decide(SHIP, 0L) == FullSendLimiter.Decision.RESEND) {
			limiter.sent(SHIP, 0L, 300, FullSendLimiter.Decision.RESEND);
			resends++;
		}
		assertEquals(4, resends, "renvois tant que le solde est positif : 1 000 → -200");
		int priorities = 0;
		FullSendLimiter.Decision decision;
		while ((decision = limiter.decide(SHIP, 0L, () -> true)) == FullSendLimiter.Decision.PRIORITY) {
			limiter.sent(SHIP, 0L, 300, decision);
			priorities++;
		}
		assertEquals(4, priorities, "priorité tant que la dette reste au-dessus de -(1 000 + 300) : -200 → -1 400");
		assertEquals(-1_400L, limiter.bytes(0L));
	}
}
