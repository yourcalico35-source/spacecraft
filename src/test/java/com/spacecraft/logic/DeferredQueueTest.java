package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pas de récursion, plafonds (D8, P9_DESIGN §4.3, étape S2) : la file des actions différées n'exécute qu'au tick suivant,
 * une même cible au plus une fois par lot, bornée ; deux minuteries qui se relancent (A → B → A) sur 100 ticks se
 * déclenchent au plus une fois par tick chacune ; plafond d'actions par construction et par tick. Audit du 2026-12-05 :
 * quota par propriétaire et part réservée (6.M1), entrées reportées toujours comptées et servies à leur rang (6.C1),
 * ordre équitable (une directe par propriétaire d'abord), entrée laissée au lot suivant, capacité abaissée, budgets par
 * propriétaire (2.B4) et visites (6.C1).
 */
class DeferredQueueTest {
	private record Entry(String target, String from) {
	}

	/** Ouvre le lot du tick et l'exécute en entier, dans l'ordre d'arrivée. */
	private static List<Entry> drain(DeferredQueue<Entry> queue) {
		queue.beginBatch(false);
		List<Entry> entries = new ArrayList<>();
		for (Entry entry = queue.next(); entry != null; entry = queue.next()) {
			entries.add(entry);
		}
		return entries;
	}

	private static DeferredQueue.Quota quota(Object group, Object owner, boolean direct) {
		return new DeferredQueue.Quota(group, 100, owner, 100, direct);
	}

	@Test
	void sameTargetOncePerBatchAndBounded() {
		int[] capacity = {3};
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> capacity[0]);
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("A", new Entry("A", "x")));
		assertEquals(DeferredQueue.Offer.DUPLICATE, queue.offer("A", new Entry("A", "y")), "même cible déjà en attente");
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("B", new Entry("B", "x")));
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("C", new Entry("C", "x")));
		assertEquals(DeferredQueue.Offer.FULL, queue.offer("D", new Entry("D", "x")), "file pleine");
		assertEquals(1, queue.refused());
		List<Entry> batch = drain(queue);
		assertEquals(List.of("A", "B", "C"), batch.stream().map(Entry::target).toList());
		assertEquals(0, queue.size());
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("A", new Entry("A", "z")), "nouveau lot : la cible peut revenir");
		assertTrue(drain(queue).size() == 1 && drain(queue).isEmpty());
	}

	/**
	 * Minuteries A et B : chacune, exécutée, relance l'autre (action différée) et se relance elle-même. Sur 100 ticks :
	 * aucune exécution dans le tick de sa demande, chaque cible au plus une fois par tick, file jamais au-delà de 2 entre deux
	 * ticks.
	 */
	@Test
	void timerLoopNeverRecurses() {
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> 1024);
		Map<String, Integer> runsThisTick = new HashMap<>();
		List<Integer> perTick = new ArrayList<>();
		queue.offer("A", new Entry("A", "joueur"));
		int total = 0;
		for (int tick = 0; tick < 100; tick++) {
			runsThisTick.clear();
			queue.beginBatch(false);
			for (Entry entry = queue.next(); entry != null; entry = queue.next()) {
				runsThisTick.merge(entry.target(), 1, Integer::sum);
				total++;
				String other = entry.target().equals("A") ? "B" : "A";
				queue.offer(other, new Entry(other, entry.target()));
				queue.offer(entry.target(), new Entry(entry.target(), entry.target()));
			}
			assertTrue(queue.size() <= 2, "la file ne grossit pas");
			for (int runs : runsThisTick.values()) {
				assertEquals(1, runs, "une cible au plus une fois par tick");
			}
			perTick.add(runsThisTick.size());
		}
		assertEquals(1, perTick.getFirst(), "tick 0 : seule A, demandée avant");
		assertEquals(2, perTick.get(1), "dès le tick 1 : A et B, une fois chacune");
		assertEquals(1 + 99 * 2, total);
	}

	/**
	 * Revue finale (I3) : quota par groupe dès l'offre — un groupe qui a déjà {@code limit} entrées en attente est refusé, les
	 * autres non ; le quota se libère quand ses entrées sont exécutées ; un doublon ne compte pas.
	 */
	@Test
	void quotaPerGroupAtOffer() {
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> 1024);
		for (int i = 0; i < 3; i++) {
			assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("A" + i, 7L, 3, new Entry("A" + i, "x")));
		}
		assertEquals(DeferredQueue.Offer.DUPLICATE, queue.offer("A0", 7L, 3, new Entry("A0", "y")), "doublon : ignoré, pas compté");
		assertEquals(DeferredQueue.Offer.QUOTA, queue.offer("A3", 7L, 3, new Entry("A3", "x")), "construction 7 au quota");
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("B0", 8L, 3, new Entry("B0", "x")), "autre construction : acceptée");
		assertEquals(3, queue.groupSize(7L));
		assertEquals(1, queue.refused());
		assertEquals(4, drain(queue).size());
		assertEquals(0, queue.groupSize(7L), "entrées exécutées : quota libéré");
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("A3", 7L, 3, new Entry("A3", "x")));
	}

	/**
	 * Audit 6.M1 (2026-12-05) : quota par propriétaire de la source (un joueur et ses constructions ne prennent pas plus de
	 * {@code ownerLimit} places) ; part réservée aux actions directes des joueurs (les automatismes trouvent la file pleine
	 * avant, un joueur y entre encore) ; réserve bornée à la moitié de la file ; quotas libérés par l'exécution.
	 */
	@Test
	void ownerQuotaAndReservedShare() {
		int[] reserved = {3};
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> 10, () -> reserved[0]);
		String x = "joueur X";
		String y = "joueur Y";
		for (int i = 0; i < 4; i++) {
			assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("X" + i, new DeferredQueue.Quota(1L, 100, x, 4, false), new Entry("X" + i, x)));
		}
		assertEquals(DeferredQueue.Offer.OWNER_QUOTA, queue.offer("X4", new DeferredQueue.Quota(2L, 100, x, 4, false), new Entry("X4", x)),
			"X au quota, même depuis une autre construction");
		assertEquals(4, queue.ownerSize(x));
		for (int i = 0; i < 3; i++) {
			assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("Y" + i, new DeferredQueue.Quota(3L, 100, y, 100, false), new Entry("Y" + i, y)));
		}
		assertEquals(DeferredQueue.Offer.FULL, queue.offer("Y3", new DeferredQueue.Quota(3L, 100, y, 100, false), new Entry("Y3", y)),
			"automatisme : 7 places sur 10, les 3 dernières réservées aux joueurs");
		for (int i = 3; i < 6; i++) {
			assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("Y" + i, new DeferredQueue.Quota(3L, 100, y, 100, true), new Entry("Y" + i, y)),
				"action directe d'un joueur : part réservée");
		}
		assertEquals(DeferredQueue.Offer.FULL, queue.offer("Y6", new DeferredQueue.Quota(3L, 100, y, 100, true), new Entry("Y6", y)), "file pleine");
		assertEquals(10, queue.size());
		assertEquals(10, drain(queue).size());
		assertEquals(0, queue.ownerSize(x), "entrées exécutées : quota du propriétaire libéré");
		reserved[0] = 50;
		for (int i = 0; i < 5; i++) {
			assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("Z" + i, new DeferredQueue.Quota(4L, 100, null, 100, false), new Entry("Z" + i, "")));
		}
		assertEquals(DeferredQueue.Offer.FULL, queue.offer("Z5", new DeferredQueue.Quota(4L, 100, null, 100, false), new Entry("Z5", "")),
			"réserve bornée à la moitié de la file");
		assertEquals(5, queue.ownerSize(null), "sans propriétaire : une clé commune");
	}

	/**
	 * Audit 6.C1, relecture : un lot entamé puis interrompu. Les entrées non servies restent comptées dans la place occupée et
	 * dans les quotas (la file ne dépasse jamais sa capacité) ; elles ne font pas écarter une offre plus récente sur la même
	 * cible (pas de perte) ; au tick suivant, elles passent avant les plus récentes, et une cible ne sert qu'une fois par tick
	 * (la plus récente attend un tick de plus).
	 */
	@Test
	void carriedEntriesStayCountedAndInOrder() {
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> 6);
		for (String target : List.of("A", "B", "C", "D")) {
			queue.offer(target, quota(7L, "x", false), new Entry(target, "lot 1"));
		}
		assertEquals(4, queue.beginBatch(false));
		assertEquals("A", queue.next().target());
		// Pendant l'exécution de A : deux offres, dont une sur C (encore en attente dans le lot entamé), puis l'arrêt.
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("C", quota(7L, "x", false), new Entry("C", "lot 2")), "rien de perdu");
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("E", quota(8L, "y", false), new Entry("E", "lot 2")));
		assertEquals(3, queue.remaining(), "B, C, D reportées");
		assertEquals(5, queue.size(), "reportées et nouvelles comptées ensemble");
		assertEquals(4, queue.groupSize(7L), "les reportées comptent dans le quota de leur groupe");
		assertEquals(4, queue.ownerSize("x"));
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("F", quota(8L, "y", false), new Entry("F", "lot 2")));
		assertEquals(DeferredQueue.Offer.FULL, queue.offer("G", quota(8L, "y", false), new Entry("G", "lot 2")), "les reportées occupent leur place");
		assertEquals(DeferredQueue.Offer.DUPLICATE, queue.offer("E", new Entry("E", "lot 2")), "E déjà offerte dans ce lot");
		List<Entry> next = drain(queue);
		assertEquals(List.of("B", "C", "D", "E", "F"), next.stream().map(Entry::target).toList(), "reportées d'abord ; C une fois par tick");
		assertEquals("lot 1", next.get(1).from(), "C : la plus ancienne d'abord");
		List<Entry> after = drain(queue);
		assertEquals(List.of(new Entry("C", "lot 2")), after, "la plus récente au tick suivant : rien de perdu");
		assertEquals(0, queue.size());
	}

	/**
	 * Relecture de l'audit : en multijoueur, le lot sert les entrées directes d'abord, puis les autres à tour de rôle par
	 * propriétaire (un attaquant aux nombreuses entrées n'en passe qu'une par tour) ; sinon, l'ordre d'arrivée.
	 */
	@Test
	void fairOrderDirectFirstThenRoundRobin() {
		for (boolean fair : new boolean[] {true, false}) {
			DeferredQueue<Entry> queue = new DeferredQueue<>(() -> 64);
			for (String target : List.of("X1", "X2", "X3")) {
				queue.offer(target, quota(1L, "x", false), new Entry(target, "x"));
			}
			queue.offer("Y1", quota(2L, "y", false), new Entry("Y1", "y"));
			queue.offer("P1", quota(3L, "p", true), new Entry("P1", "p"));
			queue.offer("X4", quota(1L, "x", false), new Entry("X4", "x"));
			queue.offer("Y2", quota(2L, "y", false), new Entry("Y2", "y"));
			assertEquals(7, queue.beginBatch(fair));
			List<String> order = new ArrayList<>();
			for (Entry entry = queue.next(); entry != null; entry = queue.next()) {
				order.add(entry.target());
			}
			assertEquals(fair ? List.of("P1", "X1", "Y1", "X2", "Y2", "X3", "X4") : List.of("X1", "X2", "X3", "Y1", "P1", "X4", "Y2"), order,
				fair ? "directes d'abord, puis à tour de rôle" : "ordre d'arrivée");
		}
	}

	/**
	 * Contre-revue de l'audit : un joueur aux nombreuses actions directes (boutons appuyés à chaque tick) n'en passe qu'une au
	 * premier tour ; vient ensuite la directe d'un autre joueur, puis le reste à tour de rôle par propriétaire.
	 */
	@Test
	void directEntriesOnePerOwnerFirst() {
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> 64);
		for (String target : List.of("P1", "P2", "P3", "P4")) {
			queue.offer(target, quota(1L, "p", true), new Entry(target, "p"));
		}
		queue.offer("X1", quota(2L, "x", false), new Entry("X1", "x"));
		queue.offer("Q1", quota(3L, "q", true), new Entry("Q1", "q"));
		queue.offer("X2", quota(2L, "x", false), new Entry("X2", "x"));
		queue.offer("Y1", quota(4L, "y", false), new Entry("Y1", "y"));
		assertEquals(8, queue.beginBatch(true));
		List<String> order = new ArrayList<>();
		for (Entry entry = queue.next(); entry != null; entry = queue.next()) {
			order.add(entry.target());
		}
		assertEquals(List.of("P1", "Q1", "P2", "X1", "Y1", "P3", "X2", "P4"), order, "une directe par propriétaire, puis à tour de rôle");
	}

	/** Une entrée laissée ({@code skip}) reste en attente, comptée, et passe au lot suivant ; les autres propriétaires sont vus. */
	@Test
	void skippedEntryWaitsForNextBatch() {
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> 64);
		queue.offer("A", quota(1L, "x", false), new Entry("A", "x"));
		queue.offer("B", quota(1L, "x", false), new Entry("B", "x"));
		queue.offer("C", quota(2L, "y", false), new Entry("C", "y"));
		assertEquals(3, queue.beginBatch(false));
		assertEquals("x", queue.nextOwner());
		assertEquals(1, queue.othersRemaining("x"), "C attend");
		assertEquals("A", queue.next().target());
		assertTrue(queue.skip(), "B laissée");
		assertEquals("y", queue.nextOwner());
		assertEquals(0, queue.othersRemaining("y"));
		assertEquals("C", queue.next().target());
		assertNull(queue.nextOwner());
		assertFalse(queue.skip());
		assertEquals(1, queue.size(), "B toujours comptée");
		assertEquals(1, queue.groupSize(1L));
		assertEquals(List.of(new Entry("B", "x")), drain(queue), "B au lot suivant");
		assertEquals(0, queue.size());
	}

	/** Capacité abaissée : la file y est ramenée en écartant les plus récentes, celles qui ne viennent pas d'un joueur d'abord. */
	@Test
	void loweredCapacityDropsNewestAutomatedFirst() {
		int[] capacity = {5};
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> capacity[0]);
		queue.offer("A", quota(1L, "x", false), new Entry("A", "auto"));
		queue.offer("B", quota(1L, "p", true), new Entry("B", "joueur"));
		queue.offer("C", quota(1L, "x", false), new Entry("C", "auto"));
		queue.offer("D", quota(1L, "p", true), new Entry("D", "joueur"));
		queue.offer("E", quota(1L, "x", false), new Entry("E", "auto"));
		capacity[0] = 3;
		assertEquals(3, queue.beginBatch(false));
		assertEquals(3, queue.size());
		assertEquals(2, queue.refused());
		List<String> kept = new ArrayList<>();
		for (Entry entry = queue.next(); entry != null; entry = queue.next()) {
			kept.add(entry.target());
		}
		assertEquals(List.of("A", "B", "D"), kept, "E puis C écartées");
		assertEquals(0, queue.groupSize(1L), "quotas rendus");
	}

	@Test
	void cancelledTargetNeverRuns() {
		DeferredQueue<Entry> queue = new DeferredQueue<>(() -> 8);
		DeferredQueue.Quota quota = quota("base", "x", false);
		queue.offer("A", quota, new Entry("A", "x"));
		queue.offer("B", quota, new Entry("B", "x"));
		queue.beginBatch(false);
		// Lot laissé au tick suivant, puis une seconde demande sur A.
		queue.offer("A", quota, new Entry("A", "y"));
		queue.cancel("A");
		assertEquals(1, queue.size());
		assertEquals(1, queue.groupSize("base"));
		assertEquals(1, queue.ownerSize("x"));
		assertEquals(DeferredQueue.Offer.ACCEPTED, queue.offer("A", quota, new Entry("A", "z")), "une demande d'après passe");
		assertEquals(List.of(new Entry("B", "x"), new Entry("A", "z")), drain(queue));
		assertEquals(0, queue.size());
	}

	@Test
	void budgetPerConstructAndTick() {
		ActionBudget budget = new ActionBudget();
		for (int i = 0; i < 3; i++) {
			assertTrue(budget.usage(7L, null, 100L).tryAction(3));
		}
		assertFalse(budget.usage(7L, null, 100L).tryAction(3), "plafond de la construction 7 atteint");
		assertTrue(budget.usage(8L, null, 100L).tryAction(3), "une autre construction a son propre plafond");
		assertEquals(3, budget.usage(7L, null, 100L).actions());
		assertTrue(budget.usage(7L, null, 101L).tryAction(3), "nouveau tick : compteurs remis à zéro");
		assertEquals(0, budget.usage(8L, null, 101L).actions());
	}

	/**
	 * Audit 2.B4 : sur une même construction, chaque propriétaire d'auteur a son propre plafond ; les auteurs sans propriétaire
	 * partagent le leur. Audit 6.C1 : les visites ont leur propre plafond, sur la même clé, et un plafond par propriétaire
	 * toutes constructions confondues (relecture).
	 */
	@Test
	void budgetPerOwnerAndVisits() {
		ActionBudget budget = new ActionBudget();
		java.util.UUID a = new java.util.UUID(1L, 1L);
		java.util.UUID b = new java.util.UUID(2L, 2L);
		for (int i = 0; i < 3; i++) {
			assertTrue(budget.usage(7L, b, 100L).tryAction(3), "B consomme");
		}
		assertFalse(budget.usage(7L, b, 100L).tryAction(3), "B au plafond");
		assertTrue(budget.usage(7L, a, 100L).tryAction(3), "A garde le sien sur la même construction");
		assertEquals(3, budget.usage(7L, b, 100L).actions());
		assertEquals(1, budget.usage(7L, a, 100L).actions());
		assertEquals(0, budget.usage(7L, null, 100L).actions(), "sans propriétaire : intact");
		assertTrue(budget.usage(7L, ActionBudget.NO_OWNER, 100L).tryAction(3), "sans propriétaire : clé commune");
		assertEquals(1, budget.usage(7L, null, 100L).actions());
		ActionBudget.Usage a7 = budget.usage(7L, a, 100L);
		assertTrue(a7 == budget.usage(7L, a, 100L), "mêmes compteurs dans le tick");
		for (int i = 0; i < 5; i++) {
			assertTrue(a7.tryVisit(5, 8));
		}
		assertFalse(a7.tryVisit(5, 8), "visites de la construction 7 épuisées pour A");
		assertFalse(a7.canVisit(5, 100));
		ActionBudget.Usage a8 = budget.usage(8L, a, 100L);
		for (int i = 0; i < 3; i++) {
			assertTrue(a8.tryVisit(5, 8), "autre construction de A");
		}
		assertFalse(a8.tryVisit(5, 8), "A au plafond du niveau, toutes constructions confondues");
		assertEquals(8, a8.ownerVisits());
		assertTrue(budget.usage(8L, b, 100L).tryVisit(5, 8), "B garde les siennes");
		assertEquals(0, budget.usage(7L, a, 101L).visits(), "nouveau tick : visites remises à zéro");
		assertEquals(0, budget.usage(8L, a, 101L).ownerVisits());
	}
}
