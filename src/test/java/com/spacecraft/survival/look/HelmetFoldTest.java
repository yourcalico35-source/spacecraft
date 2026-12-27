package com.spacecraft.survival.look;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.client.suit.look.model.CockpitFit;
import com.spacecraft.client.suit.look.model.FoldPlate;
import com.spacecraft.client.suit.look.model.HelmetFold;
import com.spacecraft.client.suit.look.model.PieceModel;
import com.spacecraft.client.suit.look.model.Quad;
import com.spacecraft.client.suit.look.model.SuitModels;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** Casque repliable (docs/SUIT_LOOK_DESIGN.md §4) : ses plaques couvrent exactement le casque formé, puis filent vers l'oreille. */
class HelmetFoldTest {
	private static final int FOLDING = 14;
	private static final int STEPS = 100;
	private static final PieceModel HELMET = SuitModels.get(SuitSlot.HELMET, FOLDING);

	private static List<FoldPlate> plates() {
		return HELMET.folding().plates();
	}

	private static double area(FoldPlate plate, float formed) {
		double wx = plate.x(1, formed, 0) - plate.x(0, formed, 0);
		double wy = plate.y(1, formed, 0) - plate.y(0, formed, 0);
		double wz = plate.z(1, formed, 0) - plate.z(0, formed, 0);
		double hx = plate.x(3, formed, 0) - plate.x(0, formed, 0);
		double hy = plate.y(3, formed, 0) - plate.y(0, formed, 0);
		double hz = plate.z(3, formed, 0) - plate.z(0, formed, 0);
		return Math.sqrt(wx * wx + wy * wy + wz * wz) * Math.sqrt(hx * hx + hy * hy + hz * hz);
	}

	private static double area(Quad quad) {
		double w = Math.sqrt(square(quad.x(1) - quad.x(0)) + square(quad.y(1) - quad.y(0)) + square(quad.z(1) - quad.z(0)));
		double h = Math.sqrt(square(quad.x(3) - quad.x(0)) + square(quad.y(3) - quad.y(0)) + square(quad.z(3) - quad.z(0)));
		return w * h;
	}

	private static double square(double value) {
		return value * value;
	}

	@Test
	void onlyTheLastHelmetFolds() {
		for (int model = 0; model < SuitSlot.HELMET.models(); model++) {
			assertEquals(model != FOLDING, SuitModels.get(SuitSlot.HELMET, model).folding().isEmpty(), "casque " + model);
		}
		SuitLook look = SuitLook.DEFAULT;
		assertTrue(!SuitModels.foldsHelmet(look));
		assertTrue(SuitModels.foldsHelmet(look.withPiece(SuitSlot.HELMET, look.piece(SuitSlot.HELMET).withChoice(FOLDING))));
	}

	/** Au départ du repli, rien ne saute : les plaques en place redonnent les faces du casque formé, textures comprises. */
	@Test
	void platesInPlaceCoverTheFormedHelmet() {
		List<Quad> faces = HELMET.folding().formed().solid();
		double formed = faces.stream().mapToDouble(HelmetFoldTest::area).sum();
		double plates = plates().stream().mapToDouble(plate -> area(plate, 1.0F)).sum();
		assertEquals(formed, plates, formed * 1.0E-4);
		for (FoldPlate plate : HELMET.folding().farPlates()) {
			for (int corner = 0; corner < 4; corner++) {
				assertEquals(plate.face().x(corner), plate.x(corner, 1.0F, 0.0F), 1.0E-5F);
				assertEquals(plate.face().y(corner), plate.y(corner, 1.0F, 0.0F), 1.0E-5F);
				assertEquals(plate.face().z(corner), plate.z(corner, 1.0F, 0.0F), 1.0E-5F);
				assertEquals(plate.face().u(corner), plate.u(corner, 1.0F), 1.0E-5F);
				assertEquals(plate.face().v(corner), plate.v(corner, 1.0F), 1.0E-5F);
			}
		}
	}

	/** Chaque plaque en place est un rectangle de sa face, à sa place et avec sa texture ; aucune n'en recouvre une autre, aucun trou ne reste. */
	@Test
	void platesInPlaceTileEveryFace() {
		Map<Quad, List<float[]>> tiles = new IdentityHashMap<>();
		for (FoldPlate plate : plates()) {
			Quad face = plate.face();
			float[] from = onFace(plate, 0);
			float[] to = onFace(plate, 2);
			assertArrayEquals(new float[] {to[0], from[1]}, onFace(plate, 1), 1.0E-4F, "plaque de travers");
			assertArrayEquals(new float[] {from[0], to[1]}, onFace(plate, 3), 1.0E-4F, "plaque de travers");
			assertTrue(from[0] > -1.0E-4F && from[1] > -1.0E-4F && to[0] < 1.0001F && to[1] < 1.0001F && from[0] < to[0] && from[1] < to[1],
				"plaque hors de sa face : " + Arrays.toString(from) + " à " + Arrays.toString(to));
			for (int corner = 0; corner < 4; corner++) {
				float[] at = onFace(plate, corner);
				assertEquals(face.u(0) + (face.u(1) - face.u(0)) * at[0], plate.u(corner, 1.0F), 1.0E-5F, "texture");
				assertEquals(face.v(0) + (face.v(3) - face.v(0)) * at[1], plate.v(corner, 1.0F), 1.0E-5F, "texture");
			}
			tiles.computeIfAbsent(face, unknown -> new ArrayList<>()).add(new float[] {from[0], from[1], to[0], to[1]});
		}
		assertEquals(HELMET.folding().formed().solid().size(), tiles.size(), "faces du casque formé sans plaque");
		for (List<float[]> face : tiles.values()) {
			double covered = 0.0;
			for (int i = 0; i < face.size(); i++) {
				float[] a = face.get(i);
				covered += (a[2] - a[0]) * (a[3] - a[1]);
				for (float[] b : face.subList(i + 1, face.size())) {
					assertTrue(Math.min(a[2], b[2]) - Math.max(a[0], b[0]) < 1.0E-4F || Math.min(a[3], b[3]) - Math.max(a[1], b[1]) < 1.0E-4F,
						"plaques l'une sur l'autre");
				}
			}
			assertEquals(1.0, covered, 1.0E-3, "face mal couverte");
		}
	}

