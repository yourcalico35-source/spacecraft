package com.spacecraft.grid.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * Propagation d'un choc dans une coque (COLLISION_DAMAGE.md §2.3) sur des coques synthétiques : absorption, pénétration
 * jusqu'à épuisement (comparée au calcul à la main), armure lourde, cône, blocs inertes et air, déterminisme, budget et
 * reprise, profondeur maximale, conservation de l'énergie.
 */
class CrashPropagationTest {
	private static final double Q = 4000.0;
	private static final double LIGHT = 200.0;
	private static final double HEAVY = 660.0;

	/** Coque synthétique : intégrité et énergie par point par bloc. */
	private static final class Hull implements CrashPropagation.BlockView {
		final Map<Long, double[]> blocks = new HashMap<>();
		/** Case principale de chaque case secondaire d'un bloc de plusieurs cases. */
		final Map<Long, Long> owners = new HashMap<>();
		int reads;

		Hull put(int x, int y, int z, double integrity, double perPoint) {
			blocks.put(BlockPos.asLong(x, y, z), new double[] {integrity, perPoint});
			return this;
		}

		Hull light(int x, int y, int z) {
			return put(x, y, z, LIGHT, Q);
		}

		Hull box(int sx, int sy, int sz) {
			for (int x = 0; x < sx; x++) {
				for (int y = 0; y < sy; y++) {
					for (int z = 0; z < sz; z++) {
						light(x, y, z);
					}
				}
			}
			return this;
		}

		@Override
		public double integrity(int x, int y, int z) {
			reads++;
			double[] block = blocks.get(BlockPos.asLong(x, y, z));
			return block == null ? CrashPropagation.AIR : block[0];
		}

		@Override
		public double energyPerPoint(int x, int y, int z) {
			return blocks.get(BlockPos.asLong(x, y, z))[1];
		}

		@Override
		public long owner(int x, int y, int z) {
			long key = BlockPos.asLong(x, y, z);
			return owners.getOrDefault(key, key);
		}

		/** Bloc de plusieurs cases : colonne x = x0..x0+1, y = 0..height−1, z = 0, intégrité sur la case principale (x0, 1, 0). */
		Hull tower(int x0, int height, double integrity) {
			long main = BlockPos.asLong(x0, 1, 0);
			for (int x = x0; x < x0 + 2; x++) {
				for (int y = 0; y < height; y++) {
					long key = BlockPos.asLong(x, y, 0);
					// Comme ShipView : une case secondaire lue directement donne l'intégrité commune.
					blocks.put(key, new double[] {integrity, Q});
					if (key != main) {
						owners.put(key, main);
					}
				}
			}
			return this;
		}
	}

	private record Damage(int x, int y, int z, double total, boolean destroyed) {
	}

	private static CrashPropagation propagation(double attenuation, double cone) {
		return new CrashPropagation(new CrashPropagation.Settings(Q, attenuation, cone, 64));
	}

	private static Map<Long, Damage> drain(CrashPropagation propagation) {
		Map<Long, Damage> result = new HashMap<>();
		propagation.drainDamage(0.0, (x, y, z, points, total, destroyed) -> result.put(BlockPos.asLong(x, y, z), new Damage(x, y, z, total, destroyed)));
		return result;
	}

	private static Map<Long, Damage> runAll(Hull hull, CrashPropagation propagation) {
		assertTrue(propagation.run(hull, Integer.MAX_VALUE), "propagation non terminée");
		return drain(propagation);
	}

	private static int destroyed(Map<Long, Damage> damage) {
		int count = 0;
		for (Damage d : damage.values()) {
			if (d.destroyed()) {
				count++;
			}
		}
		return count;
	}

	@Test
	void blockAbsorbsBelowItsIntegrity() {
		Hull hull = new Hull().light(0, 0, 0).light(0, 1, 0);
		Map<Long, Damage> damage = runAll(hull, seeded(propagation(0.75, 0.3), 0, 0, 0, 100.0 * Q));
		assertEquals(1, damage.size(), "seul le bloc touché est abîmé");
		Damage hit = damage.get(BlockPos.asLong(0, 0, 0));
		assertEquals(100.0, hit.total(), 1e-9);
		assertFalse(hit.destroyed());
	}

