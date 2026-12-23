package com.spacecraft.space.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.ClassReferences;
import com.spacecraft.space.earth.EarthMapping.Imposter;
import com.spacecraft.space.earth.EarthMapping.OverworldPoint;
import com.spacecraft.space.earth.EarthMapping.SurfacePoint;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Intersectiond;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Vector2d;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Correspondance Terre ↔ Overworld et géométrie du cube (P6C_DESIGN §B, §H, étape 1) : repères et rotations R_f,
 * allers-retours à 1e-9, formules du plan, continuité sur les arêtes du dessus, bornage, face d'entrée et pénétration,
 * distances, rayon-boîte, imposteur. Sans amorçage de Minecraft : ces noyaux sont purs.
 */
class EarthMappingTest {
	/** Disposition du jeu, ancrée hors de l'origine. */
	private static final EarthLayout GAME = EarthLayout.DEFAULT.withAnchor(1234.5, -5678.25);
	/** Terre réduite des GameTests (h = 16), ailleurs : les formules ne dépendent pas des constantes du jeu. */
	private static final EarthLayout SMALL = new EarthLayout(40.0, 100.0, -24.0, 16.0, 8.0, -300.0, 77.0);
	private static final List<EarthLayout> LAYOUTS = List.of(GAME, SMALL);
	private static final double EPS = 1.0e-9;
	private static final int SAMPLES = 10_000;
	private static final Vec3 X = new Vec3(1, 0, 0);
	private static final Vec3 Y = new Vec3(0, 1, 0);
	private static final Vec3 Z = new Vec3(0, 0, 1);

	// --- Repères et rotations ---------------------------------------------------------------------------------------

	@Test
	void faceFramesAreThoseOfThePlan() {
		assertFrame(EarthFace.TOP, Y, X, Z);
		assertFrame(EarthFace.EAST, X, Y.reverse(), Z);
		assertFrame(EarthFace.WEST, X.reverse(), Y, Z);
		assertFrame(EarthFace.SOUTH, Z, X, Y.reverse());
		assertFrame(EarthFace.NORTH, Z.reverse(), X, Y);
		assertFrame(EarthFace.BOTTOM, Y.reverse(), X, Z.reverse());
		for (EarthFace face : EarthFace.values()) {
			assertVec(face.normal().reverse(), face.tangentU().cross(face.tangentV()), 0.0, face + " : t_u × t_v = −n");
			assertEquals(face, EarthFace.of(face.axis(), face.sign()));
			assertEquals(face, EarthFace.byOrdinal(face.ordinal()));
		}
		assertNull(EarthFace.byOrdinal(6));
		assertNull(EarthFace.byOrdinal(-1));
	}

	@Test
	void rotationIsProperAndMapsTheFaceFrameToTheOverworldAxes() {
		SplittableRandom random = new SplittableRandom(1);
		for (EarthFace face : EarthFace.values()) {
			Matrix3dc r = face.toOverworld();
			assertEquals(1.0, r.determinant(), 1.0e-12, face + " : det R_f");
			assertVec(Y.reverse(), apply(r, face.normal().reverse()), 1.0e-12, face + " : R_f(−n) = −Y");
			assertVec(X, apply(r, face.tangentU()), 1.0e-12, face + " : R_f·t_u = X");
			assertVec(Z, apply(r, face.tangentV()), 1.0e-12, face + " : R_f·t_v = Z");
			assertTrue(new Matrix3d(face.toSpace()).mul(r).equals(new Matrix3d(), 1.0e-12), face + " : R_fᵀ·R_f = I");
			assertTrue(new Matrix3d(r).transpose().equals(face.toSpace(), 0.0), face + " : montée = R_fᵀ");
			for (int i = 0; i < 100; i++) {
				Vector3d v = new Vector3d(random.nextDouble(-50, 50), random.nextDouble(-50, 50), random.nextDouble(-50, 50));
				Vector3d byMatrix = r.transform(new Vector3d(v));
				Vector3d byQuaternion = face.rotationToOverworld().transform(new Vector3d(v));
				assertTrue(byMatrix.equals(byQuaternion, 1.0e-12), face + " : quaternion = matrice");
				assertEquals(v.length(), byQuaternion.length(), 1.0e-12, face + " : norme conservée");
				assertTrue(face.rotationToSpace().transform(byQuaternion).equals(v, 1.0e-12), face + " : montée inverse de la descente");
			}
		}
		assertTrue(new Matrix3d(EarthFace.TOP.toOverworld()).equals(new Matrix3d(), 0.0), "R = I pour le dessus");
		// Un vaisseau qui tombe dans la face est (vers −X) descend dans l'Overworld.
		assertVec(new Vec3(0, -12, 0), apply(EarthFace.EAST.toOverworld(), new Vec3(-12, 0, 0)), 1.0e-12, "vitesse tournée vers −Y");
	}

	// --- Allers-retours ---------------------------------------------------------------------------------------------

	@Test
	void overworldToFaceAndBackAt1e9() {
		SplittableRandom random = new SplittableRandom(2);
		for (EarthLayout base : LAYOUTS) {
			int[] perFace = new int[EarthFace.values().length];
			double max = base.mapHalfExtent();
			for (int i = 0; i < SAMPLES; i++) {
				EarthLayout layout = base.withAnchor(random.nextDouble(-100_000, 100_000), random.nextDouble(-100_000, 100_000));
				double x = layout.anchorX() + random.nextDouble(-max, max);
				double z = layout.anchorZ() + random.nextDouble(-max, max);
				SurfacePoint point = EarthMapping.toEarth(layout, x, z);
				assertFalse(point.outsideMap(), "dans la carte");
				assertOnFace(layout, point);
				OverworldPoint back = EarthMapping.toOverworld(layout, point);
				assertEquals(x, back.x(), EPS, "x après aller-retour");
				assertEquals(z, back.z(), EPS, "z après aller-retour");
				perFace[point.face().ordinal()]++;
			}
			for (EarthFace face : EarthFace.values()) {
				assertTrue(perFace[face.ordinal()] > SAMPLES / 20, face + " atteinte : " + perFace[face.ordinal()]);
			}
			assertTrue(perFace[EarthFace.BOTTOM.ordinal()] > 3 * SAMPLES / 9, "les 4 coins (4/9 de la carte) vont sous la Terre");
		}
	}

