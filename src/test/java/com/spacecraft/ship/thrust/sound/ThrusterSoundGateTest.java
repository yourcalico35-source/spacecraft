package com.spacecraft.ship.thrust.sound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.thrust.ThrustSmoothing;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Porte de démarrage et d'arrêt (THRUSTER_SOUNDS_DESIGN §4.4, §7.1). S et le régime viennent de vraies commandes passées par
 * {@link ThrustSmoothing} (cibles, canaux lissés du panache ou de l'hélice), puis par {@link ThrusterAcoustics#evaluate}, comme dans le
 * moteur client : une poussée tenue s'allume et s'éteint une fois ; tapoter ou relâcher par à-coups ne fait pas de « mitraillette » ;
 * un clignotement ne s'éteint pas ; un faible régime sur un gros vaisseau passe ON sans s'allumer ; la première observation adopte
 * l'état sans événement.
 */
class ThrusterSoundGateTest {
	private static final int UP = 1;

	private record Fired(long tick, ThrusterSoundGate.Event event) {
	}

	/** Un vaisseau d'essai : {@code count} propulseurs d'une famille et d'une échelle, tous vers le haut. */
	private static final class Rig {
		final ThrusterAcoustics acoustics = new ThrusterAcoustics();
		final ThrustSmoothing.Channels channels;
		final ThrusterSoundGate gate;
		final int voice;
		final double[] commands = new double[ShipThrust.DIRECTIONS];
		final double[] factors = {1.0, 1.0, 1.0};
		final double[] targets = new double[ThrustSmoothing.CHANNELS];
		final double[] current = new double[ThrustSmoothing.CHANNELS];
		final ThrusterAcoustics.Evaluation evaluation = new ThrusterAcoustics.Evaluation();
		final List<Fired> fired = new ArrayList<>();
		long tick = 1000L;

		Rig(ThrusterType type, int count, double scale) {
			for (int i = 0; i < count; i++) {
				acoustics.add(UP, type, scale, i, 0.0, 0.0);
			}
			voice = ThrusterAcoustics.voice(type, ThrusterAcoustics.isLarge(scale));
			gate = new ThrusterSoundGate(type);
			channels = ThrusterAcoustics.usesRotor(type)
				? new ThrustSmoothing.Channels(ThrustSmoothing.ROTOR_RISE, ThrustSmoothing.ROTOR_FALL)
				: new ThrustSmoothing.Channels(ThrustSmoothing.PLUME_RISE, ThrustSmoothing.PLUME_FALL);
		}

		static Rig smallHydrogen() {
			return new Rig(ThrusterType.HYDROGEN, 1, 1.0);
		}

		/** Un tick de lissage à la commande {@code command}, sans passer par la porte. */
		void smooth(double command) {
			commands[UP] = command;
			ThrustSmoothing.targets(commands, factors, targets);
			channels.advance(targets, ShipPhysics.TICK_SECONDS);
			for (int c = 0; c < ThrustSmoothing.CHANNELS; c++) {
				current[c] = channels.current(c);
			}
			acoustics.evaluate(voice, current, evaluation);
		}

		/** Un tick complet : lissage, évaluation, porte. */
		ThrusterSoundGate.Event step(double command) {
			smooth(command);
			ThrusterSoundGate.Event event = gate.update(evaluation.sum(), evaluation.regime(), tick);
			if (event != ThrusterSoundGate.Event.NONE) {
				fired.add(new Fired(tick, event));
			}
			tick++;
			return event;
		}

		Rig hold(double command, int ticks) {
			for (int i = 0; i < ticks; i++) {
				step(command);
			}
			return this;
		}

		/** Alternance {@code on} ticks à pleine commande, {@code off} ticks à 0, pendant {@code ticks} ticks. */
		Rig pulse(int on, int off, int ticks) {
			for (int i = 0; i < ticks; i++) {
				step(i % (on + off) < on ? 1.0 : 0.0);
			}
			return this;
		}

		int count(ThrusterSoundGate.Event event) {
			int n = 0;
			for (Fired f : fired) {
				n += f.event() == event ? 1 : 0;
			}
			return n;
		}

		/** Plus petit écart (ticks) entre deux événements {@code event} ; {@code Long.MAX_VALUE} s'il y en a moins de deux. */
		long minGap(ThrusterSoundGate.Event event) {
			long gap = Long.MAX_VALUE;
			long previous = Long.MIN_VALUE;
			for (Fired f : fired) {
				if (f.event() != event) {
					continue;
				}
				if (previous != Long.MIN_VALUE) {
					gap = Math.min(gap, f.tick() - previous);
				}
				previous = f.tick();
			}
			return gap;
		}
	}

	@Test
	void heldThrustStartsOnceThenStopsOnce() {
		Rig rig = Rig.smallHydrogen().hold(0.0, 20);
		assertFalse(rig.gate.on(), "au repos");
		long pressed = rig.tick;
		rig.hold(1.0, 60);
		assertTrue(rig.gate.on());
		assertEquals(1.0, rig.gate.peakSum(), 1.0e-9, "pic : un petit à pleine poussée");
		rig.hold(0.0, 60);
		assertFalse(rig.gate.on(), "éteint après le relâchement");
		assertEquals(2, rig.fired.size(), "un seul START, puis un seul STOP : " + rig.fired);
		assertEquals(new Fired(pressed, ThrusterSoundGate.Event.START), rig.fired.get(0), "allumé dès le premier tick");
		assertEquals(ThrusterSoundGate.Event.STOP, rig.fired.get(1).event());
		long released = pressed + 60;
		long stop = rig.fired.get(1).tick();
		assertTrue(stop > released && stop - released <= 20, "coupure moins d'une seconde après le relâchement : " + (stop - released));
		assertEquals(1.0, rig.gate.peakSum(), 1.0e-9, "pic de la phase gardé après l'arrêt (volume du STOP)");
	}

	@Test
	void tappingTwoTicksOnTwoTicksOffStartsAtMostOnce() {
		for (Rig rig : new Rig[] {Rig.smallHydrogen(), new Rig(ThrusterType.HYDROGEN, 4, ThrusterSoundLawsTest.largeScale(ThrusterType.HYDROGEN))}) {
			rig.hold(0.0, 20).pulse(2, 2, 100);
			assertTrue(rig.count(ThrusterSoundGate.Event.START) <= 1, "au plus un START : " + rig.fired);
			assertEquals(0, rig.count(ThrusterSoundGate.Event.STOP), "la porte reste ouverte : " + rig.fired);
			assertTrue(rig.gate.on());
		}
	}

	@Test
	void releasingOnceASecondStartsAndStopsAtMostOncePerTwentyTicks() {
		int[][] patterns = {{10, 10}, {5, 15}, {15, 5}, {1, 19}, {7, 13}, {3, 3}, {12, 28}};
		for (int[] pattern : patterns) {
			for (ThrusterType type : new ThrusterType[] {ThrusterType.HYDROGEN, ThrusterType.ION}) {
				Rig rig = new Rig(type, 1, 1.0).hold(0.0, 20).pulse(pattern[0], pattern[1], 400).hold(0.0, 60);
				String label = type + " " + pattern[0] + "/" + pattern[1] + " : " + rig.fired;
				assertTrue(rig.minGap(ThrusterSoundGate.Event.START) >= 20, "au plus un START par tranche de 20 ticks, " + label);
				assertTrue(rig.minGap(ThrusterSoundGate.Event.STOP) >= 20, "au plus un STOP par tranche de 20 ticks, " + label);
				assertTrue(rig.count(ThrusterSoundGate.Event.START) <= 400 / 20, label);
			}
		}
		// Relâchement de 10 ticks par seconde : S ne descend pas assez longtemps sous 0,05, la porte reste ouverte.
		Rig held = Rig.smallHydrogen().hold(0.0, 20).pulse(10, 10, 200);
		assertEquals(1, held.count(ThrusterSoundGate.Event.START), held.fired.toString());
		assertEquals(0, held.count(ThrusterSoundGate.Event.STOP), held.fired.toString());
	}

	@Test
	void aThreeTickBlinkStartsAtMostOnceAndNeverStops() {
		for (ThrusterType type : new ThrusterType[] {ThrusterType.HYDROGEN, ThrusterType.ION}) {
			Rig rig = new Rig(type, 1, 1.0).hold(0.0, 20).hold(1.0, 3).hold(0.0, 80);
			assertTrue(rig.count(ThrusterSoundGate.Event.START) <= 1, type + " : " + rig.fired);
			assertEquals(0, rig.count(ThrusterSoundGate.Event.STOP), type + " : aucun STOP après un clignotement, " + rig.fired);
			assertFalse(rig.gate.on(), type + " : la porte s'est refermée");
		}
		// Une vraie poussée, un peu plus longue, s'éteint bien.
		Rig longer = Rig.smallHydrogen().hold(0.0, 20).hold(1.0, 10).hold(0.0, 80);
		assertEquals(1, longer.count(ThrusterSoundGate.Event.STOP), longer.fired.toString());
	}

	@Test
	void aLowRegimeOnALargeShipOpensWithoutStart() {
		Rig rig = new Rig(ThrusterType.HYDROGEN, 1, ThrusterSoundLawsTest.largeScale(ThrusterType.HYDROGEN)).hold(0.0, 20).hold(0.1, 40);
		assertTrue(rig.evaluation.sum() >= 0.15, "S au-dessus du seuil ON : " + rig.evaluation.sum());
		assertEquals(0.1, rig.evaluation.regime(), 1.0e-6);
		assertTrue(rig.gate.on(), "la porte est ouverte");
		assertEquals(0, rig.count(ThrusterSoundGate.Event.START), "une petite correction n'allume rien : " + rig.fired);
		rig.hold(0.0, 60);
		assertFalse(rig.gate.on());
		assertEquals(0, rig.count(ThrusterSoundGate.Event.STOP), "ni ne s'éteint : " + rig.fired);
	}

	@Test
	void theFirstObservationAtFullThrustOpensWithoutEvent() {
		Rig rig = Rig.smallHydrogen();
		for (int i = 0; i < 20; i++) {
			rig.smooth(1.0);
		}
		assertFalse(rig.gate.observed());
		assertEquals(ThrusterSoundGate.Event.NONE, rig.step(1.0), "première observation : pas de START");
		assertTrue(rig.gate.observed());
		assertTrue(rig.gate.on(), "ON adopté");
		rig.hold(1.0, 40);
		assertEquals(0, rig.count(ThrusterSoundGate.Event.START), rig.fired.toString());
		// Le vaisseau entré en pleine poussée s'éteint normalement.
		rig.hold(0.0, 40);
		assertEquals(1, rig.count(ThrusterSoundGate.Event.STOP), rig.fired.toString());
		// Après reset, la porte réobserve sans événement, même en pleine montée.
		rig.gate.reset();
		assertFalse(rig.gate.observed());
		assertEquals(ThrusterSoundGate.Event.NONE, rig.step(1.0));
		assertTrue(rig.gate.on(), "ON adopté sans START");
		assertEquals(0, rig.count(ThrusterSoundGate.Event.START), rig.fired.toString());
	}

	@Test
	void aHeldHalfCommandStillIgnitesWithinTheStartWindow() {
		// Au premier tick, le panache lissé n'est qu'à 0,28 pour une commande de 0,5 : le START vient au tick suivant.
		Rig half = Rig.smallHydrogen().hold(0.0, 20);
		long pressed = half.tick;
		half.hold(0.5, 30);
		assertEquals(1, half.count(ThrusterSoundGate.Event.START), half.fired.toString());
		long delay = half.fired.getFirst().tick() - pressed;
		assertTrue(delay >= 1 && delay <= ThrusterSoundTuning.START_WINDOW_TICKS, "dans la fenêtre d'allumage : " + delay);
		// Une commande de 0,25 reste sous le régime minimal : pas d'allumage.
		Rig low = Rig.smallHydrogen().hold(0.0, 20).hold(0.25, 30);
		assertTrue(low.gate.on());
		assertEquals(0, low.count(ThrusterSoundGate.Event.START), low.fired.toString());
	}

	@Test
	void restartRequiresTheRearmDelay() {
		Rig rig = Rig.smallHydrogen().hold(0.0, 20).hold(1.0, 30);
		while (rig.gate.on()) {
			rig.step(0.0);
		}
		assertEquals(1, rig.count(ThrusterSoundGate.Event.STOP));
		rig.hold(1.0, 30);
		assertEquals(1, rig.count(ThrusterSoundGate.Event.START), "rallumé aussitôt après l'arrêt : pas de START, " + rig.fired);
		while (rig.gate.on()) {
			rig.step(0.0);
		}
		rig.hold(0.0, ThrusterSoundTuning.REARM_TICKS).hold(1.0, 10);
		assertEquals(2, rig.count(ThrusterSoundGate.Event.START), "après le réarmement : START, " + rig.fired);
	}

	@Test
	void familiesHaveTheirOwnEvents() {
		Rig atmospheric = new Rig(ThrusterType.ATMOSPHERIC, 2, 1.0).hold(0.0, 20).hold(1.0, 80).hold(0.0, 200);
		assertTrue(atmospheric.fired.isEmpty(), "l'atmosphérique n'a que sa boucle : " + atmospheric.fired);
		assertFalse(atmospheric.gate.on(), "l'hélice a fini par ralentir");
		Rig ion = new Rig(ThrusterType.ION, 2, 1.0).hold(0.0, 20).hold(1.0, 40).hold(0.0, 40);
		assertEquals(0, ion.count(ThrusterSoundGate.Event.START), "l'ionique ne s'allume pas");
		assertEquals(1, ion.count(ThrusterSoundGate.Event.STOP), "mais s'éteint");
		assertTrue(ThrusterSoundGate.hasStart(ThrusterType.HYDROGEN) && !ThrusterSoundGate.hasStart(ThrusterType.ION)
			&& !ThrusterSoundGate.hasStart(ThrusterType.ATMOSPHERIC));
		assertTrue(ThrusterSoundGate.hasStop(ThrusterType.HYDROGEN) && ThrusterSoundGate.hasStop(ThrusterType.ION)
			&& !ThrusterSoundGate.hasStop(ThrusterType.ATMOSPHERIC));
	}
}
