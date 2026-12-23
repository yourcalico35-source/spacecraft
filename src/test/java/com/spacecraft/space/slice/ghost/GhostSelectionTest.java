package com.spacecraft.space.slice.ghost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.ClassReferences;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Sélection des fantômes de la tranche voisine (P6C_DESIGN §J, étape 12) : observateur concerné (R_g de part et d'autre d'une
 * frontière, tranches extrêmes qui voient la boucle verticale), bande des candidats (distance signée, bande morte comprise), portée de suivi vanilla
 * ({@code min(portée du type, vue × 16)}), exclusions, plafond et tri par distance dans le repère de l'observateur. Sans
 * amorçage de Minecraft : noyau pur.
 */
class GhostSelectionTest {
	private static final SpaceSlices.Range RANGE = SpaceSlices.DEFAULT_RANGE;
	private static final int R = GhostSettings.DEFAULT_RADIUS;
	/** Portée de suivi d'un vaisseau (16 chunks) et d'un joueur (32 chunks), échelle 100 %. */
	private static final double SHIP_RANGE = 16 * 16;
	private static final double PLAYER_RANGE = 32 * 16;

	@Test
	void decisionD6() {
		assertEquals(256, GhostSettings.DEFAULT_RADIUS);
		assertEquals(128, GhostSettings.MIN_RADIUS);
		assertEquals(512, GhostSettings.MAX_RADIUS);
		assertEquals(16, GhostSettings.MAX_SHIPS);
		assertEquals(16, GhostSettings.MAX_PLAYERS);
		assertEquals(128, GhostSettings.clampRadius(10));
		assertEquals(512, GhostSettings.clampRadius(4000));
		assertEquals(300, GhostSettings.clampRadius(300));
		assertTrue(GhostSettings.MAX_CONTENTS_BYTES <= GhostSettings.BURST_BYTES, "un contenu permis doit tenir dans la réserve de jetons");
	}

	@Test
	void observerNearABoundarySeesTheNeighbourSlice() {
		assertEquals(1, GhostSelection.neighbourSide(1900, R, RANGE, 0), "132 blocs sous la frontière haute");
		assertEquals(0, GhostSelection.neighbourSide(1700, R, RANGE, 0), "332 blocs : trop loin");
		assertEquals(1, GhostSelection.neighbourSide(SpaceSlices.HALF_PITCH - R, R, RANGE, 0), "à R_g pile");
		assertEquals(0, GhostSelection.neighbourSide(Math.nextDown((double) SpaceSlices.HALF_PITCH - R), R, RANGE, 0));
		assertEquals(1, GhostSelection.neighbourSide(2040, R, RANGE, 0), "dans la bande morte, au-delà de sa frontière");
		assertEquals(-1, GhostSelection.neighbourSide(-1900, R, RANGE, 3), "frontière basse");
		assertEquals(-1, GhostSelection.neighbourSide(-2040, R, RANGE, 3));
		assertEquals(0, GhostSelection.neighbourSide(0, R, RANGE, 0), "milieu de la tranche");
		assertEquals(0, GhostSelection.neighbourSide(1900, 128, RANGE, 0), "rayon réduit");
		assertEquals(1, GhostSelection.neighbourSide(1600, 512, RANGE, 0), "rayon maximal");
		assertEquals(1, GhostSelection.neighbourSide(1900, R, RANGE, RANGE.highest()), "+7 : la boucle au-dessus (−7)");
		assertEquals(-1, GhostSelection.neighbourSide(-1900, R, RANGE, RANGE.lowest()), "−7 : la boucle au-dessous (+7)");
		assertEquals(-1, GhostSelection.neighbourSide(-1900, R, RANGE, RANGE.highest()));
		assertEquals(0, GhostSelection.neighbourSide(1900, R, RANGE, 99), "tranche absente");
		assertEquals(0, GhostSelection.neighbourSide(1900, R, new SpaceSlices.Range(0, 0), 0), "une seule tranche : aucune voisine");
		assertEquals(-1, GhostSelection.neighbourSide(-1900, R, new SpaceSlices.Range(0, 1), 0), "deux tranches : 1 au-dessous (boucle)");
	}