	@Test
	void faceToOverworldAndBackAt1e9() {
		SplittableRandom random = new SplittableRandom(3);
		EarthFace[] faces = EarthFace.values();
		for (EarthLayout layout : LAYOUTS) {
			double h = layout.halfSize();
			for (int i = 0; i < SAMPLES; i++) {
				EarthFace face = faces[random.nextInt(faces.length)];
				Vec3 point = EarthMapping.surfacePoint(layout, face, random.nextDouble(-h, h), random.nextDouble(-h, h));
				OverworldPoint map = EarthMapping.toOverworld(layout, face, point);
				assertTrue(Math.abs(map.x() - layout.anchorX()) <= layout.mapHalfExtent() + EPS, "dans le carré 3L");
				assertTrue(Math.abs(map.z() - layout.anchorZ()) <= layout.mapHalfExtent() + EPS, "dans le carré 3L");
				SurfacePoint back = EarthMapping.toEarth(layout, map.x(), map.z());
				assertEquals(face, back.face(), "même face");
				assertVec(point, back.position(), EPS, face + " : même point");
			}
		}
	}

	/** La réécriture en coordonnées de face donne exactement la table du plan (§B). */
	@Test
	void faceFormulasAreThoseOfThePlanTable() {
		SplittableRandom random = new SplittableRandom(4);
		EarthFace[] faces = EarthFace.values();
		for (EarthLayout layout : LAYOUTS) {
			double h = layout.halfSize();
			double k = layout.scale();
			double half = 0.5 * layout.faceSpan();
			for (int i = 0; i < 2000; i++) {
				EarthFace face = faces[random.nextInt(faces.length)];
				Vec3 p = EarthMapping.surfacePoint(layout, face, random.nextDouble(-h, h), random.nextDouble(-h, h));
				double d = layout.centerY() + h - p.y;
				double a;
				double b;
				switch (face) {
					case TOP -> {
						a = k * (p.x - layout.centerX());
						b = k * (p.z - layout.centerZ());
					}
					case EAST -> {
						a = half + k * d;
						b = k * (p.z - layout.centerZ());
					}
					case WEST -> {
						a = -(half + k * d);
						b = k * (p.z - layout.centerZ());
					}
					case SOUTH -> {
						a = k * (p.x - layout.centerX());
						b = half + k * d;
					}
					case NORTH -> {
						a = k * (p.x - layout.centerX());
						b = -(half + k * d);
					}
					default -> {
						double u = p.x - layout.centerX();
						double w = layout.centerZ() - p.z;
						a = Math.signum(u) * (half + 2 * k * Math.abs(u));
						b = Math.signum(w) * (half + 2 * k * Math.abs(w));
					}
				}
				OverworldPoint map = EarthMapping.toOverworld(layout, face, p);
				assertEquals(layout.anchorX() + a, map.x(), EPS, face + " : a");
				assertEquals(layout.anchorZ() + b, map.z(), EPS, face + " : b");
			}
		}
	}

	/** Un déplacement δ dans le plan d'une face devient k·(R_f·δ) sur la carte (2k sous la Terre) : la carte suit la rotation. */
	@Test
	void mapDisplacementsFollowTheRotation() {
		SplittableRandom random = new SplittableRandom(5);
		for (EarthLayout layout : LAYOUTS) {
			double h = layout.halfSize();
			for (EarthFace face : EarthFace.values()) {
				double factor = face == EarthFace.BOTTOM ? 2.0 * layout.scale() : layout.scale();
				for (int i = 0; i < 200; i++) {
					// Loin des arêtes et de la couture du dessous.
					double u = Math.copySign(random.nextDouble(0.2 * h, 0.8 * h), random.nextDouble(-1, 1));
					double v = Math.copySign(random.nextDouble(0.2 * h, 0.8 * h), random.nextDouble(-1, 1));
					double du = random.nextDouble(-0.1 * h, 0.1 * h);
					double dv = random.nextDouble(-0.1 * h, 0.1 * h);
					OverworldPoint from = EarthMapping.toOverworld(layout, face, EarthMapping.surfacePoint(layout, face, u, v));
					OverworldPoint to = EarthMapping.toOverworld(layout, face, EarthMapping.surfacePoint(layout, face, u + du, v + dv));
					Vec3 delta = face.tangentU().scale(du).add(face.tangentV().scale(dv));
					Vec3 rotated = apply(face.toOverworld(), delta);
					assertEquals(0.0, rotated.y, 1.0e-12, face + " : le plan de la face devient horizontal");
					assertEquals(factor * rotated.x, to.x() - from.x(), EPS, face + " : Δx");
					assertEquals(factor * rotated.z, to.z() - from.z(), EPS, face + " : Δz");
				}
			}
		}
	}

	// --- Continuité et bornage --------------------------------------------------------------------------------------

	@Test
	void mappingIsContinuousOnTheFourTopEdges() {
		for (EarthLayout layout : LAYOUTS) {
			double h = layout.halfSize();
			double k = layout.scale();
			for (EarthFace side : List.of(EarthFace.EAST, EarthFace.WEST, EarthFace.SOUTH, EarthFace.NORTH)) {
				Vec3 n = side.normal();
				for (int i = 0; i <= 100; i++) {
					double t = -h + 2.0 * h * i / 100.0;
					// Point de l'arête commune au dessus et à la face latérale.
					Vec3 edge = new Vec3(layout.centerX() + h * n.x + (n.x == 0 ? t : 0),
						layout.maxY(),
						layout.centerZ() + h * n.z + (n.z == 0 ? t : 0));
					OverworldPoint fromTop = EarthMapping.toOverworld(layout, EarthFace.TOP, edge);
					OverworldPoint fromSide = EarthMapping.toOverworld(layout, side, edge);
					assertEquals(fromTop.x(), fromSide.x(), EPS, side + " : arête, x");
					assertEquals(fromTop.z(), fromSide.z(), EPS, side + " : arête, z");
					SurfacePoint back = EarthMapping.toEarth(layout, fromTop.x(), fromTop.z());
					assertEquals(EarthFace.TOP, back.face(), "frontière exacte : côté du centre");
					assertVec(edge, back.position(), EPS, "même point d'arête");
					for (double epsilon : new double[] {1.0, 1.0e-3, 1.0e-6}) {
						OverworldPoint top = EarthMapping.toOverworld(layout, EarthFace.TOP, edge.subtract(n.scale(epsilon)));
						OverworldPoint below = EarthMapping.toOverworld(layout, side, edge.subtract(0, epsilon, 0));
						assertTrue(distance(top, fromTop) <= k * epsilon + EPS, side + " : continuité côté dessus, ε = " + epsilon);
						assertTrue(distance(below, fromTop) <= k * epsilon + EPS, side + " : continuité côté latéral, ε = " + epsilon);
					}
				}
			}
		}
	}

