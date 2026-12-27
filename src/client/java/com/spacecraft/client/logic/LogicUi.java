package com.spacecraft.client.logic;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

/**
 * Dessin commun des écrans de logique (P9, lot 2), dans le style des écrans du mod ({@code SEScreen} : panneau acier, creux
 * sombres, accents ambre) : panneau et bandeau du titre, boutons, pastilles, onglets, lignes de liste, textes coupés.
 * Coordonnées absolues. Repris par les onglets GPS et Groupe de l'inventaire ({@code client/tabs}, {@link LogicButton},
 * {@link LogicConfirmScreen}) : même palette, mêmes cadres que le terminal de grille (touche K).
 */
public final class LogicUi {
	public static final int PANEL = 0xFF2B3036;
	public static final int PANEL_INSET = 0xFF22262B;
	public static final int ROW_ALT = 0xFF262A30;
	/** Fond d'une ligne de liste survolée. */
	public static final int ROW_HOVER = 0xFF3A3F46;
	public static final int EDGE_LIGHT = 0xFF59616B;
	public static final int EDGE_DARK = 0xFF121417;
	public static final int AMBER = 0xFFFFB000;
	public static final int AMBER_DIM = 0xFF7A5A12;
	public static final int TEXT = 0xFFDCE1E6;
	public static final int TEXT_DIM = 0xFF8D97A1;
	public static final int GOOD = 0xFF7BCB6A;
	public static final int BAD = 0xFFE5583F;
	public static final int CYAN = 0xFF54B8E2;
	/** Largeur des lignes d'une infobulle d'explication ({@link #explain}). */
	private static final int TIP_WIDTH = 190;
	/** Hauteur d'un onglet ({@link #tab}). */
	public static final int TAB_HEIGHT = 12;

	private LogicUi() {
	}

	public static boolean inside(int x, int y, int width, int height, double mouseX, double mouseY) {
		return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
	}

