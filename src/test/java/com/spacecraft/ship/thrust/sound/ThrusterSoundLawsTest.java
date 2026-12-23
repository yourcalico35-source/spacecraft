package com.spacecraft.ship.thrust.sound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.ship.physics.ShipPhysics;
import org.junit.jupiter.api.Test;

/**
 * Lois des sons de propulseurs (THRUSTER_SOUNDS_DESIGN §4.3, §7.1) : volume croissant, compressif et plafonné, un gros plus fort qu'un
 * petit ; hauteur bornée, plus grave pour un gros, montée en régime de l'atmosphérique ; portée croissante et plafonnée ; gain de
 * distance ; air continu ; poids des variantes normale et coque ; panoramique à 16 blocs au moins dans la vraie direction ; lissage.
 */
class ThrusterSoundLawsTest {
	private static final double EPS = 1.0e-9;

	/** Échelle d'un gros propulseur de la famille : sa poussée en petits propulseurs (6,67 pour l'hydrogène, 10 sinon). */
	static double largeScale(ThrusterType type) {
		BlockDefinitions.ThrusterDefinition large = switch (type) {
			case ATMOSPHERIC -> BlockDefinitions.LARGE_ATMOSPHERIC_THRUSTER;
			case ION -> BlockDefinitions.LARGE_ION_THRUSTER;
			case HYDROGEN -> BlockDefinitions.LARGE_HYDROGEN_THRUSTER;
		};
		return large.maxThrustN() / type.definition().maxThrustN();
	}

	@Test
	void volumeIsIncreasingCompressiveAndCapped() {
		double cubeRootOfTwo = Math.cbrt(2.0);
		for (ThrusterType type : ThrusterType.values()) {
			double previous = 0.0;
			for (double sum = 0.01; sum < 1.0e4; sum *= 1.1) {
				double volume = ThrusterSoundLaws.volume(type, sum);
				assertTrue(volume >= previous - EPS, type + " : croissant en " + sum);
				assertTrue(volume <= 1.0 && volume <= ThrusterSoundLaws.gain(type) + EPS, type + " : plafonné en " + sum);
				double doubled = ThrusterSoundLaws.volume(type, 2.0 * sum);
				assertTrue(doubled <= cubeRootOfTwo * volume + EPS, type + " : compressif en " + sum + " (" + doubled / volume + ")");
				previous = volume;
			}
			assertEquals(0.0, ThrusterSoundLaws.volume(type, 0.0), 0.0, "silence sans poussée");
			assertEquals(0.0, ThrusterSoundLaws.volume(type, -3.0), 0.0, "poussée négative");
			assertEquals(0.0, ThrusterSoundLaws.volume(type, Double.NaN), 0.0, "poussée non finie");
			assertEquals(ThrusterSoundLaws.gain(type), ThrusterSoundLaws.volume(type, 1.0e6), EPS, "plafond = gain de famille");
		}
		// Exemples du §4.3, hydrogène.
		double large = largeScale(ThrusterType.HYDROGEN);
		assertEquals(0.25, ThrusterSoundLaws.volume(ThrusterType.HYDROGEN, 1.0), 1.0e-12, "un petit");
		assertEquals(0.40, ThrusterSoundLaws.volume(ThrusterType.HYDROGEN, 4.0), 0.005, "quatre petits");
		assertEquals(0.47, ThrusterSoundLaws.volume(ThrusterType.HYDROGEN, large), 0.005, "un gros");
		assertEquals(0.75, ThrusterSoundLaws.volume(ThrusterType.HYDROGEN, 4.0 * large), 0.005, "quatre gros");
		assertEquals(1.0, ThrusterSoundLaws.volume(ThrusterType.HYDROGEN, 64.0), 1.0e-12, "plafond");
		assertEquals(0.85 * 0.25, ThrusterSoundLaws.volume(ThrusterType.ATMOSPHERIC, 1.0), 1.0e-12, "gain atmosphérique");
		assertEquals(0.6 * 0.25, ThrusterSoundLaws.volume(ThrusterType.ION, 1.0), 1.0e-12, "gain ionique");
	}

