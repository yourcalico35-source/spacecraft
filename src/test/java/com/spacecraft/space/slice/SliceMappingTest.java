package com.spacecraft.space.slice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.ClassReferences;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SliceMapping.Crossing;
import com.spacecraft.space.slice.SliceMapping.Direction;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SplittableRandom;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Tranches de l'espace (P6C_DESIGN §A, étape 1, et « Boucle verticale ») : noms de clés, repères local ↔ global, propriété
 * des Y globaux, seuils de passage stricts à ±2048, arrivée à ∓2016, Y global conservé (sauf à travers la boucle, où il
 * saute de toute la hauteur de la pile), bande morte, voisinage bouclé (plages réduites et correspondance de test à deux
 * tranches comprises), conversion vers la voisine, écart vertical le plus court, et Terre inaccessible depuis les tranches
 * ±1. Sans amorçage de Minecraft : ces noyaux sont purs.
 */
class SliceMappingTest {
	private static final SpaceSlices.Range RANGE = SpaceSlices.DEFAULT_RANGE;
	/** Extension maximale d'un vaisseau depuis son centre de masse, dans toutes les directions (§A). */
	private static final double MAX_EXTENSION = 240.0;

	// --- Constantes et noms -----------------------------------------------------------------------------------------

	@Test
	void constantsAreThoseOfTheDecisions() {
		assertEquals(4064, SpaceSlices.PITCH, "D1 : pas");
		assertEquals(2032, SpaceSlices.HALF_PITCH);
		assertEquals(-1984, SpaceSlices.BLOCK_MIN_Y, "D1b");
		assertEquals(3968, SpaceSlices.BLOCK_HEIGHT, "D1b");
		assertEquals(1983, SpaceSlices.BLOCK_MAX_Y, "D1b");
		assertEquals(0, SpaceSlices.BLOCK_MIN_Y % 16, "min_y multiple de 16");
		assertEquals(0, SpaceSlices.BLOCK_HEIGHT % 16, "height multiple de 16");
		// Haut de la tranche n (au-dessus de son dernier bloc) plus bas de la tranche n+1 (sous son premier bloc).
		assertEquals(96, (SpaceSlices.HALF_PITCH - (SpaceSlices.BLOCK_MAX_Y + 1)) + (SpaceSlices.BLOCK_MIN_Y + SpaceSlices.HALF_PITCH),
			"96 blocs sans bloc autour de chaque frontière");
		assertEquals(2048, SpaceSlices.THRESHOLD);
		assertEquals(2016, SpaceSlices.ARRIVAL_Y);
		assertEquals(32, SpaceSlices.DEAD_BAND);
		assertEquals(15, RANGE.count(), "D1 : 15 tranches");
		assertEquals(-7, RANGE.lowest());
		assertEquals(7, RANGE.highest());
		assertFalse(SpaceSlices.isInBlockRange(SpaceSlices.ARRIVAL_Y), "arrivée hors de la hauteur de construction (D1b)");
		assertFalse(SpaceSlices.isInBlockRange(-SpaceSlices.ARRIVAL_Y));
		assertTrue(SpaceSlices.isInBlockRange(SpaceSlices.BLOCK_MAX_Y + 0.999));
		assertFalse(SpaceSlices.isInBlockRange(SpaceSlices.BLOCK_MAX_Y + 1));
		assertTrue(SpaceSlices.isInBlockRange(SpaceSlices.BLOCK_MIN_Y));
		assertFalse(SpaceSlices.isInBlockRange(Math.nextDown((double) SpaceSlices.BLOCK_MIN_Y)));
	}

