package com.spacecraft.blueprint.preview;

import java.util.Optional;

/**
 * Géométrie du panneau d'aperçu 3D des plans (P9_DESIGN §9.9), à droite de la fenêtre d'un conteneur, en pixels d'interface. Pur,
 * testé en JUnit ({@code PreviewLayoutTest}).
 *
 * <p>Règles : le panneau commence à {@value #MARGIN} px à droite de la fenêtre ; il prend la place disponible jusqu'à
 * {@value #MAX_WIDTH} px et ne s'affiche pas sous {@value #MIN_WIDTH} px ; il a la hauteur de la fenêtre, bornée par l'écran,
 * et ne s'affiche pas sous {@code HEADER + SUMMARY + FOOTER + 64} px. La vue 3D est carrée, centrée horizontalement, sous
 * l'en-tête ; la bande de la composition ({@value #SUMMARY} px, rôles des blocs du plan) est juste sous la vue.
 *
 * @param x        bord gauche du panneau
 * @param y        bord haut du panneau
 * @param width    largeur du panneau
 * @param height   hauteur du panneau
 * @param viewX    bord gauche de la vue carrée
 * @param viewY    bord haut de la vue carrée
 * @param viewSize côté de la vue carrée
 */
public record PreviewLayout(int x, int y, int width, int height, int viewX, int viewY, int viewSize) {
	public static final int MARGIN = 4;
	public static final int MIN_WIDTH = 96;
	public static final int MAX_WIDTH = 200;
	public static final int HEADER = 22;
	public static final int FOOTER = 14;
	public static final int PADDING = 4;
	/** Hauteur de la bande de la composition sous la vue (icônes de 16 px et leur relief). */
	public static final int SUMMARY = 20;
	/** Côté minimal de la vue : en dessous, le panneau n'est pas affiché. */
	public static final int MIN_VIEW = 64;

	/**
	 * Panneau pour un écran de {@code screenW × screenH} px d'interface dont la fenêtre occupe {@code imageW × imageH} px à partir de
	 * ({@code leftPos}, {@code topPos}) ; vide s'il n'y a pas la place.
	 */
	public static Optional<PreviewLayout> compute(int screenW, int screenH, int leftPos, int topPos, int imageW, int imageH) {
		int x = leftPos + imageW + MARGIN;
		int available = screenW - x - MARGIN;
		if (available < MIN_WIDTH) {
			return Optional.empty();
		}
		int width = Math.min(available, MAX_WIDTH);
		int y = topPos;
		int height = Math.min(imageH, screenH - y - MARGIN);
		if (height < HEADER + SUMMARY + FOOTER + MIN_VIEW) {
			return Optional.empty();
		}
		int viewSize = Math.min(width - 2 * PADDING, height - HEADER - SUMMARY - FOOTER - 2 * PADDING);
		return Optional.of(new PreviewLayout(x, y, width, height, x + (width - viewSize) / 2, y + HEADER + PADDING, viewSize));
	}

	/** Le point ({@code mouseX}, {@code mouseY}) est dans le panneau. */
	public boolean contains(double mouseX, double mouseY) {
		return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
	}

	/** Le point est-il sur le panneau ou dans l'espace qui le sépare de la fenêtre ? Rien n'y est jeté. */
	public boolean shields(double mouseX, double mouseY) {
		return mouseX >= x - MARGIN && mouseX < x + width && mouseY >= y && mouseY < y + height;
	}

	/** Le point est dans la vue 3D. */
	public boolean inView(double mouseX, double mouseY) {
		return mouseX >= viewX && mouseX < viewX + viewSize && mouseY >= viewY && mouseY < viewY + viewSize;
	}

	/** Haut de la bande de la composition, juste sous la vue ; elle finit au-dessus du pied. */
	public int summaryY() {
		return viewY + viewSize + PADDING / 2;
	}

	/** Haut du pied (dimensions, astuce). */
	public int footerY() {
		return y + height - FOOTER;
	}
}
