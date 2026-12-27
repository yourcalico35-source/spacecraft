package com.spacecraft.client.screen;

import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.SettingsCopyBar;
import com.spacecraft.client.network.ClientGridInfo;
import com.spacecraft.content.menu.BatteryMenu;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.network.payload.GridInfoPayload;
import com.spacecraft.registry.SESound;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran de la batterie, en deux onglets : la batterie elle-même (charge, flux) et la grille
 * (production, consommation, stock et satisfaction par priorité, reçus par {@link GridInfoPayload}). « Copier » et « Coller »
 * ({@link SettingsCopyBar}) sont au bas du premier.
 */
public class BatteryScreen extends SEScreen<BatteryMenu> implements SettingsCopyBar.Host {
	private static final int WIDTH = 176;
	private static final int HEIGHT = 158;
	private static final int TAB_Y = 19;
	private static final int TAB_HEIGHT = 13;
	private static final int TAB_WIDTH = 78;
	private static final int CONTENT_Y = 38;

	private final SettingsCopyBar settings;
	private boolean gridTab;

	public BatteryScreen(BatteryMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
		settings = new SettingsCopyBar(menu.containerId, WIDTH - 8 - SettingsCopyBar.WIDTH, 140, new SettingsCopyBar.NoticeArea(4, 113, WIDTH - 8, 2));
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
		return HEIGHT;
	}

	@Override
	protected boolean hasPlayerInventory() {
		return false;
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		tab(graphics, 8, !gridTab, mouseX, mouseY);
		tab(graphics, 8 + TAB_WIDTH + 4, gridTab, mouseX, mouseY);
		graphics.fill(leftPos + 6, topPos + TAB_Y + TAB_HEIGHT, leftPos + WIDTH - 6, topPos + TAB_Y + TAB_HEIGHT + 1, AMBER);

		if (!gridTab) {
			bar(graphics, leftPos + 8, topPos + CONTENT_Y + 2, WIDTH - 16, 14, (float) ratio(menu.storedMWh(), menu.capacityMWh()), AMBER);
			settings.extract(graphics, font, leftPos, topPos, mouseX, mouseY);
		} else {
			GridInfoPayload info = ClientGridInfo.forMenu(menu.containerId);
			if (info != null) {
				PowerReport report = info.report();
				int y = topPos + CONTENT_Y + 46;
				for (PowerPriority priority : PowerPriority.values()) {
					boolean demanded = report.demand(priority) > 0;
					double satisfaction = report.satisfaction(priority);
					int color = !demanded ? EDGE_LIGHT : satisfaction >= 0.999 ? GOOD : satisfaction > 0 ? AMBER : BAD;
					bar(graphics, leftPos + 76, y + 1, 64, 6, demanded ? (float) satisfaction : 0.0F, color);
					y += 11;
				}
			}
		}
	}

	private void tab(GuiGraphicsExtractor graphics, int x, boolean selected, int mouseX, int mouseY) {
		boolean hovered = inArea(x, TAB_Y, TAB_WIDTH, TAB_HEIGHT, mouseX, mouseY);
		int color = selected ? AMBER_DIM : hovered ? EDGE_LIGHT : PANEL_INSET;
		graphics.fill(leftPos + x, topPos + TAB_Y, leftPos + x + TAB_WIDTH, topPos + TAB_Y + TAB_HEIGHT, color);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		centered(graphics, Component.translatable("gui.spacecraft.battery.tab.battery"), 8, !gridTab);
		centered(graphics, Component.translatable("gui.spacecraft.battery.tab.grid"), 8 + TAB_WIDTH + 4, gridTab);
		if (gridTab) {
			extractGridTab(graphics);
		} else {
			extractBatteryTab(graphics);
		}
	}

	private void centered(GuiGraphicsExtractor graphics, Component text, int tabX, boolean selected) {
		int x = tabX + (TAB_WIDTH - font.width(text)) / 2;
		graphics.text(font, text, x, TAB_Y + 3, selected ? TEXT : TEXT_DIM, false);
	}

