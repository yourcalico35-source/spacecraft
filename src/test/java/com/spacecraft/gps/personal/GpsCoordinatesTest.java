package com.spacecraft.gps.personal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.slice.SpaceSlices;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/**
 * Coordonnées des points GPS personnels (docs/SOCIAL_DESIGN.md §3) : format de Space Engineers avec et sans couleur,
 * négatifs, décimales, {@code :} dans le nom, aller-retour de l'export, Y global de l'espace et frontière entre deux
 * tranches, tranche absente, bornes.
 */
class GpsCoordinatesTest {
	@Test
	void parsesSpaceEngineersFormatWithAndWithoutColor() {
		List<GpsCoordinates.Parsed> plain = GpsCoordinates.parse("GPS:Base:100:64:-20:");
		assertEquals(1, plain.size());
		GpsCoordinates.Parsed base = plain.getFirst();
		assertEquals("Base", base.name());
		assertEquals(100.0, base.x());
		assertEquals(64.0, base.y());
		assertEquals(-20.0, base.z());
		assertTrue(base.argb().isEmpty());
		assertEquals(GpsCoordinates.DEFAULT_COLOR, base.rgb());

		GpsCoordinates.Parsed colored = GpsCoordinates.parse("GPS:Base:100:64:-20:#FF75C9F1:").getFirst();
		assertEquals(OptionalInt.of(0xFF75C9F1), colored.argb());
		assertEquals(0x75C9F1, colored.rgb());

		// Décimales et négatifs, au centième ; plusieurs points dans un texte collé (lignes, texte autour).
		List<GpsCoordinates.Parsed> several = GpsCoordinates.parse("Rendez-vous :\nGPS:Mine de fer:-1234.567:-60.5:98765.004:\n"
			+ "et GPS:Astéroïde:0.25:8120:-3:#80FF0000: merci");
		assertEquals(2, several.size());
		assertEquals("Mine de fer", several.get(0).name());
		assertEquals(-1234.57, several.get(0).x(), 1.0e-9);
		assertEquals(-60.5, several.get(0).y(), 1.0e-9);
		assertEquals(98765.0, several.get(0).z(), 1.0e-9);
		assertEquals(0xFF0000, several.get(1).rgb());
	}

	@Test
	void rejectsGarbageAndBoundsAndCapsThePaste() {
		assertTrue(GpsCoordinates.parse("GPS:Base:abc:64:-20:").isEmpty());
		assertTrue(GpsCoordinates.parse("GPS:Base:100:64:").isEmpty());
		assertTrue(GpsCoordinates.parse("GPS:Loin:40000000:64:0:").isEmpty(), "hors de |x| ≤ 30 000 000");
		assertTrue(GpsCoordinates.parse("GPS:Haut:0:100001:0:").isEmpty(), "hors de |y| ≤ 100 000");
		assertTrue(GpsCoordinates.parse(null).isEmpty());
		String many = "GPS:P:1:2:3:\n".repeat(40);
		assertEquals(GpsCoordinates.MAX_PASTE, GpsCoordinates.parse(many).size());
		assertFalse(GpsCoordinates.inBounds(Double.NaN, 0.0, 0.0));
		assertFalse(GpsCoordinates.inBounds(0.0, Double.POSITIVE_INFINITY, 0.0));
		assertTrue(GpsCoordinates.inBounds(-30_000_000.0, -100_000.0, 30_000_000.0));
	}

	@Test
	void exportRoundTripsAndEscapesColons() {
		String exported = GpsCoordinates.format("Base:nord", 100.0, 64.0, -20.0, 0x75C9F1);
		assertEquals("GPS:Base-nord:100:64:-20:#FF75C9F1:", exported);
		GpsCoordinates.Parsed back = GpsCoordinates.parse(exported).getFirst();
		assertEquals("Base-nord", back.name());
		assertEquals(0x75C9F1, back.rgb());
		assertEquals("GPS:P:-0.5:12.25:0:#FF000000:", GpsCoordinates.format("P", -0.5, 12.249999, -0.001, 0));
		assertEquals("Ab-cd", GpsCoordinates.cleanName("Ab:cd\u0000"), "« : » remplacé, contrôle retiré");
		assertEquals(GpsCoordinates.NAME_MAX, GpsCoordinates.cleanName("x".repeat(80)).length());
	}

	@Test
	void spacePointsLiveInTheSliceOwningTheirGlobalY() {
		// Tranche 0 : Y global [−2032 ; 2032[ ; la tranche +1 commence à 2032 (y local −2032).
		assertEquals(new GpsCoordinates.SlicePosition(0, 2031.99), GpsCoordinates.inSpace(2031.99));
		assertEquals(new GpsCoordinates.SlicePosition(1, -2032.0), GpsCoordinates.inSpace(2032.0));
		assertEquals(new GpsCoordinates.SlicePosition(-1, 2031.0), GpsCoordinates.inSpace(-2033.0));
		GpsCoordinates.SlicePosition far = GpsCoordinates.inSpace(8120.0);
		assertEquals(2, far.slice());
		assertEquals(8120.0, GpsCoordinates.globalY(far.slice(), far.localY()), 1.0e-9, "aller-retour du Y global");
		assertEquals(8120.0, GpsCoordinates.shownY(OptionalInt.of(2), far.localY()), 1.0e-9);
		assertEquals(64.0, GpsCoordinates.shownY(OptionalInt.empty(), 64.0), 1.0e-9, "hors de l'espace : Y vanilla");
		// Tranche inexistante : ±7 tranches présentes, Y global 100 000 dans la tranche 25.
		assertTrue(GpsCoordinates.sliceAvailable(SpaceSlices.DEFAULT_RANGE, 7 * SpaceSlices.PITCH));
		assertFalse(GpsCoordinates.sliceAvailable(SpaceSlices.DEFAULT_RANGE, 100_000.0));
		assertFalse(GpsCoordinates.sliceAvailable(null, 0.0), "aucune tranche (pack de données retiré)");
	}
}
