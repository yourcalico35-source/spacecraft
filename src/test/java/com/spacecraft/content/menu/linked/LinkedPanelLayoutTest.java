package com.spacecraft.content.menu.linked;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Géométrie du panneau des conteneurs reliés ({@link LinkedPanelLayout}), à gauche d'un coffre de 176 px centré. */
class LinkedPanelLayoutTest {
	private static final int CHEST_W = 176;

	private static Optional<LinkedPanelLayout> chest(int w, int h, int count) {
		return LinkedPanelLayout.compute(w, h, (w - CHEST_W) / 2, count, 0);
	}

	private static LinkedPanelLayout panel(int w, int h, int count) {
		return chest(w, h, count).orElseThrow(() -> new AssertionError("pas de panneau en " + w + "×" + h));
	}

	@Test
	void widthFollowsTheRoom() {
		// 1920 × 1080 aux échelles 1 à 4, 1280 × 720 à l'échelle 3 (automatique).
		assertEquals(150, panel(1920, 1080, 6).width(), "échelle 1");
		assertEquals(150, panel(960, 540, 6).width(), "échelle 2");
		assertEquals(150, panel(640, 360, 6).width(), "échelle 3");
		assertEquals(147, panel(480, 270, 6).width(), "échelle 4");
		assertEquals(120, panel(427, 240, 6).width(), "1280 × 720");
		// Plus petite interface du jeu : icônes seules, avec ou sans barre de défilement.
		LinkedPanelLayout narrow = panel(320, 240, 6);
		assertFalse(narrow.wide(), "réduit aux icônes");
		assertEquals(31, narrow.width(), "réduit");
		assertEquals(37, panel(320, 240, 20).width(), "réduit, avec barre de défilement");
		assertTrue(chest(240, 240, 6).isEmpty(), "27 px de place : rien");
		assertTrue(LinkedPanelLayout.compute(427, 240, 0, 6, 0).isEmpty(), "fenêtre collée à gauche : rien");
	}

	@Test
	void staysOnTheScreenBesideTheWindow() {
		for (int w = 176; w <= 960; w += 7) {
			for (int h = 20; h <= 540; h += 13) {
				for (int count : new int[] {0, 1, 2, 5, 9, 128}) {
					Optional<LinkedPanelLayout> found = chest(w, h, count);
					if (count < 2) {
						assertTrue(found.isEmpty(), "moins de deux conteneurs");
						continue;
					}
					if (found.isEmpty()) {
						continue;
					}
					LinkedPanelLayout layout = found.get();
					String where = w + "×" + h + ", " + count + " : " + layout;
					assertTrue(layout.x() >= LinkedPanelLayout.EDGE && layout.x() + layout.width() + LinkedPanelLayout.MARGIN == (w - CHEST_W) / 2, where);
					assertTrue(layout.y() >= LinkedPanelLayout.EDGE && layout.y() + layout.height() <= h - LinkedPanelLayout.EDGE, where);
					assertTrue(layout.rows() >= 1 && layout.rows() <= LinkedPanelLayout.MAX_ROWS && layout.rows() <= count, where);
					assertTrue(layout.rowWidth() >= LinkedPanelLayout.SLOT, where);
				}
			}
		}
	}

	/** Ni sur le panneau, ni dans l'espace qui le sépare de la fenêtre, une pile au curseur n'est jetée ; ailleurs, le jeu décide. */
	@Test
	void nothingIsThrownBetweenThePanelAndTheWindow() {
		LinkedPanelLayout layout = panel(640, 360, 6);
		int leftPos = (640 - CHEST_W) / 2;
		double y = layout.y() + 20.0;
		assertTrue(layout.shields(layout.x(), y), "bord gauche du panneau");
		assertFalse(layout.shields(layout.x() - 0.5, y), "à gauche du panneau");
		assertFalse(layout.contains(leftPos - 0.5, y), "l'espace n'est pas le panneau");
		for (double x = layout.x() + layout.width(); x < leftPos; x += 0.25) {
			assertTrue(layout.shields(x, y), "espace, " + x);
		}
		assertFalse(layout.shields(leftPos, y), "la fenêtre");
		assertTrue(layout.shields(leftPos - 1.0, layout.y()) && !layout.shields(leftPos - 1.0, layout.y() - 0.5), "haut");
		assertFalse(layout.shields(leftPos - 1.0, layout.y() + layout.height()), "bas");
	}

	/** Conteneurs non listés : une ligne de plus, la dernière ; aucune sans eux. */
	@Test
	void omittedContainersTakeOneMoreRow() {
		LinkedPanelLayout layout = LinkedPanelLayout.compute(640, 360, 232, 128, 16).orElseThrow();
		assertEquals(129, layout.count(), "128 conteneurs et la ligne des autres");
		assertEquals(121, layout.maxScroll());
		assertEquals(128, layout.indexAt(layout.listX() + 2, layout.listY() + 7 * LinkedPanelLayout.ROW, layout.maxScroll()), "dernière ligne");
		assertEquals(128, LinkedPanelLayout.compute(640, 360, 232, 128, 0).orElseThrow().count(), "tout est listé");
		assertTrue(LinkedPanelLayout.compute(640, 360, 232, 1, 3).isEmpty(), "un seul listé : pas de panneau");
	}

	@Test
	void rowsAndScrolling() {
		LinkedPanelLayout layout = panel(640, 360, 20);
		int x = layout.listX() + 2;
		assertEquals(0, layout.indexAt(x, layout.listY(), 0), "première ligne");
		assertEquals(7, layout.indexAt(x, layout.listY() + 8 * LinkedPanelLayout.ROW - 1, 0), "dernière ligne visible");
		assertEquals(-1, layout.indexAt(x, layout.listY() + 8 * LinkedPanelLayout.ROW, 0), "sous la liste");
		assertEquals(-1, layout.indexAt(x, layout.listY() - 1, 0), "en-tête");
		assertEquals(19, layout.indexAt(x, layout.listY() + 8 * LinkedPanelLayout.ROW - 1, 99), "défilement borné");
		assertEquals(-1, layout.indexAt(layout.scrollbarX() + 1, layout.listY() + 3, 0), "barre de défilement");
		assertTrue(layout.inScrollbar(layout.scrollbarX() + 1, layout.listY() + 3), "barre de défilement");
		assertEquals(12, layout.maxScroll());
		assertEquals(0, layout.scrollAt(layout.listY()), "barre tirée en haut");
		assertEquals(12, layout.scrollAt(layout.listY() + layout.scrollbarHeight()), "barre tirée en bas");
		assertEquals(layout.listY(), layout.thumbY(0));
		assertEquals(layout.listY() + layout.scrollbarHeight() - layout.thumbHeight(), layout.thumbY(12));
		assertEquals(8, layout.reveal(0, 15), "ligne 15 montrée en bas");
		assertEquals(3, layout.reveal(9, 3), "ligne 3 montrée en haut");
		assertEquals(5, layout.reveal(5, 8), "déjà visible");
		assertFalse(panel(640, 360, 8).scrollable(), "huit lignes tiennent");
	}
}