	@Test
	void mapIsClampedWithAnOutsideFlag() {
		EarthLayout layout = GAME;
		double span = layout.faceSpan();
		double max = layout.mapHalfExtent();
		double sx = layout.anchorX();
		double sz = layout.anchorZ();
		Vec3 eastBottomEdge = new Vec3(layout.maxX(), layout.minY(), layout.centerZ());

		SurfacePoint border = EarthMapping.toEarth(layout, sx + max, sz);
		assertFalse(border.outsideMap(), "bord exact : dans la carte");
		assertEquals(EarthFace.EAST, border.face());
		assertVec(eastBottomEdge, border.position(), EPS, "bord est de la carte = bas de la face est");
		for (double beyond : new double[] {0.001, span, 1.0e7}) {
			SurfacePoint clamped = EarthMapping.toEarth(layout, sx + max + beyond, sz);
			assertTrue(clamped.outsideMap(), "hors carte de " + beyond);
			assertEquals(EarthFace.EAST, clamped.face());
			assertVec(eastBottomEdge, clamped.position(), EPS, "borné sur le bord");
		}
		SurfacePoint corner = EarthMapping.toEarth(layout, sx - 5 * span, sz + 7 * span);
		assertTrue(corner.outsideMap());
		assertEquals(EarthFace.BOTTOM, corner.face(), "coin sud-ouest au-delà de la carte : dessous");
		assertVec(new Vec3(layout.minX(), layout.minY(), layout.minZ()), corner.position(), EPS, "coin du dessous (t_v = −Z)");
		SurfacePoint nan = EarthMapping.toEarth(layout, Double.NaN, Double.NaN);
		assertTrue(nan.outsideMap(), "NaN : hors carte");
		assertVec(new Vec3(layout.centerX(), layout.maxY(), layout.centerZ()), nan.position(), 0.0, "NaN : ramené sur l'ancre");

		// Frontières exactes : côté du centre.
		assertEquals(EarthFace.TOP, EarthMapping.toEarth(layout, sx + span / 2, sz).face());
		assertEquals(EarthFace.TOP, EarthMapping.toEarth(layout, sx - span / 2, sz + span / 2).face());
		assertEquals(EarthFace.WEST, EarthMapping.toEarth(layout, sx - span / 2 - 1, sz + span / 2).face());
		assertEquals(EarthFace.NORTH, EarthMapping.toEarth(layout, sx + span / 2, sz - span / 2 - 1).face());
		assertEquals(EarthFace.BOTTOM, EarthMapping.toEarth(layout, sx + span / 2 + 1, sz + span / 2 + 1).face());
		// L'arrivée d'une montée hors carte est au-dessus du point de bord.
		Vec3 arrival = border.above(48.0);
		assertEquals(layout.maxX() + 48.0, arrival.x, EPS);
		assertTrue(EarthMapping.distanceToSurface(layout, arrival) > 47.0);
	}

	// --- Entrée dans la Terre ---------------------------------------------------------------------------------------

	@Test
	void entryFaceTakesTheLargestGapAndBreaksTiesYThenXThenZ() {
		assertEquals(EarthFace.TOP, entryFace(0, 0, 0), "centre exact");
		assertEquals(EarthFace.TOP, entryFace(5, 5, 5), "égalité des trois : Y");
		assertEquals(EarthFace.BOTTOM, entryFace(-5, -5, 5), "égalité des trois, en dessous");
		assertEquals(EarthFace.TOP, entryFace(7, 7, 3), "égalité X/Y : Y");
		assertEquals(EarthFace.BOTTOM, entryFace(3, -7, -7), "égalité Y/Z : Y");
		assertEquals(EarthFace.EAST, entryFace(7, 3, 7), "égalité X/Z : X");
		assertEquals(EarthFace.WEST, entryFace(-7, 3, -7), "égalité X/Z : X, côté négatif");
		assertEquals(EarthFace.SOUTH, entryFace(3, 2, 7));
		assertEquals(EarthFace.NORTH, entryFace(3, 2, -7));
		assertEquals(EarthFace.EAST, entryFace(1500, -1499.5, 0));
		SplittableRandom random = new SplittableRandom(6);
		for (int i = 0; i < SAMPLES; i++) {
			double[] gap = {random.nextDouble(-5000, 5000), random.nextDouble(-5000, 5000), random.nextDouble(-5000, 5000)};
			EarthFace face = entryFace(gap[0], gap[1], gap[2]);
			for (int axis = 0; axis < 3; axis++) {
				assertTrue(Math.abs(gap[face.axis()]) >= Math.abs(gap[axis]), "axe du plus grand écart");
			}
			assertEquals(Math.signum(gap[face.axis()]), face.sign(), "côté du signe");
		}
	}

	@Test
	void entryPointIsTheProjectedAndClampedCentre() {
		EarthLayout layout = GAME;
		SurfacePoint above = EarthMapping.entryPoint(layout, new Vec3(layout.centerX() + 100.5, layout.maxY() + 300, layout.centerZ() - 200.25));
		assertEquals(EarthFace.TOP, above.face());
		assertVec(new Vec3(layout.centerX() + 100.5, layout.maxY(), layout.centerZ() - 200.25), above.position(), 0.0, "projeté");
		assertFalse(above.outsideMap());
		OverworldPoint arrival = EarthMapping.toOverworld(layout, above);
		assertEquals(layout.anchorX() + 8 * 100.5, arrival.x(), EPS, "dessus au 1:8");
		assertEquals(layout.anchorZ() - 8 * 200.25, arrival.z(), EPS);

		SurfacePoint side = EarthMapping.entryPoint(layout, new Vec3(layout.centerX() + 5000, layout.centerY() + 100, layout.centerZ() + 3000));
		assertEquals(EarthFace.EAST, side.face());
		assertVec(new Vec3(layout.maxX(), layout.centerY() + 100, layout.maxZ()), side.position(), 0.0, "projeté puis borné");
		// Le point d'entrée ne dépend que du centre, pas de la profondeur atteinte.
		SurfacePoint deeper = EarthMapping.entryPoint(layout, new Vec3(layout.maxX() - 1.5, layout.centerY() + 100, layout.centerZ() + 3));
		assertEquals(EarthFace.EAST, deeper.face());
		assertEquals(layout.maxX(), deeper.position().x, 0.0);
	}

