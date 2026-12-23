package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Équiper et tirer (P9_DESIGN §6.9, D9) : bascule de l'emplacement équipé, et gâchette transmise aux seules cibles qui
 * changent (relâchées d'abord), par identité ; tout relâché quand le tir cesse ou que l'équipement change.
 */
class SeatControlTest {
	/** Fausse cible équipable : journal de ses changements. */
	private static final class Gun {
		final String name;
		final List<Boolean> log = new ArrayList<>();
		boolean held;

		Gun(String name) {
			this.name = name;
		}

		@Override
		public String toString() {
			return name;
		}
	}

	private static void setHeld(Gun gun, boolean held) {
		gun.held = held;
		gun.log.add(held);
	}

	@Test
	void toggleEquipment() {
		SeatControl<Gun> seat = new SeatControl<>();
		assertEquals(SeatControl.NONE, seat.equipped());
		assertEquals(2, seat.toggle(2), "équiper l'emplacement 3");
		assertEquals(5, seat.toggle(5), "un autre emplacement le remplace");
		assertEquals(SeatControl.NONE, seat.toggle(5), "le même : rangé");
		assertFalse(seat.unequip());
		seat.toggle(0);
		assertTrue(seat.unequip());
	}

	@Test
	void triggerOnlySignalsChanges() {
		SeatControl<Gun> seat = new SeatControl<>();
		Gun a = new Gun("a");
		Gun b = new Gun("b");
		assertEquals(2, seat.apply(true, List.of(a, b), SeatControlTest::setHeld));
		assertEquals(0, seat.apply(true, List.of(a, b), SeatControlTest::setHeld), "tenue : aucun nouveau signal");
		assertEquals(1, seat.apply(true, List.of(b), SeatControlTest::setHeld), "a sort du groupe : relâchée seule");
		assertFalse(a.held);
		assertTrue(b.held);
		assertEquals(1, seat.apply(false, List.of(a, b), SeatControlTest::setHeld), "gâchette relâchée");
		assertFalse(b.held);
		assertEquals(List.of(true, false), a.log);
		assertEquals(List.of(true, false), b.log);
		assertEquals(0, seat.release(SeatControlTest::setHeld), "rien à relâcher");
	}

	@Test
	void duplicatesAreHeldOnce() {
		SeatControl<Gun> seat = new SeatControl<>();
		Gun a = new Gun("a");
		seat.apply(true, List.of(a, a), SeatControlTest::setHeld);
		assertEquals(1, seat.held().size());
		assertEquals(List.of(true), a.log);
		assertEquals(1, seat.release(SeatControlTest::setHeld));
	}
}
