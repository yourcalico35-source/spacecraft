package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Palette des grilles du terminal ({@link GridPalette}) : blanc pour la grille de l'ancre, puis orange, bleu, vert, violet,
 * jaune, cyan, rose ; au-delà, couleurs tirées de façon déterministe. Toutes lisibles sur les fonds de la liste (contraste
 * WCAG d'au moins 4,5), assez saturées pour ne pas passer pour le gris « arrêté », loin des teintes des voyants d'état, et
 * distinctes.
 */
class GridPaletteTest {
	/** Fonds des lignes de la liste ({@code LogicUi#PANEL_INSET}, {@code LogicUi#ROW_ALT}). */
	private static final int[] BACKGROUNDS = {0xFF22262B, 0xFF262A30};
	private static final int SLOTS = 64;

	@Test
	void rootIsWhiteThenFixedOrder() {
		assertEquals(GridPalette.ROOT, GridPalette.color(GridSlots.ROOT));
		assertEquals(GridPalette.ROOT, GridPalette.color(-3));
		float[][] expected = {{15, 40}, {200, 240}, {130, 170}, {250, 290}, {48, 66}, {170, 190}, {305, 345}};
		for (int slot = 1; slot <= expected.length; slot++) {
			float hue = hue(GridPalette.color(slot));
			assertTrue(hue >= expected[slot - 1][0] && hue <= expected[slot - 1][1], "emplacement " + slot + " : teinte " + hue);
		}
	}

	@Test
	void readableSaturatedAndAwayFromStateColors() {
		for (int slot = 0; slot <= SLOTS; slot++) {
			int color = GridPalette.color(slot);
			assertEquals(0xFF, color >>> 24, "opaque");
			for (int background : BACKGROUNDS) {
				double contrast = contrast(color, background);
				assertTrue(contrast >= 4.5, "emplacement " + slot + " : contraste " + contrast);
			}
			if (slot == GridSlots.ROOT) {
				continue;
			}
			int max = Math.max(red(color), Math.max(green(color), blue(color)));
			int min = Math.min(red(color), Math.min(green(color), blue(color)));
			assertTrue(max - min >= 0x50, "emplacement " + slot + " : trop gris " + Integer.toHexString(color));
			for (float avoided : GridPalette.STATE_HUES) {
				assertTrue(hueDistance(hue(color), avoided) >= 12.0F, "emplacement " + slot + " : teinte " + hue(color) + " trop près de " + avoided);
			}
		}
	}

	@Test
	void distinctAndDeterministic() {
		Set<Integer> seen = new HashSet<>();
		for (int slot = 0; slot <= SLOTS; slot++) {
			assertTrue(seen.add(GridPalette.color(slot)), "couleur répétée à l'emplacement " + slot);
			assertEquals(GridPalette.color(slot), GridPalette.color(slot));
		}
		// Les huit premières (blanc et palette fixe) bien séparées.
		for (int a = 0; a <= 7; a++) {
			for (int b = a + 1; b <= 7; b++) {
				assertTrue(distance(GridPalette.color(a), GridPalette.color(b)) >= 80.0, "emplacements " + a + " et " + b + " trop proches");
			}
		}
	}

	private static int red(int color) {
		return color >> 16 & 0xFF;
	}

	private static int green(int color) {
		return color >> 8 & 0xFF;
	}

	private static int blue(int color) {
		return color & 0xFF;
	}

	private static double distance(int a, int b) {
		int dr = red(a) - red(b);
		int dg = green(a) - green(b);
		int db = blue(a) - blue(b);
		return Math.sqrt(dr * dr + dg * dg + db * db);
	}

	private static float hue(int color) {
		float r = red(color) / 255.0F;
		float g = green(color) / 255.0F;
		float b = blue(color) / 255.0F;
		float max = Math.max(r, Math.max(g, b));
		float delta = max - Math.min(r, Math.min(g, b));
		if (delta == 0.0F) {
			return 0.0F;
		}
		float hue = max == r ? (g - b) / delta : max == g ? 2.0F + (b - r) / delta : 4.0F + (r - g) / delta;
		return (hue * 60.0F + 360.0F) % 360.0F;
	}

	private static float hueDistance(float a, float b) {
		float delta = Math.abs(a - b) % 360.0F;
		return Math.min(delta, 360.0F - delta);
	}

	private static double luminance(int color) {
		return 0.2126 * linear(red(color)) + 0.7152 * linear(green(color)) + 0.0722 * linear(blue(color));
	}

	private static double linear(int channel) {
		double c = channel / 255.0;
		return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
	}

	private static double contrast(int a, int b) {
		double la = luminance(a);
		double lb = luminance(b);
		return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
	}
}