	@Test
	void columnPenetratesUntilEnergyIsExhausted() {
		Hull hull = new Hull();
		for (int y = 0; y < 12; y++) {
			hull.light(0, y, 0);
		}
		double attenuation = 0.75;
		double energy = 3000.0 * Q;
		Map<Long, Damage> damage = runAll(hull, seeded(propagation(attenuation, 0.0), 0, 0, 0, energy));
		// Calcul à la main : chaque bloc détruit prend 200 points, le surplus est atténué.
		double remaining = energy;
		int expected = 0;
		double lastPoints = 0.0;
		for (int y = 0; y < 12 && remaining >= Q; y++) {
			double points = Math.min(remaining / Q, LIGHT);
			if (points >= LIGHT) {
				expected++;
			} else {
				lastPoints = points;
			}
			remaining = (remaining - points * Q) * attenuation;
		}
		assertEquals(expected, destroyed(damage), "blocs détruits");
		assertEquals(lastPoints, damage.get(BlockPos.asLong(0, expected, 0)).total(), 1e-6, "dégâts du premier bloc qui résiste");
		assertFalse(damage.containsKey(BlockPos.asLong(0, expected + 1, 0)), "rien au-delà");
	}

	@Test
	void heavyArmorStopsThePenetrationSooner() {
		double energy = 2500.0 * Q;
		Hull light = new Hull();
		Hull heavy = new Hull();
		for (int y = 0; y < 10; y++) {
			light.light(0, y, 0);
			if (y == 0) {
				heavy.put(0, y, 0, HEAVY, 2.0 * Q);
			} else {
				heavy.light(0, y, 0);
			}
		}
		int behindLight = destroyed(runAll(light, seeded(propagation(0.75, 0.0), 0, 0, 0, energy))) - 1;
		Map<Long, Damage> heavyDamage = runAll(heavy, seeded(propagation(0.75, 0.0), 0, 0, 0, energy));
		assertTrue(heavyDamage.get(BlockPos.asLong(0, 0, 0)).destroyed(), "le nez lourd cède à cette énergie");
		int behindHeavy = destroyed(heavyDamage) - 1;
		assertTrue(behindHeavy < behindLight, "derrière un nez lourd : " + behindHeavy + " contre " + behindLight);
	}

	@Test
	void coneSpreadsToTheSidesAndColumnStaysStraightWithoutIt() {
		Hull hull = new Hull().box(5, 6, 5);
		Map<Long, Damage> straight = runAll(hull, seeded(propagation(0.75, 0.0), 2, 0, 2, 3000.0 * Q));
		for (Damage d : straight.values()) {
			assertTrue(d.x() == 2 && d.z() == 2, "hors de la colonne sans cône : " + d);
		}
		Map<Long, Damage> cone = runAll(new Hull().box(5, 6, 5), seeded(propagation(0.75, 0.3), 2, 0, 2, 3000.0 * Q));
		assertTrue(cone.values().stream().anyMatch(d -> d.x() != 2 || d.z() != 2), "le cône abîme les voisins");
		assertTrue(cone.size() > straight.size(), "zone touchée plus large avec le cône : " + cone.size() + " contre " + straight.size());
	}

	@Test
	void inertBlocksTransmitAndAirGapsStop() {
		Hull hull = new Hull().light(0, 0, 0).put(0, 1, 0, CrashPropagation.INERT, 0.0).light(0, 2, 0);
		Map<Long, Damage> damage = runAll(hull, seeded(propagation(0.75, 0.0), 0, 0, 0, 400.0 * Q));
		assertTrue(damage.get(BlockPos.asLong(0, 0, 0)).destroyed(), "bloc de contact détruit");
		assertFalse(damage.containsKey(BlockPos.asLong(0, 1, 0)), "un bloc inerte n'est pas abîmé");
		// 400 − 200 = 200 points de surplus, × 0,75 deux fois (bloc de contact, bloc inerte) = 112,5.
		assertEquals(112.5, damage.get(BlockPos.asLong(0, 2, 0)).total(), 1e-9, "le bloc derrière le bloc inerte reçoit le surplus");

		Hull gap = new Hull().light(0, 0, 0).light(0, 2, 0);
		Map<Long, Damage> stopped = runAll(gap, seeded(propagation(0.75, 0.0), 0, 0, 0, 400.0 * Q));
		assertFalse(stopped.containsKey(BlockPos.asLong(0, 2, 0)), "l'énergie ne traverse pas l'air");
	}

