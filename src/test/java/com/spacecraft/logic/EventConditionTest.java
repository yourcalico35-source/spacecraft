package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Contrôleur d'événements (P9_DESIGN §6.4, étape L2.7) : seuil {@code ≥} / {@code ≤}, combinaison « au moins une » / «
 * toutes », aucune valeur = condition fausse, fronts ; cibles écrites en texte (réglage générique).
 */
class EventConditionTest {
	private static final EventCondition.Comparator GE = EventCondition.Comparator.AT_LEAST;
	private static final EventCondition.Comparator LE = EventCondition.Comparator.AT_MOST;
	private static final EventCondition.Combine ANY = EventCondition.Combine.ANY;
	private static final EventCondition.Combine ALL = EventCondition.Combine.ALL;

	@Test
	void thresholdAndCombination() {
		double[] cargos = {0.2, 0.95, 1.0};
		assertTrue(EventCondition.evaluate(cargos, 3, GE, 0.95, ANY), "un cargo plein suffit");
		assertFalse(EventCondition.evaluate(cargos, 3, GE, 0.95, ALL), "pas tous pleins");
		assertTrue(EventCondition.evaluate(cargos, 3, LE, 1.0, ALL));
		assertTrue(EventCondition.evaluate(new double[] {0.1}, 1, LE, 0.2, ANY), "batterie faible");
		assertFalse(EventCondition.evaluate(new double[] {0.5}, 1, LE, 0.2, ANY));
		assertFalse(EventCondition.evaluate(new double[0], 0, GE, 0.0, ALL), "aucune valeur : condition fausse, même « toutes »");
		assertFalse(EventCondition.evaluate(new double[] {1.0, 1.0}, 0, GE, 0.0, ANY), "seules les count premières valeurs comptent");
		// Booléens : 1 = vrai ; « ≥ 1 » teste vrai, « ≤ 0 » teste faux.
		assertTrue(EventCondition.evaluate(new double[] {1.0}, 1, GE, 1.0, ANY));
		assertTrue(EventCondition.evaluate(new double[] {0.0}, 1, LE, 0.0, ANY));
	}

	@Test
	void edges() {
		assertEquals(EventCondition.Edge.RISING, EventCondition.Edge.of(false, true));
		assertEquals(EventCondition.Edge.FALLING, EventCondition.Edge.of(true, false));
		assertEquals(EventCondition.Edge.NONE, EventCondition.Edge.of(true, true));
		assertEquals(EventCondition.Edge.NONE, EventCondition.Edge.of(false, false));
	}

	@Test
	void targetTextRoundTrip() {
		for (ActionTarget target : new ActionTarget[] {new ActionTarget.BlockRef(-42L), new ActionTarget.BlockRef(0x7FFF_FFFF_FFFFL),
			new ActionTarget.GroupRef("Foreuses"), ActionTarget.GridRef.INSTANCE}) {
			assertEquals(target, EventControllerBlockEntity.decode(EventControllerBlockEntity.encode(target)));
		}
		assertNull(EventControllerBlockEntity.decode("b:0"), "identifiant nul refusé");
		assertNull(EventControllerBlockEntity.decode("b:zz"));
		assertNull(EventControllerBlockEntity.decode("g:"));
		assertNull(EventControllerBlockEntity.decode("x"));
	}
}