	@Test
	void boxPenetrationThroughEachFace() {
		EarthLayout layout = GAME;
		double size = 3.0;
		for (EarthFace face : EarthFace.values()) {
			Vec3 n = face.normal();
			Vec3 faceCentre = EarthMapping.surfacePoint(layout, face, 0.0, 0.0);
			for (double depth : new double[] {-5.0, 0.0, 1.999, 2.0, 2.001, 10.0}) {
				Vec3 centre = faceCentre.add(n.scale(size - depth));
				Vec3 min = centre.subtract(size, size, size);
				Vec3 max = centre.add(size, size, size);
				assertEquals(depth, EarthMapping.penetration(layout, face, min, max), 1.0e-9, face + " : profondeur " + depth);
				assertEquals(face, EarthMapping.entryFace(layout, centre));
				assertEquals(depth, EarthMapping.penetration(layout, min, max), 1.0e-9, face + " : face d'entrée du centre");
				assertEquals(depth >= 2.0, EarthMapping.entersEarth(layout, min, max), face + " : déclencheur à " + depth);
			}
		}
		// Égalité exacte au seuil de 2 blocs : déclenche ; touche sans pénétrer : 0.
		Vec3 min = new Vec3(layout.centerX() - 4, layout.maxY() - 2, layout.centerZ() - 4);
		Vec3 max = new Vec3(layout.centerX() + 4, layout.maxY() + 30, layout.centerZ() + 4);
		assertEquals(2.0, EarthMapping.penetration(layout, min, max), 0.0);
		assertTrue(EarthMapping.entersEarth(layout, min, max));
		assertEquals(0.0, EarthMapping.penetration(layout, new Vec3(min.x, layout.maxY(), min.z), max), 0.0, "contact sans pénétration");
	}

	@Test
	void penetrationNeedsTheBoxToOverlapTheFace() {
		EarthLayout layout = GAME;
		// Boîte qui descend sous le plan du dessus mais à côté du cube : elle ne fait que toucher l'arête est.
		Vec3 min = new Vec3(layout.maxX(), layout.maxY() - 10, layout.centerZ());
		Vec3 max = new Vec3(layout.maxX() + 20, layout.maxY() + 10, layout.centerZ() + 20);
		assertEquals(Double.NEGATIVE_INFINITY, EarthMapping.penetration(layout, EarthFace.TOP, min, max), "contact d'arête : pas d'entrée");
		Vec3 overlapping = new Vec3(layout.maxX() - 0.001, min.y, min.z);
		assertEquals(10.0, EarthMapping.penetration(layout, EarthFace.TOP, overlapping, max), 1.0e-12, "recouvrement de 1 mm");
		assertEquals(Double.NEGATIVE_INFINITY, EarthMapping.penetration(layout, EarthFace.TOP,
			new Vec3(layout.centerX(), layout.maxY() - 3, layout.maxZ() + 1), new Vec3(layout.centerX() + 2, layout.maxY() + 3, layout.maxZ() + 5)));
	}

	// --- Distances et rayon -----------------------------------------------------------------------------------------

	@Test
	void signedDistanceToTheSurfaceAndBoxDistance() {
		EarthLayout layout = GAME;
		double h = layout.halfSize();
		double cx = layout.centerX();
		double cy = layout.centerY();
		double cz = layout.centerZ();
		assertEquals(-h, EarthMapping.distanceToSurface(layout, cx, cy, cz), 0.0, "centre");
		assertEquals(0.0, EarthMapping.distanceToSurface(layout, cx + 3, layout.maxY(), cz), 0.0, "sur le dessus");
		assertEquals(10.0, EarthMapping.distanceToSurface(layout, cx + 3, layout.maxY() + 10, cz), 0.0);
		assertEquals(-1.0, EarthMapping.distanceToSurface(layout, cx + 3, layout.maxY() - 1, cz), 0.0, "dedans");
		assertEquals(5.0, EarthMapping.distanceToSurface(layout, layout.maxX() + 3, layout.maxY() + 4, cz), 1.0e-12, "près d'une arête");
		// Départ (0, 1100, 0) : vue en coin à ~1,56 km (§A).
		assertEquals(1563.0, EarthMapping.distanceToSurface(layout, 0, 1100, 0), 0.5);

		Vec3 size = new Vec3(4, 4, 4);
		Vec3 above = new Vec3(cx, layout.maxY() + 7 + 4, cz);
		assertEquals(7.0, EarthMapping.distance(layout, above.subtract(size), above.add(size)), 1.0e-12);
		Vec3 touching = new Vec3(cx, layout.maxY() + 4, cz);
		assertEquals(0.0, EarthMapping.distance(layout, touching.subtract(size), touching.add(size)), 0.0);
		Vec3 inside = new Vec3(cx, cy, cz);
		assertEquals(0.0, EarthMapping.distance(layout, inside.subtract(size), inside.add(size)), 0.0);
		Vec3 diagonal = new Vec3(layout.maxX() + 3 + 4, layout.maxY() + 4 + 4, cz);
		assertEquals(5.0, EarthMapping.distance(layout, diagonal.subtract(size), diagonal.add(size)), 1.0e-12);
	}