	/**
	 * Bloc vanilla embarqué (chantier vanilla-armor) : il absorbe sur sa résistance à bord (180 points au plus) à
	 * {@code impactEnergyPerPoint} (5 kJ) le point, soit 0,9 MJ, avant de transmettre le reste atténué ; un bloc immunisé (inerte)
	 * transmet tout. Usé, il absorbe d'autant moins.
	 */
	@Test
	void cappedVanillaCellAbsorbsBeforeTransmitting() {
		double perPoint = ConstructionSettings.impactEnergyPerPoint;
		assertEquals(5000.0, perPoint, 1e-9);
		double energy = 2.0e6;
		Hull vanilla = new Hull().put(0, 0, 0, 180.0, perPoint).light(0, 1, 0).light(0, 2, 0);
		CrashPropagation propagation = seeded(propagation(0.75, 0.0), 0, 0, 0, energy);
		Map<Long, Damage> damage = runAll(vanilla, propagation);
		Damage nose = damage.get(BlockPos.asLong(0, 0, 0));
		assertTrue(nose.destroyed(), "le bloc vanilla cède à 2 MJ");
		assertEquals(180.0, nose.total(), 1e-9, "180 points absorbés");
		// (2 − 0,9) MJ × 0,75 = 825 kJ : l'armure légère derrière (200 points à 4 kJ) cède, le surplus de 25 kJ × 0,75 passe.
		assertTrue(damage.get(BlockPos.asLong(0, 1, 0)).destroyed(), "l'armure derrière cède");
		assertEquals(25_000.0 * 0.75 / Q, damage.get(BlockPos.asLong(0, 2, 0)).total(), 1e-9, "le reste au troisième bloc");
		assertEquals(180.0 * perPoint + 200.0 * Q + 25_000.0 * 0.75, propagation.absorbedEnergy(), 1e-6, "énergie absorbée");

		Hull inert = new Hull().put(0, 0, 0, CrashPropagation.INERT, 0.0).light(0, 1, 0).light(0, 2, 0);
		Map<Long, Damage> through = runAll(inert, seeded(propagation(0.75, 0.0), 0, 0, 0, energy));
		assertFalse(through.containsKey(BlockPos.asLong(0, 0, 0)), "immunisé : pas abîmé");
		// 2 MJ × 0,75 = 1,5 MJ ; l'armure cède (0,8 MJ), 0,7 MJ × 0,75 = 525 kJ au troisième bloc.
		assertEquals(525_000.0 / Q, through.get(BlockPos.asLong(0, 2, 0)).total(), 1e-9, "immunisé : le choc passe presque entier");

		Hull worn = new Hull().put(0, 0, 0, 180.0 * 0.5, perPoint).light(0, 1, 0).light(0, 2, 0);
		Map<Long, Damage> wornDamage = runAll(worn, seeded(propagation(0.75, 0.0), 0, 0, 0, energy));
		assertEquals(90.0, wornDamage.get(BlockPos.asLong(0, 0, 0)).total(), 1e-9, "usé de moitié : 90 points, 0,45 MJ");
		// (2 − 0,45) MJ × 0,75 = 1,1625 MJ ; l'armure cède (0,8 MJ), 362,5 kJ × 0,75 au troisième bloc.
		assertEquals(362_500.0 * 0.75 / Q, wornDamage.get(BlockPos.asLong(0, 2, 0)).total(), 1e-9, "usé, il protège moins");

		Map<Long, Damage> soft = runAll(new Hull().put(0, 0, 0, 180.0, perPoint).light(0, 1, 0),
			seeded(propagation(0.75, 0.0), 0, 0, 0, 0.5e6));
		assertEquals(100.0, soft.get(BlockPos.asLong(0, 0, 0)).total(), 1e-9, "0,5 MJ : 100 points, il tient");
		assertFalse(soft.get(BlockPos.asLong(0, 0, 0)).destroyed());
		assertFalse(soft.containsKey(BlockPos.asLong(0, 1, 0)), "rien ne passe tant qu'il tient");
	}

