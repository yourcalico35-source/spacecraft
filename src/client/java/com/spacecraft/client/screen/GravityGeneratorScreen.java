package com.spacecraft.client.screen;

import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.menu.GravityGeneratorMenu;
import com.spacecraft.core.PowerFormat;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran du générateur de gravité (P6B_DESIGN §6.4) : état (actif, non alimenté, atténué ou annulé par la gravité naturelle, sans
 * effet hors vaisseau…), puissance demandée, dimensions du champ (en blocs) et intensité réglables par boutons −/+,
 * marche/arrêt. La boîte du champ est dessinée dans le monde tant que l'écran est ouvert. Panneau court : le champ reste
 * visible au-dessus.
 */
public class GravityGeneratorScreen extends SEScreen<GravityGeneratorMenu> {
	private static final int WIDTH = 176;
	private static final int HEIGHT = 124;
	private static final int ROW_Y = 45;
	private static final int ROW = 14;
	private static final int MINUS_X = 92;
	private static final int PLUS_X = 154;
	private static final int STEP_SIZE = 14;
	private static final int STEP_HEIGHT = 12;
	private static final int TOGGLE_Y = 104;
	private static final int TOGGLE_X = 8;
	private static final int TOGGLE_WIDTH = WIDTH - 16;
	private static final int TOGGLE_HEIGHT = 14;
	private static final String[] ROWS = {"size_x", "size_y", "size_z", "strength"};

	public GravityGeneratorScreen(GravityGeneratorMenu menu, Inventory inventory, Component title) {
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
		for (int row = 0; row < ROWS.length; row++) {
			int y = ROW_Y + row * ROW;
			button(graphics, MINUS_X, y, STEP_SIZE, STEP_HEIGHT, mouseX, mouseY, false);
			button(graphics, PLUS_X, y, STEP_SIZE, STEP_HEIGHT, mouseX, mouseY, false);
		}
		button(graphics, TOGGLE_X, TOGGLE_Y, TOGGLE_WIDTH, TOGGLE_HEIGHT, mouseX, mouseY, menu.status() == GravityGeneratorBlockEntity.Status.ACTIVE);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		GravityGeneratorBlockEntity.Status status = menu.status();
		int statusColor = switch (status) {
			case ACTIVE -> GOOD;
			case ATTENUATED, NO_EFFECT_OUTSIDE_SHIP, CANCELLED -> AMBER;
			case OFF -> TEXT_DIM;
			default -> BAD;
		};
		graphics.text(font, Component.translatable("gui.spacecraft.gravity.status." + status.name().toLowerCase(Locale.ROOT)), 8, 19, statusColor, false);
		graphics.text(font, Component.translatable("gui.spacecraft.gravity.power", PowerFormat.megawatts(menu.demandMW())), 8, 31, TEXT_DIM, false);
		String[] values = {
			blocks(menu.halfX()), blocks(menu.halfY()), blocks(menu.halfZ()), String.format(Locale.ROOT, "%.2f g", menu.strength())
		};
		for (int row = 0; row < ROWS.length; row++) {
			int y = ROW_Y + row * ROW;
			graphics.text(font, Component.translatable("gui.spacecraft.gravity." + ROWS[row]), 8, y + 2, TEXT, false);
			int center = (MINUS_X + STEP_SIZE + PLUS_X) / 2;
			graphics.text(font, values[row], center - font.width(values[row]) / 2, y + 2, AMBER, false);
			buttonLabel(graphics, Component.literal("−"), MINUS_X, y, STEP_SIZE, STEP_HEIGHT, TEXT);
			buttonLabel(graphics, Component.literal("+"), PLUS_X, y, STEP_SIZE, STEP_HEIGHT, TEXT);
		}
		buttonLabel(graphics, Component.translatable(status == GravityGeneratorBlockEntity.Status.OFF ? "gui.spacecraft.gravity.turn_on"
			: "gui.spacecraft.gravity.turn_off"), TOGGLE_X, TOGGLE_Y, TOGGLE_WIDTH, TOGGLE_HEIGHT, TEXT);
	}

	/** Côté complet du champ (2 × demi-côté + 1), en blocs. */
	private static String blocks(int half) {
		return (2 * half + 1) + " m";
	}

	/** Boutons : 1 à 6 demi-côtés −/+, 7 et 8 intensité −/+, 0 marche/arrêt (identifiants du menu). */
	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		for (int row = 0; row < ROWS.length; row++) {
			int y = ROW_Y + row * ROW;
			if (pressMenuButton(event, MINUS_X, y, STEP_SIZE, STEP_HEIGHT, 1 + row * 2) || pressMenuButton(event, PLUS_X, y, STEP_SIZE, STEP_HEIGHT, 2 + row * 2)) {
				return true;
			}
		}
		return pressMenuButton(event, TOGGLE_X, TOGGLE_Y, TOGGLE_WIDTH, TOGGLE_HEIGHT, GravityGeneratorMenu.BUTTON_TOGGLE) || super.mouseClicked(event, doubleClick);
	}
}