	@Test
	void rayAgainstTheCube() {
		EarthLayout layout = GAME;
		double cx = layout.centerX();
		double cz = layout.centerZ();
		double top = layout.maxY();
		assertEquals(100.0, EarthMapping.rayDistance(layout, cx, top + 100, cz, 0, -1, 0), 1.0e-12, "droit vers le bas");
		assertEquals(50.0, EarthMapping.rayDistance(layout, cx, top + 100, cz, 0, -2, 0), 1.0e-12, "en unités de |d|");
		assertEquals(0.0, EarthMapping.rayDistance(layout, cx, layout.centerY(), cz, 1, 0, 0), 0.0, "origine dedans");
		assertEquals(Double.POSITIVE_INFINITY, EarthMapping.rayDistance(layout, cx, top + 100, cz, 0, 1, 0), "s'éloigne");
		assertEquals(Double.POSITIVE_INFINITY, EarthMapping.rayDistance(layout, cx, top + 1, cz, 1, 0, 0), "parallèle au-dessus");
		assertEquals(Double.POSITIVE_INFINITY, EarthMapping.rayDistance(layout, cx, top + 100, cz, 0, 0, 0), "direction nulle dehors");
		assertEquals(Double.POSITIVE_INFINITY, EarthMapping.rayDistance(layout, cx, Double.NaN, cz, 0, -1, 0), "NaN");
		assertEquals(30.0, EarthMapping.rayDistance(layout, layout.minX() - 30, top, cz, 1, 0, 0), 1.0e-12, "rase le dessus (cube fermé)");
		assertEquals(10.0, EarthMapping.rayDistance(layout, layout.maxX() + 10, top - 10, cz, -1, 1, 0), 1.0e-12, "ne touche que l'arête");
		assertEquals(Double.POSITIVE_INFINITY, EarthMapping.rayDistance(layout, layout.maxX() + 10, top - 9.999, cz, -1, 1, 0), "passe au ras de l'arête");
		Vec3 start = new Vec3(0, 1100, 0);
		double towardsCentre = EarthMapping.rayDistance(layout, start, new Vec3(cx, layout.centerY(), cz).subtract(start));
		assertTrue(towardsCentre > 0.0 && towardsCentre < 1.0, "depuis le départ, la surface avant le centre : " + towardsCentre);

		// Rayons au hasard : comparaison avec l'intersection rayon-boîte de JOML.
		SplittableRandom random = new SplittableRandom(8);
		Vector2d joml = new Vector2d();
		int hits = 0;
		for (int i = 0; i < SAMPLES; i++) {
			double ox = cx + random.nextDouble(-5000, 5000);
			double oy = layout.centerY() + random.nextDouble(-5000, 5000);
			double oz = cz + random.nextDouble(-5000, 5000);
			double dx;
			double dy;
			double dz;
			if (random.nextBoolean()) {
				dx = cx + random.nextDouble(-1100, 1100) - ox;
				dy = layout.centerY() + random.nextDouble(-1100, 1100) - oy;
				dz = cz + random.nextDouble(-1100, 1100) - oz;
			} else {
				dx = random.nextDouble(-1, 1);
				dy = random.nextDouble(-1, 1);
				dz = random.nextDouble(-1, 1);
			}
			double t = EarthMapping.rayDistance(layout, ox, oy, oz, dx, dy, dz);
			boolean expectedHit = Intersectiond.intersectRayAab(ox, oy, oz, dx, dy, dz, layout.minX(), layout.minY(), layout.minZ(),
				layout.maxX(), layout.maxY(), layout.maxZ(), joml);
			assertEquals(expectedHit, t != Double.POSITIVE_INFINITY, "touché comme JOML");
			if (expectedHit) {
				hits++;
				assertEquals(Math.max(0.0, joml.x), t, 1.0e-9 * Math.max(1.0, t), "même distance que JOML");
				if (t > 0.0) {
					assertEquals(0.0, EarthMapping.distanceToSurface(layout, ox + t * dx, oy + t * dy, oz + t * dz), 1.0e-6, "premier contact sur la surface");
				}
			}
		}
		assertTrue(hits > SAMPLES / 4, "assez de rayons touchent : " + hits);
	}

	/**
	 * Masquage par la Terre (étape 13) : un point derrière l'arête du dessus vu depuis le pied de la face est, le même point vu
	 * d'au-dessus, un point devant la face, un point dans le cube ; caméra dans le cube ; décalage de tranche ; segments au
	 * hasard comparés à un échantillonnage du segment.
	 */
	@Test
	void earthHidesWhatIsBehindItAlongTheSegment() {
		EarthLayout layout = GAME;
		double z = layout.centerZ();
		double east = layout.maxX();
		double top = layout.maxY();
		// Caméra 20 blocs devant la face est, 30 sous son arête du haut ; vaisseau 48 au-dessus du dessus, 76 en retrait de l'arête.
		assertTrue(EarthMapping.hides(layout, 0, east + 20, top - 30, z, east - 76, top + 48, z), "derrière l'arête");
		assertFalse(EarthMapping.hides(layout, 0, east + 20, top + 88, z, east - 76, top + 48, z), "vu d'au-dessus de l'arête");
		assertFalse(EarthMapping.hides(layout, 0, east + 20, top - 30, z, east + 10, top - 40, z), "devant la face");
		assertTrue(EarthMapping.hides(layout, 0, east + 20, top - 30, z, east - 5, top - 30, z), "dans le cube");
		assertFalse(EarthMapping.hides(layout, 0, east - 5, top - 30, z, east + 50, top - 30, z), "caméra dans le cube : rien de dessiné");
		assertFalse(EarthMapping.hides(layout, 0, east + 20, top - 30, z, east + 20, top - 30, z), "point confondu avec la caméra");
		// Tranche +1 : même scène, y locaux rebasés de −4 064 ; lue sans décalage, la Terre serait 4 km plus haut et ne masque rien.
		double shift = SpaceSlices.PITCH;
		assertTrue(EarthMapping.hides(layout, 1, east + 20, top - 30 - shift, z, east - 76, top + 48 - shift, z), "décalage de tranche");
		assertFalse(EarthMapping.hides(layout, 0, east + 20, top - 30 - shift, z, east - 76, top + 48 - shift, z), "sans décalage");

		SplittableRandom random = new SplittableRandom(13);
		int hidden = 0;
		for (int i = 0; i < 4000; i++) {
			double cx = layout.centerX() + random.nextDouble(-1500, 1500);
			double cy = layout.centerY() + random.nextDouble(-1500, 1500);
			double cz = layout.centerZ() + random.nextDouble(-1500, 1500);
			double px = layout.centerX() + random.nextDouble(-1500, 1500);
			double py = layout.centerY() + random.nextDouble(-1500, 1500);
			double pz = layout.centerZ() + random.nextDouble(-1500, 1500);
			boolean cameraOutside = EarthMapping.distanceToSurface(layout, cx, cy, cz) > 0.0;
			boolean crosses = false;
			for (int k = 1; k <= 400 && cameraOutside && !crosses; k++) {
				double t = k / 400.0;
				crosses = EarthMapping.distanceToSurface(layout, cx + t * (px - cx), cy + t * (py - cy), cz + t * (pz - cz)) < -1.0e-3;
			}
			boolean result = EarthMapping.hides(layout, 0, cx, cy, cz, px, py, pz);
			if (crosses) {
				assertTrue(result, "segment qui entre dans le cube : masqué");
				hidden++;
			} else if (!cameraOutside) {
				assertFalse(result, "caméra dans le cube : jamais masqué");
			}
		}
		assertTrue(hidden > 400, "assez de segments masqués : " + hidden);
	}

