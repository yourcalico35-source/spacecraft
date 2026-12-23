package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Munitions et cadence (P9_DESIGN §8.2) : 100 coups par caisse de gatling, un missile par objet ; aucun coup créé ni perdu
 * hors des tirs (bilan sur 10 000 opérations aléatoires : remplissage, tirs, retrait de l'emplacement comme un démontage) ;
 * cadence de 2 ticks = 10 coups par seconde, de 20 ticks = un missile par seconde.
 */
class AmmoAndCadenceTest {
	@Test
	void hundredRoundsPerAmmoBox() {
		Magazine magazine = new Magazine(100);
		int[] items = {2};
		int fired = 0;
		while (magazine.fire(() -> items[0] > 0 && items[0]-- > 0)) {
			fired++;
		}
		assertEquals(200, fired, "deux caisses : 200 coups");
		assertEquals(0, items[0]);
		assertEquals(0, magazine.rounds());
		assertFalse(magazine.fire(() -> false), "sans munition : aucun tir");

		Magazine missiles = new Magazine(1);
		int[] stock = {3};
		int launched = 0;
		while (missiles.fire(() -> stock[0] > 0 && stock[0]-- > 0)) {
			launched++;
		}
		assertEquals(3, launched, "un missile par objet");
	}

	@Test
	void roundsAreConservedUnderRandomUse() {
		Random random = new Random(42L);
		for (int run = 0; run < 20; run++) {
			int perItem = 1 + random.nextInt(150);
			Magazine magazine = new Magazine(perItem);
			int[] slot = {0};
			int cargo = 50;
			int inserted = cargo * perItem;
			int fired = 0;
			int removedItems = 0;
			for (int op = 0; op < 500; op++) {
				switch (random.nextInt(4)) {
					case 0 -> {
						int moved = Math.min(cargo, 2 - slot[0]);
						cargo -= moved;
						slot[0] += moved;
					}
					case 1, 2 -> {
						if (magazine.fire(() -> slot[0] > 0 && slot[0]-- > 0)) {
							fired++;
						}
					}
					default -> {
						// Démontage partiel : les objets de l'emplacement repartent intacts, la charge entamée reste.
						removedItems += slot[0];
						slot[0] = 0;
					}
				}
				int accounted = (cargo + slot[0] + removedItems) * perItem + magazine.rounds() + fired;
				assertEquals(inserted, accounted, "bilan des coups (run " + run + ", op " + op + ")");
				assertTrue(magazine.available(slot[0]) == magazine.rounds() + slot[0] * perItem);
			}
		}
	}

	@Test
	void roundsAreClampedOnRead() {
		Magazine magazine = new Magazine(100);
		magazine.setRounds(250);
		assertEquals(100, magazine.rounds());
		magazine.setRounds(-3);
		assertEquals(0, magazine.rounds());
		assertEquals(Integer.MAX_VALUE, Magazine.available(10, Integer.MAX_VALUE, 100), "pas de débordement");
	}

	@Test
	void cadenceGivesRateOfFire() {
		assertEquals(20, FireCadence.shotsIn(40, 2), "gatling : 10 coups par seconde (40 ticks = 20 coups)");
		assertEquals(2, FireCadence.shotsIn(40, 20), "lance-missiles : un par seconde");
		assertEquals(1, FireCadence.shotsIn(1, 20));
		assertEquals(0, FireCadence.shotsIn(0, 2));

		FireCadence cadence = new FireCadence(2);
		int shots = 0;
		for (long tick = 100; tick < 140; tick++) {
			if (cadence.ready(tick)) {
				cadence.fired(tick);
				shots++;
			}
		}
		assertEquals(20, shots, "même compte en simulation");
		assertTrue(cadence.ready(10L), "horloge revenue en arrière : cadence libérée");
	}
}
