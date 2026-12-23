package com.spacecraft.client.screen;

import com.spacecraft.content.menu.ReactorMenu;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.core.definition.BlockDefinitions;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran d'un réacteur (P6B_DESIGN §5.2) : sortie courante sur la sortie maximale, jauge du lingot entamé, nombre de
 * lingots, autonomie estimée au débit courant, bouton marche/arrêt ; emplacements d'uranium à droite.
 */
public class ReactorScreen extends SEScreen<ReactorMenu> {
	private static final int FUEL_COLOR = 0xFF58CC28;
	private static final int TEXT_X = 8;
	private static final int TEXT_WIDTH = ReactorMenu.SLOTS_X - 16;
	private static final int BUTTON_X = 8;
	private static final int BUTTON_Y = 100;
	private static final int BUTTON_WIDTH = ReactorMenu.WIDTH - 16;
	private static final int BUTTON_HEIGHT = 14;

	public ReactorScreen(ReactorMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, ReactorMenu.WIDTH, ReactorMenu.HEIGHT);
	}

	@Override
	protected int inventoryLabelY() {
		return ReactorMenu.INVENTORY_Y - 11;
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		bar(graphics, leftPos + TEXT_X, topPos + 56, TEXT_WIDTH, 4, (float) menu.fuelFraction(), FUEL_COLOR);
		button(graphics, BUTTON_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, menu.enabled());
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		double output = menu.outputMW();
		int ingots = menu.ingots();
		// Statut calculé par la block entity, le même que le cœur allumé (prêt ou en production) : jamais « en veille » cœur allumé.
		ReactorMenu.Status state = menu.status();
		int statusColor = switch (state) {
			case OFF -> TEXT_DIM;
			case OUT_OF_SERVICE, NO_FUEL -> BAD;
			case READY -> AMBER;
			case PRODUCING -> GOOD;
		};
		graphics.text(font, Component.translatable(statusKey(state)), TEXT_X, 19, statusColor, false);
		graphics.text(font, Component.translatable("gui.spacecraft.reactor.output", PowerFormat.megawatts(output), PowerFormat.megawatts(menu.maxOutputMW())),
			TEXT_X, 30, TEXT, false);
		graphics.text(font, Component.translatable("gui.spacecraft.reactor.fuel", PowerFormat.percent(menu.fuelFraction())), TEXT_X, 46, TEXT_DIM, false);
		graphics.text(font, Component.translatable("gui.spacecraft.reactor.ingots", ingots), TEXT_X, 64, TEXT, false);
		graphics.text(font, Component.translatable("gui.spacecraft.reactor.autonomy"), TEXT_X, 76, TEXT_DIM, false);
		graphics.text(font, autonomy(output, ingots), TEXT_X, 86, TEXT, false);
		buttonLabel(graphics, Component.translatable(menu.enabled() ? "gui.spacecraft.reactor.turn_off" : "gui.spacecraft.reactor.turn_on"),
			BUTTON_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, TEXT);
	}

	/** Clé du libellé de statut. */
	static String statusKey(ReactorMenu.Status state) {
		return switch (state) {
			case OFF -> "gui.spacecraft.reactor.off";
			case OUT_OF_SERVICE -> "gui.spacecraft.reactor.out_of_service";
			case NO_FUEL -> "gui.spacecraft.reactor.no_fuel";
			case READY -> "gui.spacecraft.reactor.ready";
			case PRODUCING -> "gui.spacecraft.reactor.producing";
		};
	}

	/** Autonomie au débit courant (temps réel) : « 2 h 14 min », ou « — » à l'arrêt. */
	private Component autonomy(double outputMW, int ingots) {
		double energyMWh = (ingots + menu.fuelFraction()) * BlockDefinitions.URANIUM_INGOT_MWH;
		if (outputMW <= 1.0e-6 || energyMWh <= 0.0) {
			return Component.literal("—");
		}
		long minutes = Math.round(energyMWh / outputMW * 60.0);
		return Component.literal(minutes >= 60 ? String.format(Locale.ROOT, "%d h %02d min", minutes / 60, minutes % 60) : minutes + " min");
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		return pressMenuButton(event, BUTTON_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, ReactorMenu.BUTTON_TOGGLE) || super.mouseClicked(event, doubleClick);
	}
}