	// --- Imposteur --------------------------------------------------------------------------------------------------

	@Test
	void imposterKeepsDirectionsAndStaysWithinD() {
		SplittableRandom random = new SplittableRandom(9);
		for (EarthLayout layout : LAYOUTS) {
			int scaled = 0;
			int trueSize = 0;
			int inside = 0;
			double h = layout.halfSize();
			for (int i = 0; i < SAMPLES; i++) {
				int slice = random.nextInt(-7, 8);
				double reach = random.nextInt(4) == 0 ? 3.0 * h : 40_000.0;
				double camX = layout.centerX() + random.nextDouble(-reach, reach);
				double globalY = random.nextInt(4) == 0 ? layout.centerY() + random.nextDouble(-3 * h, 3 * h)
					: SpaceSlices.toGlobalY(slice, random.nextDouble(-2100, 2100));
				double camY = SpaceSlices.toLocalY(slice, globalY);
				double camZ = layout.centerZ() + random.nextDouble(-reach, reach);
				double depthFar = random.nextDouble(16, 4096);
				Imposter imposter = EarthMapping.imposter(layout, slice, camX, camY, camZ, depthFar);
				if (layout.contains(camX, globalY, camZ)) {
					assertNull(imposter, "caméra dans le cube : rien");
					inside++;
					continue;
				}
				assertNotNull(imposter);
				double d = EarthMapping.imposterDistance(depthFar);
				if (imposter.scale() < 1.0) {
					scaled++;
				} else {
					trueSize++;
					assertEquals(layout.centerX() - camX, imposter.offsetX(), 0.0, "s = 1 : la vraie Terre");
				}
				for (Vec3 q : cubePoints()) {
					Vector3d real = new Vector3d(layout.centerX() + h * q.x - camX, layout.centerY() + h * q.y - globalY,
						layout.centerZ() + h * q.z - camZ);
					Vector3d shown = new Vector3d(imposter.offsetX() + imposter.halfSize() * q.x,
						imposter.offsetY() + imposter.halfSize() * q.y, imposter.offsetZ() + imposter.halfSize() * q.z);
					assertTrue(angle(real, shown) < 1.0e-6, "direction conservée : " + angle(real, shown));
					assertTrue(shown.length() <= d * (1.0 + 1.0e-12), "distance ≤ D : " + shown.length() + " > " + d);
				}
			}
			assertTrue(scaled > 0, layout + " : imposteurs réduits");
			assertTrue(inside > 0, layout + " : caméras dans le cube");
			if (layout == SMALL) {
				assertTrue(trueSize > 0, "petite Terre proche : à sa vraie taille");
			}
		}
		assertEquals(96.0, EarthMapping.imposterDistance(10), 0.0, "D borné en bas");
		assertEquals(1536.0, EarthMapping.imposterDistance(100_000), 0.0, "D borné en haut");
		assertEquals(0.8 * 512, EarthMapping.imposterDistance(512), 1.0e-12);
	}

	/** Depuis les tranches voisines, la Terre a la même direction et la même taille apparente qu'au même Y global en tranche 0. */
	@Test
	void imposterFromNeighbourSlicesMatchesTheSameGlobalY() {
		assertSameImposter(EarthMapping.imposter(GAME, 1, 100, -1950, -300, 512), EarthMapping.imposter(GAME, 0, 100, -1950 + SpaceSlices.PITCH, -300, 512));
		assertSameImposter(EarthMapping.imposter(GAME, -1, 100, 1950, -300, 512), EarthMapping.imposter(GAME, 0, 100, 1950 - SpaceSlices.PITCH, -300, 512));
		Imposter fromTop = EarthMapping.imposter(GAME, 7, 0, 0, 0, 512);
		assertNotNull(fromTop);
		assertEquals(EarthFace.TOP.bit(), fromTop.visibleFaces() & EarthFace.TOP.bit(), "dessus vu depuis +7");
		assertTrue(fromTop.halfSize() < 30.0, "petite mais exacte depuis +7 : " + fromTop.halfSize());
		Imposter fromBottom = EarthMapping.imposter(GAME, -7, 0, 0, 0, 512);
		assertNotNull(fromBottom);
		assertTrue(fromBottom.isVisible(EarthFace.BOTTOM), "dessous vu depuis −7");
		assertFalse(fromBottom.isVisible(EarthFace.TOP));
	}

