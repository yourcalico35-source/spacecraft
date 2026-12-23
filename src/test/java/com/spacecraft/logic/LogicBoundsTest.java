package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Audit de sécurité du 2026-12-05, lot E : limiteur des messages répétables (6.M1, 6.B5), validation des identifiants
 * d'actions sans expression régulière (6.C1), qui doit rester exactement {@link ActionSlot#ID_PATTERN}, et membres des groupes
 * rangés par propriétaire dans l'index (relecture de 6.C1).
 */
class LogicBoundsTest {
	/** Une ligne par intervalle au plus ; les occurrences tues sont comptées et rendues avec la ligne suivante. */
	@Test
	void logThrottleOneLinePerInterval() {
		LogThrottle throttle = new LogThrottle(LogThrottle.MINUTE);
		assertTrue(throttle.shouldLog(100L), "première occurrence : écrite");
		assertEquals(0, throttle.takeSuppressed());
		for (long tick = 101L; tick < 100L + LogThrottle.MINUTE; tick++) {
			assertFalse(throttle.shouldLog(tick), "dans la minute : tue");
		}
		assertTrue(throttle.shouldLog(100L + LogThrottle.MINUTE), "une minute après : écrite");
		assertEquals(LogThrottle.MINUTE - 1, throttle.takeSuppressed(), "avec le nombre d'occurrences tues");
		assertEquals(0, throttle.takeSuppressed(), "compteur remis à zéro");
		assertTrue(throttle.shouldLog(5L), "temps revenu en arrière (autre serveur) : écrite");
	}

	/**
	 * Audit 5.M2 : rafale de {@code burst} lignes, puis une par intervalle ; une minuterie qui déclenche le même journal à chaque tick
	 * pendant une journée n'écrit plus que quelques milliers de lignes au lieu de 1,7 million.
	 */
	@Test
	void logThrottleBurstThenOnePerInterval() {
		LogThrottle throttle = new LogThrottle(100L, 20);
		int written = 0;
		for (long tick = 0L; tick < 20L; tick++) {
			written += throttle.shouldLog(tick) ? 1 : 0;
		}
		assertEquals(20, written, "rafale : 20 lignes de suite");
		assertFalse(throttle.shouldLog(20L), "rafale épuisée");
		assertFalse(throttle.shouldLog(99L));
		assertTrue(throttle.shouldLog(100L), "un jeton regagné après un intervalle");
		assertEquals(2, throttle.takeSuppressed());
		assertFalse(throttle.shouldLog(101L));
		// Une journée de déclenchements à chaque tick : rafale, puis une ligne toutes les 100 ticks.
		LogThrottle daily = LogThrottle.flood();
		int lines = 0;
		long day = 24L * 60L * LogThrottle.MINUTE / 60L;
		for (long tick = 0L; tick < day; tick++) {
			lines += daily.shouldLog(tick) ? 1 : 0;
		}
		assertEquals(LogThrottle.FLOOD_BURST + (day - 1) / LogThrottle.FLOOD_INTERVAL, lines);
		// Occurrences espacées d'un joueur (une par minute) : toutes écrites.
		LogThrottle manual = LogThrottle.flood();
		for (long tick = 0L; tick < 100L * LogThrottle.MINUTE; tick += LogThrottle.MINUTE) {
			assertTrue(manual.shouldLog(tick));
		}
		// Rafale regagnée peu à peu : 20 intervalles de calme la remettent entière.
		LogThrottle refill = new LogThrottle(10L, 3);
		for (int i = 0; i < 3; i++) {
			assertTrue(refill.shouldLog(0L));
		}
		assertFalse(refill.shouldLog(9L));
		assertTrue(refill.shouldLog(10L));
		assertFalse(refill.shouldLog(19L));
		assertTrue(refill.shouldLog(1_000L));
		assertTrue(refill.shouldLog(1_000L));
		assertTrue(refill.shouldLog(1_000L));
		assertFalse(refill.shouldLog(1_000L), "jamais plus que la rafale, même après un long calme");
	}

	/** {@link ActionSlot#isValidId} lu caractère par caractère : même verdict que l'expression régulière, sur tous les cas. */
	@Test
	void idCheckMatchesPattern() {
		List<String> samples = List.of("", "a", "onoff", "trigger_now", "set_velocity", "a1_b2", "0", "_", "x".repeat(32), "x".repeat(33),
			"On", "on off", "on-off", "é", "on\n", "ON", "a.b", "a:b", "\u0000", "zz9_");
		for (String sample : samples) {
			assertEquals(ActionSlot.ID_PATTERN.matcher(sample).matches(), ActionSlot.isValidId(sample), "identifiant « " + sample + " »");
		}
		for (char c = 0; c < 256; c++) {
			String one = String.valueOf(c);
			assertEquals(ActionSlot.ID_PATTERN.matcher(one).matches(), ActionSlot.isValidId(one), "caractère " + (int) c);
		}
		assertFalse(ActionSlot.isValidId(null));
		assertThrows(IllegalArgumentException.class, () -> new ActionSlot(ActionTarget.GridRef.INSTANCE, "Bad"));
		ActionSlot slot = new ActionSlot(new ActionTarget.GroupRef("Lampes"), "onoff");
		assertEquals(new ActionTarget.BlockRef(42L), slot.withTarget(new ActionTarget.BlockRef(42L)).target());
	}

	private record Node(long id, List<String> groups, String owner) {
	}

	/**
	 * Index : chaque groupe rangé aussi par propriétaire, dans l'ordre où chacun apparaît et, pour chacun, dans l'ordre de
	 * l'index ; la liste plate du groupe est inchangée ; sans propriétaire : clé nulle.
	 */
	@Test
	void groupMembersByOwner() {
		List<Node> nodes = List.of(new Node(1L, List.of("Lampes"), "A"), new Node(2L, List.of("Lampes", "Portes"), "B"),
			new Node(3L, List.of("Lampes"), "A"), new Node(4L, List.of("Portes"), null), new Node(5L, List.of(), "B"),
			new Node(6L, List.of("Lampes"), "B"));
		BlockIndex<Node> index = BlockIndex.build(nodes, Node::id, Node::groups, Node::owner);
		assertEquals(List.of(1L, 2L, 3L, 6L), index.group("Lampes").stream().map(Node::id).toList(), "liste plate inchangée");
		List<BlockIndex.Owned<Node>> lamps = index.groupByOwner("Lampes");
		assertEquals(2, lamps.size());
		assertEquals("A", lamps.get(0).owner());
		assertEquals(List.of(1L, 3L), lamps.get(0).members().stream().map(Node::id).toList());
		assertEquals("B", lamps.get(1).owner());
		assertEquals(List.of(2L, 6L), lamps.get(1).members().stream().map(Node::id).toList());
		List<BlockIndex.Owned<Node>> doors = index.groupByOwner("Portes");
		assertEquals(List.of("B", "sans"), doors.stream().map(owned -> owned.owner() == null ? "sans" : owned.owner().toString()).toList());
		assertTrue(index.groupByOwner("Absent").isEmpty());
		assertEquals(1, BlockIndex.build(nodes, Node::id, Node::groups).groupByOwner("Lampes").size(), "sans propriétaires : un seul paquet");
	}
}
