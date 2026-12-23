package com.spacecraft.client.hud;

/**
 * Places des libellés de marqueurs posés à l'image courante ({@link GpsHudElement}) : un libellé qui en recouperait un déjà posé
 * est décalé verticalement, d'un pas à la fois, au plus {@link #MAX_SHIFTS} fois ; le premier posé garde sa place (ordre de
 * priorité de l'appelant). Les rectangles sont en pixels de l'interface, bornes basses incluses et hautes exclues, comme
 * {@code GuiGraphicsExtractor#fill}. Coût borné : au plus {@value #CAPACITY} rectangles, comparaison linéaire à chaque essai.
 * Fil du client ; l'instance de {@link GpsHudElement} est vidée en tête de chaque image et lue par les tests après l'image.
 */
public final class HudLabelSlots {
	/** Rectangles retenus au plus : 32 signaux, 32 points personnels, 2 marqueurs fixes, et de la marge. */
	public static final int CAPACITY = 96;
	/** Décalages essayés au plus après la place d'origine. */
	public static final int MAX_SHIFTS = 3;

	private final int[] rects = new int[CAPACITY * 4];
	private int count;
	private int shifted;

	/** Oublie les libellés de l'image précédente. */
	public void reset() {
		count = 0;
		shifted = 0;
	}

	/**
	 * Place un libellé de rectangle {@code [x0 ; x1[ × [y0 ; y1[} : décalage vertical retenu (0 si la place d'origine est libre,
	 * sinon le premier multiple de {@code step} qui ne recoupe aucun libellé posé, au plus {@link #MAX_SHIFTS} pas ; le dernier essai
	 * si tous recoupent). Le rectangle retenu est enregistré.
	 */
	public int place(int x0, int y0, int x1, int y1, int step) {
		int dy = 0;
		for (int attempt = 0; attempt <= MAX_SHIFTS; attempt++) {
			dy = attempt * step;
			if (!overlaps(x0, y0 + dy, x1, y1 + dy)) {
				break;
			}
		}
		if (dy != 0) {
			shifted++;
		}
		if (count < CAPACITY) {
			int at = count * 4;
			rects[at] = x0;
			rects[at + 1] = y0 + dy;
			rects[at + 2] = x1;
			rects[at + 3] = y1 + dy;
			count++;
		}
		return dy;
	}

	/** Le rectangle recoupe-t-il un libellé déjà posé (intérieurs qui se chevauchent, un bord commun ne compte pas) ? */
	public boolean overlaps(int x0, int y0, int x1, int y1) {
		for (int i = 0; i < count; i++) {
			int at = i * 4;
			if (x0 < rects[at + 2] && rects[at] < x1 && y0 < rects[at + 3] && rects[at + 1] < y1) {
				return true;
			}
		}
		return false;
	}

	/** Libellés posés depuis le dernier {@link #reset()}. */
	public int count() {
		return count;
	}

	/** Libellés décalés depuis le dernier {@link #reset()}. */
	public int shifted() {
		return shifted;
	}

	/** Copie des rectangles posés, {@code {x0, y0, x1, y1}} chacun (tests). */
	public int[][] snapshot() {
		int[][] copy = new int[count][];
		for (int i = 0; i < count; i++) {
			copy[i] = new int[] {rects[i * 4], rects[i * 4 + 1], rects[i * 4 + 2], rects[i * 4 + 3]};
		}
		return copy;
	}
}
