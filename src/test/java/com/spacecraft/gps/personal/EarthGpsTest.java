package com.spacecraft.gps.personal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.orbit.OrbitMapping;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Points GPS personnels de l'Overworld vus sur la Terre depuis l'espace ({@link EarthGps}, docs/SOCIAL_DESIGN.md §13) : projection
 * inverse exacte de la descente (et identique à la montée), points hors carte écartés, seuls les points affichés de l'Overworld,
 * décalage de tranche, grisage selon les faces dessinées par l'imposteur, plafond des points personnels du HUD.
 */
class EarthGpsTest {
	/** Disposition du jeu, ancrée hors de l'origine. */
	private static final EarthLayout GAME = EarthLayout.DEFAULT.withAnchor(1234.5, -5678.25);
	/** Terre réduite des GameTests (h = 16), ailleurs. */
	private static final EarthLayout SMALL = new EarthLayout(40.0, 100.0, -24.0, 16.0, 8.0, -300.0, 77.0);
	private static final List<EarthLayout> LAYOUTS = List.of(GAME, SMALL);
	private static final double EPS = 1.0e-9;
	/** Marge aux arêtes du cube (blocs de face) : strictement plus grande que la plus grande profondeur essayée. */
	private static final double MARGIN = 4.0;
	/** Profondeurs le long de la normale : vaisseau loin, contact, pieds enfoncés (négatif : dans la Terre). */
	private static final double[] DEPTHS = {30.0, 0.0, -0.5, -2.0, -3.0};

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	// --- Projection ---------------------------------------------------------------------------------------------------------

	/**
	 * Pour chaque face (et chaque quadrant du dessous), à 4 blocs au moins des arêtes : le point de la Terre d'un (x, z) est celui
	 * de la montée ({@link OrbitMapping#toSpace}), et la descente par ce point, de loin ou pieds enfoncés, ramène exactement en
	 * (x, z).
	 */
	@Test
	void projectionIsTheExactInverseOfTheDescent() {
		for (EarthLayout layout : LAYOUTS) {
			int checked = 0;
			for (EarthFace face : EarthFace.values()) {
				for (double[] uv : samples(layout, face)) {
					Vec3 onFace = EarthMapping.surfacePoint(layout, face, uv[0], uv[1]);
					EarthMapping.OverworldPoint map = EarthMapping.toOverworld(layout, face, onFace);
					String where = face + " (" + uv[0] + ", " + uv[1] + ") → (" + map.x() + ", " + map.z() + ")";

					EarthMapping.SurfacePoint surface = EarthGps.surface(layout, map.x(), map.z());
					assertNotNull(surface, where + " : dans la carte");
					assertEquals(face, surface.face(), where + " : même face");
					assertVec(onFace, surface.position(), where + " : même point");
					Vec3 ascent = OrbitMapping.toSpace(layout, new Vec3(map.x(), 1200.0, map.z()), Level.END).surface().position();
					assertVec(ascent, surface.position(), where + " : point de la montée");

					for (double t : DEPTHS) {
						Vec3 transit = onFace.add(face.normal().scale(t));
						EarthMapping.SurfacePoint entry = EarthMapping.entryPoint(layout, transit);
						assertEquals(face, entry.face(), where + ", profondeur " + t + " : face d'entrée");
						Vec3 arrival = OrbitMapping.toOverworld(layout, entry, Math.abs(t), Level.OVERWORLD).arrival();
						assertEquals(map.x(), arrival.x, EPS, where + ", profondeur " + t + " : x d'arrivée");
						assertEquals(map.z(), arrival.z, EPS, where + ", profondeur " + t + " : z d'arrivée");
					}
					checked++;
				}
			}
			assertEquals(5 * 9 + 4 * 9, checked, "points essayés");
		}
	}

