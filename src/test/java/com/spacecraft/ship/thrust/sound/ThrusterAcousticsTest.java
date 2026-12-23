package com.spacecraft.ship.thrust.sound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.ship.thrust.ThrustSmoothing;
import org.junit.jupiter.api.Test;

/**
 * Acoustique précalculée d'un vaisseau (THRUSTER_SOUNDS_DESIGN §4.2, §7.1) : barycentre pondéré par l'échelle et par le canal, seule
 * la direction qui pousse contribue, muets et non opérationnels exclus, gros et petits dans des voix séparées, régime d'une direction
 * seule égal à son canal, dernier barycentre gardé quand S tombe à 0, chaque famille lue sur ses propres canaux.
 */
class ThrusterAcousticsTest {
	/** Directions de poussée ({@code Direction#ordinal}). */
	private static final int DOWN = 0;
	private static final int UP = 1;
	private static final int NORTH = 2;

	private static double[] channels() {
		return new double[ThrustSmoothing.CHANNELS];
	}

	private static void set(double[] channels, int direction, ThrusterType type, double value) {
		channels[ThrustSmoothing.channel(direction, type)] = value;
	}

	@Test
	void barycenterIsWeightedByScaleAndByChannel() {
		// Même voix (gros hydrogène), échelles dans le rapport 1 à 10 : le barycentre est aux 10/11 du chemin.
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		acoustics.add(UP, ThrusterType.HYDROGEN, 2.0, 0.0, 0.0, 0.0);
		acoustics.add(UP, ThrusterType.HYDROGEN, 20.0, 11.0, 3.0, -22.0);
		double[] channels = channels();
		set(channels, UP, ThrusterType.HYDROGEN, 1.0);
		ThrusterAcoustics.Evaluation out = new ThrusterAcoustics.Evaluation();
		assertSame(out, acoustics.evaluate(ThrusterAcoustics.voice(ThrusterType.HYDROGEN, true), channels, out));
		assertEquals(22.0, out.sum(), 1.0e-12, "S en petits propulseurs");
		assertEquals(10.0, out.x(), 1.0e-12);
		assertEquals(30.0 / 11.0, out.y(), 1.0e-12);
		assertEquals(-20.0, out.z(), 1.0e-12);

		// Deux directions de poids égal : chaque direction pèse son canal.
		ThrusterAcoustics two = new ThrusterAcoustics();
		two.add(UP, ThrusterType.ION, 1.0, 0.0, 0.0, 0.0);
		two.add(NORTH, ThrusterType.ION, 1.0, 0.0, 10.0, 0.0);
		double[] mixed = channels();
		set(mixed, UP, ThrusterType.ION, 1.0);
		set(mixed, NORTH, ThrusterType.ION, 0.25);
		two.evaluate(ThrusterAcoustics.voice(ThrusterType.ION, false), mixed, out);
		assertEquals(1.25, out.sum(), 1.0e-12);
		assertEquals(10.0 * 0.25 / 1.25, out.y(), 1.0e-12, "barycentre tiré vers la direction la plus poussée");
		assertEquals((1.0 + 0.25 * 0.25) / 1.25, out.regime(), 1.0e-12, "régime : Σc²W / ΣcW");
	}

