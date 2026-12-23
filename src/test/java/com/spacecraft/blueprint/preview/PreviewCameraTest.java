package com.spacecraft.blueprint.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** {@link PreviewCamera} : cadrage, gestes, bornes, rotation automatique et cadence des rendus. */
class PreviewCameraTest {
	private static final float EPS = 1.0e-4F;

	/** Le plan entier tient dans la vue au zoom 1, quelle que soit l'orientation (8 coins projetés, boîtes 1³ et 32 × 16 × 48). */
	@Test
	void framingKeepsTheWholeBoxInView() {
		for (int[] box : new int[][] {{1, 1, 1}, {32, 16, 48}, {1, 1, 64}, {64, 2, 2}}) {
			float radius = PreviewCamera.radius(box[0], box[1], box[2]);
			float viewSize = 136.0F;
			float perBlock = PreviewCamera.pixelsPerBlock(viewSize, radius, 1.0F);
			float widest = 0.0F;
			for (float yaw = 0.0F; yaw < 360.0F; yaw += 15.0F) {
				for (float pitch = PreviewCamera.MIN_PITCH; pitch <= PreviewCamera.MAX_PITCH; pitch += 10.0F) {
					widest = Math.max(widest, widestCorner(box, yaw, pitch) * perBlock);
				}
			}
			assertTrue(widest <= viewSize / 2.0F + EPS, "boîte " + box[0] + "×" + box[1] + "×" + box[2] + " : " + widest + " px du centre");
			// La sphère englobante remplit 2 × 0,42 du côté : la boîte n'est pas minuscule non plus.
			assertTrue(widest >= viewSize * 0.2F, "boîte " + box[0] + "×" + box[1] + "×" + box[2] + " trop petite : " + widest);
		}
		assertEquals(0.5F * (float) Math.sqrt(3.0), PreviewCamera.radius(1, 1, 1), EPS);
		assertEquals(0.5F * (float) Math.sqrt(32 * 32 + 16 * 16 + 48 * 48), PreviewCamera.radius(32, 16, 48), EPS);
		assertEquals(136.0F * 0.42F / PreviewCamera.radius(32, 16, 48) * 2.0F, PreviewCamera.pixelsPerBlock(136.0F, PreviewCamera.radius(32, 16, 48), 2.0F),
			EPS);
	}

	/** Plus grande coordonnée d'écran (x ou y) des coins de la boîte centrée, après lacet puis tangage. */
	private static float widestCorner(int[] box, float yawDegrees, float pitchDegrees) {
		double yaw = Math.toRadians(yawDegrees);
		double pitch = Math.toRadians(pitchDegrees);
		float widest = 0.0F;
		for (int corner = 0; corner < 8; corner++) {
			double x = ((corner & 1) != 0 ? 0.5 : -0.5) * box[0];
			double y = ((corner & 2) != 0 ? 0.5 : -0.5) * box[1];
			double z = ((corner & 4) != 0 ? 0.5 : -0.5) * box[2];
			double x1 = x * Math.cos(yaw) + z * Math.sin(yaw);
			double z1 = -x * Math.sin(yaw) + z * Math.cos(yaw);
			double y2 = y * Math.cos(pitch) - z1 * Math.sin(pitch);
			widest = (float) Math.max(widest, Math.max(Math.abs(x1), Math.abs(y2)));
		}
		return widest;
	}

	@Test
	void dragRotatesAndClampsThePitch() {
		PreviewCamera camera = new PreviewCamera();
		camera.drag(10, 10, 0L);
		assertEquals(PreviewCamera.DEFAULT_YAW, camera.yaw(), EPS, "sans glisser, rien ne bouge");
		camera.press(1_000L);
		camera.drag(10, 5, 1_010L);
		assertEquals(PreviewCamera.DEFAULT_YAW + 8.0F, camera.yaw(), EPS);
		assertEquals(PreviewCamera.DEFAULT_PITCH + 4.0F, camera.pitch(), EPS);
		camera.drag(0, 1_000, 1_020L);
		assertEquals(PreviewCamera.MAX_PITCH, camera.pitch(), EPS);
		camera.drag(0, -10_000, 1_030L);
		assertEquals(PreviewCamera.MIN_PITCH, camera.pitch(), EPS);
		camera.drag(500, 0, 1_040L);
		assertTrue(camera.yaw() >= 0.0F && camera.yaw() < 360.0F, "lacet ramené dans [0, 360) : " + camera.yaw());
		assertEquals((PreviewCamera.DEFAULT_YAW + 8.0F + 400.0F) % 360.0F, camera.yaw(), EPS);
		camera.release(1_050L);
		assertFalse(camera.dragging());
	}

