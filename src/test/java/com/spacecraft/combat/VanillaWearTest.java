package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionSettings;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;

/** Usure des blocs vanilla (chantier vanilla-armor) : réparation du monde, étapes, identifiants de fissure, butin des chocs. */
class VanillaWearTest {
	private static final long DELAY = 60L;
	/** 1 h, le réglage par défaut. */
	private static final long HOUR = 72_000L;

	/** Rien pendant le délai, puis une réparation linéaire : 1 h pour une usure complète, une demi-heure pour une demi-usure. */
	@Test
	void healingWaitsThenRunsLinearly() {
		assertEquals(1.0F, VanillaWear.effective(1.0F, 0L, 60L, DELAY, HOUR), 1.0e-6F, "usure complète, fin du délai");
		assertEquals(0.5F, VanillaWear.effective(1.0F, 0L, 36_060L, DELAY, HOUR), 1.0e-6F, "une demi-heure après le délai");
		assertEquals(0.0F, VanillaWear.effective(1.0F, 0L, 72_060L, DELAY, HOUR), 1.0e-6F, "une heure après le délai");
		assertEquals(0.5F, VanillaWear.effective(0.5F, 1_000L, 1_000L, DELAY, HOUR), 1.0e-6F, "au coup");
		assertEquals(0.5F, VanillaWear.effective(0.5F, 1_000L, 1_000L + DELAY, DELAY, HOUR), 1.0e-6F, "pendant le délai");
		assertEquals(0.25F, VanillaWear.effective(0.5F, 1_000L, 1_000L + DELAY + HOUR / 4, DELAY, HOUR), 1.0e-6F, "un quart d'heure plus tard");
		assertEquals(0.0F, VanillaWear.effective(0.5F, 1_000L, 1_000L + DELAY + HOUR / 2, DELAY, HOUR), 1.0e-6F, "une demi-heure : réparé");
		assertEquals(0.0F, VanillaWear.effective(1.0F, 0L, DELAY + HOUR, DELAY, HOUR), 1.0e-6F, "usure complète : 1 h");
		assertTrue(VanillaWear.effective(1.0F, 0L, DELAY + HOUR - 20L, DELAY, HOUR) > 0.0F, "une seconde avant l'heure : encore usé");
		assertEquals(1.0F, VanillaWear.effective(3.0F, 0L, 0L, DELAY, HOUR), 1.0e-6F, "plafonnée à 1");
		assertEquals(0.0F, VanillaWear.effective(-0.5F, 0L, 0L, DELAY, HOUR), 1.0e-6F, "négative : rien");
		assertEquals(0.0F, VanillaWear.effective(Float.NaN, 0L, 0L, DELAY, HOUR), 1.0e-6F, "NaN : rien");
		assertEquals(0.4F, VanillaWear.effective(0.4F, 500L, 100L, DELAY, HOUR), 1.0e-6F, "horloge revenue en arrière : inchangée");
	}

	/** Réparation réglée à 0 : l'usure du monde ne se répare jamais, comme à bord. */
	@Test
	void zeroRecoveryNeverHeals() {
		assertEquals(0.7F, VanillaWear.effective(0.7F, 0L, Long.MAX_VALUE / 2, DELAY, 0L), 1.0e-6F);
		assertEquals(0.7F, VanillaWear.effective(0.7F, 0L, 10_000_000L, 0L, 0L), 1.0e-6F);
	}

	/** Étape {@code ⌊10 × usure⌋}, de 0 à 9 ; −1 sans usure ; une somme de flottants juste sous un palier compte pour lui. */
	@Test
	void stageFromFraction() {
		assertEquals(-1, VanillaWear.stage(0.0F));
		assertEquals(-1, VanillaWear.stage(-0.2F));
		assertEquals(-1, VanillaWear.stage(Float.NaN));
		assertEquals(0, VanillaWear.stage(0.05F));
		assertEquals(1, VanillaWear.stage(1.0F / 6.0F), "une balle sur 180 points");
		assertEquals(6, VanillaWear.stage(120.0F / 180.0F), "quatre balles sur 180 points");
		assertEquals(5, VanillaWear.stage(0.55F));
		assertEquals(9, VanillaWear.stage(0.95F));
		assertEquals(9, VanillaWear.stage(0.999F));
		assertEquals(9, VanillaWear.stage(1.0F), "jamais 10");
		float sum = 0.0F;
		for (int i = 0; i < 3; i++) {
			sum += 0.1F;
		}
		assertEquals(3, VanillaWear.stage(sum), "trois dixièmes : " + sum);
		float bullets = 0.0F;
		for (int shot = 1; shot <= 5; shot++) {
			bullets += 30.0F / 180.0F;
			assertEquals(shot * 10 / 6, VanillaWear.stage(bullets), "balle " + shot);
		}
	}

	/**
	 * Identifiant de fissure : le même pour le même bloc, négatif, dans sa plage (sous celle des foreuses, de −1 000 à −999 999),
	 * et distinct entre voisins et entre propriétaires (100 000 positions).
	 */
	@Test
	void crackIdStableAndInRange() {
		Map<Integer, Long> seen = new HashMap<>();
		int collisions = 0;
		for (int owner : new int[] {Integer.MIN_VALUE, 0, 1, 42, 1_000_000}) {
			for (int x = -10; x < 10; x++) {
				for (int y = -25; y < 25; y++) {
					for (int z = -10; z < 10; z++) {
						long pos = BlockPos.asLong(x, y, z);
						int id = VanillaWear.crackId(owner, pos);
						assertEquals(id, VanillaWear.crackId(owner, pos), "stable");
						assertTrue(id <= VanillaWear.MAX_CRACK_ID && id >= VanillaWear.MIN_CRACK_ID, "dans la plage : " + id);
						assertTrue(id < -999_999, "hors de la plage des foreuses : " + id);
						if (seen.put(id, pos) != null) {
							collisions++;
						}
					}
				}
			}
		}
		assertEquals(100_000, seen.size() + collisions);
		assertTrue(collisions <= 10, "collisions sur 100 000 blocs : " + collisions);
	}

	/** Butin d'un bloc vanilla écrasé : chaque pile à 30 % en moyenne, entière ou nulle pour une pile d'un objet. */
	@Test
	void salvageAveragesThirtyPercent() {
		RandomSource random = RandomSource.create(1234L);
		double ratio = ConstructionSettings.destroySalvageRatio;
		assertEquals(0.3, ratio, 1.0e-9);
		int kept = 0;
		for (int i = 0; i < 10_000; i++) {
			kept += ConstructionRules.stochasticRound(ratio, random);
		}
		assertEquals(3_000.0, kept, 150.0, "10 000 piles d'un objet");
		int runs = 100_000;
		long single = 0L;
		long stacks = 0L;
		for (int i = 0; i < runs; i++) {
			int one = ConstructionRules.stochasticRound(1 * ratio, random);
			assertTrue(one == 0 || one == 1, "une pile d'un objet : entière ou rien");
			single += one;
			int four = ConstructionRules.stochasticRound(4 * ratio, random);
			assertTrue(four == 1 || four == 2, "quatre objets : 1 ou 2");
			stacks += four;
		}
		assertEquals(0.3, single / (double) runs, 0.01, "un objet");
		assertEquals(1.2, stacks / (double) runs, 0.02, "quatre objets");
	}
}
