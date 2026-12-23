package com.spacecraft.client.logic;

import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.config.ConfigValue;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran de la minuterie (P9_DESIGN §6.2) : délai (saisie en secondes, au tick près, ou ±1 s, ±10 s avec Maj), boutons
 * Démarrer, Arrêter et Déclencher maintenant (mêmes actions que la logique, différées comme elles), décompte en cours, et la
 * liste des 9 actions exécutées au déclenchement.
 */
public class TimerScreen extends LogicBlockScreen {
	private static final int ROW1 = SETTINGS_Y + 2;
	private static final int ROW2 = SETTINGS_Y + 19;
	private static final int BOX_X = 52;
	private static final int APPLY_X = 112;
	private static final int MINUS_X = 158;
	private static final int PLUS_X = 184;

	private EditBox delay;

	public TimerScreen(LogicBlockMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title);
	}

	@Override
	protected int listCount() {
		return 1;
	}

	@Override
	protected Component listTitle(int index) {
		return Component.translatable("gui.spacecraft.timer.actions");
	}

	@Override
	protected int settingsHeight() {
		return 34;
	}

	private double delaySeconds() {
		return number(TimerBlockEntity.FIELD_DELAY, 5.0);
	}

	@Override
	protected void initSettings() {
		delay = new EditBox(font, leftPos + BOX_X, topPos + ROW1, 48, 12, Component.translatable("gui.spacecraft.timer.delay"));
		delay.setMaxLength(8);
		delay.setValue(format(delaySeconds()));
		addRenderableWidget(delay);
	}

	@Override
	protected void onStateRead() {
		if (delay != null && !delay.isFocused()) {
			delay.setValue(format(delaySeconds()));
		}
	}

	private static String format(double seconds) {
		return String.format(Locale.ROOT, "%.2f", seconds);
	}

	@Override
	protected Component status() {
		if (custom.getBooleanOr(TimerBlockEntity.RUNNING_KEY, false)) {
			return Component.translatable("gui.spacecraft.timer.running", format(custom.getIntOr(TimerBlockEntity.REMAINING_KEY, 0) / 20.0));
		}
		return Component.translatable("gui.spacecraft.timer.stopped");
	}

	@Override
	protected void extractSettings(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x = leftPos;
		int y = topPos;
		graphics.text(font, Component.translatable("gui.spacecraft.timer.delay"), x + PAD, y + ROW1 + 2, TEXT_DIM, false);
		graphics.text(font, "s", x + BOX_X + 51, y + ROW1 + 2, TEXT_DIM, false);
		LogicUi.button(graphics, font, x + APPLY_X, y + ROW1, 40, 12, Component.translatable("gui.spacecraft.config.apply"), mouseX, mouseY, false, true);
		LogicUi.button(graphics, font, x + MINUS_X, y + ROW1, 22, 12, Component.literal("−1"), mouseX, mouseY, false, true);
		LogicUi.button(graphics, font, x + PLUS_X, y + ROW1, 22, 12, Component.literal("+1"), mouseX, mouseY, false, true);
		boolean running = custom.getBooleanOr(TimerBlockEntity.RUNNING_KEY, false);
		LogicUi.button(graphics, font, x + PAD, y + ROW2, 70, 12, Component.translatable("gui.spacecraft.timer.start"), mouseX, mouseY, running, true);
		LogicUi.button(graphics, font, x + PAD + 76, y + ROW2, 70, 12, Component.translatable("gui.spacecraft.timer.stop"), mouseX, mouseY, false, true);
		LogicUi.button(graphics, font, x + PAD + 152, y + ROW2, 110, 12, Component.translatable("gui.spacecraft.timer.trigger"), mouseX, mouseY, false,
			true);
		if (running) {
			int total = Math.max(1, (int) Math.round(delaySeconds() * 20.0));
			float progress = 1.0F - (float) custom.getIntOr(TimerBlockEntity.REMAINING_KEY, 0) / total;
			bar(graphics, x + 216, y + ROW1 + 4, WIDTH - 216 - PAD, 4, progress, AMBER);
		}
	}

	@Override
	protected boolean clickSettings(MouseButtonEvent event) {
		double mx = event.x();
		double my = event.y();
		double step = event.hasShiftDown() ? 10.0 : 1.0;
		if (inArea(APPLY_X, ROW1, 40, 12, mx, my)) {
			return applyTyped();
		}
		if (inArea(MINUS_X, ROW1, 22, 12, mx, my)) {
			send(TimerBlockEntity.FIELD_DELAY, new ConfigValue.Num(Math.max(1.0, delaySeconds() - step)));
			return true;
		}
		if (inArea(PLUS_X, ROW1, 22, 12, mx, my)) {
			send(TimerBlockEntity.FIELD_DELAY, new ConfigValue.Num(delaySeconds() + step));
			return true;
		}
		if (inArea(PAD, ROW2, 70, 12, mx, my)) {
			send(TimerBlockEntity.FIELD_START, new ConfigValue.Bool(true));
			return true;
		}
		if (inArea(PAD + 76, ROW2, 70, 12, mx, my)) {
			send(TimerBlockEntity.FIELD_STOP, new ConfigValue.Bool(true));
			return true;
		}
		if (inArea(PAD + 152, ROW2, 110, 12, mx, my)) {
			send(TimerBlockEntity.FIELD_TRIGGER, new ConfigValue.Bool(true));
			return true;
		}
		return false;
	}

	private boolean applyTyped() {
		try {
			double seconds = Double.parseDouble(delay.getValue().trim().replace(',', '.'));
			send(TimerBlockEntity.FIELD_DELAY, new ConfigValue.Num(seconds));
			delay.setTextColor(TEXT);
		} catch (NumberFormatException e) {
			delay.setTextColor(BAD);
		}
		return true;
	}

	@Override
	protected boolean confirm(EditBox box) {
		return box == delay && applyTyped();
	}
}