	/**
	 * Arêtes du dessus (documentation) : un point exactement sur une arête du dessus, pieds enfoncés de 2 blocs, entre par la face
	 * voisine (écart le plus grand) ; l'arrivée reste à k × 2 blocs au plus du point, car la carte est continue sur ces arêtes.
	 * Les arêtes verticales et celles du dessous ne le sont pas (coutures de la carte) : l'arrivée peut y être très loin. C'est le
	 * comportement de la descente, que la projection ne change pas ; le panneau Navigation donne l'arrivée exacte.
	 */
	@Test
	void descentOnATopEdgeStaysWithinKTimesTheDepth() {
		double depth = 2.0;
		for (EarthLayout layout : LAYOUTS) {
			double h = layout.halfSize();
			double[][] edges = {{h, 0.0}, {-h, 0.0}, {0.0, h}, {0.0, -h}};
			for (double[] edge : edges) {
				for (double along : new double[] {-h / 2.0, 0.0, h / 2.0}) {
					double u = edge[0] != 0.0 ? edge[0] : along;
					double v = edge[1] != 0.0 ? edge[1] : along;
					Vec3 onEdge = EarthMapping.surfacePoint(layout, EarthFace.TOP, u, v);
					EarthMapping.OverworldPoint map = EarthMapping.toOverworld(layout, EarthFace.TOP, onEdge);
					EarthMapping.SurfacePoint surface = EarthGps.surface(layout, map.x(), map.z());
					assertNotNull(surface);
					assertEquals(EarthFace.TOP, surface.face(), "frontière exacte : le côté du centre");
					EarthMapping.SurfacePoint entry = EarthMapping.entryPoint(layout, onEdge.add(0.0, -depth, 0.0));
					assertTrue(entry.face() != EarthFace.TOP && entry.face() != EarthFace.BOTTOM, "entrée par la face voisine : " + entry.face());
					Vec3 arrival = OrbitMapping.toOverworld(layout, entry, depth, Level.OVERWORLD).arrival();
					double gap = Math.hypot(arrival.x - map.x(), arrival.z - map.z());
					assertTrue(gap <= layout.scale() * depth + EPS, "arête (" + u + ", " + v + ") : arrivée à " + gap + " blocs");
				}
			}
		}
	}

	/** Au-delà de 1,5 L de l'ancre, rien n'est projeté (redescendre n'y mène pas) ; le bord exact de la carte l'est. */
	@Test
	void outsideTheMapIsNotProjected() {
		for (EarthLayout layout : LAYOUTS) {
			double max = layout.mapHalfExtent();
			double[][] outside = {{max + 0.001, 0.0}, {-max - 0.001, 0.0}, {0.0, max + 0.001}, {0.0, -max - 0.001}, {max + 0.001, max + 0.001}};
			for (double[] offset : outside) {
				double x = layout.anchorX() + offset[0];
				double z = layout.anchorZ() + offset[1];
				assertNull(EarthGps.surface(layout, x, z), "hors carte : (" + x + ", " + z + ")");
				assertTrue(EarthGps.select(List.of(point(Level.OVERWORLD, x, z, true)), layout, 0, Vec3.ZERO).isEmpty(), "hors carte écarté");
			}
			double[][] border = {{max, 0.0}, {-max, 0.0}, {0.0, max}, {0.0, -max}, {max, -max}};
			for (double[] offset : border) {
				double x = layout.anchorX() + offset[0];
				double z = layout.anchorZ() + offset[1];
				assertNotNull(EarthGps.surface(layout, x, z), "bord exact : (" + x + ", " + z + ")");
				assertEquals(1, EarthGps.select(List.of(point(Level.OVERWORLD, x, z, true)), layout, 0, Vec3.ZERO).size(), "bord exact gardé");
			}
			assertNull(EarthGps.surface(layout, Double.NaN, layout.anchorZ()), "coordonnée NaN");
		}
	}

