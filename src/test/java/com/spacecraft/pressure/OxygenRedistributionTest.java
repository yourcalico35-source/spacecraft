package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Redistribution de l'O2 au prorata des cases (P7_DESIGN §5.4, étape 2). */
class OxygenRedistributionTest {
	private static final double EPSILON = 1.0E-6;

	private static OxygenRedistribution.Region sealed(double capacity) {
		return new OxygenRedistribution.Region(true, capacity, 0.0);
	}

	@Test
	void mergeAddsUp() {
		OxygenRedistribution.Result result = OxygenRedistribution.redistribute(new double[]{1000.0, 500.0}, new int[][]{{10}, {5}},
			new OxygenRedistribution.Region[]{sealed(10_000.0)});
		assertEquals(1500.0, result.oxygen()[0], EPSILON);
		assertEquals(0.0, result.lost(), EPSILON);
	}

	@Test
	void splitFollowsTheVolumes() {
		OxygenRedistribution.Result result = OxygenRedistribution.redistribute(new double[]{1000.0}, new int[][]{{60, 40}},
			new OxygenRedistribution.Region[]{sealed(6000.0), sealed(4000.0)});
		assertEquals(600.0, result.oxygen()[0], EPSILON);
		assertEquals(400.0, result.oxygen()[1], EPSILON);
	}

	@Test
	void breachLosesEverything() {
		OxygenRedistribution.Result result = OxygenRedistribution.redistribute(new double[]{1000.0}, new int[][]{{27}},
			new OxygenRedistribution.Region[]{new OxygenRedistribution.Region(false, 2800.0, 0.0)});
		assertEquals(0.0, result.oxygen()[0], EPSILON);
		assertEquals(1000.0, result.lost(), EPSILON);
		assertEquals(1000.0, result.leakedInto()[0], EPSILON);
	}

	/** Blocs posés dans une pièce pleine : l'air comprimé au-delà de la capacité est perdu. */
	@Test
	void fillingIsCappedByCapacity() {
		OxygenRedistribution.Result result = OxygenRedistribution.redistribute(new double[]{1000.0}, new int[][]{{8}},
			new OxygenRedistribution.Region[]{sealed(800.0)});
		assertEquals(800.0, result.oxygen()[0], EPSILON);
		assertEquals(200.0, result.lost(), EPSILON);
	}

	/** Toutes les cases devenues parois : l'O2 est perdu. Dépôt absorbé : ajouté. */
	@Test
	void wallsAndDeposits() {
		OxygenRedistribution.Result walled = OxygenRedistribution.redistribute(new double[]{300.0}, new int[][]{{0}},
			new OxygenRedistribution.Region[]{sealed(1000.0)});
		assertEquals(300.0, walled.lost(), EPSILON);
		OxygenRedistribution.Result deposit = OxygenRedistribution.redistribute(new double[0], new int[0][],
			new OxygenRedistribution.Region[]{new OxygenRedistribution.Region(true, 2700.0, 1971.0)});
		assertEquals(1971.0, deposit.oxygen()[0], EPSILON);
	}

	/** Conservation exacte sur 10 000 cas aléatoires : avant + dépôts = après + perdu. */
	@Test
	void oxygenIsConserved() {
		Random random = new Random(42);
		for (int test = 0; test < 10_000; test++) {
			int olds = random.nextInt(5);
			int regions = 1 + random.nextInt(5);
			double[] oxygen = new double[olds];
			int[][] overlap = new int[olds][regions];
			double before = 0.0;
			for (int o = 0; o < olds; o++) {
				oxygen[o] = random.nextDouble() * 5000.0;
				before += oxygen[o];
				for (int i = 0; i < regions; i++) {
					overlap[o][i] = random.nextInt(4) == 0 ? 0 : random.nextInt(200);
				}
			}
			OxygenRedistribution.Region[] parameters = new OxygenRedistribution.Region[regions];
			for (int i = 0; i < regions; i++) {
				double deposit = random.nextInt(3) == 0 ? random.nextDouble() * 1000.0 : 0.0;
				before += deposit;
				parameters[i] = new OxygenRedistribution.Region(random.nextBoolean(), random.nextDouble() * 8000.0, deposit);
			}
			OxygenRedistribution.Result result = OxygenRedistribution.redistribute(oxygen, overlap, parameters);
			double after = result.lost();
			for (int i = 0; i < regions; i++) {
				after += result.oxygen()[i];
				if (!parameters[i].sealed()) {
					assertEquals(0.0, result.oxygen()[i], 0.0, "une région qui fuit ne garde rien");
				} else {
					assertEquals(true, result.oxygen()[i] <= parameters[i].capacity() + EPSILON, "capacité dépassée");
				}
			}
			assertEquals(before, after, 1.0E-6 * Math.max(1.0, before), "cas " + test);
		}
	}
}
