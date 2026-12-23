package com.spacecraft.client.logic;

import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.SensorBlockEntity;
import com.spacecraft.logic.SensorBox;
import com.spacecraft.logic.config.ConfigValue;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran du capteur (P9_DESIGN §6.3) : six étendues de la boîte de détection (devant, derrière, gauche, droite, haut, bas ;
 * ±1, ±5 avec Maj), filtres par catégorie (pastilles), nombre de détections, et les deux listes : à la détection, à la perte.
 */
public class SensorScreen extends LogicBlockScreen {
	private static final int CELL_W = (WIDTH - 2 * PAD) / 3;
	private static final int EXTENT_Y = SETTINGS_Y + 2;
	private static final int FILTER_Y = SETTINGS_Y + 34;

	public SensorScreen(LogicBlockMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title);
	}

	@Override
	protected int listCount() {
		return 2;
	}

	@Override
	protected Component listTitle(int index) {
		return Component.translatable(index == SensorBlockEntity.LIST_DETECT ? "gui.spacecraft.sensor.on_detect" : "gui.spacecraft.sensor.on_lost");
	}

	@Override
	protected int settingsHeight() {
		return 60;
	}

	@Override
	protected Component status() {
		boolean active = custom.getBooleanOr(SensorBlockEntity.ACTIVE_KEY, false);
		return Component.translatable(active ? "gui.spacecraft.sensor.active" : "gui.spacecraft.sensor.idle", custom.getIntOr("detected", 0));
	}

	private int extent(int index) {
		int[] extents = custom.getIntArray(SensorBlockEntity.EXTENTS_KEY).orElse(new int[0]);
		return index < extents.length ? extents[index] : SensorBlockEntity.DEFAULT_EXTENT;
	}

	private int filters() {
		return custom.getIntOr(SensorBlockEntity.FILTERS_KEY, SensorBlockEntity.DEFAULT_FILTERS);
	}

	private static int cellX(int index) {
		return PAD + (index % 3) * CELL_W;
	}

	private static int cellY(int index) {
		return EXTENT_Y + (index / 3) * 15;
	}

	private int chipX(int index) {
		int x = PAD;
		for (int i = 0; i < index; i++) {
			x += chipWidth(i) + 4;
			if (x + chipWidth(i + 1) > WIDTH - PAD) {
				x = PAD;
			}
		}
		return x;
	}

	private int chipY(int index) {
		int x = PAD;
		int y = FILTER_Y;
		for (int i = 0; i < index; i++) {
			x += chipWidth(i) + 4;
			if (x + chipWidth(i + 1) > WIDTH - PAD) {
				x = PAD;
				y += 14;
			}
		}
		return y;
	}

	private int chipWidth(int index) {
		return font.width(Component.translatable("gui.spacecraft.sensor.filter." + index)) + 14;
	}

	@Override
	protected void extractSettings(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		for (int i = 0; i < SensorBox.COUNT; i++) {
			int x = leftPos + cellX(i);
			int y = topPos + cellY(i);
			graphics.text(font, Component.translatable("gui.spacecraft.sensor.extent." + i), x, y + 2, TEXT_DIM, false);
			LogicUi.button(graphics, font, x + 46, y, 12, 12, Component.literal("−"), mouseX, mouseY, false, true);
			String value = Integer.toString(extent(i));
			graphics.text(font, value, x + 68 - font.width(value) / 2, y + 2, AMBER, false);
			LogicUi.button(graphics, font, x + 78, y, 12, 12, Component.literal("+"), mouseX, mouseY, false, true);
		}
		int filters = filters();
		for (int i = 0; i < SensorBlockEntity.FILTER_COUNT; i++) {
			boolean on = (filters & (1 << i)) != 0;
			LogicUi.chip(graphics, font, leftPos + chipX(i), topPos + chipY(i), chipWidth(i),
				(on ? "■ " : "□ ") + Component.translatable("gui.spacecraft.sensor.filter." + i).getString(), on ? GOOD : EDGE_LIGHT, on ? TEXT : TEXT_DIM,
				mouseX, mouseY);
		}
	}

	@Override
	protected boolean clickSettings(MouseButtonEvent event) {
		double mx = event.x();
		double my = event.y();
		int step = event.hasShiftDown() ? 5 : 1;
		for (int i = 0; i < SensorBox.COUNT; i++) {
			int x = cellX(i);
			int y = cellY(i);
			if (inArea(x + 46, y, 12, 12, mx, my)) {
				send(SensorBlockEntity.FIELD_EXTENT + i, new ConfigValue.Num(Math.max(1, extent(i) - step)));
				return true;
			}
			if (inArea(x + 78, y, 12, 12, mx, my)) {
				send(SensorBlockEntity.FIELD_EXTENT + i, new ConfigValue.Num(Math.min(LogicSettings.sensorMaxExtent, extent(i) + step)));
				return true;
			}
		}
		for (int i = 0; i < SensorBlockEntity.FILTER_COUNT; i++) {
			if (inArea(chipX(i), chipY(i), chipWidth(i), 11, mx, my)) {
				send(SensorBlockEntity.FIELD_FILTER + i, new ConfigValue.Bool((filters() & (1 << i)) == 0));
				return true;
			}
		}
		return false;
	}
}
