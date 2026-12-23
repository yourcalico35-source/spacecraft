package com.spacecraft.ship.thrust.sound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.ship.ThrusterType;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Vaisseaux audibles et budget des boucles (THRUSTER_SOUNDS_DESIGN §4.6, §7.1) : le vaisseau d'appartenance passe d'abord, même au
 * plus loin ; les autres par distance, 4 au plus ; l'hystérésis évite l'oscillation de deux distances voisines ; une voix
 * d'appartenance compte 2 instances sur 16 ; un vaisseau étranger dans le vide n'est pas candidat.
 */
class AudibleSelectionTest {
	private static final int SMALL_HYDROGEN = ThrusterAcoustics.voice(ThrusterType.HYDROGEN, false);
	private static final IntSet NONE = new IntOpenHashSet();

	/** Étranger à une voix (petit hydrogène) audible. */
	private static AudibleSelection.Candidate foreign(int ship, double distance) {
		return new AudibleSelection.Candidate().reset(ship, false).voice(SMALL_HYDROGEN, 0.2, distance, false);
	}

	/** Vaisseau dont les {@code voices} premières voix sont audibles, de niveaux décroissants à partir de {@code level}. */
	private static AudibleSelection.Candidate ship(int id, boolean own, double distance, int voices, double level) {
		AudibleSelection.Candidate candidate = new AudibleSelection.Candidate().reset(id, own);
		for (int v = 0; v < voices; v++) {
			candidate.voice(v, level - 0.01 * v, distance, false);
		}
		return candidate;
	}

	private static AudibleSelection.Result select(List<AudibleSelection.Candidate> candidates, IntSet previous) {
		return AudibleSelection.select(candidates, previous, ThrusterSoundTuning.MAX_SHIPS, ThrusterSoundTuning.MAX_LOOPS,
			new AudibleSelection.Result());
	}

