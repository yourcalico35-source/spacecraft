package com.spacecraft.client.hud;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * Style commun des HUD du mod (pilote, combinaison) : panneaux gris acier, valeurs en ambre, alertes en rouge, en haut à
 * gauche de l'écran. Couleurs ARGB et petits éléments de dessin partagés.
 */
public final class HudPalette {
	public static final int PANEL = 0xC02B3036;
	public static final int PANEL_INSET = 0xD022262B;
	public static final int EDGE = 0xFF59616B;
	public static final int AMBER = 0xFFFFB000;
	public static final int AMBER_DIM = 0xFF7A5A12;
	public static final int LABEL = 0xFF8D97A1;
	public static final int BAD = 0xFFE5583F;
	public static final int TRACK = 0xFF15181B;

	/** Marge au bord de l'écran, largeur des panneaux, marge intérieure, hauteur d'une ligne, hauteur du titre. */
	public static final int MARGIN = 6;
	public static final int WIDTH = 150;
	public static final int PADDING = 5;
	public static final int ROW = 10;
	public static final int TITLE = 12;

	private HudPalette() {
	}

	/** Hauteur d'un panneau de {@code rows} lignes. */
	public static int panelHeight(int rows) {
		return PADDING * 2 + TITLE + rows * ROW;
	}

	/** Fond, bordure et bandeau de titre (repère ambre à gauche). */
	public static void panel(GuiGraphicsExtractor graphics, Font font, int x0, int y0, int height, Component title) {
		graphics.fill(x0, y0, x0 + WIDTH, y0 + height, PANEL);
		graphics.outline(x0, y0, WIDTH, height, EDGE);
		graphics.fill(x0 + 1, y0 + 1, x0 + WIDTH - 1, y0 + TITLE, PANEL_INSET);
		graphics.fill(x0 + 1, y0 + TITLE, x0 + WIDTH - 1, y0 + TITLE + 1, AMBER_DIM);
		graphics.fill(x0 + 1, y0 + 1, x0 + 3, y0 + TITLE, AMBER);
		graphics.text(font, title, x0 + 6, y0 + 3, AMBER, false);
	}

	/** Jauge horizontale (fraction 0–1), hauteur 5. */
	public static void bar(GuiGraphicsExtractor graphics, int x, int y, int width, double fraction, int color) {
		graphics.fill(x, y, x + width, y + 5, TRACK);
		int filled = (int) Math.round(width * Mth.clamp(fraction, 0.0, 1.0));
		if (filled > 0) {
			graphics.fill(x, y, x + filled, y + 5, color);
		}
	}
}
