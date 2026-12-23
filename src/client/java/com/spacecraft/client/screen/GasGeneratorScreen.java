package com.spacecraft.client.screen;

import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.menu.GasGeneratorMenu;
import com.spacecraft.core.GasFormat;
import com.spacecraft.core.PowerFormat;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran du générateur O2/H2 : énergie et état en tête, emplacement de glace à gauche (jauge de la réserve dessous), et
 * pour chaque gaz le contenu des réservoirs du réseau (jauge), puis les tampons internes, la réserve de glace et les cases où
 * poser des bouteilles à remplir.
 */
public class GasGeneratorScreen extends SEScreen<GasGeneratorMenu> {
	private static final int OXYGEN_COLOR = 0xFF5AB4FF;
	private static final int COLUMN_X = 34;
	private static final int COLUMN_WIDTH = GasGeneratorMenu.WIDTH - 8 - COLUMN_X;
	private static final int OXYGEN_Y = 41;
	private static final int HYDROGEN_Y = 58;
	private static final int BUFFERS_Y = 76;
	private static final int ICE_TEXT_Y = 86;

	public GasGeneratorScreen(GasGeneratorMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, GasGeneratorMenu.WIDTH, GasGeneratorMenu.HEIGHT);
	}

	@Override
	protected int inventoryLabelY() {
		return GasGeneratorMenu.INVENTORY_Y - 11;
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		gauge(graphics, OXYGEN_Y, menu.network(0), menu.network(1), OXYGEN_COLOR);
		gauge(graphics, HYDROGEN_Y, menu.network(2), menu.network(3), AMBER);
		// Réserve de glace : petite jauge sous l'emplacement (une unité = plein).
		bar(graphics, leftPos + GasGeneratorMenu.ICE_X - 1, topPos + GasGeneratorMenu.ICE_Y + 19, 18, 3, (float) Math.min(1.0, menu.iceReserve()),
			OXYGEN_COLOR);
	}

	private void gauge(GuiGraphicsExtractor graphics, int y, int stored, int capacity, int color) {
		float ratio = capacity > 0 ? (float) stored / capacity : 0.0F;
		bar(graphics, leftPos + COLUMN_X, topPos + y + 10, COLUMN_WIDTH, 4, ratio, capacity > 0 ? color : EDGE_LIGHT);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		graphics.text(font, powerLine(), 8, 19, powerColor(), false);
		graphics.text(font, Component.translatable("gui.spacecraft.generator.status." + menu.status().name().toLowerCase(Locale.ROOT)), 8, 29,
			menu.status() == GasGeneratorBlockEntity.Status.WORKING ? GOOD : TEXT, false);
		gaugeLabel(graphics, OXYGEN_Y, "oxygen", menu.network(0), menu.network(1));
		gaugeLabel(graphics, HYDROGEN_Y, "hydrogen", menu.network(2), menu.network(3));
		graphics.text(font, Component.translatable("gui.spacecraft.generator.buffers", GasFormat.litres(menu.oxygenBuffer()),
			GasFormat.litres(menu.hydrogenBuffer())), COLUMN_X, BUFFERS_Y, TEXT_DIM, false);
		graphics.text(font, Component.translatable("gui.spacecraft.generator.ice", String.format(Locale.ROOT, "%.2f", menu.iceReserve())), COLUMN_X,
			ICE_TEXT_Y, TEXT_DIM, false);
		graphics.text(font, Component.translatable("gui.spacecraft.generator.bottles"), 8, GasGeneratorMenu.BOTTLES_Y + 4, TEXT, false);
	}

	/** Nom du gaz à gauche, contenu des réservoirs du réseau à droite. */
	private void gaugeLabel(GuiGraphicsExtractor graphics, int y, String gas, int stored, int capacity) {
		graphics.text(font, Component.translatable("gas.spacecraft." + gas), COLUMN_X, y, TEXT, false);
		Component value = capacity > 0 ? Component.literal(GasFormat.litresOf(stored, capacity))
			: Component.translatable("gui.spacecraft.generator.no_tank");
		graphics.text(font, value, COLUMN_X + COLUMN_WIDTH - font.width(value), y, capacity > 0 ? TEXT : TEXT_DIM, false);
	}

	private Component powerLine() {
		double demand = menu.demandMW();
		if (demand <= 0) {
			return Component.translatable("gui.spacecraft.power.idle");
		}
		if (menu.satisfaction() < 0.01) {
			return Component.translatable("gui.spacecraft.power.none");
		}
		return Component.translatable("gui.spacecraft.power.supplied", PowerFormat.megawatts(demand * menu.satisfaction()),
			PowerFormat.percent(menu.satisfaction()));
	}

	private int powerColor() {
		if (menu.demandMW() <= 0) {
			return TEXT_DIM;
		}
		double satisfaction = menu.satisfaction();
		return satisfaction < 0.01 ? BAD : satisfaction < 0.999 ? AMBER : GOOD;
	}
}
