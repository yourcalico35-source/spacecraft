package com.spacecraft.ship.thrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.ship.ThrusterType;
import org.junit.jupiter.api.Test;

/**
 * Lissage des effets de poussée (THRUSTER_EFFECTS_DESIGN §3.4, étape 5) : pas exponentiel aux constantes du §3.4, montée plus vive
 * que la descente, cible atteinte sans traîne, interpolation entre deux ticks, cibles commande × facteur, scintillement borné.
 */
class ThrustSmoothingTest {
	private static final double DT = 0.05;

	@Test
	void exponentialStepsWithAsymmetricTimeConstants() {
		double up = ThrustSmoothing.step(0.0, 1.0, ThrustSmoothing.PLUME_RISE, ThrustSmoothing.PLUME_FALL, DT);
		assertEquals(1.0 - Math.exp(-DT / 0.06), up, 1.0e-12, "montée du panache");
		double down = ThrustSmoothing.step(1.0, 0.0, ThrustSmoothing.PLUME_RISE, ThrustSmoothing.PLUME_FALL, DT);
		assertEquals(Math.exp(-DT / 0.15), down, 1.0e-12, "descente du panache");
		assertTrue(up > 1.0 - down, "la montée est plus vive que la descente");
		double rotor = ThrustSmoothing.step(0.0, 1.0, ThrustSmoothing.ROTOR_RISE, ThrustSmoothing.ROTOR_FALL, DT);
		assertEquals(1.0 - Math.exp(-DT / 0.8), rotor, 1.0e-12, "montée de l'hélice");
		// En 0,5 s, le panache a rejoint sa cible ; l'hélice est encore loin de la sienne.
		double plume = 0.0;
		double spin = 0.0;
		for (int tick = 0; tick < 10; tick++) {
			plume = ThrustSmoothing.step(plume, 1.0, ThrustSmoothing.PLUME_RISE, ThrustSmoothing.PLUME_FALL, DT);
			spin = ThrustSmoothing.step(spin, 1.0, ThrustSmoothing.ROTOR_RISE, ThrustSmoothing.ROTOR_FALL, DT);
		}
		assertTrue(plume > 0.999, "panache : " + plume);
		assertTrue(spin > 0.4 && spin < 0.5, "hélice : " + spin);
		// Pas de traîne infinie : la cible est rejointe exactement.
		double tail = 1.0;
		for (int tick = 0; tick < 200; tick++) {
			tail = ThrustSmoothing.step(tail, 0.0, ThrustSmoothing.PLUME_RISE, ThrustSmoothing.PLUME_FALL, DT);
		}
		assertEquals(0.0, tail, 0.0);
	}

	@Test
	void channelsInterpolateBetweenTicks() {
		ThrustSmoothing.Channels channels = new ThrustSmoothing.Channels(ThrustSmoothing.PLUME_RISE, ThrustSmoothing.PLUME_FALL);
		double[] commands = {0.0, 1.0, 0.0, 0.5, 0.0, 0.0};
		double[] factors = {1.0, 0.3, 1.0};
		double[] targets = new double[ThrustSmoothing.CHANNELS];
		ThrustSmoothing.targets(commands, factors, targets);
		assertEquals(0.3, targets[ThrustSmoothing.channel(1, ThrusterType.ION)], 1.0e-12, "commande × facteur");
		assertEquals(0.5, targets[ThrustSmoothing.channel(3, ThrusterType.HYDROGEN)], 1.0e-12);
		assertEquals(0.0, targets[ThrustSmoothing.channel(0, ThrusterType.ATMOSPHERIC)], 0.0);
		channels.advance(targets, DT);
		int c = ThrustSmoothing.channel(3, ThrusterType.HYDROGEN);
		assertEquals(0.0, channels.at(c, 0.0F), 0.0, "début du tick : valeur précédente");
		assertEquals(channels.current(c), channels.at(c, 1.0F), 0.0, "fin du tick : valeur courante");
		assertEquals(channels.current(c) / 2.0, channels.at(c, 0.5F), 1.0e-12, "milieu");
		assertTrue(channels.max() > 0.0);
	}

	@Test
	void flickerStaysWithinTheStyleAmplitude() {
		double ion = 0.0;
		double hydrogen = 0.0;
		for (int i = 0; i < 20_000; i++) {
			double time = i * 0.0137;
			ion = Math.max(ion, Math.abs(ThrustSmoothing.flicker(PlumeStyle.ION, time, i % 64)));
			hydrogen = Math.max(hydrogen, Math.abs(ThrustSmoothing.flicker(PlumeStyle.HYDROGEN, time, i % 64)));
		}
		assertTrue(ion <= 0.06 + 1.0e-12 && ion > 0.04, "ionique : ±6 % (" + ion + ")");
		assertTrue(hydrogen <= 0.12 + 1.0e-12 && hydrogen > 0.08, "hydrogène : ±12 % (" + hydrogen + ")");
	}
}
