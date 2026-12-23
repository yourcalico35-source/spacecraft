package com.spacecraft.client.tabs;

import com.spacecraft.client.logic.LogicUi;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

/**
 * Liste à lignes des écrans d'onglets (membres, invitations, points GPS), dessinée comme la liste du terminal de grille
 * ({@link LogicUi}) : creux sombre, lignes de 11 pixels aux fonds alternés, ligne choisie sur fond ambre (gardée par sa clé
 * quand la liste est rebâtie), ligne survolée éclaircie, défilement à la molette, fine barre de défilement ambre. Le contenu
 * d'une ligne est dessiné par {@link Painter}, à 2 pixels du bord de la ligne (pastille, puis texte à 7 pixels).
 */
public final class RowList<T> {
	public static final int ROW = 11;

	/** Dessin d'une ligne dans le rectangle donné. */
	@FunctionalInterface
	public interface Painter<T> {
		void paint(GuiGraphicsExtractor graphics, T item, int x, int y, int width, boolean selected, boolean hovered, int mouseX, int mouseY);
	}

	private final Function<T, Object> key;
	private final Painter<T> painter;
	private List<T> items = List.of();
	private int x;
	private int y;
	private int width;
	private int height;
	private int scroll;
	private @Nullable Object selectedKey;

	public RowList(Function<T, Object> key, Painter<T> painter) {
		this.key = key;
		this.painter = painter;
	}

	public void place(int x, int y, int width, int height) {
		this.x = x;
		this.y = y;
		this.width = width;
		this.height = height;
		clampScroll();
	}

	public int x() {
		return x;
	}

	public int y() {
		return y;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** Nouvelles lignes ; la ligne choisie est gardée si sa clé y est encore. */
	public void setItems(List<T> items) {
		this.items = List.copyOf(items);
		if (selectedKey != null && items.stream().noneMatch(item -> Objects.equals(key.apply(item), selectedKey))) {
			selectedKey = null;
		}
		clampScroll();
	}

	public List<T> items() {
		return items;
	}

	public @Nullable T selected() {
		if (selectedKey == null) {
			return null;
		}
		for (T item : items) {
			if (Objects.equals(key.apply(item), selectedKey)) {
				return item;
			}
		}
		return null;
	}

	public void select(@Nullable T item) {
		selectedKey = item == null ? null : key.apply(item);
	}

	private int visibleRows() {
		return Math.max(1, height / ROW);
	}

	private void clampScroll() {
		scroll = Math.max(0, Math.min(scroll, items.size() - visibleRows()));
	}

	/** Ligne sous la souris, ou null. */
	public @Nullable T at(double mouseX, double mouseY) {
		if (mouseX < x || mouseX >= x + width || mouseY < y || mouseY >= y + height) {
			return null;
		}
		int index = scroll + (int) ((mouseY - y) / ROW);
		return index >= 0 && index < items.size() ? items.get(index) : null;
	}

	/** Ordonnée d'une ligne visible (tests client), ou −1. */
	public int rowY(T item) {
		int index = items.indexOf(item);
		if (index < scroll || index >= scroll + visibleRows()) {
			return -1;
		}
		return y + (index - scroll) * ROW;
	}

	public boolean contains(double mouseX, double mouseY) {
		return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
	}

	/** Clic dans la liste : choisit la ligne ; vrai si le clic est dans la liste. */
	public boolean mouseClicked(double mouseX, double mouseY) {
		if (!contains(mouseX, mouseY)) {
			return false;
		}
		T item = at(mouseX, mouseY);
		if (item != null) {
			select(item);
		}
		return true;
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
		if (!contains(mouseX, mouseY) || items.size() <= visibleRows()) {
			return false;
		}
		scroll -= (int) Math.signum(amount);
		clampScroll();
		return true;
	}

	public void extract(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		LogicUi.well(graphics, x, y, width, height);
		graphics.enableScissor(x, y, x + width, y + height);
		T selected = selected();
		int rows = visibleRows();
		boolean scrollbar = items.size() > rows;
		int rowWidth = width - (scrollbar ? 4 : 0);
		for (int i = 0; i < rows && scroll + i < items.size(); i++) {
			T item = items.get(scroll + i);
			int rowY = y + i * ROW;
			boolean chosen = item == selected;
			boolean hovered = mouseX >= x && mouseX < x + rowWidth && mouseY >= rowY && mouseY < rowY + ROW;
			int background = chosen ? LogicUi.AMBER_DIM : hovered ? LogicUi.ROW_HOVER : i % 2 == 0 ? LogicUi.PANEL_INSET : LogicUi.ROW_ALT;
			graphics.fill(x, rowY, x + rowWidth, rowY + ROW, background);
			painter.paint(graphics, item, x + 2, rowY + 2, rowWidth - 4, chosen, hovered, mouseX, mouseY);
		}
		graphics.disableScissor();
		LogicUi.scrollbar(graphics, x + width - 3, y, height, scroll, rows, items.size());
	}

	/** Texte d'une liste vide, en gris en haut du creux (comme « Aucun bloc » au terminal). */
	public void extractEmpty(GuiGraphicsExtractor graphics, Font font, Component text) {
		graphics.text(font, LogicUi.trim(font, text.getString(), width - 8), x + 4, y + 2, LogicUi.TEXT_DIM, false);
	}

	/** Comme {@link #extractEmpty}, mais le texte passe à la ligne au lieu d'être coupé (autant de lignes que le creux en tient). */
	public void extractEmptyWrapped(GuiGraphicsExtractor graphics, Font font, Component text) {
		List<FormattedCharSequence> lines = font.split(text, width - 8);
		for (int i = 0; i < lines.size() && (i + 1) * 10 <= height - 2; i++) {
			graphics.text(font, lines.get(i), x + 4, y + 2 + i * 10, LogicUi.TEXT_DIM, false);
		}
	}

	/**
	 * Couleur d'un texte de ligne : sur la ligne choisie (fond ambre sombre), le gris et le cyan, trop peu contrastés (2,1:1 et
	 * 2,8:1), passent au texte clair ; les autres couleurs restent.
	 */
	public static int ink(int color, boolean selected) {
		return selected && (color == LogicUi.TEXT_DIM || color == LogicUi.CYAN) ? LogicUi.TEXT : color;
	}

	/** Hauteur d'une liste de lignes entières qui tient dans {@code available} pixels (une ligne au moins). */
	public static int fit(int available) {
		return Math.max(ROW, available / ROW * ROW);
	}
}
