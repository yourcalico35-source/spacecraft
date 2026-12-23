package com.spacecraft.ship.thrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.ship.ThrusterVisual;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Géométrie des panaches (THRUSTER_EFFECTS_DESIGN §4.1, étape 6) : nombre de triangles (profil, dans l'axe, lointain), enroulement face
 * à la caméra pour 26 directions de vue (disque de bouche tourné vers l'extérieur), repli dans l'axe (rubans remplacés par le halo),
 * longueur proportionnelle à {@code 0,2 + 0,8·√I}, rien à {@code I = 0} ni trop loin ; palettes (hydrogène jamais bleu, ionique bleu).
 */
class PlumeGeometryTest {
	private static final double R = 5.0 / 16.0;
	private static final double OX = 10.5;
	private static final double OY = 64.5;
	private static final double OZ = -3.0;

	private record Vertex(double x, double y, double z, int argb) {
	}

	private static List<Vertex> emit(PlumeStyle style, Direction axis, Direction up, ThrusterVisual.Shape shape, double intensity, double cx,
			double cy, double cz) {
		List<Vertex> vertices = new ArrayList<>();
		int triangles = PlumeGeometry.emit((x, y, z, argb) -> vertices.add(new Vertex(x, y, z, argb)), style, OX, OY, OZ, axis, up, R, shape,
			intensity, 0.0, 1.25, 3.0F, cx, cy, cz);
		assertEquals(3 * triangles, vertices.size(), "trois sommets par triangle");
		return vertices;
	}

	private static double along(Vertex v, Direction axis) {
		return (v.x - OX) * axis.getStepX() + (v.y - OY) * axis.getStepY() + (v.z - OZ) * axis.getStepZ();
	}

	@Test
	void triangleCounts() {
		// Profil exact (caméra sur le côté, au niveau de la bouche) : deux rubans de 6 segments et le disque, sans halo.
		double length = PlumeGeometry.length(PlumeStyle.ION, R, 1.0, 0.0);
		List<Vertex> side = emit(PlumeStyle.ION, Direction.SOUTH, Direction.UP, ThrusterVisual.Shape.ROUND, 1.0, OX + 6.0, OY, OZ + length / 2.0);
		assertEquals(PlumeGeometry.sideTriangles(ThrusterVisual.Shape.ROUND), side.size() / 3, "profil, bouche ronde");
		assertEquals(4 * PlumeGeometry.SEGMENTS + 4 * PlumeGeometry.CORE_SEGMENTS + PlumeGeometry.FAN, side.size() / 3);
		List<Vertex> square = emit(PlumeStyle.ION, Direction.SOUTH, Direction.UP, ThrusterVisual.Shape.SQUARE, 1.0, OX + 6.0, OY, OZ + length / 2.0);
		assertEquals(4 * PlumeGeometry.SEGMENTS + 4 * PlumeGeometry.CORE_SEGMENTS + 4, square.size() / 3, "profil, bouche carrée");
		// Dans l'axe, en aval : rubans repliés (poids nul), disque et halo.
		List<Vertex> axial = emit(PlumeStyle.HYDROGEN, Direction.SOUTH, Direction.UP, ThrusterVisual.Shape.ROUND, 1.0, OX, OY, OZ + 12.0);
		assertEquals(2 * PlumeGeometry.FAN, axial.size() / 3, "dans l'axe : disque et halo");
		// De biais : tout, sous le budget de 72 triangles du §4.1.
		List<Vertex> oblique = emit(PlumeStyle.HYDROGEN, Direction.SOUTH, Direction.UP, ThrusterVisual.Shape.ROUND, 1.0, OX + 4.0, OY + 3.0, OZ + 6.0);
		assertEquals(PlumeGeometry.maxTriangles(), oblique.size() / 3, "de biais : rubans, disque et halo");
		assertTrue(PlumeGeometry.maxTriangles() <= 72, "budget : " + PlumeGeometry.maxTriangles());
		// Au-delà de 128 blocs : le cœur seul sur 3 segments.
		List<Vertex> far = emit(PlumeStyle.ION, Direction.SOUTH, Direction.UP, ThrusterVisual.Shape.ROUND, 1.0, OX + 150.0, OY, OZ);
		assertEquals(4 * PlumeGeometry.FAR_SEGMENTS, far.size() / 3, "lointain : cœur seul");
	}

	@Test
	void nothingWhenIdleOrTooFar() {
		assertEquals(0, emit(PlumeStyle.ION, Direction.NORTH, Direction.UP, ThrusterVisual.Shape.ROUND, 0.0, OX + 3.0, OY, OZ).size());
		assertEquals(0, emit(PlumeStyle.ION, Direction.NORTH, Direction.UP, ThrusterVisual.Shape.ROUND, 0.009, OX + 3.0, OY, OZ).size());
		assertEquals(0, emit(PlumeStyle.ION, Direction.NORTH, Direction.UP, ThrusterVisual.Shape.ROUND, Double.NaN, OX + 3.0, OY, OZ).size());
		assertEquals(0, emit(PlumeStyle.HYDROGEN, Direction.NORTH, Direction.UP, ThrusterVisual.Shape.ROUND, 1.0, OX + 300.0, OY, OZ).size(),
			"au-delà de 256 blocs");
		// À 200 blocs : une bouche de 5 px a un rayon apparent sous 0,002 (rien) ; celle du gros hydrogène (22 px) garde son cœur.
		assertEquals(0, emit(PlumeStyle.HYDROGEN, Direction.NORTH, Direction.UP, ThrusterVisual.Shape.ROUND, 1.0, OX + 200.0, OY, OZ).size(),
			"rayon apparent trop petit");
		int[] count = {0};
		int triangles = PlumeGeometry.emit((x, y, z, argb) -> count[0]++, PlumeStyle.HYDROGEN, OX, OY, OZ, Direction.NORTH, Direction.UP, 22.0 / 16.0,
			ThrusterVisual.Shape.ROUND, 1.0, 0.0, 0.0, 1.0F, OX + 200.0, OY, OZ);
		assertEquals(4 * PlumeGeometry.FAR_SEGMENTS, triangles, "gros hydrogène à 200 blocs : cœur lointain");
	}

	/** 26 directions de vue (voisins d'un cube), 6 axes : chaque triangle regarde la caméra, le disque de bouche regarde dehors. */
	@Test
	void everyTriangleFacesTheCamera() {
		for (Direction axis : Direction.values()) {
			Direction up = axis.getAxis() == Direction.Axis.Y ? Direction.NORTH : Direction.UP;
			for (int dx = -1; dx <= 1; dx++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dz = -1; dz <= 1; dz++) {
						if (dx == 0 && dy == 0 && dz == 0) {
							continue;
						}
						double norm = Math.sqrt(dx * dx + dy * dy + dz * dz);
						double cx = OX + 7.0 * dx / norm;
						double cy = OY + 7.0 * dy / norm;
						double cz = OZ + 7.0 * dz / norm;
						for (ThrusterVisual.Shape shape : ThrusterVisual.Shape.values()) {
							List<Vertex> vertices = emit(PlumeStyle.HYDROGEN, axis, up, shape, 0.8, cx, cy, cz);
							assertTrue(!vertices.isEmpty(), axis + " vue " + dx + "," + dy + "," + dz);
							for (int t = 0; t < vertices.size(); t += 3) {
								Vertex a = vertices.get(t);
								Vertex b = vertices.get(t + 1);
								Vertex c = vertices.get(t + 2);
								double nx = (b.y - a.y) * (c.z - a.z) - (b.z - a.z) * (c.y - a.y);
								double ny = (b.z - a.z) * (c.x - a.x) - (b.x - a.x) * (c.z - a.z);
								double nz = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
								String what = axis + " " + shape + " vue " + dx + "," + dy + "," + dz + " triangle " + t / 3;
								boolean mouth = Math.abs(along(a, axis) - PlumeGeometry.MOUTH_OFFSET) < 1.0e-5
									&& Math.abs(along(b, axis) - PlumeGeometry.MOUTH_OFFSET) < 1.0e-5
									&& Math.abs(along(c, axis) - PlumeGeometry.MOUTH_OFFSET) < 1.0e-5;
								if (mouth) {
									double outward = nx * axis.getStepX() + ny * axis.getStepY() + nz * axis.getStepZ();
									assertTrue(outward > 0.0, what + " : disque de bouche tourné vers l'intérieur");
								} else {
									double facing = nx * (cx - a.x) + ny * (cy - a.y) + nz * (cz - a.z);
									assertTrue(facing >= -1.0e-6, what + " : dos à la caméra (" + facing + ")");
								}
							}
						}
					}
				}
			}
		}
	}

	@Test
	void lengthFollowsTheSquareRootOfIntensity() {
		double full = PlumeGeometry.length(PlumeStyle.ION, R, 1.0, 0.0);
		assertEquals(R * 6.0, full, 1.0e-12, "petit ionique à pleine poussée");
		assertEquals(22.0 / 16.0 * 8.0, PlumeGeometry.length(PlumeStyle.HYDROGEN, 22.0 / 16.0, 1.0, 0.0), 1.0e-12, "gros hydrogène : 11 blocs");
		for (double intensity : new double[] {0.02, 0.1, 0.25, 0.5, 0.81, 1.0}) {
			// Profil : l'étendue des sommets le long de l'axe est la longueur du jet.
			double length = PlumeGeometry.length(PlumeStyle.ION, R, intensity, 0.0);
			List<Vertex> vertices = emit(PlumeStyle.ION, Direction.EAST, Direction.UP, ThrusterVisual.Shape.ROUND, intensity, OX + length / 2.0, OY,
				OZ + 5.0);
			double extent = 0.0;
			for (Vertex v : vertices) {
				extent = Math.max(extent, along(v, Direction.EAST));
			}
			assertEquals(length, extent, 1.0e-4, "étendue à I = " + intensity);
			assertEquals(0.2 + 0.8 * Math.sqrt(intensity), length / full, 1.0e-9, "proportion à I = " + intensity);
		}
		assertTrue(PlumeGeometry.reach(PlumeStyle.HYDROGEN, R) > PlumeGeometry.maxLength(PlumeStyle.HYDROGEN, R), "portée d'élagage");
	}

	private static boolean onAxis(Vertex v) {
		return Math.abs(v.x - OX) < 1.0e-5 && Math.abs(v.y - OY) < 1.0e-5;
	}

	private static List<Vertex> emitCut(PlumeStyle style, double maxLength, double cx, double cy, double cz) {
		List<Vertex> vertices = new ArrayList<>();
		int triangles = PlumeGeometry.emit((x, y, z, argb) -> vertices.add(new Vertex(x, y, z, argb)), style, OX, OY, OZ, Direction.SOUTH, Direction.UP,
			R, ThrusterVisual.Shape.ROUND, 1.0, 0.04, 1.25, 3.0F, cx, cy, cz, maxLength);
		assertEquals(3 * triangles, vertices.size(), "trois sommets par triangle");
		return vertices;
	}

	private static List<Vertex> emitWhole(PlumeStyle style, double cx, double cy, double cz) {
		List<Vertex> vertices = new ArrayList<>();
		PlumeGeometry.emit((x, y, z, argb) -> vertices.add(new Vertex(x, y, z, argb)), style, OX, OY, OZ, Direction.SOUTH, Direction.UP, R,
			ThrusterVisual.Shape.ROUND, 1.0, 0.04, 1.25, 3.0F, cx, cy, cz);
		return vertices;
	}

	private static List<Vertex> emitTint(PlumeStyle style, double maxLength, double[] camera) {
		List<Vertex> vertices = new ArrayList<>();
		int quads = PlumeGeometry.emitTint((x, y, z, argb) -> vertices.add(new Vertex(x, y, z, argb)), style, OX, OY, OZ, Direction.SOUTH, R, 1.0,
			0.04, 1.0, camera[0], camera[1], camera[2], maxLength);
		assertEquals(4 * quads, vertices.size(), "quatre sommets par quadrilatère");
		return vertices;
	}

	/**
	 * Occultation (THRUSTER_DAMAGE_DESIGN D14, lot F), pour l'ionique, l'hydrogène et l'atmosphérique (voile, gaine large) : sans coupe
	 * (F infinie ou NaN), sommets identiques à ceux de la flamme entière sous toutes les vues ; coupée à F, rien au-delà de F et la
	 * colonne centrale va jusqu'à F ; sous toutes les vues (caméras hors du plan de l'axe comprises), les segments des rubans avant la
	 * coupe, le disque de bouche et le halo sont exactement ceux de la flamme entière (profil et direction de vue calculés sur L : rien
	 * ne bouge quand F change) ; la dernière rangée est sur le ruban entier (interpolation des deux rangées voisines) ; le voile est
	 * coupé de même.
	 */
	@Test
	void cutAtTheFreeLength() {
		int ribbonVertices = 12 * (PlumeGeometry.SEGMENTS + PlumeGeometry.CORE_SEGMENTS);
		for (PlumeStyle style : new PlumeStyle[] {PlumeStyle.ION, PlumeStyle.HYDROGEN, PlumeStyle.ATMOSPHERIC}) {
			double length = PlumeGeometry.length(style, R, 1.0, 0.04);
			double[][] anyView = {{OX + 6.0, OY, OZ + 1.0}, {OX + 3.0, OY + 2.0, OZ + 5.0}, {OX, OY, OZ + 9.0}, {OX - 2.5, OY + 3.5, OZ + 0.4 * length},
				{OX + 1.5, OY - 4.0, OZ + 1.2 * length}};
			for (double[] camera : anyView) {
				List<Vertex> whole = emitWhole(style, camera[0], camera[1], camera[2]);
				assertEquals(whole, emitCut(style, Double.POSITIVE_INFINITY, camera[0], camera[1], camera[2]), style + " : F infinie");
				assertEquals(whole, emitCut(style, Double.NaN, camera[0], camera[1], camera[2]), style + " : F inconnue");
				assertEquals(whole, emitCut(style, length + 0.5, camera[0], camera[1], camera[2]), style + " : F au-delà de la flamme");
			}
			// Vues des rubans pleins : de profil (plan y = OY) et hors de ce plan, au-dessus et au-dessous, de part et d'autre.
			double[][] views = {{OX + 6.0, OY, OZ + length / 2.0}, {OX + 4.0, OY + 3.0, OZ + 0.3 * length}, {OX - 3.0, OY - 2.5, OZ + 0.8 * length}};
			for (double cut : new double[] {0.3, 0.71, 0.5 * length, 0.97 * length}) {
				for (double[] camera : views) {
					String what = style + " coupée à " + cut + " vue de " + Arrays.toString(camera);
					List<Vertex> vertices = emitCut(style, cut, camera[0], camera[1], camera[2]);
					List<Vertex> whole = emitWhole(style, camera[0], camera[1], camera[2]);
					// Disque de bouche et halo (après les rubans, jamais coupés : le halo, face caméra, déborde d'une coupe courte).
					int tail = whole.size() - ribbonVertices;
					assertTrue(tail > 0 && vertices.size() > tail, what + " : " + whole.size() + " / " + vertices.size() + " sommets");
					double extent = 0.0;
					double axisExtent = 0.0;
					for (Vertex v : vertices.subList(0, vertices.size() - tail)) {
						double along = along(v, Direction.SOUTH);
						assertTrue(along <= cut + 1.0e-5, what + " : sommet à " + along);
						extent = Math.max(extent, along);
						if (onAxis(v)) {
							axisExtent = Math.max(axisExtent, along);
						}
					}
					assertEquals(cut, axisExtent, 1.0e-5, what + " : la colonne centrale va jusqu'à F");
					assertEquals(cut, extent, 1.0e-5, what);
					// Gaine : segments pleins avant la coupe identiques à ceux de la flamme entière vue du même point.
					int full = (int) Math.floor(cut / length * PlumeGeometry.SEGMENTS);
					int perSegment = 12;
					assertEquals(whole.subList(0, full * perSegment), vertices.subList(0, full * perSegment), what + " : segments avant la coupe");
					// Disque de bouche et halo : identiques, même plan et même poids du halo.
					assertEquals(whole.subList(whole.size() - tail, whole.size()), vertices.subList(vertices.size() - tail, vertices.size()),
						what + " : disque de bouche et halo");
					// Rangée de coupe : centre (sur l'axe, à F) du dernier segment de la gaine, sur la droite des deux rangées voisines de
					// la flamme entière (sommets sur l'axe du même segment).
					Vertex cutCenter = null;
					for (Vertex v : vertices.subList(full * perSegment, (full + 1) * perSegment)) {
						if (onAxis(v) && Math.abs(along(v, Direction.SOUTH) - cut) < 1.0e-5) {
							cutCenter = v;
						}
					}
					Vertex wholeStart = null;
					Vertex wholeEnd = null;
					for (Vertex v : whole.subList(full * perSegment, (full + 1) * perSegment)) {
						if (onAxis(v)) {
							if (wholeStart == null || along(v, Direction.SOUTH) < along(wholeStart, Direction.SOUTH)) {
								wholeStart = v;
							}
							if (wholeEnd == null || along(v, Direction.SOUTH) > along(wholeEnd, Direction.SOUTH)) {
								wholeEnd = v;
							}
						}
					}
					assertTrue(cutCenter != null && wholeStart != null && wholeEnd != null, what + " : rangées introuvables");
					double f = (cut - along(wholeStart, Direction.SOUTH)) / (along(wholeEnd, Direction.SOUTH) - along(wholeStart, Direction.SOUTH));
					// f = 0 : coupe sur une limite de segment (0,5 L pour l'atmosphérique, segments réguliers).
					assertTrue(f >= -1.0e-6 && f <= 1.0 + 1.0e-6, what + " : coupe dans le segment : " + f);
					int expected = PlumeGeometry.lerpArgb(wholeStart.argb(), wholeEnd.argb(), f);
					for (int shift = 0; shift < 32; shift += 8) {
						assertEquals((expected >>> shift) & 0xFF, (cutCenter.argb() >>> shift) & 0xFF, 1, what + " : couleur de la rangée de coupe");
					}
					// Segments au-delà de la coupe non émis : moins de sommets, sauf coupe dans le dernier segment.
					assertTrue(full + 1 == PlumeGeometry.SEGMENTS ? vertices.size() <= whole.size() : vertices.size() < whole.size(),
						what + " : " + vertices.size() + " sommets pour " + whole.size());
				}
			}
		}
		// Voile (hydrogène, atmosphérique) coupé de même, sous les mêmes vues : rien au-delà, bout à F, quadrilatères pleins avant la
		// coupe identiques à ceux du voile entier, moins de quadrilatères.
		for (PlumeStyle style : new PlumeStyle[] {PlumeStyle.HYDROGEN, PlumeStyle.ATMOSPHERIC}) {
			assertTrue(style.tinted(), style + " : voile attendu");
			double length = PlumeGeometry.length(style, R, 1.0, 0.04);
			for (double[] camera : new double[][] {{OX + 6.0, OY, OZ + length / 2.0}, {OX + 4.0, OY + 3.0, OZ + 0.3 * length},
				{OX - 3.0, OY - 2.5, OZ + 0.8 * length}}) {
				List<Vertex> whole = emitTint(style, Double.POSITIVE_INFINITY, camera);
				assertEquals(2 * PlumeGeometry.FAR_SEGMENTS * 4, whole.size(), style + " : voile entier");
				assertEquals(whole, emitTint(style, Double.NaN, camera), style + " : voile, F inconnue");
				for (double cut : new double[] {0.4 * length, 0.8 * length}) {
					String what = style + " : voile coupé à " + cut + " vu de " + Arrays.toString(camera);
					List<Vertex> tint = emitTint(style, cut, camera);
					double extent = 0.0;
					for (Vertex v : tint) {
						assertTrue(along(v, Direction.SOUTH) <= cut + 1.0e-5, what + " : sommet au-delà");
						extent = Math.max(extent, along(v, Direction.SOUTH));
					}
					assertEquals(cut, extent, 1.0e-5, what);
					int segments = (int) Math.ceil(cut / length * PlumeGeometry.FAR_SEGMENTS);
					assertEquals(2 * segments * 4, tint.size(), what + " : segments jusqu'à la coupe");
					int full = (int) Math.floor(cut / length * PlumeGeometry.FAR_SEGMENTS);
					assertEquals(whole.subList(0, 8 * full), tint.subList(0, 8 * full), what + " : quadrilatères avant la coupe");
				}
			}
		}
		assertEquals(0.0, PlumeGeometry.drawnLength(2.0, -1.0), 0.0, "longueur dessinée jamais négative");
		assertEquals(2.0, PlumeGeometry.drawnLength(2.0, Double.NaN), 0.0, "F inconnue : flamme entière");
		assertEquals(1.5, PlumeGeometry.drawnLength(2.0, 1.5), 0.0);
	}

	/** Voile de l'hydrogène (mélange alpha sous la flamme) : 12 quadrilatères de profil, rien pour l'ionique, ni dans l'axe, ni au loin. */
	@Test
	void tintUnderlaysTheHydrogenSheathOnly() {
		double length = PlumeGeometry.length(PlumeStyle.HYDROGEN, R, 1.0, 0.0);
		int[] vertices = {0};
		PlumeGeometry.Sink count = (x, y, z, argb) -> vertices[0]++;
		int quads = PlumeGeometry.emitTint(count, PlumeStyle.HYDROGEN, OX, OY, OZ, Direction.SOUTH, R, 1.0, 0.0, 1.0, OX + 6.0, OY, OZ + length / 2.0);
		assertEquals(2 * PlumeGeometry.FAR_SEGMENTS, quads, "profil : deux moitiés de 3 segments");
		assertEquals(4 * quads, vertices[0], "quatre sommets par quadrilatère");
		assertEquals(0, PlumeGeometry.emitTint(count, PlumeStyle.ION, OX, OY, OZ, Direction.SOUTH, R, 1.0, 0.0, 1.0, OX + 6.0, OY, OZ), "ionique : pas de voile");
		assertEquals(0, PlumeGeometry.emitTint(count, PlumeStyle.HYDROGEN, OX, OY, OZ, Direction.SOUTH, R, 1.0, 0.0, 1.0, OX, OY, OZ + 10.0), "dans l'axe");
		assertEquals(0, PlumeGeometry.emitTint(count, PlumeStyle.HYDROGEN, OX, OY, OZ, Direction.SOUTH, 22.0 / 16.0, 1.0, 0.0, 1.0, OX + 100.0, OY, OZ),
			"au-delà de 96 blocs (pas de brouillard sur ce type de rendu)");
		assertEquals(0, PlumeGeometry.emitTint(count, PlumeStyle.HYDROGEN, OX, OY, OZ, Direction.SOUTH, R, 0.0, 0.0, 1.0, OX + 6.0, OY, OZ), "au repos");
		assertEquals(0, PlumeGeometry.emitTint(count, PlumeStyle.HYDROGEN, OX, OY, OZ, Direction.SOUTH, R, 1.0, 0.0, 0.0, OX + 6.0, OY, OZ + length / 2.0),
			"dans un brouillard complet (eau, Cécité) : rien");
		// Brouillard vanilla : rien avant le début, linéaire ensuite, plein à la fin ; le plus fort des deux (environnement, distance de vue).
		assertEquals(0.0, PlumeGeometry.fogValue(3.0, 0.0, 4.0, 10.0, 20.0, 100.0, 120.0), 1.0e-12);
		assertEquals(0.5, PlumeGeometry.fogValue(15.0, 0.0, 0.0, 10.0, 20.0, 100.0, 120.0), 1.0e-12);
		assertEquals(1.0, PlumeGeometry.fogValue(0.0, 25.0, 0.0, 10.0, 20.0, 100.0, 120.0), 1.0e-12);
		assertEquals(0.5, PlumeGeometry.fogValue(110.0, 0.0, 0.0, 1000.0, 2000.0, 100.0, 120.0), 1.0e-12, "distance de vue (cylindrique)");
	}

	private static double[] rgb(int color) {
		return new double[] {(color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF};
	}

	/** Consigne du joueur : hydrogène rouge-orangé, jamais bleu ; ionique bleu à cœur blanc. */
	@Test
	void palettesMatchThePlayersRequest() {
		for (int color : PlumeStyle.HYDROGEN.colors()) {
			double[] c = rgb(color);
			assertTrue(c[0] > c[2] && c[0] >= c[1], String.format("hydrogène : %06X n'est pas rouge-orangé", color));
		}
		for (int color : PlumeStyle.ION.colors()) {
			double[] c = rgb(color);
			assertTrue(c[2] >= c[0] && c[2] >= c[1], String.format("ionique : %06X n'est pas bleu", color));
		}
		double[] core = rgb(PlumeStyle.ION.core());
		assertTrue(core[0] > 230 && core[1] > 230, "cœur ionique presque blanc");
		assertTrue(PlumeStyle.HYDROGEN.shockDiamonds() && !PlumeStyle.ION.shockDiamonds());
		// Flamme blanche de l'atmosphérique retourné (D17) : cœur blanc pur, gaine blanc bleuté à gris-bleu, voile gris-bleu à 0,30.
		assertTrue(PlumeStyle.of(com.spacecraft.content.block.ship.ThrusterType.ATMOSPHERIC) == PlumeStyle.ATMOSPHERIC, "atmosphérique : flamme blanche");
		assertEquals(0xFFFFFF, PlumeStyle.ATMOSPHERIC.core());
		for (int color : new int[] {PlumeStyle.ATMOSPHERIC.core(), PlumeStyle.ATMOSPHERIC.middle(), PlumeStyle.ATMOSPHERIC.sheath(),
			PlumeStyle.ATMOSPHERIC.tail(), PlumeStyle.ATMOSPHERIC.halo(), PlumeStyle.ATMOSPHERIC.tint()}) {
			double[] c = rgb(color);
			assertTrue(c[2] >= c[0] && c[2] >= c[1] && c[2] - c[0] <= 0x30, String.format("atmosphérique : %06X n'est pas blanc ou gris-bleu", color));
		}
		assertTrue(PlumeStyle.ATMOSPHERIC.tinted() && PlumeStyle.ATMOSPHERIC.tintAlpha() == 0.30 && !PlumeStyle.ATMOSPHERIC.shockDiamonds());
		assertTrue(PlumeStyle.ATMOSPHERIC.flicker() < PlumeStyle.ION.flicker(), "scintillement faible (air chaud)");
	}

	/**
	 * Flamme blanche : même géométrie que les autres (rubans, disque, halo, mêmes plafonds de triangles), et le voile en mélange alpha
	 * (chemin du voile commun à tout style dont l'alpha de voile n'est pas nul), estompé par le brouillard comme celui de l'hydrogène.
	 */
	@Test
	void whiteFlameHasTheCommonGeometryAndATint() {
		double length = PlumeGeometry.length(PlumeStyle.ATMOSPHERIC, R, 1.0, 0.0);
		List<Vertex> side = emit(PlumeStyle.ATMOSPHERIC, Direction.SOUTH, Direction.UP, ThrusterVisual.Shape.ROUND, 1.0, OX + 6.0, OY, OZ + length / 2.0);
		assertEquals(PlumeGeometry.sideTriangles(ThrusterVisual.Shape.ROUND), side.size() / 3, "profil");
		List<Vertex> oblique = emit(PlumeStyle.ATMOSPHERIC, Direction.SOUTH, Direction.UP, ThrusterVisual.Shape.ROUND, 1.0, OX + 4.0, OY + 3.0, OZ + 6.0);
		assertEquals(PlumeGeometry.maxTriangles(), oblique.size() / 3, "de biais : rubans, disque et halo");
		int[] vertices = {0};
		int[] alpha = {0};
		PlumeGeometry.Sink sink = (x, y, z, argb) -> {
			vertices[0]++;
			alpha[0] = Math.max(alpha[0], argb >>> 24);
			assertEquals(PlumeStyle.ATMOSPHERIC.tint(), argb & 0x00FFFFFF, "voile gris-bleu");
		};
		int quads = PlumeGeometry.emitTint(sink, PlumeStyle.ATMOSPHERIC, OX, OY, OZ, Direction.SOUTH, R, 1.0, 0.0, 1.0, OX + 6.0, OY, OZ + length / 2.0);
		assertEquals(2 * PlumeGeometry.FAR_SEGMENTS, quads, "voile : deux moitiés de 3 segments");
		assertEquals(4 * quads, vertices[0]);
		assertEquals((int) (0.30 * 255.0 + 0.5), alpha[0], "alpha du voile au plus 0,30, plein au centre de la bouche de profil");
		assertEquals(0, PlumeGeometry.emitTint(sink, PlumeStyle.ATMOSPHERIC, OX, OY, OZ, Direction.SOUTH, R, 1.0, 0.0, 0.0, OX + 6.0, OY, OZ),
			"brouillard complet : pas de voile");
		assertEquals(0, PlumeGeometry.emitTint(sink, PlumeStyle.ATMOSPHERIC, OX, OY, OZ, Direction.SOUTH, R, 0.0, 0.0, 1.0, OX + 6.0, OY, OZ),
			"au repos (dans le vide, facteur nul) : pas de voile");
	}
}