	@Test
	void theOwnShipIsKeptEvenWhenItIsTheFarthest() {
		List<AudibleSelection.Candidate> candidates = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			candidates.add(foreign(10 + i, 10.0 + 10.0 * i));
		}
		AudibleSelection.Candidate own = ship(99, true, 300.0, 1, 0.1);
		candidates.add(own);
		AudibleSelection.Result result = select(candidates, NONE);
		assertEquals(4, result.size());
		assertEquals(99, result.ship(0), "le vaisseau d'appartenance d'abord");
		assertEquals(10, result.ship(1));
		assertEquals(11, result.ship(2));
		assertEquals(12, result.ship(3), "puis les trois étrangers les plus proches");
		assertTrue(own.selected() && own.allocated(0));
		assertFalse(candidates.get(3).selected(), "le quatrième étranger n'a plus de place");
	}

	@Test
	void foreignShipsComeByDistanceFourAtMost() {
		double[] distances = {70.0, 12.0, 45.0, 5.0, 90.0, 33.0, 60.0};
		List<AudibleSelection.Candidate> candidates = new ArrayList<>();
		for (int i = 0; i < distances.length; i++) {
			candidates.add(foreign(i, distances[i]));
		}
		AudibleSelection.Result result = select(candidates, NONE);
		assertEquals(4, result.size());
		int[] expected = {3, 1, 5, 2};
		for (int i = 0; i < expected.length; i++) {
			assertEquals(expected[i], result.ship(i), "rang " + i);
		}
		assertEquals(4, result.loops(), "une instance par voix étrangère");
		assertThrows(IndexOutOfBoundsException.class, () -> result.ship(4));
		// La distance d'un vaisseau est la plus petite sur ses voix audibles ou vivantes.
		AudibleSelection.Candidate several = new AudibleSelection.Candidate().reset(7, false)
			.voice(0, 0.0, 1.0, false)
			.voice(1, 0.3, 40.0, false)
			.voice(2, 0.0, 25.0, true);
		assertEquals(25.0, several.minDistance(), 0.0, "voix muette et sans instance ignorée");
	}

	@Test
	void twoNeighbouringDistancesThatSwapEveryTickDoNotFlipFlop() {
		List<AudibleSelection.Candidate> candidates = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			candidates.add(new AudibleSelection.Candidate());
		}
		IntSet previous = new IntOpenHashSet();
		AudibleSelection.Result result = new AudibleSelection.Result();
		IntSet first = null;
		for (int tick = 0; tick < 40; tick++) {
			boolean even = tick % 2 == 0;
			candidates.get(0).reset(1, false).voice(SMALL_HYDROGEN, 0.2, 10.0, false);
			candidates.get(1).reset(2, false).voice(SMALL_HYDROGEN, 0.2, 20.0, false);
			candidates.get(2).reset(3, false).voice(SMALL_HYDROGEN, 0.2, 30.0, false);
			candidates.get(3).reset(4, false).voice(SMALL_HYDROGEN, 0.2, even ? 50.0 : 51.0, false);
			candidates.get(4).reset(5, false).voice(SMALL_HYDROGEN, 0.2, even ? 51.0 : 50.0, false);
			AudibleSelection.select(candidates, previous, 4, 16, result);
			IntSet now = new IntOpenHashSet();
			result.copyTo(now);
			if (first == null) {
				first = now;
			}
			assertEquals(first, now, "tick " + tick + " : même sélection");
			result.copyTo(previous);
		}
		assertTrue(first.contains(4) && !first.contains(5), "le premier venu garde sa place");
		// Un vaisseau nettement plus proche (moins de 80 % de la distance du retenu) prend la place.
		candidates.get(4).reset(5, false).voice(SMALL_HYDROGEN, 0.2, 35.0, false);
		AudibleSelection.select(candidates, previous, 4, 16, result);
		assertTrue(result.contains(5) && !result.contains(4), "le plus proche l'emporte au-delà de l'hystérésis");
	}

	@Test
	void anOwnVoiceCostsTwoLoopsOfTheBudget() {
		// Appartenance : 6 voix audibles, soit 12 instances ; il en reste 4 pour l'étranger, ses voix les plus fortes.
		AudibleSelection.Candidate own = ship(1, true, 50.0, 6, 0.1);
		AudibleSelection.Candidate stranger = ship(2, false, 5.0, 6, 0.9);
		AudibleSelection.Result result = select(new ArrayList<>(List.of(stranger, own)), NONE);
		assertEquals(16, result.loops());
		for (int v = 0; v < 6; v++) {
			assertTrue(own.allocated(v), "voix d'appartenance " + v);
			assertEquals(v < 4, stranger.allocated(v), "voix étrangère " + v + " (niveaux décroissants)");
		}
		// Deux vaisseaux d'appartenance (groupe amarré) : 8 voix tiennent dans 16, l'étranger n'a rien.
		AudibleSelection.Candidate a = ship(3, true, 10.0, 6, 0.5);
		AudibleSelection.Candidate b = ship(4, true, 20.0, 6, 0.45);
		AudibleSelection.Candidate c = ship(5, false, 1.0, 1, 0.99);
		result = select(new ArrayList<>(List.of(a, b, c)), NONE);
		assertEquals(16, result.loops());
		int allocated = 0;
		for (int v = 0; v < 6; v++) {
			allocated += (a.allocated(v) ? 1 : 0) + (b.allocated(v) ? 1 : 0);
		}
		assertEquals(8, allocated);
		assertTrue(a.allocated(0) && a.allocated(5) && b.allocated(0) && b.allocated(1) && !b.allocated(2), "par niveau décroissant");
		assertTrue(c.selected() && !c.allocated(0), "étranger retenu, mais sans instance");
		// Une voix qui ne tient pas est sautée, la suivante plus petite passe : 3 instances, 2 + 1.
		AudibleSelection.Candidate owner = ship(6, true, 10.0, 2, 0.5);
		AudibleSelection.Candidate other = ship(7, false, 10.0, 1, 0.1);
		result = AudibleSelection.select(new ArrayList<>(List.of(owner, other)), NONE, 4, 3, new AudibleSelection.Result());
		assertEquals(3, result.loops());
		assertTrue(owner.allocated(0) && !owner.allocated(1) && other.allocated(0));
	}

	@Test
	void aForeignShipInVacuumIsExcluded() {
		double volume = ThrusterSoundLaws.volume(ThrusterType.HYDROGEN, 1.0);
		double gain = ThrusterSoundLaws.distanceGain(5.0, ThrusterSoundLaws.range(ThrusterType.HYDROGEN, 1.0));
		double[] weights = new double[2];
		// Vide à l'auditeur et à la source.
		double air = ThrusterSoundLaws.airBlend(0.0);
		ThrusterSoundLaws.weights(false, air, air, weights);
		double stranger = ThrusterSoundLaws.level(ThrusterSoundLaws.normalVolume(volume, gain, weights[ThrusterSoundLaws.NORMAL]),
			ThrusterSoundLaws.hullVolume(volume, weights[ThrusterSoundLaws.HULL]));
		ThrusterSoundLaws.weights(true, air, air, weights);
		double owned = ThrusterSoundLaws.level(ThrusterSoundLaws.normalVolume(volume, gain, weights[ThrusterSoundLaws.NORMAL]),
			ThrusterSoundLaws.hullVolume(volume, weights[ThrusterSoundLaws.HULL]));
		assertEquals(0.0, stranger, 0.0, "étranger muet dans le vide");
		assertEquals(volume * 0.6, owned, 1.0e-12, "vaisseau d'appartenance : la coque");
		AudibleSelection.Candidate far = new AudibleSelection.Candidate().reset(1, false).voice(SMALL_HYDROGEN, stranger, 5.0, false);
		AudibleSelection.Candidate home = new AudibleSelection.Candidate().reset(2, true).voice(SMALL_HYDROGEN, owned, 30.0, false);
		AudibleSelection.Result result = select(new ArrayList<>(List.of(far, home)), NONE);
		assertFalse(far.eligible());
		assertFalse(far.selected() || far.allocated(SMALL_HYDROGEN), "pas candidat, pas d'instance");
		assertTrue(home.selected() && home.allocated(SMALL_HYDROGEN));
		assertEquals(1, result.size());
		assertEquals(2, result.loops(), "la paire du vaisseau d'appartenance");
		// Un étranger dont l'instance s'éteint encore reste candidat, mais rien ne lui est alloué : il vise 0.
		far.reset(1, false).voice(SMALL_HYDROGEN, stranger, 5.0, true);
		AudibleSelection.select(new ArrayList<>(List.of(far, home)), NONE, 4, 16, result);
		assertTrue(far.selected() && !far.allocated(SMALL_HYDROGEN));
	}

	@Test
	void outputsAreRewrittenAtEachSelection() {
		AudibleSelection.Candidate a = foreign(1, 10.0);
		List<AudibleSelection.Candidate> candidates = new ArrayList<>(List.of(a));
		AudibleSelection.Result result = new AudibleSelection.Result();
		assertSame(result, AudibleSelection.select(candidates, NONE, 4, 16, result));
		assertTrue(a.selected() && a.allocated(SMALL_HYDROGEN));
		a.voice(SMALL_HYDROGEN, 0.0, 10.0, false);
		AudibleSelection.select(candidates, NONE, 4, 16, result);
		assertFalse(a.selected() || a.allocated(SMALL_HYDROGEN), "plus audible : plus retenu");
		assertEquals(0, result.size());
		assertEquals(0, result.loops());
		IntSet previous = new IntOpenHashSet(new int[] {42});
		result.copyTo(previous);
		assertTrue(previous.isEmpty(), "copyTo vide l'ensemble d'abord");
		// Des plafonds plus grands que ceux du réglage agrandissent les tampons.
		List<AudibleSelection.Candidate> many = new ArrayList<>();
		for (int i = 0; i < 9; i++) {
			many.add(ship(i, false, i, 6, 0.5));
		}
		AudibleSelection.select(many, NONE, 8, 100, result);
		assertEquals(8, result.size());
		assertEquals(48, result.loops());
	}
}