	/**
	 * Borne de l'autre côté de la frontière : un joueur qui ne change pas de tranche (spectateur, passager d'un véhicule vanilla)
	 * et dérive loin au-delà n'observe rien ; une entité qui dérive loin au-delà de sa frontière n'est pas candidate.
	 */
	@Test
	void observersAndCandidatesFarBeyondTheirBoundaryAreIgnored() {
		assertEquals(32, GhostSelection.BEYOND_MARGIN, "bande morte de passage");
		assertEquals(-1, GhostSelection.neighbourSide(-2040, R, RANGE, -7), "bande morte : observateur");
		assertEquals(-1, GhostSelection.neighbourSide(-2032 - R - 32, R, RANGE, -7), "à R_g + 32 au-delà : encore");
		assertEquals(0, GhostSelection.neighbourSide(Math.nextDown(-2032.0 - R - 32), R, RANGE, -7), "au-delà : plus rien");
		assertEquals(0, GhostSelection.neighbourSide(-50_000, R, RANGE, -7), "spectateur à des kilomètres sous la −7 : aucune bande de la +7");
		assertEquals(0, GhostSelection.neighbourSide(50_000, R, RANGE, 3), "ni au-dessus d'une autre tranche");
		assertEquals(1, GhostSelection.neighbourSide(2100, R, RANGE, 3), "68 blocs au-delà : encore");
		assertFalse(GhostSelection.inBand(1, -50_000, -49_990, R), "candidat qui dérive loin sous sa frontière basse");
		assertFalse(GhostSelection.inBand(-1, 49_990, 50_000, R), "… ou loin au-dessus de sa frontière haute");
		assertTrue(GhostSelection.inBand(1, -2400, -1800, R), "grand vaisseau à cheval sur la frontière : compte");
		assertTrue(GhostSelection.inBand(1, -2330, -2320, R), "bout haut à 288 blocs au-delà (R_g + 32) : compte");
		assertFalse(GhostSelection.inBand(1, -2340, -2330, R), "bout haut à 298 blocs au-delà : non");
	}

	@Test
	void candidatesMustBeNearTheSameBoundaryOnTheirSide() {
		assertTrue(GhostSelection.inBand(1, -1950, -1940, R), "82 blocs au-dessus de la frontière basse de la tranche du dessus");
		assertFalse(GhostSelection.inBand(1, -1700, -1690, R), "332 blocs");
		assertTrue(GhostSelection.inBand(1, -2040, -2030, R), "encore sous sa frontière (bande morte) : distance signée");
		assertTrue(GhostSelection.inBand(1, -1800, 400, R), "grand vaisseau : le bas compte");
		assertTrue(GhostSelection.inBand(-1, 1700, 1950, R), "tranche du dessous : le haut compte");
		assertFalse(GhostSelection.inBand(-1, 1500, 1700, R));
		assertFalse(GhostSelection.inBand(1, 1900, 1910, R), "proche de l'autre frontière de sa tranche : pas celle qu'on partage");
	}

	@Test
	void vanillaTrackingRangeIsRespected() {
		assertEquals(128.0, GhostSelection.visibleRange(SHIP_RANGE, 8), "vue de 8 chunks");
		assertEquals(256.0, GhostSelection.visibleRange(SHIP_RANGE, 32), "portée du vaisseau");
		assertEquals(512.0, GhostSelection.visibleRange(PLAYER_RANGE, 32), "portée du joueur");
		List<GhostSelection.Candidate<String>> candidates = List.of(
			ship("in", 120, 0, -1950),
			ship("out", 0, 130, -1950),
			ship("edge", 128, 0, -1950),
			new GhostSelection.Candidate<>("player", 0, 200, -1950, -1948.2, PLAYER_RANGE, true));
		assertEquals(List.of("in", "edge"), GhostSelection.select(0, 1900, 0, 1, 8, R, 16, candidates), "vue de 8 chunks : 128 blocs");
		assertEquals(List.of("in", "edge", "out", "player"), GhostSelection.select(0, 1900, 0, 1, 32, R, 16, candidates),
			"vue de 32 chunks, les plus proches d'abord");
		List<GhostSelection.Candidate<String>> far = List.of(ship("ship", 250, 0, -1950), ship("beyond", 260, 0, -1950),
			new GhostSelection.Candidate<>("player", 300, 0, -1950, -1948.2, PLAYER_RANGE, true));
		assertEquals(List.of("ship", "player"), GhostSelection.select(0, 1900, 0, 1, 32, R, 16, far), "vaisseau : 16 chunks au plus");
	}

	@Test
	void hiddenCandidatesAndOutOfBandOnesAreExcluded() {
		List<GhostSelection.Candidate<String>> candidates = List.of(
			ship("visible", 10, 0, -1950),
			new GhostSelection.Candidate<>("spectator", 5, 0, -1950, -1948.2, PLAYER_RANGE, false),
			ship("far-above", 0, 0, -1500));
		assertEquals(List.of("visible"), GhostSelection.select(0, 1900, 0, 1, 16, R, 16, candidates));
		assertEquals(List.of(), GhostSelection.select(0, 1900, 0, 0, 16, R, 16, candidates), "pas de voisine");
		assertEquals(List.of(), GhostSelection.select(0, 1900, 0, 1, 16, R, 0, candidates), "plafond nul");
	}