	@Test
	void imposterSelectsTheFacesTurnedTowardsTheCamera() {
		Imposter start = EarthMapping.imposter(GAME, 0, 0, 1100, 0, 512);
		assertNotNull(start);
		assertEquals(EarthFace.TOP.bit() | EarthFace.EAST.bit() | EarthFace.SOUTH.bit(), start.visibleFaces(),
			"départ : vue en coin sur le dessus et les faces +X et +Z");
		Imposter overhead = EarthMapping.imposter(GAME, 0, GAME.centerX(), GAME.maxY() + 300, GAME.centerZ(), 512);
		assertNotNull(overhead);
		assertEquals(EarthFace.TOP.bit(), overhead.visibleFaces(), "à l'aplomb : le dessus seul");
		assertNull(EarthMapping.imposter(GAME, 0, GAME.centerX(), GAME.maxY(), GAME.centerZ(), 512), "sur la surface : rien");
		assertNull(EarthMapping.imposter(GAME, 0, GAME.centerX(), GAME.centerY(), GAME.centerZ(), 512), "dedans : rien");

		SplittableRandom random = new SplittableRandom(10);
		for (int i = 0; i < SAMPLES; i++) {
			int slice = random.nextInt(-2, 3);
			double camX = GAME.centerX() + random.nextDouble(-4000, 4000);
			double camY = random.nextDouble(-2100, 2100);
			double camZ = GAME.centerZ() + random.nextDouble(-4000, 4000);
			Imposter imposter = EarthMapping.imposter(GAME, slice, camX, camY, camZ, 1024);
			Vec3 camera = new Vec3(camX, SpaceSlices.toGlobalY(slice, camY), camZ);
			int expected = 0;
			for (EarthFace face : EarthFace.values()) {
				Vec3 faceCentre = EarthMapping.surfacePoint(GAME, face, 0.0, 0.0);
				if (camera.subtract(faceCentre).dot(face.normal()) > 0.0) {
					expected |= face.bit();
				}
			}
			if (expected == 0) {
				assertNull(imposter);
				continue;
			}
			assertNotNull(imposter);
			assertEquals(expected, imposter.visibleFaces(), "faces visibles");
			int count = Integer.bitCount(imposter.visibleFaces());
			assertTrue(count >= 1 && count <= 3, "une à trois faces");
			for (EarthFace face : EarthFace.values()) {
				EarthFace opposite = EarthFace.of(face.axis(), -face.sign());
				assertFalse(imposter.isVisible(face) && imposter.isVisible(opposite), "jamais deux faces opposées");
			}
		}
	}

	/**
	 * Masque de profondeur : décalage du vrai cube depuis la caméra, avec le décalage de tranche ; même direction que l'imposteur
	 * (homothétie de rapport {@code scale}), null exactement quand l'imposteur l'est (caméra dans le cube fermé).
	 */
	@Test
	void maskOffsetIsTheTrueCubeBehindTheImposter() {
		Vec3 above = EarthMapping.maskOffset(GAME, 0, GAME.centerX(), GAME.maxY() + 48, GAME.centerZ());
		assertNotNull(above);
		assertEquals(0.0, above.x, 0.0);
		assertEquals(-GAME.halfSize() - 48, above.y, 0.0);
		assertEquals(0.0, above.z, 0.0);
		Vec3 fromPlusOne = EarthMapping.maskOffset(GAME, 1, 100, -1950, -300);
		Vec3 sameGlobalY = EarthMapping.maskOffset(GAME, 0, 100, -1950 + SpaceSlices.PITCH, -300);
		assertNotNull(fromPlusOne);
		assertEquals(sameGlobalY, fromPlusOne, "décalage de tranche");
		assertNull(EarthMapping.maskOffset(GAME, 0, GAME.centerX(), GAME.maxY(), GAME.centerZ()), "sur la surface : rien");
		SplittableRandom random = new SplittableRandom(23);
		for (int i = 0; i < SAMPLES; i++) {
			int slice = random.nextInt(-2, 3);
			double camX = GAME.centerX() + random.nextDouble(-3000, 3000);
			double camY = random.nextDouble(-2100, 2100);
			double camZ = GAME.centerZ() + random.nextDouble(-3000, 3000);
			Imposter imposter = EarthMapping.imposter(GAME, slice, camX, camY, camZ, 1024);
			Vec3 mask = EarthMapping.maskOffset(GAME, slice, camX, camY, camZ);
			if (imposter == null) {
				assertNull(mask, "masque sans imposteur");
				continue;
			}
			assertNotNull(mask, "imposteur sans masque");
			assertEquals(imposter.offsetX(), mask.x * imposter.scale(), 1.0e-9);
			assertEquals(imposter.offsetY(), mask.y * imposter.scale(), 1.0e-9);
			assertEquals(imposter.offsetZ(), mask.z * imposter.scale(), 1.0e-9);
		}
	}

	/**
	 * Boîte entièrement cachée : ses huit coins le sont ; une boîte à cheval sur l'arête ne l'est pas ; sur des boîtes au hasard
	 * jugées cachées, tous les points intérieurs tirés le sont aussi (convexité du domaine caché).
	 */
	@Test
	void hidesBoxOnlyWhenTheWholeBoxIsBehind() {
		double east = GAME.maxX();
		double top = GAME.maxY();
		double z = GAME.centerZ();
		// Caméra 4 blocs devant la face est, 30 sous l'arête : un cube de 3 blocs à 34 au-dessus du dessus, 10 en retrait, est caché.
		double camX = east + 4;
		double camY = top - 30 + 1.62;
		assertTrue(EarthMapping.hidesBox(GAME, 0, camX, camY, z, east - 13, top + 34, z - 1, east - 10, top + 37, z + 2), "derrière l'arête");
		assertFalse(EarthMapping.hidesBox(GAME, 0, camX, camY, z, east - 13, top + 34, z - 1, east + 2, top + 37, z + 2), "à cheval sur l'arête");
		assertFalse(EarthMapping.hidesBox(GAME, 0, GAME.centerX(), top + 300, z, east - 13, top + 34, z - 1, east - 10, top + 37, z + 2),
			"vu d'en haut");
		assertFalse(EarthMapping.hidesBox(GAME, 0, GAME.centerX(), GAME.centerY(), z, east - 13, top + 34, z - 1, east - 10, top + 37, z + 2),
			"caméra dans la Terre");
		SplittableRandom random = new SplittableRandom(31);
		int hidden = 0;
		for (int i = 0; i < SAMPLES; i++) {
			double cx = GAME.centerX() + random.nextDouble(-3000, 3000);
			double cy = random.nextDouble(-2000, 2000);
			double cz = GAME.centerZ() + random.nextDouble(-3000, 3000);
			double bx = GAME.centerX() + random.nextDouble(-2500, 2500);
			double by = random.nextDouble(-2000, 1500);
			double bz = GAME.centerZ() + random.nextDouble(-2500, 2500);
			double size = random.nextDouble(1, 200);
			if (!EarthMapping.hidesBox(GAME, 0, cx, cy, cz, bx, by, bz, bx + size, by + size, bz + size)) {
				continue;
			}
			hidden++;
			for (int k = 0; k < 20; k++) {
				assertTrue(EarthMapping.hides(GAME, 0, cx, cy, cz, bx + random.nextDouble() * size, by + random.nextDouble() * size,
					bz + random.nextDouble() * size), "point intérieur visible d'une boîte cachée");
			}
		}
		assertTrue(hidden > 50, "boîtes cachées dans l'échantillon : " + hidden);
	}

