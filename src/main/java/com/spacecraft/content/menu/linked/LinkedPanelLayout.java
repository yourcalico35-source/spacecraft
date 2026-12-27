package com.spacecraft.content.menu.linked;

import java.util.Optional;

/**
 * Géométrie du panneau « Conteneurs reliés », à gauche de la fenêtre d'un conteneur, en pixels d'interface. Pur, testé en JUnit.
 *
 * <p>Règles : le panneau finit à {@value #MARGIN} px de la fenêtre. Large ({@code wide} : icône, nom et barre) dès {@value #MIN_WIDE} px
 * de place, jusqu'à {@value #MAX_WIDE} ; sinon réduit aux icônes ; sinon absent. Une ligne par conteneur, {@value #MAX_ROWS} au plus à la
 * fois, le reste par défilement. Il est centré sur la hauteur de l'écran, sans regard à celle de la fenêtre : en passant d'un petit
 * conteneur à un grand, les lignes ne bougent pas sous le curseur. Quand tous les conteneurs ne sont pas listés, une dernière ligne le
 * dit ({@code omitted}).
 *
 * @param x          bord gauche du panneau
 * @param y          bord haut du panneau
 * @param width      largeur du panneau
 * @param height     hauteur du panneau
 * @param rows       lignes visibles
 * @param count      lignes de la liste : conteneurs, puis celle des non listés s'il y en a
 * @param wide       noms affichés ; sinon, icônes seules
 */
public record LinkedPanelLayout(int x, int y, int width, int height, int rows, int count, boolean wide) {
	/** Espace entre le panneau et la fenêtre. */
	public static final int MARGIN = 3;
	/** Espace gardé au bord de l'écran. */
	public static final int EDGE = 2;
	/** Entre le bord du panneau et son contenu. */
	public static final int PADDING = 5;
	/** Hauteur de l'en-tête du panneau large (titre). */
	public static final int HEADER = 17;
	/** Case d'icône, relief compris, comme un emplacement du jeu. */
	public static final int SLOT = 18;
	public static final int ROW = 20;
	public static final int MAX_ROWS = 8;
	public static final int MIN_WIDE = 90;
	public static final int MAX_WIDE = 150;
	/** Barre de défilement et l'espace qui la précède. */
	public static final int SCROLLBAR = 4;
	public static final int SCROLL_GAP = 2;
	/** Panneau réduit : icône, barre de remplissage verticale. */
	private static final int NARROW = 2 * PADDING + SLOT + 3;
	private static final int THUMB_MIN = 10;

	/**
	 * Panneau de {@code entries} conteneurs, et de {@code omitted} autres non listés, pour un écran de {@code screenW × screenH} px d'interface dont la fenêtre commence à
	 * {@code leftPos} ; vide s'il n'y a pas la place, ou moins de deux conteneurs.
	 */
	public static Optional<LinkedPanelLayout> compute(int screenW, int screenH, int leftPos, int entries, int omitted) {
		if (entries < 2 || leftPos > screenW) {
			return Optional.empty();
		}
		int count = entries + (omitted > 0 ? 1 : 0);
		int available = leftPos - MARGIN - EDGE;
		boolean wide = available >= MIN_WIDE;
		int header = wide ? HEADER : PADDING;
		int rows = Math.min(Math.min(count, MAX_ROWS), (screenH - 2 * EDGE - header - PADDING) / ROW);
		if (rows < 1) {
			return Optional.empty();
		}
		int width = wide ? Math.min(available, MAX_WIDE) : NARROW + (count > rows ? SCROLL_GAP + SCROLLBAR : 0);
		if (width > available) {
			return Optional.empty();
		}
		int height = header + rows * ROW + PADDING;
		return Optional.of(new LinkedPanelLayout(leftPos - MARGIN - width, (screenH - height) / 2, width, height, rows, count, wide));
	}

	public boolean contains(double mouseX, double mouseY) {
		return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
	}

	/** Le point est-il sur le panneau ou dans l'espace qui le sépare de la fenêtre ? Rien n'y est jeté. */
	public boolean shields(double mouseX, double mouseY) {
		return mouseX >= x && mouseX < x + width + MARGIN && mouseY >= y && mouseY < y + height;
	}

	/** Bord gauche des lignes. */
	public int listX() {
		return x + PADDING;
	}

	/** Haut de la première ligne visible. */
	public int listY() {
		return y + (wide ? HEADER : PADDING);
	}

	/** Largeur d'une ligne, barre de défilement exclue. */
	public int rowWidth() {
		return width - 2 * PADDING - (scrollable() ? SCROLL_GAP + SCROLLBAR : 0);
	}

	/** Bord gauche de la barre de défilement. */
	public int scrollbarX() {
		return x + width - PADDING - SCROLLBAR;
	}

	/** Hauteur de la barre de défilement, celle des lignes. */
	public int scrollbarHeight() {
		return rows * ROW - (ROW - SLOT);
	}

	public boolean scrollable() {
		return count > rows;
	}

	public int maxScroll() {
		return Math.max(0, count - rows);
	}

	public int clampScroll(int scroll) {
		return Math.clamp(scroll, 0, maxScroll());
	}

	/** Ligne sous le point, liste défilée de {@code scroll} lignes, ou -1. */
	public int indexAt(double mouseX, double mouseY, int scroll) {
		if (mouseX < listX() || mouseX >= listX() + rowWidth() || mouseY < listY() || mouseY >= listY() + rows * ROW) {
			return -1;
		}
		int index = clampScroll(scroll) + (int) ((mouseY - listY()) / ROW);
		return index < count ? index : -1;
	}

	/** Le point est-il sur la barre de défilement (marge comprise) ? */
	public boolean inScrollbar(double mouseX, double mouseY) {
		return scrollable() && mouseX >= scrollbarX() - SCROLL_GAP && mouseX < x + width && mouseY >= listY() && mouseY < listY() + rows * ROW;
	}

	/** Hauteur du curseur de défilement. */
	public int thumbHeight() {
		return Math.max(THUMB_MIN, scrollbarHeight() * rows / Math.max(1, count));
	}

	/** Haut du curseur de défilement. */
	public int thumbY(int scroll) {
		return listY() + (maxScroll() == 0 ? 0 : (scrollbarHeight() - thumbHeight()) * clampScroll(scroll) / maxScroll());
	}

	/** Défilement voulu quand le milieu du curseur est tenu à la hauteur {@code mouseY}. */
	public int scrollAt(double mouseY) {
		double track = scrollbarHeight() - thumbHeight();
		return track <= 0.0 ? 0 : clampScroll((int) Math.round((mouseY - listY() - thumbHeight() / 2.0) / track * maxScroll()));
	}

	/** Défilement le plus proche de {@code scroll} qui montre la ligne {@code index}. */
	public int reveal(int scroll, int index) {
		return clampScroll(Math.clamp(scroll, Math.max(0, index - rows + 1), Math.max(0, index)));
	}
}