	@Test
	void onlyThePushingDirectionContributes() {
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, 1.0, 5.0, 0.0);
		acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, -1.0, 5.0, 0.0);
		acoustics.add(DOWN, ThrusterType.HYDROGEN, 1.0, 0.0, -5.0, 0.0);
		double[] channels = channels();
		set(channels, UP, ThrusterType.HYDROGEN, 0.6);
		ThrusterAcoustics.Evaluation out = acoustics.evaluate(ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false), channels,
			new ThrusterAcoustics.Evaluation());
		assertEquals(1.2, out.sum(), 1.0e-12, "deux propulseurs vers le haut à 0,6");
		assertEquals(0.6, out.regime(), 1.0e-12);
		assertEquals(0.0, out.x(), 1.0e-12);
		assertEquals(5.0, out.y(), 1.0e-12, "le propulseur du bas ne tire pas le barycentre");
		assertEquals(2.0, acoustics.weight(UP, ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false)), 0.0);
		assertEquals(1.0, acoustics.weight(DOWN, ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false)), 0.0);
	}

	/** Propulseur bridé : son poids est la part de sa poussée, sa voix reste celle de sa taille ; le barycentre penche vers l'autre. */
	@Test
	void limitedThrusterWeighsItsShareInTheSameVoice() {
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		assertTrue(acoustics.add(UP, ThrusterType.HYDROGEN, 6.0, true, 0.3, 0.0, 0.0, 0.0));
		assertTrue(acoustics.add(UP, ThrusterType.HYDROGEN, 6.0, true, 1.0, 13.0, 0.0, 0.0));
		int large = ThrusterAcoustics.voice(ThrusterType.HYDROGEN, true);
		assertEquals(7.8, acoustics.weight(UP, large), 1.0e-12, "0,3 × 6 + 6");
		assertFalse(acoustics.has(ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false)), "un gros propulseur bridé garde sa voix");
		double[] channels = channels();
		set(channels, UP, ThrusterType.HYDROGEN, 1.0);
		assertEquals(10.0, acoustics.evaluate(large, channels, new ThrusterAcoustics.Evaluation()).x(), 1.0e-12, "13 × 6 / 7,8");
		assertFalse(acoustics.add(UP, ThrusterType.HYDROGEN, 6.0, true, Double.NaN, 0.0, 0.0, 0.0), "part non finie");
	}

	@Test
	void mutedAndNonOperationalThrustersAreExcluded() {
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		assertTrue(acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, true, 1.0, 0.0, 0.0, 0.0), "en service");
		assertFalse(acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, true, 0.0, 50.0, 0.0, 0.0), "muet");
		assertFalse(acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, false, 1.0, 0.0, 50.0, 0.0), "squelette ou partiel");
		assertFalse(acoustics.add(UP, ThrusterType.ION, 1.0, false, 0.0, 0.0, 0.0, 50.0), "les deux");
		assertFalse(acoustics.has(ThrusterAcoustics.voice(ThrusterType.ION, false)), "aucun ionique ne compte");
		double[] channels = channels();
		set(channels, UP, ThrusterType.HYDROGEN, 1.0);
		ThrusterAcoustics.Evaluation out = acoustics.evaluate(ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false), channels,
			new ThrusterAcoustics.Evaluation());
		assertEquals(1.0, out.sum(), 1.0e-12, "un seul propulseur compte");
		assertEquals(0.0, out.x(), 0.0);
		assertEquals(0.0, out.y(), 0.0);
		// Échelle invalide : rien n'est ajouté ; direction invalide : erreur de programmation.
		assertFalse(acoustics.add(UP, ThrusterType.HYDROGEN, 0.0, 0.0, 0.0, 0.0));
		assertFalse(acoustics.add(UP, ThrusterType.HYDROGEN, Double.NaN, 0.0, 0.0, 0.0));
		assertThrows(IllegalArgumentException.class, () -> acoustics.add(6, ThrusterType.HYDROGEN, 1.0, 0.0, 0.0, 0.0));
		assertThrows(IllegalArgumentException.class, () -> acoustics.add(-1, ThrusterType.HYDROGEN, 1.0, 0.0, 0.0, 0.0));
	}

	@Test
	void largeAndSmallThrustersFallInSeparateVoices() {
		for (ThrusterType type : ThrusterType.values()) {
			for (boolean large : new boolean[] {false, true}) {
				int v = ThrusterAcoustics.voice(type, large);
				assertTrue(v >= 0 && v < ThrusterAcoustics.VOICES);
				assertSame(type, ThrusterAcoustics.type(v), "famille de la voix");
				assertEquals(large, ThrusterAcoustics.large(v), "taille de la voix");
			}
		}
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		double largeScale = ThrusterSoundLawsTest.largeScale(ThrusterType.HYDROGEN);
		acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, 0.0, 0.0, 0.0);
		acoustics.add(UP, ThrusterType.HYDROGEN, largeScale, 10.0, 0.0, 0.0);
		int small = ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false);
		int large = ThrusterAcoustics.voice(ThrusterType.HYDROGEN, true);
		for (int v = 0; v < ThrusterAcoustics.VOICES; v++) {
			assertEquals(v == small || v == large, acoustics.has(v), "voix " + v);
		}
		double[] channels = channels();
		set(channels, UP, ThrusterType.HYDROGEN, 1.0);
		ThrusterAcoustics.Evaluation out = new ThrusterAcoustics.Evaluation();
		acoustics.evaluate(small, channels, out);
		assertEquals(1.0, out.sum(), 1.0e-12);
		assertEquals(0.0, out.x(), 1.0e-12, "le petit seul");
		acoustics.evaluate(large, channels, out);
		assertEquals(largeScale, out.sum(), 1.0e-12, "un gros vaut 6,67 petits");
		assertEquals(10.0, out.x(), 1.0e-12, "le gros seul");
		assertFalse(acoustics.isEmpty());
		acoustics.clear();
		assertTrue(acoustics.isEmpty());
	}

	@Test
	void withASingleActiveDirectionTheRegimeIsTheChannel() {
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		for (int i = 0; i < 5; i++) {
			acoustics.add(NORTH, ThrusterType.ION, 1.0, i, 0.0, 0.0);
		}
		acoustics.add(DOWN, ThrusterType.ION, 1.0, 0.0, -3.0, 0.0);
		double[] channels = channels();
		ThrusterAcoustics.Evaluation out = new ThrusterAcoustics.Evaluation();
		for (double c : new double[] {0.01, 0.37, 0.8, 1.0}) {
			set(channels, NORTH, ThrusterType.ION, c);
			acoustics.evaluate(ThrusterAcoustics.voice(ThrusterType.ION, false), channels, out);
			assertEquals(c, out.regime(), 1.0e-12, "régime = canal");
			assertEquals(5.0 * c, out.sum(), 1.0e-12, "S = canal × W");
		}
		set(channels, NORTH, ThrusterType.ION, 1.7);
		acoustics.evaluate(ThrusterAcoustics.voice(ThrusterType.ION, false), channels, out);
		assertEquals(1.0, out.regime(), 0.0, "canal ramené à 1");
	}

	@Test
	void theLastBarycenterIsKeptWhenTheSumFallsToZero() {
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, 0.0, 0.0, 0.0);
		acoustics.add(NORTH, ThrusterType.HYDROGEN, 1.0, 8.0, 0.0, 4.0);
		int v = ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false);
		double[] channels = channels();
		ThrusterAcoustics.Evaluation out = new ThrusterAcoustics.Evaluation();
		// Jamais poussé : le centre des propulseurs de la voix.
		acoustics.evaluate(v, channels, out);
		assertEquals(0.0, out.sum(), 0.0);
		assertEquals(0.0, out.regime(), 0.0);
		assertEquals(4.0, out.x(), 1.0e-12, "centre des propulseurs");
		assertEquals(2.0, out.z(), 1.0e-12);
		// La direction nord pousse, puis s'éteint : le barycentre reste sur elle.
		set(channels, NORTH, ThrusterType.HYDROGEN, 0.5);
		acoustics.evaluate(v, channels, out);
		assertEquals(8.0, out.x(), 1.0e-12);
		set(channels, NORTH, ThrusterType.HYDROGEN, 0.0);
		ThrusterAcoustics.Evaluation fresh = acoustics.evaluate(v, channels, new ThrusterAcoustics.Evaluation());
		assertEquals(0.0, fresh.sum(), 0.0);
		assertEquals(8.0, fresh.x(), 1.0e-12, "dernier barycentre, retenu par l'acoustique et non par la sortie");
		assertEquals(4.0, fresh.z(), 1.0e-12);
		// Une reconstruction (muets changés) ne l'oublie pas.
		acoustics.clear();
		acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, 0.0, 0.0, 0.0);
		acoustics.evaluate(v, channels, out);
		assertEquals(8.0, out.x(), 1.0e-12);
	}

	@Test
	void eachFamilyReadsItsOwnChannels() {
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		acoustics.add(UP, ThrusterType.ION, 1.0, 0.0, 0.0, 0.0);
		acoustics.add(UP, ThrusterType.ATMOSPHERIC, 1.0, 0.0, 0.0, 0.0);
		double[] channels = channels();
		set(channels, UP, ThrusterType.HYDROGEN, 1.0);
		ThrusterAcoustics.Evaluation out = new ThrusterAcoustics.Evaluation();
		acoustics.evaluate(ThrusterAcoustics.voice(ThrusterType.ION, false), channels, out);
		assertEquals(0.0, out.sum(), 0.0, "le canal hydrogène ne fait pas sonner l'ionique");
		set(channels, UP, ThrusterType.ATMOSPHERIC, 0.4);
		acoustics.evaluate(ThrusterAcoustics.voice(ThrusterType.ATMOSPHERIC, false), channels, out);
		assertEquals(0.4, out.sum(), 1.0e-12);
		assertTrue(ThrusterAcoustics.usesRotor(ThrusterType.ATMOSPHERIC), "l'atmosphérique suit l'hélice");
		assertFalse(ThrusterAcoustics.usesRotor(ThrusterType.ION));
		assertFalse(ThrusterAcoustics.usesRotor(ThrusterType.HYDROGEN));
	}

	@Test
	void sumOfTargetsLeavesTheBarycenterAlone() {
		ThrusterAcoustics acoustics = new ThrusterAcoustics();
		acoustics.add(UP, ThrusterType.HYDROGEN, 1.0, 0.0, 0.0, 0.0);
		acoustics.add(NORTH, ThrusterType.HYDROGEN, 1.0, 6.0, 0.0, 0.0);
		int v = ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false);
		double[] channels = channels();
		set(channels, UP, ThrusterType.HYDROGEN, 1.0);
		ThrusterAcoustics.Evaluation out = new ThrusterAcoustics.Evaluation();
		acoustics.evaluate(v, channels, out);
		double[] targets = channels();
		set(targets, NORTH, ThrusterType.HYDROGEN, 1.0);
		set(targets, UP, ThrusterType.HYDROGEN, 0.5);
		assertEquals(1.5, acoustics.sum(v, targets), 1.0e-12, "S des cibles");
		set(channels, UP, ThrusterType.HYDROGEN, 0.0);
		acoustics.evaluate(v, channels, out);
		assertEquals(0.0, out.x(), 1.0e-12, "sum() n'a pas déplacé le dernier barycentre");
	}
}