	// --- Disposition et pureté --------------------------------------------------------------------------------------

	@Test
	void defaultLayoutFitsSliceZeroWithItsMargins() {
		EarthLayout layout = EarthLayout.DEFAULT;
		assertEquals(16_384.0, layout.faceSpan(), 0.0, "L = 2·h·k");
		assertEquals(24_576.0, layout.mapHalfExtent(), 0.0);
		assertEquals(-3072.0, layout.minX(), 0.0);
		assertEquals(-1024.0, layout.maxX(), 0.0);
		assertEquals(-1536.0, layout.minY(), 0.0);
		assertEquals(512.0, layout.maxY(), 0.0);
		assertEquals(-3072.0, layout.minZ(), 0.0);
		assertEquals(-1024.0, layout.maxZ(), 0.0);
		// Arrivées sous le dessous (48 + 64 + extension de 240) au-dessus de −1888 > −2016 ; au-dessus, large marge.
		double reach = EarthLayout.spaceArrivalGap + EarthLayout.maxArrivalOvershoot + 240.0;
		assertEquals(-1888.0, layout.minY() - reach, 0.0);
		assertTrue(layout.minY() - reach > -SpaceSlices.ARRIVAL_Y);
		assertTrue(layout.maxY() + reach < SpaceSlices.ARRIVAL_Y);
		assertEquals(0, SpaceSlices.ownerOf(layout.minY()), "Terre entière dans la tranche 0");
		assertEquals(0, SpaceSlices.ownerOf(layout.maxY()));
		assertEquals(1500.0, layout.withAnchor(1500, -20).anchorX(), 0.0);
	}

	@Test
	void coresUseNoMinecraftClassButVec3() {
		Set<String> found = ClassReferences.minecraftClasses(EarthLayout.class, EarthFace.class, EarthMapping.class);
		assertTrue(Set.of("net/minecraft/world/phys/Vec3").containsAll(found), "classes Minecraft citées : " + found);
		assertTrue(found.contains("net/minecraft/world/phys/Vec3"), "témoin : Vec3 est bien relevé");
		assertTrue(ClassReferences.minecraftClasses(AABB.class).contains("net/minecraft/core/BlockPos"), "témoin : AABB cite BlockPos");
	}

	// --- Outils -----------------------------------------------------------------------------------------------------

	private static EarthFace entryFace(double dx, double dy, double dz) {
		return EarthMapping.entryFace(GAME, GAME.centerX() + dx, GAME.centerY() + dy, GAME.centerZ() + dz);
	}

	private static void assertFrame(EarthFace face, Vec3 normal, Vec3 tangentU, Vec3 tangentV) {
		assertVec(normal, face.normal(), 0.0, face + " : n");
		assertVec(tangentU, face.tangentU(), 0.0, face + " : t_u");
		assertVec(tangentV, face.tangentV(), 0.0, face + " : t_v");
	}

	/** Le point est sur sa face : coordonnée normale au plan, tangentes dans le carré. */
	private static void assertOnFace(EarthLayout layout, SurfacePoint point) {
		EarthFace face = point.face();
		Vec3 p = point.position();
		double h = layout.halfSize();
		double plane = layout.center(face.axis()) + face.sign() * h;
		double along = face.axis() == 0 ? p.x : face.axis() == 1 ? p.y : p.z;
		assertEquals(plane, along, EPS, face + " : sur le plan");
		assertTrue(Math.abs(EarthMapping.faceU(layout, face, p.x, p.y, p.z)) <= h + EPS, face + " : u borné");
		assertTrue(Math.abs(EarthMapping.faceV(layout, face, p.x, p.y, p.z)) <= h + EPS, face + " : v borné");
	}

	private static void assertSameImposter(Imposter a, Imposter b) {
		assertNotNull(a);
		assertNotNull(b);
		assertEquals(a.offsetX(), b.offsetX(), EPS);
		assertEquals(a.offsetY(), b.offsetY(), EPS);
		assertEquals(a.offsetZ(), b.offsetZ(), EPS);
		assertEquals(a.halfSize(), b.halfSize(), EPS);
		assertEquals(a.visibleFaces(), b.visibleFaces());
	}

	private static void assertVec(Vec3 expected, Vec3 actual, double delta, String message) {
		assertEquals(expected.x, actual.x, delta, message + " (x)");
		assertEquals(expected.y, actual.y, delta, message + " (y)");
		assertEquals(expected.z, actual.z, delta, message + " (z)");
	}

	private static Vec3 apply(Matrix3dc matrix, Vec3 v) {
		Vector3d result = matrix.transform(new Vector3d(v.x, v.y, v.z));
		return new Vec3(result.x, result.y, result.z);
	}

	private static double distance(OverworldPoint a, OverworldPoint b) {
		return Math.hypot(a.x() - b.x(), a.z() - b.z());
	}

	/** Angle entre deux vecteurs, précis pour les petits angles. */
	private static double angle(Vector3d a, Vector3d b) {
		return Math.atan2(new Vector3d(a).cross(b).length(), a.dot(b));
	}

	/** Les 8 sommets et les 6 centres de face du cube unité [−1 ; 1]³. */
	private static List<Vec3> cubePoints() {
		List<Vec3> points = new ArrayList<>();
		for (int sx = -1; sx <= 1; sx += 2) {
			for (int sy = -1; sy <= 1; sy += 2) {
				for (int sz = -1; sz <= 1; sz += 2) {
					points.add(new Vec3(sx, sy, sz));
				}
			}
		}
		for (EarthFace face : EarthFace.values()) {
			points.add(face.normal());
		}
		return points;
	}
}
