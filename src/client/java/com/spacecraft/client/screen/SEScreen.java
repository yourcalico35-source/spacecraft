package com.spacecraft.client.screen;

import com.spacecraft.client.network.ClientGridInfo;
import com.spacecraft.content.menu.SEMenu;
import com.spacecraft.registry.SESound;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;

/**
 * Base des écrans du mod, dessinés entièrement par code (pas de texture d'arrière-plan) :
 * panneau gris acier, emplacements en creux, accents ambre.
 */
public abstract class SEScreen<M extends SEMenu> extends AbstractContainerScreen<M> {
	protected static final int PANEL = 0xFF2B3036;
	protected static final int PANEL_INSET = 0xFF22262B;
	protected static final int EDGE_LIGHT = 0xFF59616B;
	protected static final int EDGE_DARK = 0xFF121417;
	protected static final int SLOT = 0xFF181B1F;
	protected static final int SLOT_EDGE = 0xFF434A53;
	protected static final int AMBER = 0xFFFFB000;
	protected static final int AMBER_DIM = 0xFF7A5A12;
	protected static final int TEXT = 0xFFDCE1E6;
	protected static final int TEXT_DIM = 0xFF8D97A1;
	protected static final int GOOD = 0xFF7BCB6A;
	protected static final int BAD = 0xFFE5583F;
	protected static final int TRACK = 0xFF15181B;

	protected SEScreen(M menu, Inventory inventory, Component title, int imageWidth, int imageHeight) {
		super(menu, inventory, title, imageWidth, imageHeight);
	}

	@Override
	protected void init() {
		super.init();
		inventoryLabelY = inventoryLabelY();
	}

	/** Ordonnée du libellé « Inventaire » (relative au panneau). */
	protected abstract int inventoryLabelY();

	/** Écran fermé : le bilan de grille reçu pour ce menu n'a plus lieu d'être. */
	@Override
	public void removed() {
		super.removed();
		ClientGridInfo.clear(menu.containerId);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		panel(graphics, leftPos, topPos, imageWidth, imageHeight);
		graphics.fill(leftPos + 4, topPos + 4, leftPos + imageWidth - 4, topPos + 14, PANEL_INSET);
		graphics.fill(leftPos + 4, topPos + 14, leftPos + imageWidth - 4, topPos + 15, AMBER_DIM);
		for (Slot slot : menu.slots) {
			if (slot.isActive()) {
				slotFrame(graphics, leftPos + slot.x, topPos + slot.y);
			}
		}
		extractPanelContents(graphics, mouseX, mouseY);
	}

	/** Contenu spécifique de l'écran, en coordonnées absolues. */
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		graphics.text(font, title, titleLabelX, titleLabelY, AMBER, false);
		if (hasPlayerInventory()) {
			graphics.text(font, playerInventoryTitle, inventoryLabelX, inventoryLabelY, TEXT_DIM, false);
		}
	}

	protected boolean hasPlayerInventory() {
		return true;
	}

	/** Panneau en relief : bord clair en haut à gauche, sombre en bas à droite. */
	protected static void panel(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
		graphics.fill(x, y, x + width, y + height, EDGE_DARK);
		graphics.fill(x, y, x + width - 1, y + height - 1, EDGE_LIGHT);
		graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, PANEL);
	}

	/** Emplacement en creux de 18×18 autour d'un objet placé en (x, y). */
	protected static void slotFrame(GuiGraphicsExtractor graphics, int x, int y) {
		graphics.fill(x - 1, y - 1, x + 17, y + 17, SLOT_EDGE);
		graphics.fill(x - 1, y - 1, x + 16, y + 16, EDGE_DARK);
		graphics.fill(x, y, x + 16, y + 16, SLOT);
	}

	/** Case cliquable (recette, file) : plus claire qu'un emplacement, pour ne pas les confondre. */
	protected static void buttonCell(GuiGraphicsExtractor graphics, int x, int y, int edge) {
		graphics.fill(x - 1, y - 1, x + 17, y + 17, edge);
		graphics.fill(x, y, x + 16, y + 16, PANEL_INSET);
	}

	/** Barre horizontale remplie à {@code ratio}. */
	protected static void bar(GuiGraphicsExtractor graphics, int x, int y, int width, int height, float ratio, int color) {
		graphics.fill(x, y, x + width, y + height, TRACK);
		int filled = Math.round(width * Mth.clamp(ratio, 0.0F, 1.0F));
		if (filled > 0) {
			graphics.fill(x, y, x + filled, y + height, color);
		}
	}

	/** Bouton (zone relative au panneau) : cadre, fond éclairé au survol, cadre vert s'il est « allumé ». */
	protected void button(GuiGraphicsExtractor graphics, int x, int y, int width, int height, int mouseX, int mouseY, boolean lit) {
		boolean hovered = inArea(x, y, width, height, mouseX, mouseY);
		int edge = lit ? GOOD : hovered ? AMBER : EDGE_LIGHT;
		graphics.fill(leftPos + x - 1, topPos + y - 1, leftPos + x + width + 1, topPos + y + height + 1, edge);
		graphics.fill(leftPos + x, topPos + y, leftPos + x + width, topPos + y + height, hovered ? AMBER_DIM : PANEL_INSET);
	}

	/** Libellé centré d'un bouton (coordonnées relatives au panneau, dans {@code extractLabels}). */
	protected void buttonLabel(GuiGraphicsExtractor graphics, Component text, int x, int y, int width, int height, int color) {
		graphics.text(font, text, x + (width - font.width(text)) / 2, y + (height - 8) / 2, color, false);
	}

	/** Clic gauche sur un bouton de menu : son et paquet vanilla {@code clickMenuButton}. Vrai si le clic est pris. */
	protected boolean pressMenuButton(MouseButtonEvent event, int x, int y, int width, int height, int buttonId) {
		if (event.button() != 0 || !inArea(x, y, width, height, event.x(), event.y()) || minecraft == null || minecraft.gameMode == null) {
			return false;
		}
		minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), 1.0F));
		minecraft.gameMode.handleInventoryButtonClick(menu.containerId, buttonId);
		return true;
	}

	/** La souris (coordonnées absolues) est-elle dans la zone (relative au panneau) ? */
	protected boolean inArea(int x, int y, int width, int height, double mouseX, double mouseY) {
		return mouseX >= leftPos + x && mouseX < leftPos + x + width && mouseY >= topPos + y && mouseY < topPos + y + height;
	}
}