	@Test
	void wheelZoomsWithinBounds() {
		PreviewCamera camera = new PreviewCamera();
		camera.scroll(1, 0L);
		assertEquals(1.1F, camera.zoom(), EPS);
		camera.scroll(-2, 0L);
		assertEquals(1.0F / 1.1F, camera.zoom(), EPS);
		camera.scroll(100, 0L);
		assertEquals(PreviewCamera.MAX_ZOOM, camera.zoom(), EPS);
		camera.scroll(-100, 0L);
		assertEquals(PreviewCamera.MIN_ZOOM, camera.zoom(), EPS);
		camera.scroll(Double.NaN, 0L);
		assertEquals(PreviewCamera.MIN_ZOOM, camera.zoom(), EPS);
	}

	@Test
	void aWheelNotchIsAGesture() {
		PreviewCamera camera = new PreviewCamera();
		assertTrue(camera.autoRotating(10_000L));
		camera.scroll(1, 10_000L);
		assertFalse(camera.autoRotating(10_000L + PreviewCamera.RESUME_DELAY_MS - 1L), "en pause 3 s après un cran de molette");
		assertTrue(camera.autoRotating(10_000L + PreviewCamera.RESUME_DELAY_MS));
		camera.scroll(0.0, 20_000L);
		assertTrue(camera.autoRotating(20_000L), "un cran nul n'est pas un geste");
	}

	@Test
	void doubleClickResetsTheView() {
		PreviewCamera camera = new PreviewCamera();
		assertFalse(camera.press(1_000L));
		camera.drag(40, 20, 1_050L);
		camera.release(1_060L);
		camera.scroll(3, 1_070L);
		assertFalse(camera.press(2_000L), "appuis espacés : pas de double-clic");
		camera.release(2_010L);
		assertTrue(camera.press(2_000L + PreviewCamera.DOUBLE_CLICK_MS), "second appui à temps : double-clic");
		camera.release(2_300L);
		assertEquals(PreviewCamera.DEFAULT_YAW, camera.yaw(), EPS);
		assertEquals(PreviewCamera.DEFAULT_PITCH, camera.pitch(), EPS);
		assertEquals(1.0F, camera.zoom(), EPS);
		assertFalse(camera.press(2_400L), "un troisième appui ne fait pas un second double-clic");
	}

	@Test
	void autoRotationPausesDuringADragAndThreeSecondsAfter() {
		PreviewCamera camera = new PreviewCamera();
		for (long t = 0L; t <= 1_000L; t += 100L) {
			camera.advance(t);
		}
		assertEquals(PreviewCamera.DEFAULT_YAW + 18.0F, camera.yaw(), EPS, "18°/s dès le départ");
		camera.advance(11_000L);
		assertEquals(PreviewCamera.DEFAULT_YAW + 18.0F + 18.0F * 0.25F, camera.yaw(), EPS, "pas borné après une pause");

		camera.press(12_000L);
		float held = camera.yaw();
		camera.advance(12_100L);
		camera.advance(12_200L);
		assertEquals(held, camera.yaw(), EPS, "en pause pendant le glisser");
		camera.release(13_000L);
		for (long t = 13_100L; t <= 15_900L; t += 100L) {
			camera.advance(t);
		}
		assertEquals(held, camera.yaw(), EPS, "en pause pendant 3 s après");
		assertFalse(camera.autoRotating(15_999L));
		assertTrue(camera.autoRotating(16_000L));
		camera.advance(16_000L);
		camera.advance(16_100L);
		assertEquals(held + 1.8F, camera.yaw(), EPS, "reprise");
	}

	/** Au plus 30 rendus par seconde ; 10 en rotation automatique au-delà de 60 000 quads ; aucun rendu d'une vue immobile. */
	@Test
	void renderCadence() {
		assertEquals(30, renders(new PreviewCamera(), 1_000, false));
		assertEquals(30, renders(new PreviewCamera(), PreviewCamera.HEAVY_QUADS, false));
		assertEquals(10, renders(new PreviewCamera(), PreviewCamera.HEAVY_QUADS + 1, false));
		assertEquals(30, renders(new PreviewCamera(), PreviewCamera.HEAVY_QUADS + 1, true), "un glisser garde 30 Hz");

		PreviewCamera still = new PreviewCamera();
		still.press(0L);
		PreviewCamera.View first = still.view(0L, 100);
		for (long t = 0L; t < 2_000L; t += 7L) {
			assertSame(first, still.view(t, 100), "vue immobile : même vue, texture réutilisée");
		}
		still.drag(5, 0, 2_000L);
		assertNotEquals(first, still.view(2_000L, 100));
	}

	/** Vues différentes rendues en 1 s à 144 images par seconde, avec rotation automatique ou glisser continu. */
	private static int renders(PreviewCamera camera, int quads, boolean dragging) {
		long start = 10_000L;
		if (dragging) {
			camera.press(start - 1L);
		}
		PreviewCamera.View last = null;
		int changes = 0;
		for (int frame = 0; frame < 144; frame++) {
			long now = start + frame * 1_000L / 144L;
			if (dragging) {
				camera.drag(1, 0, now);
			} else {
				camera.advance(now);
			}
			PreviewCamera.View view = camera.view(now, quads);
			if (!view.equals(last)) {
				changes++;
				last = view;
			}
		}
		return changes;
	}
}
