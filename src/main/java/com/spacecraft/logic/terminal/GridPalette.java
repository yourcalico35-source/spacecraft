package com.spacecraft.logic.terminal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Couleur d'une grille au terminal (2026-10-22), d'après son emplacement ({@link GridSlots}) : la grille de l'ancre en blanc
 * (le texte clair des écrans), puis orange, bleu, vert, violet, jaune, cyan et rose ; au-delà, des teintes tirées de façon
 * déterministe (angle d'or), claires et saturées. Toutes sont lisibles sur le fond sombre de la liste et se tiennent à
 * l'écart des teintes des voyants d'état ({@link #STATE_HUES} : rouge « endommagé », ambre « en marche sans travailler », vert
 * « en service ») et du cyan des valeurs, pour qu'un nom coloré ne se lise pas comme un état. Logique pure (ARGB), testée en
 * JUnit ; dessinée côté client.
 */
public final class GridPalette {
	/** Grille de l'ancre : texte clair des écrans de logique ({@code LogicUi#TEXT}). */
	public static final int ROOT = 0xFFDCE1E6;
	/** Orange, bleu, vert, violet, jaune, cyan, rose (emplacements 1 à 7). */
	static final int[] FIXED = {0xFFFF9A4A, 0xFF6FA0FF, 0xFF3DDC84, 0xFFC08CFF, 0xFFF0E86A, 0xFF8AF2F2, 0xFFFF86C8};
	/**
	 * Teintes (degrés) à éviter : voyants du terminal ({@code LogicUi#BAD} 9°, {@code AMBER} 41°, {@code GOOD} 110°) et valeur
	 * principale ({@code LogicUi#CYAN} 198°).
	 */
	static final float[] STATE_HUES = {9.0F, 41.4F, 109.5F, 197.7F};
	/** Écart minimal d'une teinte tirée aux teintes évitées (degrés). */
	static final float HUE_MARGIN = 14.0F;
	private static final float[][] FREE = freeSegments();
	private static final double FREE_TOTAL = Arrays.stream(FREE).mapToDouble(segment -> segment[1] - segment[0]).sum();

	private GridPalette() {
	}

	/** Couleur ARGB opaque de l'emplacement {@code slot} (négatif ou {@link GridSlots#ROOT} : blanc). */
	public static int color(int slot) {
		if (slot <= GridSlots.ROOT) {
			return ROOT;
		}
		if (slot <= FIXED.length) {
			return FIXED[slot - 1];
		}
		// Suite de l'angle d'or sur les seules teintes permises (fenêtres des teintes évitées retirées) : réparties, distinctes.
		int k = slot - FIXED.length - 1;
		double t = (0.37 + k * 0.6180339887) % 1.0 * FREE_TOTAL;
		float hue = FREE[FREE.length - 1][1];
		for (float[] segment : FREE) {
			double length = segment[1] - segment[0];
			if (t < length) {
				hue = (float) (segment[0] + t);
				break;
			}
			t -= length;
		}
		return hsl(hue, 0.95F, k % 2 == 0 ? 0.76F : 0.82F);
	}

	/** Segments de teintes permises [début, fin[ en degrés, dans l'ordre : le cercle moins les fenêtres des teintes évitées. */
	private static float[][] freeSegments() {
		List<float[]> free = new ArrayList<>(List.of(new float[] {0.0F, 360.0F}));
		for (float avoided : STATE_HUES) {
			for (float shift = -360.0F; shift <= 360.0F; shift += 360.0F) {
				float low = avoided - HUE_MARGIN + shift;
				float high = avoided + HUE_MARGIN + shift;
				List<float[]> next = new ArrayList<>();
				for (float[] segment : free) {
					if (Math.min(segment[1], low) > segment[0]) {
						next.add(new float[] {segment[0], Math.min(segment[1], low)});
					}
					if (Math.max(segment[0], high) < segment[1]) {
						next.add(new float[] {Math.max(segment[0], high), segment[1]});
					}
				}
				free = next;
			}
		}
		return free.toArray(float[][]::new);
	}

	/** Teinte (degrés), saturation et luminosité (0 à 1) → ARGB opaque. */
	static int hsl(float hue, float saturation, float lightness) {
		float chroma = (1.0F - Math.abs(2.0F * lightness - 1.0F)) * saturation;
		float h = hue / 60.0F;
		float x = chroma * (1.0F - Math.abs(h % 2.0F - 1.0F));
		float r;
		float g;
		float b;
		switch ((int) h % 6) {
			case 0 -> { r = chroma; g = x; b = 0.0F; }
			case 1 -> { r = x; g = chroma; b = 0.0F; }
			case 2 -> { r = 0.0F; g = chroma; b = x; }
			case 3 -> { r = 0.0F; g = x; b = chroma; }
			case 4 -> { r = x; g = 0.0F; b = chroma; }
			default -> { r = chroma; g = 0.0F; b = x; }
		}
		float m = lightness - chroma / 2.0F;
		return 0xFF000000 | channel(r + m) << 16 | channel(g + m) << 8 | channel(b + m);
	}

	private static int channel(float value) {
		return Math.clamp(Math.round(value * 255.0F), 0, 255);
	}
}
