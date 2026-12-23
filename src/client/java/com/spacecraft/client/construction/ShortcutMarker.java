package com.spacecraft.client.construction;

import com.spacecraft.content.item.ConstructionShortcuts;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.ItemStack;

/**
 * Repère discret d'un raccourci de construction dans un emplacement (barre d'action, écrans, palette) : un petit coin ambre en
 * haut à gauche de l'icône, sur un liseré sombre qui le détache d'un bloc clair. Le compte et la barre d'usure, en bas, restent
 * libres. Dessiné avec les décorations vanilla de l'emplacement (mixin M18).
 */
public final class ShortcutMarker {
	private static final int AMBER = 0xFFFFB000;
	private static final int SHADOW = 0xC0101214;
	/** Côté du coin (pixels d'interface). */
	private static final int SIZE = 4;

	private ShortcutMarker() {
	}

	/** Dessine le repère si la pile est un raccourci ; {@code x}, {@code y} : coin de l'icône 16 × 16. */
	public static void draw(GuiGraphicsExtractor graphics, ItemStack stack, int x, int y) {
		if (!ConstructionShortcuts.isShortcut(stack)) {
			return;
		}
		// Liseré : triangle d'un pixel de plus, puis le coin ambre par-dessus.
		for (int row = 0; row <= SIZE; row++) {
			graphics.fill(x, y + row, x + SIZE + 1 - row, y + row + 1, SHADOW);
		}
		for (int row = 0; row < SIZE; row++) {
			graphics.fill(x, y + row, x + SIZE - row, y + row + 1, AMBER);
		}
	}
}