	private void extractBatteryTab(GuiGraphicsExtractor graphics) {
		double stored = menu.storedMWh();
		double capacity = menu.capacityMWh();
		Component charge = Component.literal(PowerFormat.percent(ratio(stored, capacity)));
		graphics.text(font, charge, (WIDTH - font.width(charge)) / 2, CONTENT_Y + 5, TEXT, true);

		int y = CONTENT_Y + 24;
		graphics.text(font, Component.translatable("gui.spacecraft.battery.stored", PowerFormat.megawattHoursOf(stored, capacity)),
			8, y, TEXT, false);
		double flow = menu.flowMW();
		Component flowText;
		int flowColor;
		if (flow > 1.0E-6) {
			flowText = Component.translatable("gui.spacecraft.battery.charging", PowerFormat.megawatts(flow));
			flowColor = GOOD;
		} else if (flow < -1.0E-6) {
			flowText = Component.translatable("gui.spacecraft.battery.discharging", PowerFormat.megawatts(-flow));
			flowColor = AMBER;
		} else {
			flowText = Component.translatable("gui.spacecraft.battery.idle");
			flowColor = TEXT_DIM;
		}
		graphics.text(font, flowText, 8, y + 12, flowColor, false);
		graphics.text(font, Component.translatable("gui.spacecraft.battery.limits",
			PowerFormat.megawatts(menu.maxInputMW()), PowerFormat.megawatts(menu.maxOutputMW())),
			8, y + 24, TEXT_DIM, false);
		if (flow > 1.0E-6 || flow < -1.0E-6) {
			double hours = flow > 0 ? (capacity - stored) / flow : stored / -flow;
			graphics.text(font, Component.translatable(flow > 0 ? "gui.spacecraft.battery.time_full" : "gui.spacecraft.battery.time_empty",
				duration(hours)), 8, y + 36, TEXT_DIM, false);
		}
	}

	private void extractGridTab(GuiGraphicsExtractor graphics) {
		GridInfoPayload info = ClientGridInfo.forMenu(menu.containerId);
		if (info == null) {
			graphics.text(font, Component.translatable("gui.spacecraft.grid.unknown"), 8, CONTENT_Y, TEXT_DIM, false);
			return;
		}
		PowerReport report = info.report();
		int y = CONTENT_Y;
		graphics.text(font, Component.translatable("gui.spacecraft.grid.title", info.gridId(), info.gridSize()), 8, y, AMBER, false);
		graphics.text(font, Component.translatable("gui.spacecraft.grid.production", PowerFormat.megawatts(report.generation()),
			PowerFormat.megawatts(report.generationAvailable())), 8, y + 11, TEXT, false);
		graphics.text(font, Component.translatable("gui.spacecraft.grid.consumption", PowerFormat.megawatts(report.totalSupplied()),
			PowerFormat.megawatts(report.totalDemand())), 8, y + 22, report.hasShortage() ? AMBER : TEXT, false);
		graphics.text(font, Component.translatable("gui.spacecraft.grid.stored", PowerFormat.megawattHoursOf(report.storedMWh(),
			report.capacityMWh())), 8, y + 33, TEXT, false);

		int rowY = CONTENT_Y + 46;
		for (PowerPriority priority : PowerPriority.values()) {
			boolean demanded = report.demand(priority) > 0;
			graphics.text(font, Component.translatable("priority.spacecraft." + priority.id()), 8, rowY, demanded ? TEXT : TEXT_DIM, false);
			String value = demanded ? PowerFormat.percent(report.satisfaction(priority)) : "—";
			graphics.text(font, value, WIDTH - 8 - font.width(value), rowY, demanded ? TEXT : TEXT_DIM, false);
			rowY += 11;
		}
	}

	/** Fraction de charge, 0 tant que la capacité n'est pas encore synchronisée. */
	private static double ratio(double stored, double capacity) {
		return capacity > 0 ? stored / capacity : 0;
	}

	/** Durée en heures de jeu réel : « 3 h 20 min » ou « 12 min ». */
	private static Component duration(double hours) {
		long minutes = Math.round(hours * 60);
		if (minutes >= 60) {
			return Component.translatable("gui.spacecraft.duration.hours", minutes / 60, minutes % 60);
		}
		return Component.translatable("gui.spacecraft.duration.minutes", Math.max(1, minutes));
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (!gridTab && settings.mouseClicked(event, op -> null)) {
			return true;
		}
		if (event.button() == 0) {
			if (inArea(8, TAB_Y, TAB_WIDTH, TAB_HEIGHT, event.x(), event.y())) {
				return selectTab(false);
			}
			if (inArea(8 + TAB_WIDTH + 4, TAB_Y, TAB_WIDTH, TAB_HEIGHT, event.x(), event.y())) {
				return selectTab(true);
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	private boolean selectTab(boolean grid) {
		if (gridTab != grid && minecraft != null) {
			gridTab = grid;
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), 1.0F));
		}
		return true;
	}

	/** Pour les captures automatiques : ouvre directement l'onglet « Grille ». */
	public void showGridTab() {
		gridTab = true;
	}
}