	/** Seuls les points affichés de l'Overworld sont projetés, copie gardée d'un partage comprise. */
	@Test
	void onlyShownOverworldPointsAreProjected() {
		double x = GAME.anchorX() + 100.0;
		double z = GAME.anchorZ() - 200.0;
		PersonalGps shown = point(Level.OVERWORLD, x, z, true);
		PersonalGps kept = point(Level.OVERWORLD, x + 50.0, z, false).copyFor(UUID.randomUUID(), UUID.randomUUID(), "Alice", 0L);
		List<PersonalGps> points = List.of(point(Level.NETHER, x, z, true), shown, point(Level.END, x, z, true),
			point(SpaceSliceLevels.key(0), x, z, true), point(Level.OVERWORLD, x, z + 10.0, false), kept,
			point(ResourceKey.create(Registries.DIMENSION, Level.OVERWORLD.identifier()), x, z + 20.0, true));
		assertTrue(EarthGps.projected(shown));
		assertTrue(EarthGps.projected(kept), "copie d'un partage gardée : affichée");
		assertFalse(EarthGps.projected(points.getFirst()), "Nether");
		assertFalse(EarthGps.projected(points.get(4)), "masqué au HUD");
		List<EarthGps.EarthPoint> selected = EarthGps.select(points, GAME, 0, EarthMapping.surfacePoint(GAME, EarthFace.TOP, 0.0, 0.0));
		List<UUID> ids = selected.stream().map(earth -> earth.point().id()).toList();
		assertEquals(3, ids.size(), "Overworld affiché, copie et clé égale : " + ids);
		assertTrue(ids.containsAll(List.of(shown.id(), kept.id(), points.getLast().id())));
		for (EarthGps.EarthPoint earth : selected) {
			assertEquals(EarthFace.TOP, earth.face());
		}
	}

	/** Repère de la tranche : y − 4 064·n, x et z inchangés ; distance à l'origine ; tri par distance. */
	@Test
	void positionFollowsTheSliceOffset() {
		List<PersonalGps> points = new ArrayList<>();
		double[][] offsets = {{9000.0, 0.0}, {100.0, -200.0}, {-20000.0, 20000.0}, {0.0, -12000.0}, {3000.0, 3000.0}};
		for (double[] offset : offsets) {
			points.add(point(Level.OVERWORLD, GAME.anchorX() + offset[0], GAME.anchorZ() + offset[1], true));
		}
		for (int slice : new int[] {-7, -1, 0, 1, 7}) {
			Vec3 origin = new Vec3(-1500.0, 300.0, -2500.0);
			List<EarthGps.EarthPoint> selected = EarthGps.select(points, GAME, slice, origin);
			assertEquals(points.size(), selected.size(), "tranche " + slice);
			List<EarthGps.EarthPoint> projected = EarthGps.project(points, GAME, slice, origin);
			assertEquals(points.stream().map(PersonalGps::id).toList(), projected.stream().map(earth -> earth.point().id()).toList(),
				"sans tri : l'ordre du carnet");
			assertTrue(projected.containsAll(selected) && selected.containsAll(projected), "mêmes points que la sélection triée");
			double previous = -1.0;
			for (EarthGps.EarthPoint earth : selected) {
				EarthMapping.SurfacePoint surface = EarthMapping.toEarth(GAME, earth.point().position().x, earth.point().position().z);
				assertVec(surface.position(), earth.global(), "tranche " + slice + " : point global");
				assertEquals(surface.face(), earth.face());
				assertEquals(earth.global().x, earth.position().x, 0.0, "x inchangé");
				assertEquals(earth.global().z, earth.position().z, 0.0, "z inchangé");
				assertEquals(earth.global().y - SpaceSlices.PITCH * slice, earth.position().y, EPS, "tranche " + slice + " : y local");
				assertEquals(earth.position().distanceTo(origin), earth.distance(), EPS, "distance à l'origine");
				assertTrue(earth.distance() >= previous, "tri par distance");
				previous = earth.distance();
			}
		}
	}

	// --- Grisage ------------------------------------------------------------------------------------------------------------