	/** Coin d'une plaque en place, le long du haut de sa face puis de son côté, de 0 à 1 ; vérifie qu'il est sur la face. */
	private static float[] onFace(FoldPlate plate, int corner) {
		Quad face = plate.face();
		Vector3f origin = new Vector3f(face.x(0), face.y(0), face.z(0));
		Vector3f top = new Vector3f(face.x(1), face.y(1), face.z(1)).sub(origin);
		Vector3f side = new Vector3f(face.x(3), face.y(3), face.z(3)).sub(origin);
		Vector3f at = new Vector3f(plate.x(corner, 1.0F, 0.0F), plate.y(corner, 1.0F, 0.0F), plate.z(corner, 1.0F, 0.0F)).sub(origin);
		float skew = top.dot(side);
		float area = top.lengthSquared() * side.lengthSquared() - skew * skew;
		float across = (at.dot(top) * side.lengthSquared() - at.dot(side) * skew) / area;
		float down = (at.dot(side) * top.lengthSquared() - at.dot(top) * skew) / area;
		assertEquals(0.0F, top.mul(across).add(side.mul(down)).distance(at), 1.0E-5F, "plaque décollée de sa face");
		return new float[] {across, down};
	}

	@Test
	void everyPlateGoesFromFormedToGoneWithoutComingBack() {
		for (FoldPlate plate : plates()) {
			assertEquals(1.0F, plate.formed(0.0F), "casque fermé");
			assertEquals(0.0F, plate.formed(1.0F), 1.0E-5F, "casque ouvert");
			float before = 1.0F;
			for (int step = 0; step <= STEPS; step++) {
				float formed = plate.formed((float) step / STEPS);
				assertTrue(formed <= before);
				before = formed;
			}
		}
	}

	/** Le museau part d'abord, l'oreille en dernier. */
	@Test
	void snoutLeavesFirstAndEarLast() {
		List<FoldPlate> order = new ArrayList<>(plates());
		order.sort(Comparator.comparingInt(plate -> IntStream.rangeClosed(0, STEPS).filter(step -> plate.formed((float) step / STEPS) <= HelmetFold.GONE)
			.findFirst().orElse(STEPS)));
		int tenth = order.size() / 10;
		double first = order.subList(0, tenth).stream().mapToDouble(plate -> plate.z(0, 0.0F, 0.0F)).average().orElseThrow();
		double last = order.subList(order.size() - tenth, order.size()).stream().mapToDouble(plate -> plate.z(0, 0.0F, 0.0F)).average().orElseThrow();
		assertTrue(first < -3.0 / 16.0 && last > 0.0, "premières plaques à z = " + first + ", dernières à z = " + last);
	}

	/** Une plaque en chemin reste au casque : elle ne traverse ni l'écran ni, au poste fermé, la coque. */
	@Test
	void platesStayCloseToTheHead() {
		CockpitFit fit = CockpitFit.of(SuitSlot.HELMET);
		float reach = 0.0F;
		float cockpit = 0.0F;
		for (int step = 0; step <= STEPS; step++) {
			for (FoldPlate plate : plates()) {
				float formed = plate.formed((float) step / STEPS);
				float lift = HelmetFold.lift(formed);
				for (int corner = 0; corner < 4; corner++) {
					reach = Math.max(reach, Math.max(Math.abs(plate.x(corner, formed, lift)), Math.abs(plate.z(corner, formed, lift))));
					cockpit = Math.max(cockpit, Math.max(Math.abs(fit.x(plate.x(corner, formed, 0.0F))), Math.abs(fit.z(plate.z(corner, formed, 0.0F)))));
				}
			}
		}
		assertTrue(reach * 16.0F < 9.0F, "plaque à " + reach * 16.0F + " unités du milieu de la tête");
		assertTrue(cockpit * 16.0F < 4.0F + 1.1F, "au poste : " + cockpit * 16.0F);
	}

	@Test
	void lowerDetailMeansFewerPlates() {
		assertTrue(HELMET.folding().farPlates().size() < plates().size() / 2);
		assertEquals(0, HELMET.folding().formed().glass().size(), "aucune vitre à replier : elles n'auraient pas de plaques");
		assertEquals(0, HELMET.moving().quads() + HELMET.flames().size());
	}
}