	@Test
	void seedInAirReachesTheHull() {
		Hull hull = new Hull().light(0, 1, 0);
		Map<Long, Damage> damage = runAll(hull, seeded(propagation(0.75, 0.0), 0, 0, 0, 100.0 * Q));
		assertEquals(75.0, damage.get(BlockPos.asLong(0, 1, 0)).total(), 1e-9, "graine sur l'air : transmise au bloc, atténuée");
	}

	@Test
	void resultIsIndependentOfSeedOrder() {
		List<int[]> seeds = new ArrayList<>();
		for (int x = 0; x < 4; x++) {
			for (int z = 0; z < 4; z++) {
				seeds.add(new int[] {x, z, 150 + 37 * x + 11 * z});
			}
		}
		CrashPropagation forward = propagation(0.75, 0.3);
		for (int[] s : seeds) {
			forward.seed(s[0], 0, s[1], s[2] * Q, 0.0, 1.0, 0.0);
		}
		CrashPropagation backward = propagation(0.75, 0.3);
		for (int i = seeds.size() - 1; i >= 0; i--) {
			int[] s = seeds.get(i);
			backward.seed(s[0], 0, s[1], s[2] * Q, 0.0, 1.0, 0.0);
		}
		assertEquals(runAll(new Hull().box(4, 6, 4), forward), runAll(new Hull().box(4, 6, 4), backward));
	}

	@Test
	void budgetAndResumeGiveTheSameResultAsOneRun() {
		CrashPropagation whole = flat(propagation(0.75, 0.3), 8, 8, 900.0 * Q);
		Map<Long, Damage> expected = runAll(new Hull().box(8, 8, 8), whole);

		// Entre deux appels, les dégâts rendus sont appliqués à la coque (bloc détruit retiré), relue à l'appel suivant.
		Hull hull = new Hull().box(8, 8, 8);
		CrashPropagation sliced = flat(propagation(0.75, 0.3), 8, 8, 900.0 * Q);
		Map<Long, Double> totals = new HashMap<>();
		int runs = 0;
		boolean done = false;
		while (!done) {
			done = sliced.run(hull, 7);
			assertTrue(sliced.processed() <= 7, "budget dépassé");
			runs++;
			sliced.drainDamage(0.0, (x, y, z, points, total, destroyed) -> {
				long key = BlockPos.asLong(x, y, z);
				totals.merge(key, points, Double::sum);
				if (destroyed) {
					hull.blocks.remove(key);
				} else {
					hull.blocks.get(key)[0] -= points;
				}
			});
		}
		assertTrue(runs > 10, "le budget doit découper la propagation : " + runs + " appel(s)");
		assertEquals(expected.size(), totals.size(), "blocs touchés");
		for (Map.Entry<Long, Damage> entry : expected.entrySet()) {
			assertEquals(entry.getValue().total(), totals.get(entry.getKey()), 1e-9, "points du bloc " + BlockPos.of(entry.getKey()));
		}
		assertEquals(whole.processedTotal(), sliced.processedTotal(), "blocs traités");
	}

	@Test
	void maximumDepthStopsThePropagation() {
		Hull hull = new Hull();
		for (int y = 0; y < 30; y++) {
			hull.put(0, y, 0, 1.0, Q);
		}
		CrashPropagation shallow = new CrashPropagation(new CrashPropagation.Settings(Q, 1.0, 0.0, 5));
		shallow.seed(0, 0, 0, 1000.0 * Q, 0.0, 1.0, 0.0);
		Map<Long, Damage> damage = runAll(hull, shallow);
		assertEquals(6, destroyed(damage), "graine + 5 couches");
	}

	@Test
	void energyIsConserved() {
		CrashPropagation propagation = flat(propagation(0.75, 0.3), 6, 6, 1200.0 * Q);
		runAll(new Hull().box(6, 8, 6), propagation);
		double seeded = propagation.seededEnergy();
		assertEquals(seeded, propagation.absorbedEnergy() + propagation.lostEnergy(), seeded * 1e-9, "absorbée + perdue = déposée");
		assertTrue(propagation.absorbedEnergy() > 0.0 && propagation.lostEnergy() > 0.0);
	}