	/**
	 * Caché exactement quand la face n'est pas dessinée par l'imposteur ({@link EarthMapping#imposter}) pour cette caméra, dans
	 * toutes les tranches ; cas nommés au-dessus et au-dessous de la Terre.
	 */
	@Test
	void hiddenMatchesTheFacesDrawnByTheImposter() {
		SplittableRandom random = new SplittableRandom(16);
		for (EarthLayout layout : LAYOUTS) {
			double spread = layout.halfSize() * 4.0;
			int compared = 0;
			int hiddenSeen = 0;
			while (compared < 10_000) {
				int slice = random.nextInt(-7, 8);
				double camX = layout.centerX() + random.nextDouble(-spread, spread);
				double globalY = layout.centerY() + random.nextDouble(-spread, spread);
				double camZ = layout.centerZ() + random.nextDouble(-spread, spread);
				if (layout.contains(camX, globalY, camZ)) {
					continue;
				}
				double camY = SpaceSlices.toLocalY(slice, globalY);
				EarthMapping.Imposter imposter = EarthMapping.imposter(layout, slice, camX, camY, camZ, 1024.0);
				assertNotNull(imposter, "caméra hors du cube");
				for (EarthFace face : EarthFace.values()) {
					boolean hidden = EarthGps.hidden(layout, face, slice, camX, camY, camZ);
					assertEquals(!imposter.isVisible(face), hidden, face + " vue de (" + camX + ", " + globalY + ", " + camZ + "), tranche " + slice);
					hiddenSeen += hidden ? 1 : 0;
				}
				compared++;
			}
			assertTrue(hiddenSeen > 10_000 && hiddenSeen < 60_000, "faces cachées et visibles : " + hiddenSeen);

			double h = layout.halfSize();
			assertTrue(EarthGps.hidden(layout, EarthFace.TOP, 0, layout.centerX(), layout.centerY() - h - 100.0, layout.centerZ()),
				"sous le dessous : le dessus est caché");
			assertFalse(EarthGps.hidden(layout, EarthFace.BOTTOM, 0, layout.centerX(), layout.centerY() - h - 100.0, layout.centerZ()));
			assertFalse(EarthGps.hidden(layout, EarthFace.TOP, 0, layout.centerX(), layout.centerY() + h + 100.0, layout.centerZ()),
				"au-dessus du dessus : visible");
			assertTrue(EarthGps.hidden(layout, EarthFace.TOP, 0, layout.centerX(), layout.centerY() + h, layout.centerZ()),
				"dans le plan du dessus : pas strictement devant");
			assertFalse(EarthGps.hidden(layout, EarthFace.TOP, 1, layout.centerX(), layout.centerY() + h + 100.0 - SpaceSlices.PITCH, layout.centerZ()),
				"depuis la tranche +1, au même Y global");
			assertTrue(EarthGps.hidden(layout, EarthFace.EAST, 0, layout.centerX() - h - 50.0, layout.centerY(), layout.centerZ()),
				"à l'ouest : la face est est cachée");
		}
	}

	// --- Plafond ------------------------------------------------------------------------------------------------------------

