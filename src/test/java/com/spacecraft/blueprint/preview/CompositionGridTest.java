package com.spacecraft.blueprint.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Grille de la composition ({@link CompositionGrid}, P9_DESIGN §9.9) dans la vue du panneau d'aperçu : nombre de cases, grille
 * centrée avec la place de la barre de défilement, défilement borné, case sous la souris.
 */
class CompositionGridTest {
	/** Panneau à droite d'un coffre 9 × 6 centré dans un écran de {@code w × h} px d'interface. */
	private static PreviewLayout chest(int w, int h) {
		return PreviewLayout.compute(w, h, (w - 176) / 2, (h - 222) / 2, 176, 222).orElseThrow();
	}

	@Test
	void slotsFitTheView() {
		for (int[] screen : new int[][] {{640, 360}, {480, 270}, {427, 240}, {426, 240}}) {
			PreviewLayout layout = chest(screen[0], screen[1]);
			CompositionGrid grid = CompositionGrid.in(layout);
			int size = layout.viewSize();
			int left = grid.x() - layout.viewX();
			int right = layout.viewX() + size - (grid.x() + grid.columns() * CompositionGrid.SLOT);
			assertTrue(left >= CompositionGrid.GUTTER / 2 && right >= CompositionGrid.GUTTER / 2, "marges pour la barre : " + left + ", " + right);
			assertTrue(Math.abs(left - right) <= 1, "grille centrée");
			assertTrue(grid.y() > layout.viewY() && grid.y() + grid.rows() * CompositionGrid.SLOT < layout.viewY() + size, "grille dans la vue");
			assertTrue(size - grid.columns() * CompositionGrid.SLOT < CompositionGrid.GUTTER + CompositionGrid.SLOT, "pas de colonne perdue");
		}
		CompositionGrid large = CompositionGrid.in(chest(640, 360));
		assertEquals(8, large.columns(), "vue de 158 px");
		assertEquals(8, large.rows());
		CompositionGrid small = CompositionGrid.in(chest(426, 240));
		assertEquals(5, small.columns(), "vue de 109 px");
		assertEquals(5, small.rows());
	}

	@Test
	void scrollIsBounded() {
		CompositionGrid grid = new CompositionGrid(0, 0, 8, 8);
		assertEquals(0, grid.totalRows(0));
		assertEquals(1, grid.totalRows(8));
		assertEquals(2, grid.totalRows(9));
		assertEquals(0, grid.maxScroll(64), "tout tient");
		assertEquals(1, grid.maxScroll(65));
		assertEquals(5, grid.maxScroll(100));
		assertEquals(0, grid.clampScroll(-3, 100));
		assertEquals(5, grid.clampScroll(42, 100));
		assertEquals(0, grid.clampScroll(2, 10), "rien à faire défiler");
	}

	@Test
	void slotUnderTheMouse() {
		CompositionGrid grid = new CompositionGrid(100, 50, 8, 8);
		assertEquals(0, grid.indexAt(100, 50, 0, 100));
		assertEquals(0, grid.indexAt(117.9, 67.9, 0, 100), "bord de la première case");
		assertEquals(1, grid.indexAt(118, 50, 0, 100));
		assertEquals(8, grid.indexAt(100, 68, 0, 100), "deuxième ligne");
		assertEquals(24 + 3, grid.indexAt(100 + 3 * 18 + 5, 50 + 5, 3, 100), "trois lignes défilées");
		assertEquals(5 * 8, grid.indexAt(100, 50, 9, 100), "défilement borné à 5 lignes");
		assertEquals(-1, grid.indexAt(99, 50, 0, 100), "à gauche");
		assertEquals(-1, grid.indexAt(100 + 8 * 18, 50, 0, 100), "à droite");
		assertEquals(-1, grid.indexAt(100, 50 + 8 * 18, 0, 100), "en dessous");
		assertEquals(-1, grid.indexAt(100 + 18 * 3, 50, 0, 3), "case vide après le dernier bloc");
		assertEquals(2, grid.indexAt(100 + 18 * 2, 50, 0, 3));
		assertEquals(118, grid.slotX(9));
		assertEquals(68, grid.slotY(9));
	}
}