	@Test
	void eachBlockIsReadOnce() {
		Hull hull = new Hull().box(6, 8, 6);
		runAll(hull, flat(propagation(0.75, 0.3), 6, 6, 2000.0 * Q));
		assertTrue(hull.reads <= 6 * 8 * 6 + 6 * 6 * 4 + 200, "lectures : " + hull.reads);
	}

	/**
	 * Bloc de plusieurs cases (raffinerie, relecture) : un choc sur ses cases secondaires est absorbé par l'intégrité commune,
	 * comptée une fois et rendue sur la case principale ; rien ne traverse vers l'armure derrière tant que le bloc tient ; détruit,
	 * il cède une fois et le surplus repart depuis la case touchée.
	 */
	@Test
	void multiCellBlockAbsorbsOnItsSharedIntegrity() {
		// Armure en x = 0, tour de 2 × 4 en x = 1..2 (principale (1,1,0)), choc par l'est sur la colonne x = 2 (cases secondaires).
		Hull hull = new Hull().tower(1, 4, 691.0);
		for (int y = 0; y < 4; y++) {
			hull.light(0, y, 0);
		}
		CrashPropagation propagation = propagation(0.75, 0.3);
		for (int y = 0; y < 4; y++) {
			propagation.seed(2, y, 0, 60.0 * Q, -1.0, 0.0, 0.0);
		}
		Map<Long, Damage> damage = runAll(hull, propagation);
		assertEquals(1, damage.size(), "seule la tour est abîmée : " + damage.keySet());
		Damage tower = damage.get(BlockPos.asLong(1, 1, 0));
		assertEquals(240.0, tower.total(), 1e-9, "quatre chocs sur l'intégrité commune");
		assertFalse(tower.destroyed());

		// Assez fort pour la détruire : une destruction, et le surplus atteint l'armure.
		Hull strong = new Hull().tower(1, 4, 691.0);
		for (int y = 0; y < 4; y++) {
			strong.light(0, y, 0);
		}
		CrashPropagation crash = propagation(0.75, 0.0);
		for (int y = 0; y < 4; y++) {
			crash.seed(2, y, 0, 400.0 * Q, -1.0, 0.0, 0.0);
		}
		Map<Long, Damage> broken = runAll(strong, crash);
		assertTrue(broken.get(BlockPos.asLong(1, 1, 0)).destroyed(), "tour détruite");
		assertEquals(691.0, broken.get(BlockPos.asLong(1, 1, 0)).total(), 1e-9, "intégrité comptée une fois");
		assertEquals(1, broken.keySet().stream().filter(key -> BlockPos.getX(key) > 0).count(), "dégâts rendus sur la seule case principale");
		assertTrue(broken.keySet().stream().anyMatch(key -> BlockPos.getX(key) == 0), "le surplus atteint l'armure derrière");
	}

	@Test
	void invalidSettingsAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> new CrashPropagation(new CrashPropagation.Settings(Q, 1.5, 0.3, 8)));
		assertThrows(IllegalArgumentException.class, () -> new CrashPropagation(new CrashPropagation.Settings(0.0, 0.5, 0.3, 8)));
		assertThrows(IllegalArgumentException.class, () -> new CrashPropagation(new CrashPropagation.Settings(Q, 0.5, -0.1, 8)));
	}

	private static CrashPropagation seeded(CrashPropagation propagation, int x, int y, int z, double energy) {
		propagation.seed(x, y, z, energy, 0.0, 1.0, 0.0);
		return propagation;
	}

	/** Choc à plat sur la face y = 0 d'un pavé {@code sx × sz} : même énergie par bloc. */
	private static CrashPropagation flat(CrashPropagation propagation, int sx, int sz, double perBlock) {
		for (int x = 0; x < sx; x++) {
			for (int z = 0; z < sz; z++) {
				propagation.seed(x, 0, z, perBlock, 0.0, 1.0, 0.0);
			}
		}
		return propagation;
	}
}