	@Test
	void aLargeThrusterAtFullThrustIsLouderThanASmallOne() {
		for (ThrusterType type : ThrusterType.values()) {
			double scale = largeScale(type);
			assertTrue(ThrusterAcoustics.isLarge(scale), type + " : le gros est classé gros (" + scale + ")");
			assertFalse(ThrusterAcoustics.isLarge(1.0), type + " : le petit est classé petit");
			assertTrue(ThrusterSoundLaws.volume(type, scale) > ThrusterSoundLaws.volume(type, 1.0), type + " : un gros sonne plus fort");
		}
	}

	@Test
	void pitchStaysInEngineBoundsAndIsLowerForLargeThrusters() {
		for (ThrusterType type : ThrusterType.values()) {
			for (boolean large : new boolean[] {false, true}) {
				for (double regime = -0.5; regime <= 1.5; regime += 0.01) {
					double pitch = ThrusterSoundLaws.pitch(type, large, regime);
					assertTrue(pitch >= 0.5 && pitch <= 2.0, type + (large ? " gros" : " petit") + " : " + pitch + " à " + regime);
				}
			}
			double previous = 0.0;
			for (double regime = 0.0; regime <= 1.0 + EPS; regime += 0.05) {
				double small = ThrusterSoundLaws.pitch(type, false, regime);
				assertTrue(ThrusterSoundLaws.pitch(type, true, regime) < small, type + " : un gros est plus grave à " + regime);
				assertTrue(small > previous, type + " : la hauteur monte avec le régime");
				previous = small;
			}
		}
		// Atmosphérique : le petit va de 0,68 à 1,15, le gros de 0,51 à 0,86 (§4.3).
		assertEquals(0.68, ThrusterSoundLaws.pitch(ThrusterType.ATMOSPHERIC, false, 0.0), 1.0e-12);
		assertEquals(1.15, ThrusterSoundLaws.pitch(ThrusterType.ATMOSPHERIC, false, 1.0), 1.0e-12);
		assertEquals(0.51, ThrusterSoundLaws.pitch(ThrusterType.ATMOSPHERIC, true, 0.0), 1.0e-12);
		assertEquals(0.8625, ThrusterSoundLaws.pitch(ThrusterType.ATMOSPHERIC, true, 1.0), 1.0e-12);
		assertEquals(1.04, ThrusterSoundLaws.pitch(ThrusterType.HYDROGEN, false, 1.0), 1.0e-12);
		assertEquals(1.10, ThrusterSoundLaws.pitch(ThrusterType.ION, false, 1.0), 1.0e-12);
		assertEquals(ThrusterSoundLaws.pitch(ThrusterType.ION, false, 1.0), ThrusterSoundLaws.pitch(ThrusterType.ION, false, 7.0), 0.0,
			"régime ramené à 1");
	}

	@Test
	void rangeGrowsWithThrustAndNeverExceeds160() {
		for (ThrusterType type : ThrusterType.values()) {
			double previous = ThrusterSoundLaws.range(type, 0.0);
			for (double sum = 0.01; sum < 1.0e9; sum *= 1.2) {
				double range = ThrusterSoundLaws.range(type, sum);
				assertTrue(range > previous || range == 160.0, type + " : croissante en " + sum);
				assertTrue(range <= 160.0, type + " : plafonnée en " + sum);
				previous = range;
			}
			assertEquals(160.0, ThrusterSoundLaws.range(type, 1.0e12), 0.0, type + " : plafond");
		}
		assertEquals(48.0, ThrusterSoundLaws.range(ThrusterType.HYDROGEN, 0.0), 1.0e-12, "portée de base");
		assertEquals(40.0, ThrusterSoundLaws.range(ThrusterType.ATMOSPHERIC, -2.0), 1.0e-12, "poussée négative : portée de base");
		// Exemples du §4.3 : un petit hydrogène porte à environ 57 blocs, un gros à 74, 64 unités à 100.
		assertEquals(57.0, ThrusterSoundLaws.range(ThrusterType.HYDROGEN, 1.0), 1.0);
		assertEquals(74.0, ThrusterSoundLaws.range(ThrusterType.HYDROGEN, largeScale(ThrusterType.HYDROGEN)), 1.0);
		assertEquals(100.0, ThrusterSoundLaws.range(ThrusterType.HYDROGEN, 64.0), 1.0);
	}

