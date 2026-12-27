package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Tours des recherches d'une place ({@link SearchTurns}) : budget par tick tenu, et chacun son tour, même quand il ne suffit pas à tous. */
class SearchTurnsTest {
	private static final int PER_TICK = 4;
	private static final int RETRY = 10;

	private static UUID player(int index) {
		return new UUID(7L, index);
	}

	/** Cent joueurs coincés, toujours demandés dans le même ordre, chacun dix ticks après son dernier tour : aucun n'est oublié. */
	@Test
	void everyoneGetsATurn() {
		SearchTurns turns = new SearchTurns(PER_TICK);
		int players = 100;
		int[] served = new int[players];
		int[] next = new int[players];
		int ticks = 500;
		for (int tick = 0; tick < ticks; tick++) {
			int now = 0;
			for (int i = 0; i < players; i++) {
				if (tick >= next[i] && turns.take(player(i), tick)) {
					served[i]++;
					next[i] = tick + RETRY;
					now++;
				}
			}
			assertEquals(PER_TICK, now, "recherches au tick " + tick);
		}
		for (int i = 0; i < players; i++) {
			assertTrue(served[i] >= ticks * PER_TICK / players - 1, "joueur " + i + " servi " + served[i] + " fois");
		}
	}

	/** Le budget suffit : chacun est servi dès qu'il demande. */
	@Test
	void aFreeTurnIsTakenAtOnce() {
		SearchTurns turns = new SearchTurns(PER_TICK);
		for (int tick = 0; tick < 5; tick++) {
			for (int i = 0; i < PER_TICK; i++) {
				assertTrue(turns.take(player(i), tick));
			}
			assertFalse(turns.take(player(PER_TICK), tick), "au-delà du budget");
			tick++;
			assertTrue(turns.take(player(PER_TICK), tick), "refusé au tick d'avant : servi d'abord");
		}
	}

	/** Un joueur refusé qui ne redemande plus (dégagé, parti) ne prend la place de personne au-delà d'un tick. */
	@Test
	void whoeverLeavesHoldsNoTurn() {
		SearchTurns turns = new SearchTurns(1);
		assertTrue(turns.take(player(0), 0));
		assertFalse(turns.take(player(1), 0));
		assertFalse(turns.take(player(2), 1), "un joueur attend encore avant lui");
		assertTrue(turns.take(player(2), 2));
	}
}
