package com.spacecraft.blueprint.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Géométrie du panneau d'aperçu ({@link PreviewLayout}, P9_DESIGN §9.9), à droite d'un coffre 9 × 6 (176 × 222 px d'interface,
 * centré comme le fait {@code AbstractContainerScreen}) : repères du plan (largeur du panneau, côté de la vue), place insuffisante
 * en largeur et en hauteur, zones de la souris.
 */
class PreviewLayoutTest {
	private static final int CHEST_W = 176;
	private static final int CHEST_H = 222;

	/** Panneau à droite d'un coffre 9 × 6 centré dans un écran de {@code w × h} px d'interface. */
	private static Optional<PreviewLayout> chest(int w, int h) {
		return PreviewLayout.compute(w, h, (w - CHEST_W) / 2, (h - CHEST_H) / 2, CHEST_W, CHEST_H);
	}

	private static void expect(int w, int h, int width, int view) {
		PreviewLayout layout = chest(w, h).orElseThrow(() -> new AssertionError("pas de panneau en " + w + "×" + h));
		assertEquals(width, layout.width(), "largeur du panneau en " + w + "×" + h);
		assertEquals(view, layout.viewSize(), "côté de la vue en " + w + "×" + h);
		assertEquals(layout.x() + (layout.width() - view) / 2, layout.viewX(), "vue centrée");
		assertEquals(layout.y() + PreviewLayout.HEADER + PreviewLayout.PADDING, layout.viewY(), "vue sous l'en-tête");
		assertTrue(layout.viewY() + view < layout.summaryY(), "bande sous la vue");
		assertTrue(layout.summaryY() + PreviewLayout.SUMMARY <= layout.footerY(), "bande au-dessus du pied");
		assertTrue(layout.x() + layout.width() <= w - PreviewLayout.MARGIN, "panneau dans l'écran");
	}

	@Test
	void referencePoints() {
		expect(480, 270, 144, 136); // 1920 × 1080, échelle 4 (automatique)
		expect(640, 360, 200, 158); // 1920 × 1080, échelle 3 (178 avant la bande de la composition)
		expect(426, 240, 117, 109); // 1280 × 720, échelle 3 (repère du plan, largeur arrondie par défaut)
		expect(427, 240, 118, 110); // 1280 × 720, échelle 3 : Minecraft arrondit la largeur d'interface par excès
		assertTrue(chest(320, 180).isEmpty(), "1280 × 720, échelle 4 forcée : rien");
	}

	@Test
	void tooNarrowOrTooLowShowsNothing() {
		// Place disponible : écran − (gauche + fenêtre + marge) − marge.
		int left = 10;
		assertTrue(PreviewLayout.compute(left + CHEST_W + 4 + 95 + 4, 400, left, 10, CHEST_W, CHEST_H).isEmpty(), "95 px de place");
		assertEquals(96, PreviewLayout.compute(left + CHEST_W + 4 + 96 + 4, 400, left, 10, CHEST_W, CHEST_H).orElseThrow().width(), "96 px");
		// Fenêtre basse : en-tête + bande + pied + 64 px de vue au moins.
		int minimum = PreviewLayout.HEADER + PreviewLayout.SUMMARY + PreviewLayout.FOOTER + PreviewLayout.MIN_VIEW;
		assertTrue(PreviewLayout.compute(800, 600, 10, 10, CHEST_W, minimum - 1).isEmpty(), "fenêtre trop basse");
		assertTrue(PreviewLayout.compute(800, 600, 10, 10, CHEST_W, minimum).isPresent(), "juste assez haute");
		// Écran bas : la hauteur est bornée par le bas de l'écran.
		assertTrue(PreviewLayout.compute(800, 10 + minimum + 4 - 1, 10, 10, CHEST_W, CHEST_H).isEmpty(), "écran trop bas");
	}

	@Test
	void mouseZones() {
		PreviewLayout layout = chest(640, 360).orElseThrow();
		assertTrue(layout.contains(layout.x(), layout.y()));
		assertFalse(layout.contains(layout.x() - 1, layout.y()));
		assertFalse(layout.contains(layout.x() + layout.width(), layout.y()));
		// L'espace entre la fenêtre et le panneau : hors du panneau, mais rien n'y est jeté.
		assertTrue(layout.shields(layout.x() - PreviewLayout.MARGIN, layout.y()) && layout.shields(layout.x() + layout.width() - 1, layout.y()));
		assertFalse(layout.shields(layout.x() - PreviewLayout.MARGIN - 1, layout.y()));
		assertFalse(layout.shields(layout.x() + layout.width(), layout.y()));
		assertTrue(layout.inView(layout.viewX() + 1, layout.viewY() + 1));
		assertFalse(layout.inView(layout.x() + 1, layout.y() + 1), "en-tête hors de la vue");
		assertFalse(layout.inView(layout.viewX(), layout.summaryY()), "bande hors de la vue");
	}
}
