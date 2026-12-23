package com.spacecraft.client.screen;

import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity.SorterStatus;
import com.spacecraft.content.menu.ConveyorSorterMenu;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;

/**
 * Écran du trieur de convoyeurs : état (même source que le terminal), rappel « liste blanche, de l'arrière vers l'avant »,
 * {@value ConveyorSorterMenu#GHOST_SLOTS} emplacements fantômes sur deux rangées (aide au survol d'un emplacement vide), boutons
 * marche/arrêt, vider le filtre et demandes des assembleurs (explication au survol), puis l'inventaire du joueur.
 */
public class ConveyorSorterScreen extends SEScreen<ConveyorSorterMenu> {
	private static final int TEXT_X = 8;
	private static final int TEXT_WIDTH = ConveyorSorterMenu.WIDTH - 16;
	private static final int STATUS_Y = 18;
	private static final int WHITELIST_Y = 30;
	private static final int BUTTON_Y = 94;
	private static final int BUTTON_HEIGHT = 14;
	private static final int BUTTON_WIDTH = (ConveyorSorterMenu.WIDTH - 16 - 4) / 2;
	private static final int TOGGLE_X = 8;
	private static final int CLEAR_X = TOGGLE_X + BUTTON_WIDTH + 4;
	private static final int REQUESTS_Y = BUTTON_Y + BUTTON_HEIGHT + 3;

	public ConveyorSorterScreen(ConveyorSorterMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, ConveyorSorterMenu.WIDTH, ConveyorSorterMenu.HEIGHT);
	}

	@Override
	protected int inventoryLabelY() {
		return ConveyorSorterMenu.INVENTORY_Y - 11;
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		// Liseré ambre autour de la liste : ces emplacements ne contiennent que des fantômes.
		int x0 = leftPos + ConveyorSorterMenu.FILTER_X - 3;
		int y0 = topPos + ConveyorSorterMenu.FILTER_Y - 3;
		int x1 = leftPos + ConveyorSorterMenu.FILTER_X + 9 * 18 + 1;
		int y1 = topPos + ConveyorSorterMenu.FILTER_Y + 2 * 18 + 1;
		graphics.fill(x0, y0, x1, y0 + 1, AMBER_DIM);
		graphics.fill(x0, y1 - 1, x1, y1, AMBER_DIM);
		graphics.fill(x0, y0, x0 + 1, y1, AMBER_DIM);
		graphics.fill(x1 - 1, y0, x1, y1, AMBER_DIM);
		button(graphics, TOGGLE_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, menu.enabled());
		button(graphics, CLEAR_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, false);
		button(graphics, TOGGLE_X, REQUESTS_Y, TEXT_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, menu.requests());
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		SorterStatus status = menu.status();
		int statusColor = switch (status) {
			case OFF, IDLE -> TEXT_DIM;
			case SORTING -> GOOD;
			default -> status.bad() ? BAD : TEXT;
		};
		graphics.text(font, Component.translatable(status.key()), TEXT_X, STATUS_Y, statusColor, false);
		graphics.textWithWordWrap(font, Component.translatable("gui.spacecraft.sorter.whitelist"), TEXT_X, WHITELIST_Y, TEXT_WIDTH, TEXT, false);
		buttonLabel(graphics, Component.translatable(menu.enabled() ? "gui.spacecraft.sorter.turn_off" : "gui.spacecraft.sorter.turn_on"),
			TOGGLE_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, TEXT);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.sorter.clear"), CLEAR_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, TEXT);
		buttonLabel(graphics, Component.translatable(menu.requests() ? "gui.spacecraft.sorter.requests_on" : "gui.spacecraft.sorter.requests_off"),
			TOGGLE_X, REQUESTS_Y, TEXT_WIDTH, BUTTON_HEIGHT, TEXT);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		Slot hovered = hoveredSlot;
		if (hovered instanceof ConveyorSorterMenu.GhostSlot && !hovered.hasItem() && menu.getCarried().isEmpty()) {
			graphics.setTooltipForNextFrame(font, font.split(Component.translatable("gui.spacecraft.sorter.hint"), 180), mouseX, mouseY);
		} else if (inArea(TOGGLE_X, REQUESTS_Y, TEXT_WIDTH, BUTTON_HEIGHT, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, font.split(Component.translatable("gui.spacecraft.sorter.requests_hint"), 180), mouseX, mouseY);
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		return pressMenuButton(event, TOGGLE_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, ConveyorSorterMenu.BUTTON_TOGGLE)
			|| pressMenuButton(event, CLEAR_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, ConveyorSorterMenu.BUTTON_CLEAR)
			|| pressMenuButton(event, TOGGLE_X, REQUESTS_Y, TEXT_WIDTH, BUTTON_HEIGHT, ConveyorSorterMenu.BUTTON_REQUESTS)
			|| super.mouseClicked(event, doubleClick);
	}
}
