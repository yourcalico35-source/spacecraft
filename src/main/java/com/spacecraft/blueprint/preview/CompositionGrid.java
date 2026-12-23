package com.spacecraft.blueprint.preview;

/**
 * Grille de la composition d'un plan dans le panneau d'aperçu (P9_DESIGN §9.9, composition) : cases de {@value #SLOT} px comme
 * celles d'un coffre, à la place de la vue 3D. Pur, testé en JUnit ({@code CompositionGridTest}).
 *
 * <p>Autant de colonnes et de lignes que la vue en tient, en gardant au moins {@value #GUTTER} px à droite pour la barre de
 * défilement ; grille centrée dans la vue. Défilement par lignes entières, borné entre 0 et {@link #maxScroll}.
 *
 * @param x       bord gauche de la première case
 * @param y       bord haut de la première case
 * @param columns colonnes
 * @param rows    lignes visibles
 */
public record CompositionGrid(int x, int y, int columns, int rows) {
	/** Côté d'une case, bord compris (16 px d'icône). */
	public static final int SLOT = 18;
	/** Place gardée pour la barre de défilement, à droite. */
	public static final int GUTTER = 8;

	/** Grille dans la vue du panneau {@code layout}. */
	public static CompositionGrid in(PreviewLayout layout) {
		int size = layout.viewSize();
		int columns = Math.max(1, (size - GUTTER) / SLOT);
		int rows = Math.max(1, (size - 2) / SLOT);
		return new CompositionGrid(layout.viewX() + (size - columns * SLOT) / 2, layout.viewY() + (size - rows * SLOT) / 2, columns, rows);
	}

	/** Lignes nécessaires pour {@code count} blocs. */
	public int totalRows(int count) {
		return (Math.max(0, count) + columns - 1) / columns;
	}

	/** Défilement maximal, en lignes, pour {@code count} blocs (0 quand tout tient). */
	public int maxScroll(int count) {
		return Math.max(0, totalRows(count) - rows);
	}

	/** {@code scroll} ramené entre 0 et {@link #maxScroll}. */
	public int clampScroll(int scroll, int count) {
		return Math.clamp(scroll, 0, maxScroll(count));
	}

	/** Bord gauche de la case visible d'indice {@code visible} (0 en haut à gauche). */
	public int slotX(int visible) {
		return x + (visible % columns) * SLOT;
	}

	/** Bord haut de la case visible d'indice {@code visible}. */
	public int slotY(int visible) {
		return y + (visible / columns) * SLOT;
	}

	/**
	 * Indice du bloc sous le point ({@code mouseX}, {@code mouseY}), défilement {@code scroll} compris, ou -1 (hors des cases, ou
	 * case vide après le dernier des {@code count} blocs).
	 */
	public int indexAt(double mouseX, double mouseY, int scroll, int count) {
		if (mouseX < x || mouseY < y || mouseX >= x + columns * SLOT || mouseY >= y + rows * SLOT) {
			return -1;
		}
		int column = (int) ((mouseX - x) / SLOT);
		int row = (int) ((mouseY - y) / SLOT);
		int index = (row + clampScroll(scroll, count)) * columns + column;
		return index < count ? index : -1;
	}
}
