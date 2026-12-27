package com.spacecraft.client.screen;

import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.logic.SettingsCopyBar;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity.SorterStatus;
import com.spacecraft.content.menu.ConveyorSorterMenu;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;

/**
 * Écran du trieur de convoyeurs : état (même source que le terminal), sens de la liste (« Laisser passer » ou « Bloquer », le choix en
 * vigueur allumé, expliqué au survol), {@value ConveyorSorterMenu#GHOST_SLOTS} emplacements fantômes sur deux rangées (liseré rouge
 * s'ils sont bloqués ; aide au survol d'un emplacement vide), boutons marche/arrêt, vider le filtre et demandes des assembleurs
 * (explication au survol), « Copier » et « Coller » ({@link SettingsCopyBar}, bandeau d'une ligne à la place de l'état), puis l'inventaire
 * du joueur.
 */
public class ConveyorSorterScreen extends SEScreen<ConveyorSorterMenu> implements SettingsCopyBar.Host {
	private static final int TEXT_X = 8;
	private static final int TEXT_WIDTH = ConveyorSorterMenu.WIDTH - 16;
	private static final int STATUS_Y = 18;
	/** « Laisser passer » et « Bloquer », juste au-dessus de la liste. */
	private static final int MODE_Y = 30;
	private static final int ALLOW_X = 8;
	private static final int ALLOW_WIDTH = 92;
	private static final int BLOCK_X = ALLOW_X + ALLOW_WIDTH + 4;
	private static final int BLOCK_WIDTH = ConveyorSorterMenu.WIDTH - 8 - BLOCK_X;
	/** Liseré de la liste quand ses objets sont bloqués. */
	private static final int BLOCKED_EDGE = 0xFFA8402E;
	private static final int BUTTON_Y = 94;
	private static final int BUTTON_HEIGHT = 14;
	private static final int BUTTON_WIDTH = (ConveyorSorterMenu.WIDTH - 16 - 4) / 2;
	private static final int TOGGLE_X = 8;
	private static final int CLEAR_X = TOGGLE_X + BUTTON_WIDTH + 4;
	private static final int REQUESTS_Y = BUTTON_Y + BUTTON_HEIGHT + 3;

	private final SettingsCopyBar settings;

	public ConveyorSorterScreen(ConveyorSorterMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, ConveyorSorterMenu.WIDTH, ConveyorSorterMenu.HEIGHT);
		settings = new SettingsCopyBar(menu.containerId, ConveyorSorterMenu.WIDTH - 8 - SettingsCopyBar.WIDTH, REQUESTS_Y + BUTTON_HEIGHT + 3,
			new SettingsCopyBar.NoticeArea(4, 17, ConveyorSorterMenu.WIDTH - 8, 1));
	}

	@Override
	public SettingsCopyBar settingsCopy() {
		return settings;
	}

	@Override
	public int stateContainerId() {
		return menu.containerId;
	}

	@Override
	public void removed() {
		super.removed();
		ClientBlockScreens.forget(menu.containerId);
	}

	@Override
	protected int inventoryLabelY() {
		return ConveyorSorterMenu.INVENTORY_Y - 11;
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		boolean blacklist = menu.blacklist();
		button(graphics, ALLOW_X, MODE_Y, ALLOW_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, !blacklist);
		button(graphics, BLOCK_X, MODE_Y, BLOCK_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, blacklist);
		// Liseré autour de la liste (ces emplacements ne contiennent que des fantômes) : ambre, ou rouge s'ils sont bloqués.
		int edge = blacklist ? BLOCKED_EDGE : AMBER_DIM;
		int x0 = leftPos + ConveyorSorterMenu.FILTER_X - 3;
		int y0 = topPos + ConveyorSorterMenu.FILTER_Y - 3;
		int x1 = leftPos + ConveyorSorterMenu.FILTER_X + 9 * 18 + 1;
		int y1 = topPos + ConveyorSorterMenu.FILTER_Y + 2 * 18 + 1;
		graphics.fill(x0, y0, x1, y0 + 1, edge);
		graphics.fill(x0, y1 - 1, x1, y1, edge);
		graphics.fill(x0, y0, x0 + 1, y1, edge);
		graphics.fill(x1 - 1, y0, x1, y1, edge);
		button(graphics, TOGGLE_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, menu.enabled());
		button(graphics, CLEAR_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, false);
		button(graphics, TOGGLE_X, REQUESTS_Y, TEXT_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, menu.requests());
		settings.extract(graphics, font, leftPos, topPos, mouseX, mouseY);
		Component status = Component.translatable(menu.status().key());
		if (!settings.showsNotice() && font.width(status) > TEXT_WIDTH && inArea(TEXT_X, STATUS_Y - 1, TEXT_WIDTH, 10, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, status, mouseX, mouseY);
		}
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
		if (!settings.showsNotice()) {
			graphics.text(font, LogicUi.trim(font, Component.translatable(status.key()).getString(), TEXT_WIDTH), TEXT_X, STATUS_Y, statusColor, false);
		}
		buttonLabel(graphics, Component.translatable("gui.spacecraft.sorter.allow"), ALLOW_X, MODE_Y, ALLOW_WIDTH, BUTTON_HEIGHT,
			menu.blacklist() ? TEXT_DIM : TEXT);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.sorter.block"), BLOCK_X, MODE_Y, BLOCK_WIDTH, BUTTON_HEIGHT,
			menu.blacklist() ? TEXT : TEXT_DIM);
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
		} else if (inArea(ALLOW_X, MODE_Y, ALLOW_WIDTH, BUTTON_HEIGHT, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, font.split(Component.translatable("gui.spacecraft.sorter.whitelist"), 180), mouseX, mouseY);
		} else if (inArea(BLOCK_X, MODE_Y, BLOCK_WIDTH, BUTTON_HEIGHT, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, font.split(Component.translatable("gui.spacecraft.sorter.blacklist"), 180), mouseX, mouseY);
		} else if (inArea(TOGGLE_X, REQUESTS_Y, TEXT_WIDTH, BUTTON_HEIGHT, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, font.split(Component.translatable("gui.spacecraft.sorter.requests_hint"), 180), mouseX, mouseY);
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		return settings.mouseClicked(event, op -> null)
			|| pressMenuButton(event, TOGGLE_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, ConveyorSorterMenu.BUTTON_TOGGLE)
			|| pressMenuButton(event, CLEAR_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, ConveyorSorterMenu.BUTTON_CLEAR)
			|| pressMenuButton(event, TOGGLE_X, REQUESTS_Y, TEXT_WIDTH, BUTTON_HEIGHT, ConveyorSorterMenu.BUTTON_REQUESTS)
			|| pressMenuButton(event, ALLOW_X, MODE_Y, ALLOW_WIDTH, BUTTON_HEIGHT, ConveyorSorterMenu.BUTTON_ALLOW)
			|| pressMenuButton(event, BLOCK_X, MODE_Y, BLOCK_WIDTH, BUTTON_HEIGHT, ConveyorSorterMenu.BUTTON_BLOCK)
			|| super.mouseClicked(event, doubleClick);
	}
}
