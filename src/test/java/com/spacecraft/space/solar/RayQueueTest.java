package com.spacecraft.space.solar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Ordre de passage des panneaux solaires sous le plafond de rayons ({@link RayQueue}) : aucun oublié, le plus en retard d'abord. */
class RayQueueTest {
	private static final int MAX = 128;
	private static final long NEVER = Long.MIN_VALUE;

	/** Panneaux en mouvement (un calcul voulu tous les 20 ticks), demandes dans un ordre fixe : le plus grand retard constaté. */
	private static long worstDelay(int panels, int rays, int ticks) {
		RayQueue queue = new RayQueue(MAX);
		long[] computedAt = new long[panels];
		boolean[] retry = new boolean[panels];
		Arrays.fill(computedAt, NEVER);
		long worst = 0;
		for (long now = 0; now < ticks; now++) {
			int granted = 0;
			for (int panel = 0; panel < panels; panel++) {
				if (computedAt[panel] != NEVER && !retry[panel] && (now + panel * 31L) % 20 != 0) {
					continue;
				}
				retry[panel] = !queue.request(now, rays, computedAt[panel]);
				if (!retry[panel]) {
					granted += rays;
					computedAt[panel] = now;
				}
			}
			assertTrue(granted <= MAX, "plafond dépassé au tick " + now + " : " + granted);
			assertEquals(granted, queue.used(now), "rayons comptés au tick " + now);
			if (now >= (long) panels * rays / MAX + 1) {
				for (int panel = 0; panel < panels; panel++) {
					assertTrue(computedAt[panel] != NEVER, "panneau " + panel + " jamais calculé au tick " + now);
					worst = Math.max(worst, now - computedAt[panel]);
				}
			}
		}
		return worst;
	}

	@Test
	void everyPanelIsServedWhateverItsPlaceInTheTickOrder() {
		// 1000 panneaux de 16 rayons : un tour complet prend 125 ticks ; premier arrivé, premier servi n'en servait jamais que 160.
		assertTrue(worstDelay(1000, 16, 3000) <= 160, "retard, 1000 panneaux à bord dans l'espace : " + worstDelay(1000, 16, 3000));
		assertTrue(worstDelay(400, 8, 3000) <= 50, "retard, 400 panneaux à bord : " + worstDelay(400, 8, 3000));
		assertTrue(worstDelay(100, 8, 3000) <= 21, "sous le plafond, cadence normale : " + worstDelay(100, 8, 3000));
	}

	@Test
	void neverComputedFirstThenTheOldest() {
		RayQueue queue = new RayQueue(MAX);
		assertTrue(queue.request(100, 128, 90), "plafond libre");
		assertFalse(queue.request(100, 64, 95));
		assertFalse(queue.request(100, 64, NEVER));
		assertFalse(queue.request(100, 64, 20));
		// Demandes dans l'ordre inverse de la priorité : la plus récente attend, bien qu'elle passe la première.
		assertFalse(queue.request(101, 64, 95), "la plus récente");
		assertTrue(queue.request(101, 64, 20), "la plus ancienne");
		assertTrue(queue.request(101, 64, NEVER), "jamais calculé");
		assertEquals(128, queue.used(101));
		assertTrue(queue.request(102, 64, 95), "à son tour");
	}

	/** 400 grands panneaux en mouvement passent toujours avant, seize par seize, au même âge : le petit, dernier du tick, a sa part aussi. */
	@Test
	void smallPanelBehindManyLargeOnesIsServed() {
		RayQueue queue = new RayQueue(MAX);
		long[] large = new long[400];
		boolean[] retry = new boolean[large.length];
		Arrays.fill(large, NEVER);
		long small = NEVER;
		long worst = 0;
		for (long now = 0; now < 1000; now++) {
			for (int panel = 0; panel < large.length; panel++) {
				if (large[panel] == NEVER || retry[panel] || (now + panel * 31L) % 20 == 0) {
					retry[panel] = !queue.request(now, 8, large[panel]);
					large[panel] = retry[panel] ? large[panel] : now;
				}
			}
			// Un calcul tous les 20 ticks : dès qu'il est en retard, il redemande à chaque tick.
			if ((small == NEVER || now - small >= 20) && queue.request(now, 1, small)) {
				small = now;
			}
			if (now >= 30) {
				assertTrue(small != NEVER, "petit panneau jamais calculé au tick " + now);
				worst = Math.max(worst, now - small);
			}
		}
		assertTrue(worst <= 50, "retard du petit panneau : " + worst);
	}

	@Test
	void shareOfAPanelThatIsGoneIsLostForOneTickOnly() {
		RayQueue queue = new RayQueue(MAX);
		assertTrue(queue.request(1, 128, 0));
		assertFalse(queue.request(1, 128, NEVER));
		assertFalse(queue.request(2, 16, 1), "part tenue pour le panneau qui attend");
		assertEquals(0, queue.used(2));
		assertTrue(queue.request(3, 16, 1), "il n'est plus là");
	}
}
