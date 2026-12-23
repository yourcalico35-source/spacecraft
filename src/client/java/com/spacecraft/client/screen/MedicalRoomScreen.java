package com.spacecraft.client.screen;

import com.spacecraft.client.suit.look.gui.SuitLookScreen;
import com.spacecraft.content.menu.MedicalRoomMenu;
import com.spacecraft.core.GasFormat;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran de la salle médicale : état (à l'arrêt, alimentée, soin en cours ou « approchez-vous »), gaz disponibles sur le réseau, boutons
 * « Définir comme point de réapparition » et « Personnaliser la tenue » (docs/SUIT_LOOK_DESIGN.md : {@link SuitLookScreen}, ouvert
 * par-dessus ce menu, qui reste ouvert : le soin continue).
 */
public class MedicalRoomScreen extends SEScreen<MedicalRoomMenu> {
	private static final int WIDTH = 176;
	private static final int HEIGHT = 132;
	private static final int BUTTON_X = 8;
	private static final int BUTTON_Y = 88;
	private static final int BUTTON_WIDTH = WIDTH - 16;
	private static final int BUTTON_HEIGHT = 16;
	private static final int SUIT_BUTTON_Y = BUTTON_Y + BUTTON_HEIGHT + 4;

	public MedicalRoomScreen(MedicalRoomMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
	}

	@Override
	protected int inventoryLabelY() {
		return HEIGHT;
	}

	@Override
	protected boolean hasPlayerInventory() {
		return false;
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		boolean hovered = inArea(BUTTON_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY);
		int edge = menu.has(MedicalRoomMenu.FLAG_LINKED) ? GOOD : hovered ? AMBER : EDGE_LIGHT;
		graphics.fill(leftPos + BUTTON_X - 1, topPos + BUTTON_Y - 1, leftPos + BUTTON_X + BUTTON_WIDTH + 1, topPos + BUTTON_Y + BUTTON_HEIGHT + 1, edge);
		graphics.fill(leftPos + BUTTON_X, topPos + BUTTON_Y, leftPos + BUTTON_X + BUTTON_WIDTH, topPos + BUTTON_Y + BUTTON_HEIGHT,
			hovered ? AMBER_DIM : PANEL_INSET);
		button(graphics, BUTTON_X, SUIT_BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, false);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		boolean powered = menu.has(MedicalRoomMenu.FLAG_POWERED);
		boolean working = menu.has(MedicalRoomMenu.FLAG_WORKING);
		graphics.text(font, Component.translatable(!working ? "gui.spacecraft.medical.stopped"
			: powered ? "gui.spacecraft.medical.powered" : "gui.spacecraft.medical.unpowered"), 8, 20, working && powered ? GOOD : BAD, false);
		Component care;
		int careColor;
		if (menu.has(MedicalRoomMenu.FLAG_TOO_FAR)) {
			care = Component.translatable("gui.spacecraft.medical.too_far");
			careColor = AMBER;
		} else if (menu.has(MedicalRoomMenu.FLAG_TREATING)) {
			care = Component.translatable("gui.spacecraft.medical.treating");
			careColor = GOOD;
		} else {
			care = working && powered ? Component.translatable("gui.spacecraft.medical.ready") : Component.empty();
			careColor = TEXT_DIM;
		}
		graphics.text(font, care, 8, 32, careColor, false);
		graphics.text(font, Component.translatable("gui.spacecraft.medical.gas", Component.translatable("gas.spacecraft.oxygen"),
			GasFormat.litres(menu.gas(0))), 8, 46, TEXT, false);
		graphics.text(font, Component.translatable("gui.spacecraft.medical.gas", Component.translatable("gas.spacecraft.hydrogen"),
			GasFormat.litres(menu.gas(1))), 8, 57, TEXT, false);
		if (menu.has(MedicalRoomMenu.FLAG_NO_ROOM)) {
			graphics.text(font, Component.translatable("gui.spacecraft.medical.no_room"), 8, 72, BAD, false);
		} else if (menu.has(MedicalRoomMenu.FLAG_LINKED)) {
			graphics.text(font, Component.translatable("gui.spacecraft.medical.linked"), 8, 72, GOOD, false);
		}
		Component button = Component.translatable("gui.spacecraft.respawn.set");
		graphics.text(font, button, BUTTON_X + (BUTTON_WIDTH - font.width(button)) / 2, BUTTON_Y + 4, TEXT, false);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.look.customize"), BUTTON_X, SUIT_BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, TEXT);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.button() == 0 && inArea(BUTTON_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, event.x(), event.y()) && minecraft != null
			&& minecraft.gameMode != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
			minecraft.gameMode.handleInventoryButtonClick(menu.containerId, MedicalRoomMenu.BUTTON_SET_RESPAWN);
			return true;
		}
		if (event.button() == 0 && inArea(BUTTON_X, SUIT_BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, event.x(), event.y()) && minecraft != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
			minecraft.gui.setScreen(new SuitLookScreen(this, menu));
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}
}