	@Test
	void nearestFirstInTheObserverFrameAndCapped() {
		// Observateur à y = 1 900 de la tranche 0 ; candidats de la tranche 1 convertis à y + 4 064.
		List<GhostSelection.Candidate<String>> three = List.of(
			ship("B", 0, 0, -1800),
			ship("C", 100, 0, -2030),
			ship("A", 0, 0, -2030));
		assertEquals(List.of("A", "C", "B"), GhostSelection.select(0, 1900, 0, 1, 16, R, 16, three),
			"A : 134 blocs au-dessus ; C : même hauteur à 100 blocs ; B : 364 blocs au-dessus");
		List<GhostSelection.Candidate<String>> many = new ArrayList<>();
		for (int i = 20; i >= 1; i--) {
			many.add(ship("s" + i, i * 5, 0, -2000));
		}
		List<String> selected = GhostSelection.select(0, 1990, 0, 1, 16, R, GhostSettings.MAX_SHIPS, many);
		assertEquals(16, selected.size(), "plafond de 16");
		for (int i = 0; i < 16; i++) {
			assertEquals("s" + (i + 1), selected.get(i), "les plus proches d'abord");
		}
		List<GhostSelection.Candidate<String>> ties = List.of(ship("first", 10, 0, -2000), ship("second", 0, 10, -2000), ship("third", -10, 0, -2000));
		assertEquals(List.of("first", "second"), GhostSelection.select(0, 1990, 0, 1, 16, R, 2, ties), "égalité : ordre des candidats");
	}

	/**
	 * Boucle verticale : un observateur au bas de −7 voit la tranche +7 au-dessous ; un candidat de +7 près de son plafond est
	 * ramené 4 064 blocs plus bas (et, en sens inverse, un candidat de −7 près de son fond, 4 064 plus haut, vu du haut de +7).
	 */
	@Test
	void extremeSlicesSeeEachOtherThroughTheLoop() {
		int side = GhostSelection.neighbourSide(-1990, R, RANGE, -7);
		assertEquals(-1, side);
		assertEquals(7, RANGE.neighbour(-7, side), "voisine du dessous de −7 : +7");
		List<GhostSelection.Candidate<String>> fromTop = List.of(ship("seam", 0, 0, 1990), ship("low", 0, 0, -1990));
		assertEquals(List.of("seam"), GhostSelection.select(0, -1990, 0, side, 16, R, 16, fromTop),
			"seul le candidat près du plafond de +7 (le fond de +7 est loin de cette frontière)");
		assertEquals(-2074.0, RANGE.toNeighbourY(7, -7, 1990.0), 1e-9, "repère de l'observateur : 4 064 plus bas");
		int up = GhostSelection.neighbourSide(1990, R, RANGE, 7);
		assertEquals(1, up);
		assertEquals(-7, RANGE.neighbour(7, up), "voisine du dessus de +7 : −7");
		List<GhostSelection.Candidate<String>> fromBottom = List.of(ship("seam", 0, 0, -2000), ship("high", 0, 0, 1980));
		assertEquals(List.of("seam"), GhostSelection.select(0, 1990, 0, up, 16, R, 16, fromBottom));
		assertEquals(2064.0, RANGE.toNeighbourY(-7, 7, -2000.0), 1e-9, "repère de l'observateur : 4 064 plus haut");
	}

	@Test
	void observerBelowSeesTheSliceUnderneath() {
		// Observateur à y = −1 950 de la tranche 2 ; candidat de la tranche 1 à y 1 990 (converti : −2 074).
		List<GhostSelection.Candidate<String>> below = List.of(ship("under", 0, 0, 1980), ship("high", 0, 0, 1500));
		assertEquals(List.of("under"), GhostSelection.select(0, -1950, 0, -1, 16, R, 16, below));
		assertEquals(-2074.0, SpaceSlices.convertY(1, 2, 1990.0), 1e-9, "décalage de −4 064 vers la tranche du dessus");
		assertEquals(2114.0, SpaceSlices.convertY(1, 0, -1950.0), 1e-9, "décalage de +4 064 vers la tranche du dessous");
	}

	@Test
	void selectionKernelIsPure() {
		Set<String> found = ClassReferences.minecraftClasses(GhostSelection.class, GhostSettings.class);
		assertTrue(found.isEmpty(), "classes Minecraft citées : " + found);
	}

	/** Vaisseau de 10 blocs de haut, à la position horizontale donnée, bas de sa boîte à {@code minY} (repère de sa tranche). */
	private static GhostSelection.Candidate<String> ship(String name, double x, double z, double minY) {
		return new GhostSelection.Candidate<>(name, x, z, minY, minY + 10, SHIP_RANGE, true);
	}
}
