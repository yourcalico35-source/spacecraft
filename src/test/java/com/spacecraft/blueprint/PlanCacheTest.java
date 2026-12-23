package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Plans connus d'un client et leur copie côté serveur (P9_DESIGN §9.4) : le plus ancien plan non référencé part en premier,
 * un plan affiché ne part jamais, et deux tables qui voient les mêmes opérations dans le même ordre restent identiques.
 */
class PlanCacheTest {
	private static UUID id(int n) {
		return new UUID(0L, n);
	}

	@Test
	void evictsOldestUnreferencedOnly() {
		PlanCache<String> cache = new PlanCache<>(2);
		cache.put(id(1), "a");
		cache.put(id(2), "b");
		cache.put(id(3), "c");
		cache.retain(Set.of(id(1)), 0L);
		assertEquals(Set.of(id(1), id(3)), cache.ids(), "le plus ancien non référencé (2) part");
		cache.put(id(4), "d");
		cache.put(id(5), "e");
		cache.retain(Set.of(id(1), id(4), id(5)), 0L);
		assertEquals(Set.of(id(1), id(4), id(5)), cache.ids(), "plans affichés gardés au-delà de la capacité");
		cache.retain(Set.of(), 0L);
		assertEquals(Set.of(id(4), id(5)), cache.ids());
		cache.put(id(4), "d2");
		cache.put(id(6), "f");
		cache.retain(Set.of(), 0L);
		assertEquals(Set.of(id(4), id(6)), cache.ids(), "un plan reçu de nouveau redevient le plus récent");
		assertEquals("d2", cache.get(id(4)));
	}

	/**
	 * Audit 5.M1 : un plan qui n'est plus affiché reste {@link ProjectionSync#PLAN_GRACE_TICKS} ticks au moins ; 20 projecteurs basculés
	 * toutes les secondes ne font plus renvoyer aucun plan (sans délai, 4 plans de 1 Mio au plus par bascule).
	 */
	@Test
	void unreferencedPlansSurviveTheGracePeriod() {
		PlanCache<String> cache = new PlanCache<>(2, 100L);
		cache.put(id(1), "a");
		cache.put(id(2), "b");
		cache.put(id(3), "c");
		cache.retain(Set.of(id(1), id(2), id(3)), 0L);
		cache.retain(Set.of(), 10L);
		assertEquals(3, cache.size(), "non référencés depuis 0 tick : gardés au-delà de la capacité");
		cache.retain(Set.of(), 109L);
		assertEquals(3, cache.size(), "99 ticks : encore gardés");
		cache.retain(Set.of(id(3)), 110L);
		assertEquals(Set.of(id(2), id(3)), cache.ids(), "délai écoulé : le plus ancien non référencé part, un seul (capacité)");
		// Référencé de nouveau puis lâché : le délai repart de zéro.
		cache.put(id(4), "d");
		cache.retain(Set.of(id(2), id(4)), 200L);
		cache.retain(Set.of(), 250L);
		assertEquals(Set.of(id(2), id(3), id(4)), cache.ids(), "2 et 4 lâchés au tick 250, 3 au tick 200 seulement");
		cache.retain(Set.of(), 300L);
		assertEquals(Set.of(id(2), id(4)), cache.ids(), "3 (non référencé depuis 200) part au tick 300");
		cache.retain(Set.of(), 5L);
		assertEquals(2, cache.size(), "temps qui recule : délai tenu pour écoulé, mais la capacité est respectée");

		// 20 projecteurs, un plan chacun, éteints puis rallumés toutes les 20 ticks : aucun plan à renvoyer.
		PlanCache<Boolean> mirror = new PlanCache<>(ProjectionSync.CLIENT_PLANS, ProjectionSync.PLAN_GRACE_TICKS);
		Set<UUID> all = new HashSet<>();
		for (int i = 0; i < 20; i++) {
			all.add(id(100 + i));
		}
		int resent = 0;
		for (long tick = 0L; tick < 20L * 60L; tick += 20L) {
			boolean on = tick / 20L % 2L == 0L;
			for (UUID plan : all) {
				if (on && !mirror.contains(plan)) {
					mirror.put(plan, Boolean.TRUE);
					resent += tick == 0L ? 0 : 1;
				}
				mirror.retain(on ? all : Set.of(), tick);
			}
		}
		assertEquals(0, resent, "aucun renvoi pendant une minute de bascules");
	}

	@Test
	void mirrorStaysIdentical() {
		Random random = new Random(11);
		PlanCache<Boolean> server = new PlanCache<>(ProjectionSync.CLIENT_PLANS, ProjectionSync.PLAN_GRACE_TICKS);
		PlanCache<String> client = new PlanCache<>(ProjectionSync.CLIENT_PLANS, ProjectionSync.PLAN_GRACE_TICKS);
		List<UUID> shown = new ArrayList<>();
		long tick = 0L;
		for (int step = 0; step < 5_000; step++) {
			tick += random.nextInt(30);
			UUID plan = id(random.nextInt(60));
			if (random.nextInt(3) == 0 && !shown.isEmpty()) {
				shown.remove(random.nextInt(shown.size()));
			} else {
				if (!server.contains(plan)) {
					server.put(plan, Boolean.TRUE);
					client.put(plan, plan.toString());
				}
				if (shown.size() < 24) {
					shown.add(plan);
				}
			}
			Set<UUID> referenced = new HashSet<>(shown);
			server.retain(referenced, tick);
			client.retain(referenced, tick);
			assertEquals(server.ids(), client.ids(), "pas " + step);
			for (UUID visible : referenced) {
				assertTrue(client.contains(visible), "plan affiché toujours connu du client");
			}
		}
		// Délai de grâce : la table peut dépasser sa capacité, d'autant de plans au plus que reçus pendant ce délai.
		assertFalse(client.size() > Math.max(ProjectionSync.CLIENT_PLANS, 24) + 60);
	}
}
