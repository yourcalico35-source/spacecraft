package com.spacecraft.gps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Sélection des marqueurs GPS (P6B_DESIGN §7.4, tranches P6C_DESIGN §I) et filtrage des noms (§8). */
class GpsSelectionTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static GpsEntry world(double x, int range, boolean active) {
		return new GpsEntry(Optional.empty(), Level.OVERWORLD, BlockPos.containing(x, 64, 0), TransmitterKind.BEACON, "b" + x, range, active,
			new Vec3(x, 64, 0), 0L);
	}

	@Test
	void rangeDimensionAndActivityFilter() {
		List<GpsEntry> entries = List.of(world(100, 500, true), world(600, 500, true), world(50, 500, false),
			new GpsEntry(Optional.empty(), SpaceDimensions.SPACE, BlockPos.ZERO, TransmitterKind.ANTENNA, "space", 10_000, true, Vec3.ZERO, 0L));
		List<GpsEntry> selected = GpsSelection.select(entries, Level.OVERWORLD, new Vec3(0, 64, 0), null, 32);
		assertEquals(1, selected.size(), "à portée, actif, même dimension : " + selected);
		assertEquals("b100.0", selected.getFirst().label());
	}

	@Test
	void sortedByDistanceAndCapped() {
		List<GpsEntry> entries = new ArrayList<>();
		for (int i = 50; i > 0; i--) {
			entries.add(world(i * 10.0, 2000, true));
		}
		List<GpsEntry> selected = GpsSelection.select(entries, Level.OVERWORLD, Vec3.ZERO, null, GpsSelection.MAX_MARKERS);
		assertEquals(GpsSelection.MAX_MARKERS, selected.size());
		for (int i = 1; i < selected.size(); i++) {
			assertTrue(selected.get(i - 1).position().x <= selected.get(i).position().x, "tri par distance");
		}
		assertEquals(10.0, selected.getFirst().position().x, 1.0e-9);
	}

	/**
	 * Vue déportée (revue du lot 3, I-B) : une balise à portée de l'œil du drone seulement est retenue, celle du corps aussi, et le tri
	 * suit la plus courte des deux distances ; sans œil, comme avant.
	 */
	@Test
	void viewEyeAlsoReceives() {
		GpsEntry nearBody = world(100, 200, true);
		GpsEntry nearDrone = world(1450, 200, true);
		GpsEntry nowhere = world(800, 200, true);
		List<GpsEntry> entries = List.of(nearDrone, nowhere, nearBody);
		Vec3 body = new Vec3(0, 64, 0);
		Vec3 eye = new Vec3(1500, 64, 0);
		List<GpsSelection.Selected> withView = GpsSelection.selectFrom(entries, Level.OVERWORLD, body, eye, null, 32, null);
		assertEquals(List.of("b1450.0", "b100.0"), withView.stream().map(choice -> choice.entry().label()).toList(),
			"balise du drone (50 m de l'œil) puis celle du corps (100 m)");
		List<GpsSelection.Selected> bodyOnly = GpsSelection.selectFrom(entries, Level.OVERWORLD, body, null, null, 32, null);
		assertEquals(List.of("b100.0"), bodyOnly.stream().map(choice -> choice.entry().label()).toList(), "sans vue : le corps seul");
	}

	/**
	 * Tranches (P6C_DESIGN §I) : une balise de la tranche +1, juste au-dessus de la frontière, est vue depuis la tranche 0 à
	 * sa distance globale et à sa position convertie dans le repère du spectateur ; une balise trop loin en Y global, ou dans
	 * l'Overworld, ne l'est pas.
	 */
	@Test
	void slicesAreOneFamilyAcrossTheBoundary() {
		ResourceKey<Level> upOne = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("spacecraft", "space_up1"));
		ResourceKey<Level> downOne = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("spacecraft", "space_down1"));
		// Tranche +1, y local −2000 : Y global 2064. Le spectateur est en tranche 0 à y 2000 : 64 blocs plus bas.
		GpsEntry near = new GpsEntry(Optional.empty(), upOne, BlockPos.containing(10, -2000, 0), TransmitterKind.BEACON, "haut", 200, true,
			new Vec3(10, -2000, 0), 0L);
		GpsEntry far = new GpsEntry(Optional.empty(), upOne, BlockPos.containing(0, 1000, 0), TransmitterKind.BEACON, "loin", 500, true,
			new Vec3(0, 1000, 0), 0L);
		GpsEntry below = new GpsEntry(Optional.empty(), downOne, BlockPos.containing(0, 1800, 0), TransmitterKind.ANTENNA, "bas", 2000, true,
			new Vec3(0, 1800, 0), 0L);
		GpsEntry overworld = new GpsEntry(Optional.empty(), Level.OVERWORLD, BlockPos.ZERO, TransmitterKind.ANTENNA, "terre", 100_000, true,
			new Vec3(0, 2000, 0), 0L);
		List<GpsSelection.Selected> selected = GpsSelection.selectFrom(List.of(near, far, below, overworld), SpaceDimensions.SPACE,
			new Vec3(0, 2000, 0), null, 32);
		assertEquals(1, selected.size(), "seule la balise proche de la frontière : " + selected);
		assertEquals("haut", selected.getFirst().entry().label());
		assertEquals(-2000.0 + 4064.0, selected.getFirst().position().y, 1.0e-9, "position dans le repère de la tranche 0");
		assertEquals(Math.sqrt(64 * 64 + 10 * 10), selected.getFirst().position().distanceTo(new Vec3(0, 2000, 0)), 1.0e-9, "distance globale");
		// Vue depuis la tranche −1, à y local 2000 (Y global −2064) : la balise de la tranche 0 à y −2000 est 64 blocs plus haut,
		// à y 2064 dans le repère du spectateur ; l'antenne « bas », de sa propre tranche, garde sa position.
		GpsEntry zeroLow = new GpsEntry(Optional.empty(), SpaceDimensions.SPACE, BlockPos.containing(0, -2000, 0), TransmitterKind.BEACON, "zéro",
			200, true, new Vec3(0, -2000, 0), 0L);
		List<GpsSelection.Selected> fromBelow = GpsSelection.selectFrom(List.of(near, below, zeroLow), downOne, new Vec3(0, 2000, 0), null, 32);
		assertEquals(2, fromBelow.size(), "balise de la tranche 0 et antenne de la tranche −1 : " + fromBelow);
		assertEquals("zéro", fromBelow.getFirst().entry().label(), "la plus proche d'abord");
		assertEquals(-2000.0 + 4064.0, fromBelow.getFirst().position().y, 1.0e-9);
		assertEquals(1800.0, fromBelow.get(1).position().y, 1.0e-9);
		assertEquals(null, GpsSelection.positionFrom(overworld, SpaceDimensions.SPACE, 2000.0, SpaceSlices.DEFAULT_RANGE),
			"pas de marqueur d'une autre dimension");
	}

	/**
	 * Boucle verticale (P6C_DESIGN, « Boucle verticale ») : une balise en haut de la tranche +7 est vue depuis le bas de la −7
	 * par le chemin le plus court, 64 blocs plus bas (écart de Y global ramené dans [−30 480 ; 30 480)), et inversement ; la
	 * même balise ne l'est pas sans boucle (60 896 blocs). Avec la correspondance de test à deux tranches, la boucle fait
	 * 8 128 blocs.
	 */
	@Test
	void shortestPathGoesThroughTheVerticalLoop() {
		ResourceKey<Level> top = slice("space_up7");
		ResourceKey<Level> bottom = slice("space_down7");
		GpsEntry high = new GpsEntry(Optional.empty(), top, BlockPos.containing(10, 2000, 0), TransmitterKind.BEACON, "haut de +7", 200, true,
			new Vec3(10, 2000, 0), 0L);
		GpsEntry low = new GpsEntry(Optional.empty(), bottom, BlockPos.containing(0, -2000, 5), TransmitterKind.BEACON, "bas de −7", 200, true,
			new Vec3(0, -2000, 5), 0L);
		List<GpsSelection.Selected> fromBottom = GpsSelection.selectFrom(List.of(high), bottom, new Vec3(0, -2000, 0), null, 32,
			SpaceSlices.DEFAULT_RANGE);
		assertEquals(1, fromBottom.size(), "balise de +7 vue depuis le bas de −7 : " + fromBottom);
		assertEquals(-2064.0, fromBottom.getFirst().position().y, 1.0e-9, "64 blocs sous le spectateur, dans son repère");
		assertEquals(Math.sqrt(64 * 64 + 10 * 10), fromBottom.getFirst().position().distanceTo(new Vec3(0, -2000, 0)), 1.0e-9,
			"distance par la boucle");
		List<GpsSelection.Selected> fromTop = GpsSelection.selectFrom(List.of(low), top, new Vec3(0, 1990, 0), null, 32,
			SpaceSlices.DEFAULT_RANGE);
		assertEquals(1, fromTop.size(), "balise de −7 vue depuis le haut de +7 : " + fromTop);
		assertEquals(2064.0, fromTop.getFirst().position().y, 1.0e-9, "74 blocs au-dessus du spectateur");
		assertTrue(GpsSelection.selectFrom(List.of(high), bottom, new Vec3(0, -2000, 0), null, 32, null).isEmpty(),
			"sans boucle (plage inconnue) : 60 896 blocs, hors de portée");
		// Écart d'une demi-boucle et plus : l'autre sens est le plus court (direction donnée par le signe).
		GpsEntry middle = new GpsEntry(Optional.empty(), slice("space_up1"), BlockPos.ZERO, TransmitterKind.ANTENNA, "milieu", 2000, true,
			new Vec3(0, 0, 0), 0L);
		Vec3 seen = GpsSelection.positionFrom(middle, slice("space_down7"), 0.0, SpaceSlices.DEFAULT_RANGE);
		assertEquals(-28_448.0, seen.y, 1.0e-9, "+1 vu depuis −7 : 8 pas plus haut par la pile = 7 pas plus bas par la boucle");
		// Correspondance de test à deux tranches : la boucle fait 2 × 4 064 ; le haut de +1 est sous le bas de 0.
		GpsEntry upOne = new GpsEntry(Optional.empty(), slice("space_up1"), BlockPos.containing(0, 2000, 0), TransmitterKind.BEACON, "haut de +1",
			200, true, new Vec3(0, 2000, 0), 0L);
		Vec3 viaLoop = GpsSelection.positionFrom(upOne, SpaceDimensions.SPACE, -2000.0, new SpaceSlices.Range(0, 1));
		assertEquals(-2064.0, viaLoop.y, 1.0e-9, "deux tranches : 64 blocs plus bas par la boucle");
		assertEquals(6064.0, GpsSelection.positionFrom(upOne, SpaceDimensions.SPACE, -2000.0, new SpaceSlices.Range(0, 7)).y, 1.0e-9,
			"plus de deux tranches : par la pile");
	}

	private static ResourceKey<Level> slice(String path) {
		return ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("spacecraft", path));
	}

	@Test
	void ownShipTransmittersAreHidden() {
		UUID own = UUID.randomUUID();
		UUID other = UUID.randomUUID();
		List<GpsEntry> entries = List.of(
			new GpsEntry(Optional.of(own), Level.OVERWORLD, BlockPos.ZERO, TransmitterKind.BEACON, "", 500, true, new Vec3(5, 64, 0), 0L),
			new GpsEntry(Optional.of(other), Level.OVERWORLD, BlockPos.ZERO, TransmitterKind.BEACON, "", 500, true, new Vec3(8, 64, 0), 0L));
		List<GpsEntry> selected = GpsSelection.select(entries, Level.OVERWORLD, new Vec3(0, 64, 0), own, 32);
		assertEquals(1, selected.size());
		assertEquals(other, selected.getFirst().ship().orElseThrow());
	}

	@Test
	void namesAreSanitized() {
		// Comme le filtre vanilla des textes (enclumes, panneaux) : seul le § est retiré, avec les caractères de contrôle.
		assertEquals("Base cAlpha", GpsNames.sanitize("  Base §cAlpha\u0007 "));
		assertEquals("Base cAlpha", GpsNames.sanitize("Base §§cAlpha"));
		String longName = "x".repeat(50);
		assertEquals(GpsNames.MAX_LENGTH, GpsNames.sanitize(longName).length(), "au plus 32 points de code");
		String emoji = "🚀".repeat(40);
		assertEquals(GpsNames.MAX_LENGTH, GpsNames.sanitize(emoji).codePointCount(0, GpsNames.sanitize(emoji).length()));
		assertEquals("", GpsNames.sanitize("\n\t "));
	}

	@Test
	void rangesAreClampedAndRounded() {
		assertEquals(500, TransmitterKind.BEACON.clampRange(510));
		assertEquals(2000, TransmitterKind.BEACON.clampRange(99_999), "portée maximale de la balise");
		assertEquals(50, TransmitterKind.BEACON.clampRange(-20), "portée minimale");
		assertEquals(2000, TransmitterKind.ANTENNA.clampRange(10_020), "portée de l'antenne bridée à 2 km");
		assertEquals(0.001 + 0.019 * 0.25, TransmitterKind.BEACON.definition().powerMW(500), 1.0e-12);
	}
}