	@Test
	void keyNamesRoundTrip() {
		assertEquals("space", SpaceSlices.path(0));
		assertEquals("space_up3", SpaceSlices.path(3));
		assertEquals("space_down7", SpaceSlices.path(-7));
		assertEquals("spacecraft:space", SpaceSlices.keyName(0));
		assertEquals("spacecraft:space_up1", SpaceSlices.keyName(1));
		assertEquals("spacecraft:space_down1", SpaceSlices.keyName(-1));
		for (int slice = -1000; slice <= 1000; slice++) {
			assertEquals(OptionalInt.of(slice), SpaceSlices.indexOfPath(SpaceSlices.path(slice)), "aller-retour " + slice);
			assertEquals(OptionalInt.of(slice), SpaceSlices.indexOf("spacecraft", SpaceSlices.path(slice)));
		}
		for (int slice : new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE + 1}) {
			assertEquals(OptionalInt.of(slice), SpaceSlices.indexOfPath(SpaceSlices.path(slice)), "aller-retour " + slice);
		}
		for (String invalid : List.of("space_up0", "space_down0", "space_up03", "space_up+1", "space_up-1", "space_up", "space_down",
			"space_upx", "space_up1x", "space_up 1", "Space", "space_", "overworld", "space_up2147483648", "space_down2147483649",
			"space_up99999999999", "space_side1", "")) {
			assertEquals(OptionalInt.empty(), SpaceSlices.indexOfPath(invalid), "nom refusé : « " + invalid + " »");
		}
		assertEquals(OptionalInt.empty(), SpaceSlices.indexOf("minecraft", "space"), "autre espace de noms");
	}

	// --- Repères ------------------------------------------------------------------------------------------------------

	@Test
	void localAndGlobalYConversions() {
		SplittableRandom random = new SplittableRandom(11);
		for (int i = 0; i < 10_000; i++) {
			int slice = random.nextInt(-7, 8);
			int other = random.nextInt(-7, 8);
			double local = random.nextDouble(-3000, 3000);
			double global = SpaceSlices.toGlobalY(slice, local);
			assertEquals(local + 4064.0 * slice, global, 1.0e-9);
			assertEquals(local, SpaceSlices.toLocalY(slice, global), 1.0e-9, "inverse");
			assertEquals(SpaceSlices.toLocalY(other, global), SpaceSlices.convertY(slice, other, local), 1.0e-9, "changement de repère");
		}
		assertEquals(-1950.0 + 4064.0, SpaceSlices.convertY(1, 0, -1950.0), 0.0, "fantôme de +1 vu depuis 0 : +4064");
	}

	@Test
	void eachSliceOwnsItsGlobalYInterval() {
		assertEquals(0, SpaceSlices.ownerOf(0.0));
		assertEquals(0, SpaceSlices.ownerOf(-2032.0), "borne basse incluse");
		assertEquals(0, SpaceSlices.ownerOf(Math.nextDown(2032.0)));
		assertEquals(1, SpaceSlices.ownerOf(2032.0), "borne haute exclue");
		assertEquals(-1, SpaceSlices.ownerOf(Math.nextDown(-2032.0)));
		for (int slice = -7; slice <= 7; slice++) {
			assertEquals(slice, SpaceSlices.ownerOf(4064.0 * slice), "origine de la tranche " + slice);
			assertEquals(slice, SpaceSlices.ownerOf(SpaceSlices.toGlobalY(slice, -SpaceSlices.HALF_PITCH)));
			assertEquals(slice, SpaceSlices.ownerOf(SpaceSlices.toGlobalY(slice, SpaceSlices.HALF_PITCH - 1.0e-6)));
		}
		assertEquals(40, SpaceSlices.ownerOf(4064.0 * 40), "au-delà de la plage : indice brut");
		assertEquals(-5, RANGE.wrap(SpaceSlices.ownerOf(4064.0 * 40)), "ramené dans la plage par la boucle (40 ≡ −5 modulo 15)");
		assertEquals(-7, RANGE.wrap(8), "au-dessus de +7 : −7");
		assertEquals(7, RANGE.wrap(-8), "au-dessous de −7 : +7");
		assertEquals(3, RANGE.wrap(3));
		assertEquals(-6, RANGE.wrap(Integer.MIN_VALUE + 2), "sans débordement");
		assertEquals(1, new SpaceSlices.Range(0, 1).wrap(-1), "deux tranches");
		assertEquals(0, new SpaceSlices.Range(0, 0).wrap(12), "une seule tranche");
	}

	// --- Passages -----------------------------------------------------------------------------------------------------

	@Test
	void thresholdsAreStrictAt2048() {
		for (int slice = -6; slice <= 6; slice++) {
			assertNull(SliceMapping.route(slice, 2048.0, RANGE), "seuil exact : pas encore");
			assertEquals(Direction.UP, SliceMapping.route(slice, Math.nextUp(2048.0), RANGE));
			assertNull(SliceMapping.route(slice, -2048.0, RANGE));
			assertEquals(Direction.DOWN, SliceMapping.route(slice, Math.nextDown(-2048.0), RANGE));
			for (double y = -2048.0; y <= 2048.0; y += 0.5) {
				assertNull(SliceMapping.route(slice, y, RANGE), "dans la tranche, y = " + y);
			}
		}
		assertEquals(2048.0, SliceMapping.threshold(Direction.UP), 0.0);
		assertEquals(-2048.0, SliceMapping.threshold(Direction.DOWN), 0.0);
	}

	@Test
	void arrivalIsAtMinus2016AndGlobalYIsKept() {
		assertEquals(-2016.0, SliceMapping.mapY(Direction.UP, 2048.0), 0.0, "arrivée en montant");
		assertEquals(2016.0, SliceMapping.mapY(Direction.DOWN, -2048.0), 0.0, "arrivée en descendant");
		SplittableRandom random = new SplittableRandom(12);
		int loops = 0;
		for (int i = 0; i < 10_000; i++) {
			int slice = random.nextInt(-7, 8);
			boolean up = random.nextBoolean();
			double y = up ? random.nextDouble(2048.0001, 2600) : random.nextDouble(-2600, -2048.0001);
			Vec3 point = new Vec3(random.nextDouble(-3.0e7, 3.0e7), y, random.nextDouble(-3.0e7, 3.0e7));
			Crossing crossing = SliceMapping.crossing(slice, point, RANGE);
			assertNotNull(crossing, "toute tranche a un passage à ses deux seuils (boucle)");
			boolean loop = up ? slice == 7 : slice == -7;
			loops += loop ? 1 : 0;
			assertEquals(up ? Direction.UP : Direction.DOWN, crossing.direction());
			assertEquals(loop ? (up ? -7 : 7) : slice + (up ? 1 : -1), crossing.destination());
			assertEquals(SliceMapping.destination(slice, crossing.direction(), y, RANGE), crossing.destination());
			assertEquals(loop, SliceMapping.throughLoop(slice, crossing.direction(), RANGE), "passage par la boucle");
			assertEquals(point.x, crossing.arrival().x, 0.0, "même x");
			assertEquals(point.z, crossing.arrival().z, 0.0, "même z");
			// Y global conservé, sauf à travers la boucle : il saute alors de toute la hauteur de la pile (15 × 4 064).
			double jump = loop ? -crossing.direction().step() * RANGE.loopHeight() : 0.0;
			assertEquals(SpaceSlices.toGlobalY(slice, y) + jump, SpaceSlices.toGlobalY(crossing.destination(), crossing.arrival().y), 1.0e-9,
				"Y global conservé (ou sauté de la hauteur de la boucle)");
			assertEquals(up ? -2016.0 + (y - 2048.0) : 2016.0 + (y + 2048.0), crossing.arrival().y, 1.0e-9,
				"dépassement conservé, mêmes coordonnées locales qu'un passage ordinaire");
			assertEquals(crossing.direction().step(), crossing.direction().inward().y, 0.0, "vers l'intérieur : sens du déplacement");
		}
		assertTrue(loops > 500, "passages par la boucle tirés (≈ 10 000 / 15) : " + loops);
		assertEquals(60_960.0, RANGE.loopHeight(), 0.0, "15 × 4 064");
	}

	/**
	 * Depuis l'arrivée, il faut repartir de plus de 32 blocs (plus le dépassement) en sens inverse pour repasser ; dans toutes
	 * les tranches, à travers la boucle comme ailleurs.
	 */
	@Test
	void noReturnWithinTheDeadBand() {
		for (int slice = -7; slice <= 7; slice++) {
			for (double overshoot = 0.0; overshoot <= 64.0; overshoot += 0.25) {
				double arrivalUp = SliceMapping.mapY(Direction.UP, 2048.0 + overshoot);
				int above = RANGE.neighbour(slice, 1);
				assertNull(SliceMapping.route(above, arrivalUp, RANGE), "pas de retour immédiat après une montée");
				for (double back = 0.0; back <= SpaceSlices.DEAD_BAND + overshoot; back += 0.25) {
					assertNull(SliceMapping.route(above, arrivalUp - back, RANGE), "recul de " + back + " sur 32 + " + overshoot);
				}
				assertEquals(Direction.DOWN, SliceMapping.route(above, arrivalUp - SpaceSlices.DEAD_BAND - overshoot - 1.0e-9, RANGE),
					"au-delà de la bande morte : retour");

				double arrivalDown = SliceMapping.mapY(Direction.DOWN, -2048.0 - overshoot);
				int below = RANGE.neighbour(slice, -1);
				assertNull(SliceMapping.route(below, arrivalDown, RANGE), "pas de retour immédiat après une descente");
				for (double back = 0.0; back <= SpaceSlices.DEAD_BAND + overshoot; back += 0.25) {
					assertNull(SliceMapping.route(below, arrivalDown + back, RANGE));
				}
				assertEquals(Direction.UP, SliceMapping.route(below, arrivalDown + SpaceSlices.DEAD_BAND + overshoot + 1.0e-9, RANGE));
			}
		}
	}

	/** Boucle verticale : au-dessus de +7, −7 ; au-dessous de −7, +7 ; mêmes coordonnées locales qu'un passage ordinaire. */
	@Test
	void extremeSlicesLoopAround() {
		assertEquals(Direction.UP, SliceMapping.route(7, 2049.0, RANGE), "+7 : passage vers le haut");
		assertEquals(-7, SliceMapping.destination(7, Direction.UP, 2049.0, RANGE), "… vers −7");
		assertEquals(Direction.DOWN, SliceMapping.route(-7, -2049.0, RANGE), "−7 : passage vers le bas");
		assertEquals(7, SliceMapping.destination(-7, Direction.DOWN, -2049.0, RANGE), "… vers +7");
		assertNull(SliceMapping.route(7, 2048.0, RANGE), "seuil exact : pas encore, comme ailleurs");
		assertTrue(SliceMapping.throughLoop(7, Direction.UP, RANGE) && SliceMapping.throughLoop(-7, Direction.DOWN, RANGE));
		assertFalse(SliceMapping.throughLoop(7, Direction.DOWN, RANGE) || SliceMapping.throughLoop(-7, Direction.UP, RANGE)
			|| SliceMapping.throughLoop(0, Direction.UP, RANGE), "les autres passages ne traversent pas la boucle");
		Crossing down = SliceMapping.crossing(-7, new Vec3(12.5, -2048.5, -3.0), RANGE);
		assertNotNull(down);
		assertEquals(7, down.destination());
		assertEquals(new Vec3(12.5, 2015.5, -3.0), down.arrival(), "sortie à −2 048 de −7 : arrivée à +2 016 de +7");
		Crossing up = SliceMapping.crossing(7, new Vec3(0, 5000, 0), RANGE);
		assertNotNull(up);
		assertEquals(-7, up.destination());
		assertEquals(936.0, up.arrival().y, 0.0, "même rebasage qu'un passage ordinaire");
		assertNull(SliceMapping.route(8, -2049.0, RANGE), "tranche absente");

		SpaceSlices.Range small = new SpaceSlices.Range(-2, 3);
		assertEquals(Direction.UP, SliceMapping.route(2, 2049.0, small));
		assertEquals(Direction.UP, SliceMapping.route(3, 2049.0, small), "plage réglable : +3 boucle aussi");
		assertEquals(-2, SliceMapping.destination(3, Direction.UP, 2049.0, small), "… vers la plus basse de la plage");
		assertEquals(3, SliceMapping.destination(-2, Direction.DOWN, -2049.0, small));

		SpaceSlices.Range two = new SpaceSlices.Range(0, 1);
		assertEquals(1, SliceMapping.destination(0, Direction.UP, 2049.0, two), "deux tranches (correspondance de test) : 0 → 1 en montant");
		assertEquals(1, SliceMapping.destination(0, Direction.DOWN, -2049.0, two), "… et en descendant (boucle)");
		assertEquals(0, SliceMapping.destination(1, Direction.UP, 2049.0, two), "1 → 0 en montant (boucle)");
		assertTrue(SliceMapping.throughLoop(0, Direction.DOWN, two) && SliceMapping.throughLoop(1, Direction.UP, two));
		assertFalse(SliceMapping.throughLoop(0, Direction.UP, two) || SliceMapping.throughLoop(1, Direction.DOWN, two));
		assertEquals(0, SliceMapping.destination(-1, Direction.DOWN, -2049.0, new SpaceSlices.Range(-1, 0)), "deux tranches, 0 en haut");

		SpaceSlices.Range one = new SpaceSlices.Range(0, 0);
		assertNull(SliceMapping.route(0, 2049.0, one), "une seule tranche : aucun passage (elle serait sa propre voisine)");
		assertNull(SliceMapping.route(0, -2049.0, one));
		assertFalse(one.loops() || one.hasNeighbours(0));
		assertThrows(IllegalArgumentException.class, () -> one.neighbour(0, 1));
		assertThrows(IllegalArgumentException.class, () -> RANGE.neighbour(8, 1), "tranche absente");
		assertThrows(IllegalArgumentException.class, () -> RANGE.neighbour(0, 2), "pas de ±1");
		assertThrows(IllegalArgumentException.class, () -> new SpaceSlices.Range(1, 3), "la tranche 0 est toujours présente");
		assertThrows(IllegalArgumentException.class, () -> new SpaceSlices.Range(-3, -1));
	}

	/**
	 * Retour depuis l'ancien vide infini : au-delà de ±6 112, un seul saut vers la tranche qui possède le point (ramenée dans la
	 * pile par la boucle), Y global gardé modulo la hauteur de la boucle ; si cette tranche est celle de départ, arrêt une tranche
	 * avant, puis un passage ordinaire : jamais plus de deux passages, ni de cascade de tranche en tranche.
	 */
	@Test
	void farEntitiesReturnToThePileWithoutCascade() {
		assertEquals(6112.0, SliceMapping.FAR_LIMIT, 0.0);
		assertEquals(1, SliceMapping.steps(0, Direction.UP, 6112.0, RANGE), "à la limite : passage ordinaire");
		assertEquals(2048.0, SliceMapping.shiftY(1, 6112.0), 0.0, "… arrivée encore sous le seuil");
		assertEquals(2, SliceMapping.steps(0, Direction.UP, 6112.5, RANGE), "au-delà : saut direct");
		assertEquals(-2015.5, SliceMapping.shiftY(2, 6112.5), 0.0);
		Crossing far = SliceMapping.crossing(-7, new Vec3(3, -50_000, 4), RANGE);
		assertNotNull(far);
		assertEquals(-4, far.destination(), "−7 à y −50 000 : tranche −19 ≡ −4");
		assertEquals(new Vec3(3, -1232, 4), far.arrival());
		assertEquals(-4, SliceMapping.destination(-7, Direction.DOWN, -50_000.0, RANGE));
		// Le point appartient à la tranche de départ par la boucle : arrêt une tranche avant, puis passage ordinaire.
		Crossing first = SliceMapping.crossing(3, new Vec3(0, -60_000, 0), RANGE);
		assertNotNull(first);
		assertEquals(4, first.destination(), "tranche −12 ≡ 3 (départ) : arrêt dans la 4");
		assertEquals(-3104.0, first.arrival().y, 1.0e-9);
		Crossing second = SliceMapping.crossing(4, first.arrival(), RANGE);
		assertNotNull(second);
		assertEquals(3, second.destination());
		assertEquals(960.0, second.arrival().y, 1.0e-9, "passage ordinaire jusqu'au point");
		assertNull(SliceMapping.crossing(3, second.arrival(), RANGE), "plus rien ensuite");
		// Deux tranches (correspondance de test) : y −50 000 dans la 0 appartient à la −12 ≡ 0.
		SpaceSlices.Range two = new SpaceSlices.Range(0, 1);
		Crossing hop = SliceMapping.crossing(0, new Vec3(0, -50_000, 0), two);
		assertEquals(1, hop.destination());
		assertEquals(-5296.0, hop.arrival().y, 1.0e-9);
		assertEquals(0, SliceMapping.crossing(1, hop.arrival(), two).destination());
		assertEquals(-1232.0, SliceMapping.crossing(1, hop.arrival(), two).arrival().y, 1.0e-9);
		assertEquals(1, SliceMapping.crossing(0, new Vec3(0, -46_000, 0), two).destination(), "y −46 000 : tranche −11 ≡ 1, un seul saut");
		assertEquals(-1296.0, SliceMapping.crossing(0, new Vec3(0, -46_000, 0), two).arrival().y, 1.0e-9);

		SplittableRandom random = new SplittableRandom(14);
		for (SpaceSlices.Range range : List.of(RANGE, two, new SpaceSlices.Range(-2, 3))) {
			for (int i = 0; i < 20_000; i++) {
				int slice = random.nextInt(range.lowest(), range.highest() + 1);
				double y = (random.nextBoolean() ? 1 : -1) * random.nextDouble(2048.0001, 3.0e6);
				int current = slice;
				Vec3 point = new Vec3(0, y, 0);
				int passages = 0;
				Crossing crossing;
				while ((crossing = SliceMapping.crossing(current, point, range)) != null) {
					passages++;
					assertTrue(passages <= 2, "cascade depuis " + slice + ", y " + y + " dans " + range);
					assertTrue(crossing.destination() != current, "un passage change de niveau");
					current = crossing.destination();
					point = crossing.arrival();
				}
				double turns = (SpaceSlices.toGlobalY(current, point.y) - SpaceSlices.toGlobalY(slice, y)) / range.loopHeight();
				assertEquals(Math.rint(turns), turns, 1.0e-6, "Y global gardé modulo la boucle : " + slice + ", " + y + " dans " + range);
				assertTrue(Math.abs(point.y) <= SpaceSlices.THRESHOLD, "arrivée dans la plage de passage : " + point.y);
				if (Math.abs(y) <= SliceMapping.FAR_LIMIT) {
					assertEquals(1, passages, "passage ordinaire");
				}
			}
		}
	}

	/** Voisinage bouclé, pour toutes les plages contiguës autour de 0 de 1 à 15 tranches : fonction pure et cohérente. */
	@Test
	void loopNeighbourhoodIsConsistentForEveryRange() {
		for (int lowest = -7; lowest <= 0; lowest++) {
			for (int highest = 0; highest <= 7; highest++) {
				SpaceSlices.Range range = new SpaceSlices.Range(lowest, highest);
				assertEquals(range.count() >= 2, range.loops(), range.toString());
				if (!range.loops()) {
					continue;
				}
				for (int slice = lowest; slice <= highest; slice++) {
					int above = range.neighbour(slice, 1);
					int below = range.neighbour(slice, -1);
					assertTrue(range.contains(above) && range.contains(below), range + " " + slice);
					assertEquals(slice, range.neighbour(above, -1), "aller-retour " + range + " " + slice);
					assertEquals(slice, range.neighbour(below, 1));
					assertEquals(slice == highest ? lowest : slice + 1, above, "voisine du dessus " + range + " " + slice);
					assertEquals(slice == lowest ? highest : slice - 1, below, "voisine du dessous " + range + " " + slice);
					assertEquals(slice == highest, range.crossesLoop(slice, 1));
					assertEquals(slice == lowest, range.crossesLoop(slice, -1));
					assertTrue(range.adjacent(slice, above) && range.adjacent(above, slice), "voisinage symétrique");
					assertFalse(range.adjacent(slice, slice), "une tranche n'est pas sa propre voisine");
					int walked = slice;
					for (int i = 0; i < range.count(); i++) {
						walked = range.neighbour(walked, 1);
					}
					assertEquals(slice, walked, "un tour de la boucle ramène à la même tranche : " + range);
					assertEquals(slice, range.wrap(slice + range.count()));
				}
			}
		}
		assertFalse(RANGE.adjacent(0, 2), "deux pas d'écart");
		assertFalse(RANGE.adjacent(7, 8), "tranche absente");
		assertTrue(RANGE.adjacent(-7, 7), "à travers la boucle");
	}

	/**
	 * Conversion vers la tranche voisine (fantômes) : y − côté·4 064, boucle comprise ; avec deux tranches, la voisine est des
	 * deux côtés et la frontière dont le point est proche décide.
	 */
	@Test
	void neighbourConversionFollowsTheLoop() {
		assertEquals(2114.0, RANGE.toNeighbourY(1, 0, -1950.0), 1e-9, "fantôme de +1 vu depuis 0 : +4 064");
		assertEquals(SpaceSlices.convertY(1, 0, -1950.0), RANGE.toNeighbourY(1, 0, -1950.0), 1e-9, "comme le Y global continu");
		assertEquals(-2074.0, RANGE.toNeighbourY(1, 2, 1990.0), 1e-9, "vers la tranche du dessus : −4 064");
		assertEquals(-2064.0, RANGE.toNeighbourY(7, -7, 2000.0), 1e-9, "haut de +7 vu depuis le bas de −7 : 4 064 plus bas");
		assertEquals(2014.0, RANGE.toNeighbourY(-7, 7, -2050.0), 1e-9, "bas de −7 vu depuis le haut de +7 : 4 064 plus haut");
		assertEquals(-1, RANGE.sideOf(-7, 7, -2000.0), "+7 est sous −7");
		assertEquals(1, RANGE.sideOf(7, -7, 2000.0), "−7 est au-dessus de +7");
		assertEquals(0, RANGE.sideOf(0, 5, 100.0), "pas voisines");
		assertEquals(100.0, RANGE.toNeighbourY(0, 5, 100.0), 0.0, "pas voisines : inchangé");
		assertEquals(42.0, RANGE.toNeighbourY(3, 3, 42.0), 0.0, "même tranche");
		SpaceSlices.Range two = new SpaceSlices.Range(0, 1);
		assertEquals(-2114.0, two.toNeighbourY(1, 0, 1950.0), 1e-9, "deux tranches : haut de 1 vu depuis le bas de 0 (boucle)");
		assertEquals(2114.0, two.toNeighbourY(1, 0, -1950.0), 1e-9, "deux tranches : bas de 1 vu depuis le haut de 0");
		assertEquals(-2074.0, two.toNeighbourY(0, 1, 1990.0), 1e-9);
		assertEquals(2074.0, two.toNeighbourY(0, 1, -1990.0), 1e-9, "bas de 0 vu depuis le haut de 1 (boucle)");
	}

	/** Écart vertical global le plus court à travers la boucle : dans [−n·2 032 ; n·2 032), modulo n·4 064. */
	@Test
	void shortestVerticalGapGoesThroughTheLoop() {
		assertEquals(-64.0, RANGE.shortestGap(60_896.0), 1e-9, "balise en haut de +7 vue du bas de −7 : 64 blocs plus bas");
		assertEquals(64.0, RANGE.shortestGap(-60_896.0), 1e-9);
		assertEquals(1000.0, RANGE.shortestGap(1000.0), 0.0, "écart court : inchangé");
		assertEquals(-30_480.0, RANGE.shortestGap(30_480.0), 0.0, "demi-boucle : borne haute exclue");
		assertEquals(-30_480.0, RANGE.shortestGap(-30_480.0), 0.0, "borne basse incluse");
		assertEquals(30_479.5, RANGE.shortestGap(30_479.5), 0.0);
		assertEquals(-64.0, new SpaceSlices.Range(0, 1).shortestGap(8064.0), 1e-9, "deux tranches : boucle de 8 128");
		assertEquals(10_000.0, new SpaceSlices.Range(0, 0).shortestGap(10_000.0), 0.0, "une seule tranche : pas de boucle");
		assertTrue(Double.isNaN(RANGE.shortestGap(Double.NaN)));
		SplittableRandom random = new SplittableRandom(13);
		for (int i = 0; i < 10_000; i++) {
			double gap = random.nextDouble(-1.0e6, 1.0e6);
			double shortest = RANGE.shortestGap(gap);
			assertTrue(shortest >= -30_480.0 && shortest < 30_480.0, "dans la demi-boucle : " + shortest);
			double turns = (gap - shortest) / RANGE.loopHeight();
			assertEquals(Math.rint(turns), turns, 1.0e-6, "un nombre entier de tours de boucle : " + gap);
		}
	}

	@Test
	void approachTowardsTheNearestThreshold() {
		assertEquals(Direction.UP, SliceMapping.routeFrom(0, 0.0, RANGE));
		assertEquals(Direction.UP, SliceMapping.routeFrom(0, 1900.0, RANGE));
		assertEquals(Direction.DOWN, SliceMapping.routeFrom(0, -0.5, RANGE));
		assertEquals(Direction.UP, SliceMapping.routeFrom(7, 1900.0, RANGE), "+7 : la boucle au-dessus");
		assertEquals(Direction.DOWN, SliceMapping.routeFrom(7, -1900.0, RANGE));
		assertEquals(Direction.DOWN, SliceMapping.routeFrom(-7, -1900.0, RANGE), "−7 : la boucle au-dessous");
		assertNull(SliceMapping.routeFrom(0, 1900.0, new SpaceSlices.Range(0, 0)), "une seule tranche : rien");
		assertNull(SliceMapping.routeFrom(9, 1900.0, RANGE), "tranche absente");
		assertEquals(100.0, SliceMapping.distanceToThreshold(Direction.UP, 1948.0), 0.0);
		assertEquals(0.0, SliceMapping.distanceToThreshold(Direction.UP, 2100.0), 0.0, "seuil dépassé");
		assertEquals(40.0, SliceMapping.distanceToThreshold(Direction.DOWN, -2008.0), 0.0);
		assertEquals(0.0, SliceMapping.distanceToThreshold(Direction.DOWN, -2048.0), 0.0);
		assertEquals(1, Direction.UP.step());
		assertEquals(-1, Direction.DOWN.step());
	}

	// --- Terre --------------------------------------------------------------------------------------------------------

	/**
	 * Aucune entité d'une autre tranche n'atteint la Terre : en montant de −1, on arrive en tranche 0 à ≈ −2016, 480 blocs
	 * sous la Terre ; en descendant de +1, à ≈ +2016, bien au-dessus. Vérifié avec une extension de 240 dans toutes les
	 * directions, à l'aplomb du centre de la Terre, pour tout dépassement jusqu'à 240 blocs (bande morte largement comprise).
	 */
	@Test
	void earthIsUnreachableFromNeighbourSlices() {
		EarthLayout earth = EarthLayout.DEFAULT;
		assertEquals(480.0, earth.minY() + SpaceSlices.ARRIVAL_Y, 0.0, "480 blocs entre l'arrivée depuis −1 et la Terre");
		Vec3 extension = new Vec3(MAX_EXTENSION, MAX_EXTENSION, MAX_EXTENSION);
		for (double overshoot = 0.0; overshoot < 240.0; overshoot += 0.5) {
			Crossing fromBelow = SliceMapping.crossing(-1, new Vec3(earth.centerX(), 2048.0 + Math.max(overshoot, 1.0e-6), earth.centerZ()), RANGE);
			assertNotNull(fromBelow);
			assertEquals(0, fromBelow.destination());
			assertUnreachable(earth, fromBelow.arrival(), extension, "depuis −1, dépassement " + overshoot);

			Crossing fromAbove = SliceMapping.crossing(1, new Vec3(earth.centerX(), -2048.0 - Math.max(overshoot, 1.0e-6), earth.centerZ()), RANGE);
			assertNotNull(fromAbove);
			assertEquals(0, fromAbove.destination());
			assertUnreachable(earth, fromAbove.arrival(), extension, "depuis +1, dépassement " + overshoot);
		}
		// La Terre est entièrement dans la tranche 0, loin des deux frontières.
		assertTrue(earth.minY() - MAX_EXTENSION > -SpaceSlices.ARRIVAL_Y);
		assertTrue(earth.maxY() + MAX_EXTENSION < SpaceSlices.ARRIVAL_Y);
	}

	@Test
	void coresUseNoMinecraftClassButVec3() {
		Set<String> found = ClassReferences.minecraftClasses(SpaceSlices.class, SliceMapping.class);
		assertTrue(Set.of("net/minecraft/world/phys/Vec3").containsAll(found), "classes Minecraft citées : " + found);
	}

	private static void assertUnreachable(EarthLayout earth, Vec3 centre, Vec3 extension, String message) {
		Vec3 min = centre.subtract(extension);
		Vec3 max = centre.add(extension);
		assertTrue(EarthMapping.distance(earth, min, max) > 0.0, message + " : la boîte ne touche pas la Terre");
		assertFalse(EarthMapping.entersEarth(earth, min, max), message + " : pas d'entrée");
	}
}
