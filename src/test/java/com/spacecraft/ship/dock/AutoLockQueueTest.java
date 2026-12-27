package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Tour des paires en verrouillage automatique (audit de sécurité de la 0.3.0). */
class AutoLockQueueTest {
	private static final int DELAY = DockingService.REFUSAL_COOLDOWN_TICKS;

	/** Paire {@code index} du couple de vaisseaux {@code ships}. */
	private record Pair(Integer ships, int index) implements AutoLockQueue.Candidate<Pair, Integer> {
		@Override
		public Pair pair() {
			return this;
		}
	}

	private static List<Pair> pairs(int ships, int count) {
		List<Pair> pairs = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			pairs.add(new Pair(ships, i));
		}
		return pairs;
	}

	/** Essais de la phase, tous refusés. */
	private static List<Pair> refuseAll(AutoLockQueue<Pair, Integer> queue, List<Pair> ready, long now) {
		List<Pair> tried = queue.next(ready, now);
		tried.forEach(pair -> refuse(queue, pair, now));
		return tried;
	}

	private static void refuse(AutoLockQueue<Pair, Integer> queue, Pair pair, long now) {
		queue.tried(pair);
		queue.refused(pair, now, DELAY);
	}

	/**
	 * Couples ordinaires (3 de 5 paires au plus) : mêmes essais, dans le même ordre et aux mêmes ticks que la règle d'avant (toute paire
	 * prête hors délai est essayée), paires qui cessent d'être prêtes, refus et essais sans suite compris.
	 */
	@Test
	void ordinaryShipsAsBefore() {
		Random random = new Random(3);
		int tries = 0;
		for (int run = 0; run < 200; run++) {
			AutoLockQueue<Pair, Integer> queue = new AutoLockQueue<>();
			Map<Pair, Long> refusedUntil = new HashMap<>();
			List<Pair> all = new ArrayList<>();
			for (int ships = 0; ships < 3; ships++) {
				all.addAll(pairs(ships, 1 + random.nextInt(5)));
			}
			for (long now = 100; now < 400; now++) {
				List<Pair> ready = new ArrayList<>(all);
				if (random.nextInt(4) == 0) {
					ready.removeIf(pair -> random.nextInt(3) == 0);
				}
				long tick = now;
				refusedUntil.values().removeIf(until -> until <= tick);
				List<Pair> expected = new ArrayList<>(ready);
				expected.removeIf(refusedUntil::containsKey);
				List<Pair> tried = queue.next(ready, now);
				assertEquals(expected, tried, "tick " + now);
				for (Pair pair : tried) {
					queue.tried(pair);
					if (random.nextInt(5) != 0) {
						queue.refused(pair, now, DELAY);
						refusedUntil.put(pair, now + DELAY);
					}
				}
				tries += tried.size();
			}
		}
		assertTrue(tries > 5_000, "essais : " + tries);
	}

	/** 1 024 paires d'un même couple : 8 essais par phase, et chacune a son tour en 128 phases, refus après refus. */
	@Test
	void everyPairOfACrowdedCoupleGetsItsTurn() {
		AutoLockQueue<Pair, Integer> queue = new AutoLockQueue<>();
		List<Pair> ready = pairs(0, 1_024);
		Map<Pair, Long> last = new HashMap<>();
		for (long now = 1; now <= 1_000; now++) {
			List<Pair> tried = refuseAll(queue, ready, now);
			assertEquals(AutoLockQueue.PER_SHIPS, tried.size(), "essais du tick " + now);
			for (Pair pair : tried) {
				long waited = now - last.getOrDefault(pair, 0L);
				assertTrue(waited <= 128, "paire " + pair.index() + " : " + waited + " phases d'attente");
				last.put(pair, now);
			}
		}
		assertEquals(ready.size(), last.size(), "paires essayées");
	}

	/**
	 * Dix couples de 100 paires obstruées : 16 essais par phase en tout, partagés. Un couple ordinaire qui arrive au milieu n'attend pas, ni à
	 * sa première phase ni après chaque délai ; et aucun des autres n'est oublié.
	 */
	@Test
	void crowdedCouplesShareThePhase() {
		AutoLockQueue<Pair, Integer> queue = new AutoLockQueue<>();
		List<Pair> crowded = new ArrayList<>();
		for (int ships = 0; ships < 10; ships++) {
			crowded.addAll(pairs(ships, 100));
		}
		List<Pair> ordinary = pairs(10, 3);
		Map<Pair, Long> last = new HashMap<>();
		int ordinaryTries = 0;
		for (long now = 1; now <= 1_000; now++) {
			List<Pair> ready = new ArrayList<>(crowded);
			if (now >= 50) {
				ready.addAll(ordinary);
			}
			List<Pair> tried = refuseAll(queue, ready, now);
			assertEquals(AutoLockQueue.PER_PHASE, tried.size(), "essais du tick " + now);
			boolean turn = now >= 50 && (now - 50) % DELAY == 0;
			assertEquals(turn, tried.containsAll(ordinary), "couple ordinaire au tick " + now);
			ordinaryTries += turn ? 1 : 0;
			for (Pair pair : tried) {
				// 1 000 paires à 16 par phase : 63 phases, plus la part du couple ordinaire et les tours écourtés.
				long waited = now - last.getOrDefault(pair, 0L);
				assertTrue(pair.ships() == 10 || waited <= 80, pair + " : " + waited + " phases d'attente");
				last.put(pair, now);
			}
		}
		assertTrue(ordinaryTries > 20, "tours du couple ordinaire : " + ordinaryTries);
		assertEquals(crowded.size() + ordinary.size(), last.size(), "paires essayées");
	}

	/**
	 * Quatre couples de 100 paires, dont un qui cesse d'être prêt une phase sur trois : il garde son rang et n'a pas plus d'essais que les
	 * autres.
	 */
	@Test
	void flickeringCoupleGainsNothing() {
		AutoLockQueue<Pair, Integer> queue = new AutoLockQueue<>();
		int[] tries = new int[4];
		for (long now = 1; now <= 1_200; now++) {
			List<Pair> ready = new ArrayList<>();
			for (int ships = now % 3 == 0 ? 1 : 0; ships < 4; ships++) {
				ready.addAll(pairs(ships, 100));
			}
			for (Pair pair : refuseAll(queue, ready, now)) {
				tries[pair.ships()]++;
			}
		}
		for (int ships = 1; ships < 4; ships++) {
			assertTrue(tries[0] <= tries[ships] && tries[0] > 0, "essais : " + Arrays.toString(tries));
		}
	}

	/**
	 * Phases écourtées après un seul essai (très grandes coques) : une paire choisie mais non essayée garde sa place, et son couple n'est pas
	 * compté comme servi. Cinq couples de 4 paires : chacun a un essai toutes les cinq phases, et chaque paire le sien en vingt.
	 */
	@Test
	void cutPhasesLoseNoTurn() {
		AutoLockQueue<Pair, Integer> queue = new AutoLockQueue<>();
		List<Pair> ready = new ArrayList<>();
		for (int ships = 0; ships < 5; ships++) {
			ready.addAll(pairs(ships, 4));
		}
		List<Pair> tried = new ArrayList<>();
		// Moins de phases que le délai après un refus : aucune paire ne revient.
		for (long now = 1; now <= ready.size(); now++) {
			Pair first = queue.next(ready, now).getFirst();
			refuse(queue, first, now);
			queue.cutShort();
			tried.add(first);
		}
		for (int phase = 0; phase + 5 <= tried.size(); phase += 5) {
			assertEquals(5, tried.subList(phase, phase + 5).stream().map(Pair::ships).distinct().count(), "couples des phases " + phase + " et suivantes");
		}
		assertEquals(ready.size(), tried.stream().distinct().count(), "paires essayées");
	}

	/** Une paire qui cesse d'être prête garde son délai ; celle qui attendait seulement son tour est oubliée. */
	@Test
	void delayRunsWhileNotReady() {
		AutoLockQueue<Pair, Integer> queue = new AutoLockQueue<>();
		List<Pair> ready = pairs(0, 1);
		assertEquals(ready, refuseAll(queue, ready, 10));
		assertEquals(List.of(), queue.next(List.of(), 20));
		assertEquals(List.of(), queue.next(ready, 9 + DELAY));
		assertEquals(ready, queue.next(ready, 10 + DELAY));
	}
}
