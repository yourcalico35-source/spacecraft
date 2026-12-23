package com.spacecraft.space.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Sortie d'une boîte prise dans la Terre (P6C_DESIGN §I, étape 11, {@link EarthMapping#clearanceShift}) : face la plus
 * proche, longueur juste suffisante pour finir à la marge, aucune sortie au-delà de la marge, idempotence, et propriétés sur
 * des boîtes au hasard. Noyau pur (le reste de {@code EarthClearance} est couvert par {@code EarthClearanceGameTests}).
 */
class EarthClearanceTest {
	private static final EarthLayout GAME = EarthLayout.DEFAULT;
	private static final EarthLayout SMALL = new EarthLayout(600.5, 120.0, -600.5, 16.0, 8.0, 0.0, 0.0);
	private static final double MARGIN = EarthLayout.CLEARANCE_MARGIN;

	@Test
	void boxInsideLeavesThroughTheNearestFaceToTheMargin() {
		EarthLayout layout = SMALL;
		// Boîte de 3 blocs à 10 blocs à l'est du centre : face est, bord ouest de la boîte posé à 32 blocs du plan.
		Vec3 min = new Vec3(layout.centerX() + 8.5, layout.centerY() - 1.5, layout.centerZ() - 1.5);
		Vec3 max = min.add(3.0, 3.0, 3.0);
		Vec3 shift = EarthMapping.clearanceShift(layout, min, max, MARGIN);
		assertNotNull(shift, "dedans : sortie");
		assertEquals(layout.maxX() + MARGIN - min.x, shift.x, 1.0e-12, "jusqu'à la marge");
		assertEquals(0.0, shift.y, 0.0);
		assertEquals(0.0, shift.z, 0.0);
		assertEquals(MARGIN, EarthMapping.distance(layout, min.add(shift), max.add(shift)), 1.0e-9, "à la marge après la sortie");
		assertNull(EarthMapping.clearanceShift(layout, min.add(shift), max.add(shift), MARGIN), "pas de seconde sortie (arrondis)");
	}

	@Test
	void everyFaceIsReachable() {
		EarthLayout layout = SMALL;
		Vec3 half = new Vec3(1.0, 1.0, 1.0);
		for (EarthFace face : EarthFace.values()) {
			Vec3 n = face.normal();
			Vec3 centre = new Vec3(layout.centerX(), layout.centerY(), layout.centerZ()).add(n.scale(layout.halfSize() - 4.0));
			Vec3 shift = EarthMapping.clearanceShift(layout, centre.subtract(half), centre.add(half), MARGIN);
			assertNotNull(shift, face.name());
			// Bord intérieur de la boîte à h − 5 du centre, donc 5 blocs sous le plan de la face : il faut 5 + 32 blocs.
			assertEquals(5.0 + MARGIN, shift.dot(n), 1.0e-9, face + " : longueur");
			assertEquals(0.0, shift.subtract(n.scale(shift.dot(n))).length(), 1.0e-12, face + " : le long de la normale");
		}
	}

	@Test
	void marginAndBeyondAreLeftAlone() {
		EarthLayout layout = GAME;
		Vec3 size = new Vec3(10.0, 10.0, 10.0);
		Vec3 atMargin = new Vec3(layout.centerX() - 5.0, layout.maxY() + MARGIN, layout.centerZ() - 5.0);
		assertNull(EarthMapping.clearanceShift(layout, atMargin, atMargin.add(size), MARGIN), "à la marge exacte");
		Vec3 far = new Vec3(0.0, 1100.0, 0.0);
		assertNull(EarthMapping.clearanceShift(layout, far, far.add(size), MARGIN), "départ");
		Vec3 close = atMargin.subtract(0.0, 0.5, 0.0);
		Vec3 shift = EarthMapping.clearanceShift(layout, close, close.add(size), MARGIN);
		assertNotNull(shift, "un demi-bloc trop près");
		assertEquals(0.5, shift.y, 1.0e-9, "remonté d'un demi-bloc");
		// Près d'une arête : distance euclidienne. À 20 blocs en x et 20 en y de l'arête (28,3 < 32), sortie par le dessus.
		Vec3 edge = new Vec3(layout.maxX() + 20.0, layout.maxY() + 21.0, layout.centerZ());
		Vec3 edgeMin = edge.subtract(1.0, 1.0, 1.0);
		Vec3 edgeShift = EarthMapping.clearanceShift(layout, edgeMin, edge.add(1.0, 1.0, 1.0), MARGIN);
		assertNotNull(edgeShift, "près de l'arête");
		assertEquals(MARGIN - 20.0, edgeShift.y, 1.0e-9, "par le dessus jusqu'à 32 blocs du plan");
		Vec3 diagonal = new Vec3(layout.maxX() + 24.0, layout.maxY() + 24.0, layout.centerZ());
		assertNull(EarthMapping.clearanceShift(layout, diagonal, diagonal.add(2.0, 2.0, 2.0), MARGIN), "à 33,9 blocs de l'arête");
	}