	/** Les 32 plus proches toutes sortes confondues ; tout est gardé sous le plafond ; égalités dans l'ordre des listes. */
	@Test
	void capKeepsTheNearestOfBothKinds() {
		Vec3 origin = new Vec3(10.0, -20.0, 30.0);
		List<GpsMarkersPayload.Marker> personal = new ArrayList<>();
		for (int i = 19; i >= 0; i--) {
			personal.add(marker("p" + i, origin.add(2 * i + 1, 0.0, 0.0)));
		}
		List<EarthGps.EarthPoint> earth = new ArrayList<>();
		for (int j = 0; j < 40; j++) {
			earth.add(earthPoint("e" + j, origin.add(0.0, 0.0, 2 * j)));
		}
		EarthGps.Capped capped = EarthGps.cap(personal, earth, origin, 32);
		assertEquals(16, capped.personal().size(), "personnels gardés : distances impaires jusqu'à 31");
		assertEquals(16, capped.earth().size(), "points de la Terre gardés : distances paires jusqu'à 30");
		for (int i = 0; i < 16; i++) {
			assertEquals("p" + i, capped.personal().get(i).label(), "personnels du plus proche au plus loin");
			assertEquals("e" + i, capped.earth().get(i).point().name(), "points de la Terre du plus proche au plus loin");
		}

		EarthGps.Capped all = EarthGps.cap(personal.subList(0, 5), earth.subList(0, 10), origin, 32);
		assertEquals(5, all.personal().size(), "sous le plafond : tout est gardé");
		assertEquals(10, all.earth().size());
		EarthGps.Capped none = EarthGps.cap(personal, earth, origin, 0);
		assertTrue(none.personal().isEmpty() && none.earth().isEmpty(), "plafond nul");

		List<GpsMarkersPayload.Marker> tiedPersonal = List.of(marker("a", origin.add(5.0, 0.0, 0.0)), marker("b", origin.add(0.0, 5.0, 0.0)),
			marker("c", origin.add(0.0, 0.0, 5.0)));
		List<EarthGps.EarthPoint> tiedEarth = List.of(earthPoint("x", origin.add(-5.0, 0.0, 0.0)), earthPoint("y", origin.add(0.0, -5.0, 0.0)),
			earthPoint("z", origin.add(0.0, 0.0, -5.0)));
		EarthGps.Capped tied = EarthGps.cap(tiedPersonal, tiedEarth, origin, 4);
		assertEquals(List.of("a", "b", "c"), tied.personal().stream().map(GpsMarkersPayload.Marker::label).toList(), "égalités : personnels d'abord");
		assertEquals(List.of("x"), tied.earth().stream().map(point -> point.point().name()).toList(), "égalités : ordre des listes");
		assertSame(tiedEarth.getFirst(), tied.earth().getFirst(), "même instance rendue");
	}

	// --- Outils -------------------------------------------------------------------------------------------------------------

	/**
	 * Points (u, v) essayés sur une face, à {@link #MARGIN} blocs au moins des arêtes du cube : la grille {−(h−4), 0, h−4}² ; sous la
	 * Terre, dans chaque quadrant (u et v de chaque signe, loin aussi de ses coutures u = 0 et v = 0), la grille
	 * {4, h/2, h−4}² au signe du quadrant.
	 */
	private static List<double[]> samples(EarthLayout layout, EarthFace face) {
		double h = layout.halfSize();
		List<double[]> samples = new ArrayList<>();
		if (face != EarthFace.BOTTOM) {
			double[] values = {-(h - MARGIN), 0.0, h - MARGIN};
			for (double u : values) {
				for (double v : values) {
					samples.add(new double[] {u, v});
				}
			}
			return samples;
		}
		double[] values = {MARGIN, h / 2.0, h - MARGIN};
		for (int su = -1; su <= 1; su += 2) {
			for (int sv = -1; sv <= 1; sv += 2) {
				for (double u : values) {
					for (double v : values) {
						samples.add(new double[] {su * u, sv * v});
					}
				}
			}
		}
		return samples;
	}

	private static PersonalGps point(ResourceKey<Level> dimension, double x, double z, boolean shown) {
		return new PersonalGps(UUID.randomUUID(), "Base", "", dimension, new Vec3(x, 64.0, z), GpsCoordinates.DEFAULT_COLOR, shown, 0L, Optional.empty(),
			Optional.empty());
	}

	private static GpsMarkersPayload.Marker marker(String label, Vec3 position) {
		return new GpsMarkersPayload.Marker(label.hashCode(), GpsMarkersPayload.MarkerKind.PERSONAL, 0xFF5555, label, position, Optional.empty(), Vec3.ZERO);
	}

	private static EarthGps.EarthPoint earthPoint(String name, Vec3 position) {
		PersonalGps point = new PersonalGps(UUID.randomUUID(), name, "", Level.OVERWORLD, Vec3.ZERO, GpsCoordinates.DEFAULT_COLOR, true, 0L,
			Optional.empty(), Optional.empty());
		return new EarthGps.EarthPoint(point, EarthFace.TOP, position, position, Double.NaN);
	}

	private static void assertVec(Vec3 expected, Vec3 actual, String what) {
		assertTrue(expected.distanceTo(actual) <= EPS, what + " : " + actual + " ≠ " + expected);
	}
}