	@Test
	void distanceGainFallsFromOneToZeroAtRange() {
		double range = 57.0;
		assertEquals(1.0, ThrusterSoundLaws.distanceGain(0.0, range), 0.0);
		assertEquals(1.0, ThrusterSoundLaws.distanceGain(-4.0, range), 0.0, "distance négative : au contact");
		assertEquals(0.25, ThrusterSoundLaws.distanceGain(range / 2.0, range), 1.0e-12, "0,25 à R/2");
		assertEquals(0.0, ThrusterSoundLaws.distanceGain(range, range), 0.0);
		assertEquals(0.0, ThrusterSoundLaws.distanceGain(range * 3.0, range), 0.0, "au-delà de la portée");
		assertEquals(0.0, ThrusterSoundLaws.distanceGain(1.0, 0.0), 0.0, "portée nulle");
		assertEquals(0.0, ThrusterSoundLaws.distanceGain(Double.NaN, range), 0.0, "distance non finie");
		double previous = 1.0;
		for (double d = 0.5; d < range; d += 0.5) {
			double gain = ThrusterSoundLaws.distanceGain(d, range);
			assertTrue(gain < previous && gain > 0.0, "décroissant en " + d);
			previous = gain;
		}
	}

	@Test
	void airBlendIsZeroInVacuumOneFromBreathableAirAndContinuous() {
		assertEquals(0.0, ThrusterSoundLaws.airBlend(0.0), 0.0, "vide");
		assertEquals(0.0, ThrusterSoundLaws.airBlend(-1.0), 0.0);
		assertEquals(0.0, ThrusterSoundLaws.airBlend(Double.NaN), 0.0);
		assertEquals(0.5, ThrusterSoundLaws.airBlend(0.25), 1.0e-12, "mi-chemin");
		assertEquals(1.0, ThrusterSoundLaws.airBlend(0.5), 0.0, "seuil de respiration");
		assertEquals(1.0, ThrusterSoundLaws.airBlend(1.0), 0.0, "niveau de la mer");
		// Continue et croissante : la pente de smoothstep(ρ / 0,5) ne dépasse pas 3.
		double step = 1.0e-4;
		double previous = ThrusterSoundLaws.airBlend(0.0);
		for (double density = step; density <= 1.0; density += step) {
			double air = ThrusterSoundLaws.airBlend(density);
			assertTrue(air >= previous && air - previous <= 3.0 * step + EPS, "continue en " + density);
			previous = air;
		}
	}

	@Test
	void variantWeightsFollowTheVacuumRule() {
		double[] weights = new double[2];
		ThrusterSoundLaws.weights(false, 0.0, 1.0, weights);
		assertWeights(0.0, 0.0, weights, "étrangère, auditeur dans le vide");
		ThrusterSoundLaws.weights(false, 1.0, 0.0, weights);
		assertWeights(0.0, 0.0, weights, "étrangère, source dans le vide");
		ThrusterSoundLaws.weights(true, 0.0, 0.0, weights);
		assertWeights(0.0, 1.0, weights, "d'appartenance dans le vide : coque seule");
		ThrusterSoundLaws.weights(true, 1.0, 1.0, weights);
		assertWeights(1.0, 0.0, weights, "d'appartenance dans l'air : normale seule");
		ThrusterSoundLaws.weights(false, 0.7, 0.3, weights);
		assertWeights(0.3, 0.0, weights, "étrangère : min(a_L, a_S)");
		ThrusterSoundLaws.weights(false, 0.2, 0.9, weights);
		assertWeights(0.2, 0.0, weights, "étrangère : min(a_L, a_S)");
		ThrusterSoundLaws.weights(true, 0.25, 0.0, weights);
		assertWeights(0.25, 0.75, weights, "d'appartenance : fondu a_L, 1 − a_L");
		ThrusterSoundLaws.weights(true, 1.7, 0.0, weights);
		assertWeights(1.0, 0.0, weights, "air ramené dans [0, 1]");
	}

	private static void assertWeights(double normal, double hull, double[] weights, String message) {
		assertEquals(normal, weights[ThrusterSoundLaws.NORMAL], 1.0e-12, message + " (normale)");
		assertEquals(hull, weights[ThrusterSoundLaws.HULL], 1.0e-12, message + " (coque)");
	}

