package com.spacecraft.remote.autopilot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Parcours des points du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) : aller simple, aller-retour, patrouille. */
class AutopilotPlanTest {
	/** Points visités depuis le premier, jusqu'à la fin ou {@code limit} points. */
	private static List<Integer> visits(AutopilotMode mode, int size, int limit) {
		List<Integer> visited = new ArrayList<>();
		AutopilotPlan plan = AutopilotPlan.start(mode, size);
		while (plan != null && !plan.isEmpty() && visited.size() < limit) {
			visited.add(plan.index());
			plan = plan.next();
		}
		return visited;
	}

	@Test
	void oneWayStopsAfterTheLastPoint() {
		assertEquals(List.of(0, 1, 2), visits(AutopilotMode.ONE_WAY, 3, 10));
		assertEquals(List.of(0), visits(AutopilotMode.ONE_WAY, 1, 10));
	}

	@Test
	void roundTripReturnsByTheSamePathAndStops() {
		assertEquals(List.of(0, 1, 2, 1, 0), visits(AutopilotMode.ROUND_TRIP, 3, 10));
		assertEquals(List.of(0, 1, 0), visits(AutopilotMode.ROUND_TRIP, 2, 10));
		assertEquals(List.of(0), visits(AutopilotMode.ROUND_TRIP, 1, 10), "un seul point : fin à son arrivée");
	}

	@Test
	void patrolLoopsForever() {
		assertEquals(List.of(0, 1, 2, 0, 1, 2, 0), visits(AutopilotMode.PATROL, 3, 7));
		assertEquals(List.of(0, 0, 0), visits(AutopilotMode.PATROL, 1, 3), "un seul point : le drone y reste");
	}

	@Test
	void emptyPlansAndTargetModeHaveNoNextPoint() {
		assertTrue(AutopilotPlan.start(AutopilotMode.PATROL, 0).isEmpty());
		assertNull(AutopilotPlan.start(AutopilotMode.PATROL, 0).next());
		assertNull(AutopilotPlan.start(AutopilotMode.TARGET, 3).next(), "la poursuite (lot 7) ne parcourt pas de points");
	}

	@Test
	void savedStateIsBounded() {
		AutopilotPlan plan = new AutopilotPlan(AutopilotMode.ROUND_TRIP, 3, 7, -5);
		assertEquals(2, plan.index(), "index ramené au dernier point");
		assertEquals(-1, plan.direction(), "sens ramené à ±1");
		assertEquals(1, plan.next().index(), "retour depuis le dernier point");
		assertEquals(0, new AutopilotPlan(AutopilotMode.ONE_WAY, 2, -3, 0).index());
	}
}
