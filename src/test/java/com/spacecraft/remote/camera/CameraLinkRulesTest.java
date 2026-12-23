package com.spacecraft.remote.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.remote.camera.CameraLinkRules.Facts;
import com.spacecraft.remote.camera.CameraViews.Refusal;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Règle de liaison des caméras (REMOTE_CONTROL_DESIGN, complément D13 §1) : ordre des refus d'une vue liée (chaque condition seule,
 * puis toutes fausses à la fois : la première l'emporte ; les droits avant tout état de la caméra ou de l'antenne, sans sonde), Q3
 * appliqué aux caméras, aucun relais, fins au contrôle périodique, pause entre deux constructions et rayon du ticket de chargement.
 */
class CameraLinkRulesTest {
	/** Vue liée permise : toutes les conditions remplies (protection active, caméra possédée). */
	private static Facts allowed() {
		return new Facts(true, true, true, true, true, true, true, true);
	}

	private static boolean[] bits(Facts f) {
		return new boolean[] {f.enabled(), f.found(), f.rights(), f.protectionActive(), f.owned(), f.linked(), f.reachable(), f.working()};
	}

	private static Facts facts(boolean[] b) {
		return new Facts(b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7]);
	}

	private static UnaryOperator<Facts> set(int index, boolean value) {
		return f -> {
			boolean[] b = bits(f);
			b[index] = value;
			return facts(b);
		};
	}

	/** Une condition rendue fausse, le refus et la fin attendus. */
	private record Case(Refusal refusal, CameraViewEnd end, UnaryOperator<Facts> breaks) {
	}

	/** Chaque condition, dans l'ordre où elle est examinée : réglage, caméra, droits, propriétaire (Q3), liaison, vue, état. */
	private static List<Case> cases() {
		return List.of(
			new Case(Refusal.LINK_DISABLED, CameraViewEnd.LINKED_DISABLED, set(0, false)),
			new Case(Refusal.NOT_FOUND, CameraViewEnd.CAMERA_LOST, set(1, false)),
			new Case(Refusal.NO_RIGHTS, CameraViewEnd.RIGHTS_LOST, set(2, false)),
			new Case(Refusal.OWNERLESS, CameraViewEnd.RIGHTS_LOST, set(4, false)),
			new Case(Refusal.NO_LINK, CameraViewEnd.LINK_LOST, set(5, false)),
			new Case(Refusal.OUT_OF_VIEW, CameraViewEnd.OUT_OF_VIEW, set(6, false)),
			new Case(Refusal.OFF, CameraViewEnd.CAMERA_OFF, set(7, false)));
	}

	@Test
	void everythingHeldIsAllowed() {
		assertNull(CameraLinkRules.refuse(allowed()));
		assertNull(CameraLinkRules.endOnCheck(allowed()));
	}

	@Test
	void eachConditionAloneGivesItsRefusalAndItsEnd() {
		for (Case c : cases()) {
			Facts broken = c.breaks().apply(allowed());
			assertEquals(c.refusal(), CameraLinkRules.refuse(broken), "refus de " + c.refusal());
			assertEquals(c.end(), CameraLinkRules.endOnCheck(broken), "fin de " + c.refusal());
		}
	}

	@Test
	void firstConditionWinsWhenEverythingFails() {
		Facts nothing = new Facts(false, false, false, true, false, false, false, false);
		assertEquals(Refusal.LINK_DISABLED, CameraLinkRules.refuse(nothing));
		// Sans le réglage en cause, chaque refus l'emporte sur tous les suivants.
		List<Case> cases = cases();
		for (int i = 0; i < cases.size(); i++) {
			Facts f = allowed();
			for (int j = i; j < cases.size(); j++) {
				f = cases.get(j).breaks().apply(f);
			}
			assertEquals(cases.get(i).refusal(), CameraLinkRules.refuse(f), "refus " + i);
			assertEquals(cases.get(i).end(), CameraLinkRules.endOnCheck(f), "fin " + i);
		}
	}

	/** Pas de sonde : sans droit, ni l'absence de propriétaire, ni l'antenne, ni l'état de la caméra ne se laissent deviner. */
	@Test
	void rightsComeBeforeAnyStateOfTheCamera() {
		Facts foreignAndBroken = new Facts(true, true, false, true, false, false, false, false);
		assertEquals(Refusal.NO_RIGHTS, CameraLinkRules.refuse(foreignAndBroken));
		assertEquals(CameraViewEnd.RIGHTS_LOST, CameraLinkRules.endOnCheck(foreignAndBroken));
	}

	/** Q3 appliqué aux caméras : sans propriétaire, refusée si la protection est active, permise sinon (solo). */
	@Test
	void ownerlessCameraOnlyWithoutProtection() {
		Facts ownerless = set(4, false).apply(allowed());
		assertEquals(Refusal.OWNERLESS, CameraLinkRules.refuse(ownerless));
		Facts solo = set(3, false).apply(ownerless);
		assertNull(CameraLinkRules.refuse(solo), "protection inactive : une caméra sans propriétaire est visible");
		assertNull(CameraLinkRules.endOnCheck(solo));
	}

	/**
	 * Aucun relais : seule une antenne de la construction de la caméra, mesurée depuis le corps, relie. Qu'importent le poste, le drone
	 * de la session ou une autre antenne qui couvrirait la caméra : sans cette liaison, refus, et la vue ouverte finit.
	 */
	@Test
	void noRelay() {
		Facts unlinked = set(5, false).apply(allowed());
		assertEquals(Refusal.NO_LINK, CameraLinkRules.refuse(unlinked));
		assertEquals(CameraViewEnd.LINK_LOST, CameraLinkRules.endOnCheck(unlinked));
		assertTrue(CameraLinkRules.linked(500.0, 500.0), "portée atteinte au mètre près");
		assertFalse(CameraLinkRules.linked(500.01, 500.0), "corps hors de portée");
		assertFalse(CameraLinkRules.linked(0.0, -1.0), "sans antenne qui couvre (portée −1)");
	}

	@Test
	void constructionSwitchWaitsOneSecond() {
		assertTrue(CameraLinkRules.switchAllowed(Long.MIN_VALUE, 0L), "premier passage");
		assertFalse(CameraLinkRules.switchAllowed(100L, 100L + CameraLinkRules.SWITCH_PAUSE_TICKS - 1), "trop tôt");
		assertTrue(CameraLinkRules.switchAllowed(100L, 100L + CameraLinkRules.SWITCH_PAUSE_TICKS), "une seconde après");
		assertTrue(CameraLinkRules.switchAllowed(100L, 50L), "temps remis en arrière : permis");
		assertEquals(20, CameraLinkRules.SWITCH_PAUSE_TICKS);
	}

	@Test
	void ticketRadiusIsTheSmallestOfViewAndSetting() {
		assertEquals(4, CameraLinkRules.ticketRadius(10, 4));
		assertEquals(2, CameraLinkRules.ticketRadius(2, 4), "distance de vue du serveur plus courte");
		assertEquals(0, CameraLinkRules.ticketRadius(10, 0), "vues liées coupées");
		assertEquals(0, CameraLinkRules.ticketRadius(-3, 4), "jamais négatif");
	}
}