	@Test
	void targetVolumesAndAudibility() {
		double volume = ThrusterSoundLaws.volume(ThrusterType.HYDROGEN, 1.0);
		double gain = ThrusterSoundLaws.distanceGain(12.0, ThrusterSoundLaws.range(ThrusterType.HYDROGEN, 1.0));
		assertEquals(volume * gain * 0.5, ThrusterSoundLaws.normalVolume(volume, gain, 0.5), 1.0e-12, "normale : V·g·w");
		assertEquals(volume * 0.6 * 0.5, ThrusterSoundLaws.hullVolume(volume, 0.5), 1.0e-12, "coque : V × 0,6 × w, sans distance");
		assertEquals(0.3, ThrusterSoundLaws.level(0.3, 0.1), 0.0, "niveau perçu : le plus fort");
		assertEquals(0.4, ThrusterSoundLaws.level(0.1, 0.4), 0.0);
		assertTrue(ThrusterSoundLaws.audible(0.004));
		assertFalse(ThrusterSoundLaws.audible(0.0039));
		assertFalse(ThrusterSoundLaws.audible(Double.NaN));
	}

	@Test
	void panPositionKeepsTheDirectionAtSixteenBlocksAtLeast() {
		double[] out = new double[3];
		double[][] cases = {
			{0, 0, 0, 3, 0, 0},
			{10, 64, -5, 10.5, 63, -4},
			{0, 0, 0, 40, -30, 0},
			{-100, 200, 30, -100, 200, 30.0001},
			{5, 5, 5, 5, 5, 21},
		};
		for (double[] c : cases) {
			double dx = c[3] - c[0];
			double dy = c[4] - c[1];
			double dz = c[5] - c[2];
			double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
			double returned = ThrusterSoundLaws.panPosition(c[0], c[1], c[2], c[3], c[4], c[5], out);
			assertEquals(distance, returned, 1.0e-12, "vraie distance renvoyée");
			double px = out[0] - c[0];
			double py = out[1] - c[1];
			double pz = out[2] - c[2];
			double placed = Math.sqrt(px * px + py * py + pz * pz);
			assertEquals(Math.max(16.0, distance), placed, 1.0e-9, "au moins 16 blocs, la vraie distance au-delà");
			// Même direction : produit vectoriel nul et produit scalaire positif.
			double cross = Math.abs(py * dz - pz * dy) + Math.abs(pz * dx - px * dz) + Math.abs(px * dy - py * dx);
			assertTrue(cross <= 1.0e-9 * placed * distance + 1.0e-12, "même direction : " + cross);
			assertTrue(px * dx + py * dy + pz * dz > 0.0, "même sens");
		}
		// Source au-delà de 16 blocs : inchangée. Source confondue avec l'auditeur : pas de direction, P = B.
		ThrusterSoundLaws.panPosition(0, 0, 0, 30, 0, 0, out);
		assertEquals(30.0, out[0], 1.0e-12);
		assertEquals(0.0, ThrusterSoundLaws.panPosition(1, 2, 3, 1, 2, 3, out), 0.0);
		assertEquals(1.0, out[0], 0.0);
		assertEquals(2.0, out[1], 0.0);
		assertEquals(3.0, out[2], 0.0);
	}

	@Test
	void smoothIsAFirstOrderFilterThatReachesItsTarget() {
		double dt = ShipPhysics.TICK_SECONDS;
		double tau = ThrusterSoundTuning.VOICE_TAU;
		assertEquals(1.0 - Math.exp(-dt / tau), ThrusterSoundLaws.smooth(0.0, 1.0, tau, dt), 1.0e-12, "un pas");
		assertEquals(0.5 + 0.5 * Math.exp(-dt / tau), ThrusterSoundLaws.smooth(1.0, 0.5, tau, dt), 1.0e-12, "descente");
		double value = 0.0;
		for (int tick = 0; tick < 200; tick++) {
			value = ThrusterSoundLaws.smooth(value, 0.8, tau, dt);
		}
		assertEquals(0.8, value, 0.0, "cible rejointe sans traîne");
		assertEquals(0.3, ThrusterSoundLaws.smooth(0.9, 0.3, 0.0, dt), 0.0, "τ nul : la cible");
	}
}