	/** Panneau acier : bord clair en haut et à gauche, sombre en bas et à droite. */
	public static void panel(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
		graphics.fill(x, y, x + width, y + height, EDGE_DARK);
		graphics.fill(x, y, x + width - 1, y + height - 1, EDGE_LIGHT);
		graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, PANEL);
	}

	/** Bandeau du titre en haut d'un panneau : creux de 10 pixels souligné d'ambre ; le titre s'écrit en (x + 8, y + 6). */
	public static void header(GuiGraphicsExtractor graphics, int x, int y, int width) {
		graphics.fill(x + 4, y + 4, x + width - 4, y + 14, PANEL_INSET);
		graphics.fill(x + 4, y + 14, x + width - 4, y + 15, AMBER_DIM);
	}

	/** Bouton : cadre (vert s'il est « allumé », ambre au survol), fond éclairé au survol, libellé centré. */
	public static void button(GuiGraphicsExtractor graphics, Font font, int x, int y, int width, int height, Component label, int mouseX, int mouseY,
			boolean lit, boolean enabled) {
		button(graphics, font, x, y, width, height, label, enabled && inside(x, y, width, height, mouseX, mouseY), lit, enabled);
	}

	/** Bouton au survol donné (widget : souris ou focus au clavier) ; le cadre déborde d'un pixel autour du rectangle. */
	public static void button(GuiGraphicsExtractor graphics, Font font, int x, int y, int width, int height, Component label, boolean hovered,
			boolean lit, boolean enabled) {
		boolean over = enabled && hovered;
		int edge = !enabled ? EDGE_DARK : lit ? GOOD : over ? AMBER : EDGE_LIGHT;
		graphics.fill(x - 1, y - 1, x + width + 1, y + height + 1, edge);
		graphics.fill(x, y, x + width, y + height, over ? AMBER_DIM : PANEL_INSET);
		String text = trim(font, label.getString(), width - 4);
		graphics.text(font, text, x + (width - font.width(text)) / 2, y + (height - 8) / 2, enabled ? TEXT : TEXT_DIM, false);
	}

	/** Onglet : actif (ambre, relié au contenu) ou non. */
	public static void tab(GuiGraphicsExtractor graphics, Font font, int x, int y, int width, Component label, boolean active, int mouseX, int mouseY) {
		tab(graphics, font, x, y, width, label, active, inside(x, y, width, TAB_HEIGHT, mouseX, mouseY));
	}

	/** Onglet au survol donné (widget). */
	public static void tab(GuiGraphicsExtractor graphics, Font font, int x, int y, int width, Component label, boolean active, boolean hovered) {
		graphics.fill(x, y, x + width, y + TAB_HEIGHT, active ? PANEL_INSET : hovered ? AMBER_DIM : PANEL);
		graphics.fill(x, y, x + width, y + 1, active ? AMBER : EDGE_LIGHT);
		String text = trim(font, label.getString(), width - 4);
		graphics.text(font, text, x + (width - font.width(text)) / 2, y + 2, active ? AMBER : TEXT_DIM, false);
	}

	/**
	 * Onglet comme {@link #tab}, un pixel plus haut et au texte un pixel plus bas : l'accent d'une majuscule (« Énergie ») ne se confond
	 * pas avec le trait du haut. Le pixel au-dessus de {@code y} doit être libre.
	 */
	public static void tallTab(GuiGraphicsExtractor graphics, Font font, int x, int y, int width, Component label, boolean active, int mouseX, int mouseY) {
		boolean hovered = inside(x, y, width, TAB_HEIGHT, mouseX, mouseY);
		graphics.fill(x, y - 1, x + width, y + TAB_HEIGHT, active ? PANEL_INSET : hovered ? AMBER_DIM : PANEL);
		graphics.fill(x, y - 1, x + width, y, active ? AMBER : EDGE_LIGHT);
		String text = trim(font, label.getString(), width - 4);
		graphics.text(font, text, x + (width - font.width(text)) / 2, y + 3, active ? AMBER : TEXT_DIM, false);
	}

	/** Pastille (groupe, cible) : cadre coloré, creux, texte. */
	public static void chip(GuiGraphicsExtractor graphics, Font font, int x, int y, int width, String text, int edge, int color, int mouseX, int mouseY) {
		boolean hovered = inside(x, y, width, 11, mouseX, mouseY);
		graphics.fill(x - 1, y - 1, x + width + 1, y + 12, hovered ? AMBER : edge);
		graphics.fill(x, y, x + width, y + 11, PANEL_INSET);
		graphics.text(font, trim(font, text, width - 4), x + 2, y + 2, color, false);
	}

	/** Creux d'une zone de liste. */
	public static void well(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
		graphics.fill(x - 1, y - 1, x + width + 1, y + height + 1, EDGE_DARK);
		graphics.fill(x, y, x + width, y + height, PANEL_INSET);
	}

	/** Barre de défilement verticale (position {@code first} sur {@code total}, {@code visible} lignes). */
	public static void scrollbar(GuiGraphicsExtractor graphics, int x, int y, int height, int first, int visible, int total) {
		scrollbar(graphics, x, y, 2, height, first, visible, total, AMBER_DIM);
	}

	/** Barre de défilement à la largeur et à la couleur données. */
	public static void scrollbar(GuiGraphicsExtractor graphics, int x, int y, int width, int height, int first, int visible, int total, int color) {
		if (total <= visible) {
			return;
		}
		graphics.fill(x, y, x + width, y + height, EDGE_DARK);
		int thumb = Math.max(6, height * visible / total);
		int top = y + (height - thumb) * first / Math.max(1, total - visible);
		graphics.fill(x, top, x + width, top + thumb, color);
	}

	/** Texte complémentaire d'un libellé, sous la clé {@code clé.suffixe} ; null si la langue n'en a pas. */
	public static @Nullable Component extra(String labelKey, String suffix) {
		String key = labelKey + "." + suffix;
		return Language.getInstance().has(key) ? Component.translatable(key) : null;
	}

	/**
	 * Infobulle d'un libellé survolé, dessiné dans {@code width} pixels : le libellé entier s'il n'y tient pas (0 : toujours), puis son
	 * explication, sous la clé {@code clé.tip}, si la langue en a une.
	 */
	public static void explain(GuiGraphicsExtractor graphics, Font font, String labelKey, int width, int mouseX, int mouseY) {
		List<FormattedCharSequence> lines = new ArrayList<>();
		Component label = Component.translatable(labelKey);
		if (font.width(label) > width) {
			lines.addAll(font.split(label.copy().withColor(AMBER), TIP_WIDTH));
		}
		Component tip = extra(labelKey, "tip");
		if (tip != null) {
			lines.addAll(font.split(tip, TIP_WIDTH));
		}
		if (!lines.isEmpty()) {
			graphics.setTooltipForNextFrame(font, lines, mouseX, mouseY);
		}
	}

	/** Texte coupé à {@code width} pixels (points de suspension). */
	public static String trim(Font font, String text, int width) {
		if (font.width(text) <= width) {
			return text;
		}
		String ellipsis = "…";
		int keep = text.length();
		while (keep > 0 && font.width(text.substring(0, keep)) + font.width(ellipsis) > width) {
			keep--;
		}
		return text.substring(0, keep) + ellipsis;
	}

	/**
	 * Texte coupé à {@code width} pixels ; s'il est coupé et survolé, le texte entier en infobulle. Rend la largeur dessinée.
	 */
	public static int text(GuiGraphicsExtractor graphics, Font font, String text, int x, int y, int width, int color, boolean shadow, int mouseX,
			int mouseY) {
		String shown = trim(font, text, width);
		graphics.text(font, shown, x, y, color, shadow);
		int drawn = font.width(shown);
		if (!shown.equals(text) && inside(x, y - 1, drawn, 10, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, Component.literal(text), mouseX, mouseY);
		}
		return drawn;
	}
}
