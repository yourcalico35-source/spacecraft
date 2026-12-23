package com.spacecraft.remote.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Partage des places de balayage ({@link ScanShare}, revue du lot 8, I-1 ; revue finale, M-1) : 8 places par tick, 4 aux
 * automatismes, 2 par propriétaire ; les joueurs ont le reste. Tourniquet : cinq propriétaires d'automatismes qui balaient à chaque
 * tick, toujours dans le même ordre, passent tous en quelques ticks, et chacun garde ensuite sa part du temps.
 */
class ScanShareTest {
	private static ScanShare share() {
		return new ScanShare(CameraScan.MAX_PER_TICK, CameraScan.MAX_AUTOMATED_PER_TICK, CameraScan.MAX_AUTOMATED_PER_OWNER);
	}

	@Test
	void fiveOwnersAllPassWithinAFewTicks() {
		ScanShare share = share();
		List<UUID> owners = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			owners.add(UUID.randomUUID());
		}
		Map<UUID, Integer> firstServed = new HashMap<>();
		Map<UUID, Integer> scans = new HashMap<>();
		int ticks = 40;
		for (int tick = 1; tick <= ticks; tick++) {
			int automated = 0;
			// Chaque propriétaire demande deux balayages (sa part entière), dans le même ordre à chaque tick : sans tourniquet, les deux
			// premiers prendraient toujours les quatre places.
			for (UUID owner : owners) {
				for (int request = 0; request < CameraScan.MAX_AUTOMATED_PER_OWNER; request++) {
					if (share.take(tick, true, owner)) {
						automated++;
						firstServed.putIfAbsent(owner, tick);
						scans.merge(owner, 1, Integer::sum);
					}
				}
			}
			assertTrue(automated <= CameraScan.MAX_AUTOMATED_PER_TICK, "part des automatismes tenue au tick " + tick + " : " + automated);
			assertEquals(CameraScan.MAX_AUTOMATED_PER_TICK, automated, "aucune place perdue au tick " + tick);
			assertEquals(CameraScan.MAX_PER_TICK - CameraScan.MAX_AUTOMATED_PER_TICK, share.slotsLeft(tick), "places des joueurs au tick " + tick);
		}
		for (UUID owner : owners) {
			assertTrue(firstServed.containsKey(owner), "propriétaire jamais servi : " + owners.indexOf(owner));
			assertTrue(firstServed.get(owner) <= 2, "propriétaire " + owners.indexOf(owner) + " servi au tick " + firstServed.get(owner));
		}
		// Partage dans la durée : 4 places × 40 ticks pour 5 propriétaires, soit 32 en moyenne ; aucun sous la moitié.
		int total = CameraScan.MAX_AUTOMATED_PER_TICK * ticks;
		for (UUID owner : owners) {
			int count = scans.getOrDefault(owner, 0);
			assertTrue(count >= total / owners.size() / 2, "propriétaire " + owners.indexOf(owner) + " : " + count + " balayages sur " + total
				+ " (" + scans + ")");
		}
	}

	@Test
	void ownerShareAndPlayersUnchanged() {
		ScanShare share = share();
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		UUID c = UUID.randomUUID();
		assertEquals(CameraScan.MAX_AUTOMATED_PER_OWNER, share.automatedSlotsLeft(1, a), "part d'un propriétaire");
		assertTrue(share.take(1, true, a) && share.take(1, true, a), "deux pour A");
		assertFalse(share.take(1, true, a), "troisième de A : sa part");
		assertFalse(share.waiting(a), "refusé par sa propre part : pas de priorité");
		assertTrue(share.take(1, true, b) && share.take(1, true, b), "deux pour B");
		assertEquals(0, share.automatedSlotsLeft(1, c), "part des automatismes prise");
		assertFalse(share.take(1, true, c), "C refusé faute de place commune");
		assertTrue(share.waiting(c), "C dans le tourniquet");
		for (int i = 0; i < CameraScan.MAX_PER_TICK - CameraScan.MAX_AUTOMATED_PER_TICK; i++) {
			assertTrue(share.take(1, false, null), "joueur, place " + i);
		}
		assertFalse(share.take(1, false, null), "plafond du serveur");
		// Tick suivant : une place gardée à C (prioritaire), que ni A ni B ne prennent.
		assertEquals(CameraScan.MAX_AUTOMATED_PER_OWNER, share.automatedSlotsLeft(2, a), "A : sa part entière");
		assertTrue(share.take(2, true, a) && share.take(2, true, a), "A : sa part, hors de la place de C");
		assertTrue(share.take(2, true, b), "B : la dernière place non gardée");
		assertEquals(0, share.automatedSlotsLeft(2, b), "B : la place de C est gardée");
		assertFalse(share.take(2, true, b), "B refusé : la place de C est gardée");
		assertTrue(share.waiting(b), "B refusé faute de place : dans le tourniquet");
		assertEquals(1, share.automatedSlotsLeft(2, c), "C : la place gardée");
		assertTrue(share.take(2, true, c), "C servi");
		assertFalse(share.waiting(c), "C sorti du tourniquet");
		// Un prioritaire qui ne revient pas ne garde sa place qu'un tick : au tick 4, B (refusé au tick 2) n'en a plus.
		UUID d = UUID.randomUUID();
		share.automatedSlotsLeft(4, d);
		assertFalse(share.waiting(b), "B oublié du tourniquet");
		assertTrue(share.take(4, true, a) && share.take(4, true, a) && share.take(4, true, d) && share.take(4, true, d),
			"tick 4 : les quatre places, aucune gardée");
	}

	@Test
	void refusalAtActTimeQueuesTheOwner() {
		ScanShare share = share();
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		UUID c = UUID.randomUUID();
		assertFalse(share.refusesAutomated(1, a), "place libre : pas de refus du moment");
		assertFalse(share.waiting(a), "pas de refus : hors du tourniquet");
		assertTrue(share.take(1, true, a) && share.take(1, true, a) && share.take(1, true, b) && share.take(1, true, b), "part prise");
		assertTrue(share.refusesAutomated(1, a), "A : sa propre part");
		assertFalse(share.waiting(a), "refus par sa propre part : hors du tourniquet");
		assertTrue(share.refusesAutomated(1, c), "C : refus du moment, faute de place commune");
		assertTrue(share.waiting(c), "refus du moment : C entre dans le tourniquet");
		// Tick suivant : la place gardée à C le fait passer, même si A et B redemandent d'abord.
		assertTrue(share.take(2, true, a) && share.take(2, true, a) && share.take(2, true, b), "A et B, hors de la place de C");
		assertTrue(share.refusesAutomated(2, b), "B : la place de C est gardée");
		assertFalse(share.refusesAutomated(2, c), "C : sa place gardée");
		assertTrue(share.take(2, true, c), "C servi");
	}
}
