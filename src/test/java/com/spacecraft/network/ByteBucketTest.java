package com.spacecraft.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Audit de sécurité du 2026-12-05, 5.C1 et 5.M1 : seau d'octets des gros envois à un joueur ({@link ByteBucket}). */
class ByteBucketTest {
	@Test
	void sendsWhilePositiveThenRefills() {
		ByteBucket bucket = new ByteBucket(1_000L, 100L);
		assertTrue(bucket.canSend(0L));
		bucket.consume(1_500L);
		assertEquals(-500L, bucket.balance(0L), "un envoi plus gros que le solde part quand même");
		assertFalse(bucket.canSend(5L), "solde de 0 au tick 5 : rien");
		assertTrue(bucket.canSend(6L));
		assertEquals(1_000L, bucket.balance(1_000L), "jamais plus que la capacité");
	}

	@Test
	void boundedRateOverAMinute() {
		// Envois de 1 Mio dès que possible pendant une minute : 4 Mio d'avance, puis 64 Kio par tick.
		ByteBucket bucket = new ByteBucket(4L << 20, 64L << 10);
		long sent = 0L;
		for (long tick = 0L; tick < 1_200L; tick++) {
			while (bucket.canSend(tick)) {
				bucket.consume(1L << 20);
				sent += 1L << 20;
			}
		}
		assertTrue(sent <= (4L << 20) + 1_200L * (64L << 10) + (1L << 20), "débit borné : " + sent);
		assertTrue(sent >= 1_200L * (64L << 10), "mais tout le débit permis est servi : " + sent);
	}

	/** Un seau plus petit qu'un envoi : le solde négatif est comblé au débit, et non remis à la capacité d'un coup. */
	@Test
	void negativeBalanceRefillsAtTheRate() {
		ByteBucket bucket = new ByteBucket(1L, 1_000_000L);
		bucket.consume(150L);
		assertEquals(-149L, bucket.balance(0L));
		assertEquals(1L, bucket.balance(1L), "un tick de 1 000 000 octets comble le manque");
		ByteBucket slow = new ByteBucket(100L, 10L);
		slow.consume(300L);
		assertEquals(-200L, slow.balance(0L));
		assertEquals(-100L, slow.balance(10L));
		assertEquals(100L, slow.balance(1_000L));
	}

	@Test
	void clockResetNeverBlocksForever() {
		ByteBucket bucket = new ByteBucket(10L, 0L);
		bucket.consume(100L);
		assertFalse(bucket.canSend(50L));
		assertFalse(bucket.canSend(3L), "temps qui recule : rien de regagné, mais pas d'erreur");
	}
}