	@Test
	void centreOfTheEarthLeavesThroughTheTop() {
		EarthLayout layout = GAME;
		Vec3 centre = new Vec3(layout.centerX(), layout.centerY(), layout.centerZ());
		Vec3 shift = EarthMapping.clearanceShift(layout, centre.subtract(2.0, 2.0, 2.0), centre.add(2.0, 2.0, 2.0), MARGIN);
		assertNotNull(shift);
		assertEquals(layout.halfSize() + 2.0 + MARGIN, shift.y, 1.0e-9, "égalité : le dessus (comme la face d'entrée)");
	}

	@Test
	void randomBoxesEndAtTheMarginAlongOneAxis() {
		SplittableRandom random = new SplittableRandom(11);
		for (EarthLayout layout : new EarthLayout[] {GAME, SMALL}) {
			double h = layout.halfSize();
			int moved = 0;
			for (int i = 0; i < 20_000; i++) {
				Vec3 centre = new Vec3(layout.centerX() + random.nextDouble(-1.6 * h, 1.6 * h), layout.centerY() + random.nextDouble(-1.6 * h, 1.6 * h),
					layout.centerZ() + random.nextDouble(-1.6 * h, 1.6 * h));
				Vec3 half = new Vec3(random.nextDouble(0.5, 40.0), random.nextDouble(0.5, 40.0), random.nextDouble(0.5, 40.0));
				Vec3 min = centre.subtract(half);
				Vec3 max = centre.add(half);
				double before = EarthMapping.distance(layout, min, max);
				Vec3 shift = EarthMapping.clearanceShift(layout, min, max, MARGIN);
				if (before >= MARGIN) {
					assertNull(shift, "déjà à la marge : " + before);
					continue;
				}
				assertNotNull(shift, "trop près : " + before);
				moved++;
				EarthFace face = EarthMapping.entryFace(layout, centre);
				double along = shift.dot(face.normal());
				assertTrue(along > 0.0, "vers l'extérieur de la face " + face);
				assertEquals(0.0, shift.subtract(face.normal().scale(along)).length(), 1.0e-9, "le long de la normale");
				double after = EarthMapping.distance(layout, min.add(shift), max.add(shift));
				assertTrue(after >= MARGIN - 1.0e-9, "à la marge après : " + after);
				assertNull(EarthMapping.clearanceShift(layout, min.add(shift), max.add(shift), MARGIN), "idempotent");
			}
			assertTrue(moved > 5_000, "assez de boîtes dans la zone : " + moved);
		}
	}

	/**
	 * Sortie d'un groupe (revue de P6c, {@link EarthMapping#clearanceAlong}) : pour une boîte seule, la longueur le long de la
	 * face de son centre est celle de {@code clearanceShift} ; deux boîtes empilées le long de la normale est (la seconde 6 blocs
	 * plus profond) sortent du même décalage si la plus exigeante fixe la longueur, et finissent toutes deux à la marge au moins ;
	 * une boîte déjà devant le plan a une longueur négative ou nulle.
	 */
	@Test
	void groupLengthIsTheLargestAlongTheSharedFace() {
		EarthLayout layout = SMALL;
		Vec3 nearMin = new Vec3(layout.maxX() - 4.5, layout.centerY() - 1.5, layout.centerZ() - 1.5);
		Vec3 deepMin = nearMin.subtract(6.0, 0.0, 0.0);
		Vec3 size = new Vec3(3.0, 3.0, 3.0);
		Vec3 single = EarthMapping.clearanceShift(layout, nearMin, nearMin.add(size), MARGIN);
		assertNotNull(single);
		assertEquals(single.x, EarthMapping.clearanceAlong(layout, EarthFace.EAST, nearMin, nearMin.add(size), MARGIN), 1.0e-12, "boîte seule");
		double length = Math.max(EarthMapping.clearanceAlong(layout, EarthFace.EAST, nearMin, nearMin.add(size), MARGIN),
			EarthMapping.clearanceAlong(layout, EarthFace.EAST, deepMin, deepMin.add(size), MARGIN));
		assertEquals(MARGIN + 10.5, length, 1.0e-12, "la plus enfoncée fixe la longueur");
		Vec3 shift = EarthFace.EAST.normal().scale(length);
		assertTrue(EarthMapping.distance(layout, nearMin.add(shift), nearMin.add(size).add(shift)) >= MARGIN, "la première hors de la marge");
		assertEquals(MARGIN, EarthMapping.distance(layout, deepMin.add(shift), deepMin.add(size).add(shift)), 1.0e-9, "la seconde à la marge");
		Vec3 ahead = new Vec3(layout.maxX() + MARGIN + 1.0, layout.centerY(), layout.centerZ());
		assertTrue(EarthMapping.clearanceAlong(layout, EarthFace.EAST, ahead, ahead.add(size), MARGIN) <= 0.0, "déjà devant le plan");
	}
}
