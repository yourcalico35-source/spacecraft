package com.spacecraft.client.logic;

import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.EventControllerBlockEntity;
import com.spacecraft.logic.GridProperties;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.terminal.TerminalEntry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;

/**
 * Écran du contrôleur d'événements (P9_DESIGN §6.4) : propriété observée (choisie parmi celles que déclarent les cibles),
 * comparateur ≥ / ≤, seuil (saisi), combinaison « au moins une » / « toutes », cibles (pastilles, × pour retirer, « + Cible »
 * ouvre le choix dans la construction), et les deux listes : condition remplie, condition levée.
 */
public class EventControllerScreen extends LogicBlockScreen {
	private static final int ROW1 = SETTINGS_Y + 2;
	private static final int ROW2 = SETTINGS_Y + 18;
	private static final int ROW3 = SETTINGS_Y + 34;
	private static final int PROP_X = 64;
	private static final int PROP_W = 96;
	private static final int CMP_X = 176;
	private static final int THRESHOLD_X = 200;
	private static final int OK_X = 258;

	private EditBox threshold;
	/** Seuil écrit dans la case par l'écran : tout autre texte vient du joueur. */
	private String shownThreshold = "";

	public EventControllerScreen(LogicBlockMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title);
	}

	@Override
	protected int listCount() {
		return 2;
	}

	@Override
	protected Component listTitle(int index) {
		return Component.translatable(index == EventControllerBlockEntity.LIST_MET ? "gui.spacecraft.event.on_met" : "gui.spacecraft.event.on_cleared");
	}

	@Override
	protected int settingsHeight() {
		return 48;
	}

	@Override
	protected Component status() {
		boolean active = custom.getBooleanOr(EventControllerBlockEntity.ACTIVE_KEY, false);
		return Component.translatable(active ? "gui.spacecraft.event.met" : "gui.spacecraft.event.cleared");
	}

	private String property() {
		return value(EventControllerBlockEntity.FIELD_PROPERTY) instanceof ConfigValue.Text text ? text.value() : "";
	}

	private List<ActionTarget> targets() {
		return EventControllerBlockEntity.readTargets(custom);
	}

	@Override
	protected void initSettings() {
		threshold = new EditBox(font, leftPos + THRESHOLD_X, topPos + ROW1, 52, 12, Component.translatable("gui.spacecraft.event.threshold"));
		threshold.setMaxLength(16);
		showThreshold();
		addRenderableWidget(threshold);
	}

	private void showThreshold() {
		shownThreshold = format(number(EventControllerBlockEntity.FIELD_THRESHOLD, 0.0));
		threshold.setValue(shownThreshold);
	}

	@Override
	protected void onStateRead() {
		if (threshold != null && !threshold.isFocused()) {
			showThreshold();
		}
	}

	private static String format(double value) {
		return value == Math.rint(value) ? Long.toString((long) value) : String.format(Locale.ROOT, "%.3f", value);
	}

	/** Propriétés proposées : celles des types des cibles (et de la grille), sinon de tous les blocs de la construction. */
	private List<String> properties() {
		ClientTerminal.View view = ClientTerminal.view(menu.containerId);
		Set<String> ids = new LinkedHashSet<>();
		List<ActionTarget> targets = targets();
		for (ActionTarget target : targets) {
			switch (target) {
				case ActionTarget.GridRef grid -> GridProperties.all().forEach(def -> ids.add(def.id()));
				case ActionTarget.BlockRef block -> {
					TerminalEntry entry = view.get(block.blockId());
					if (entry != null) {
						PropertyRegistry.of(entry.type()).forEach(def -> ids.add(def.id()));
					}
				}
				case ActionTarget.GroupRef group -> {
					int index = view.header().groupIndex(group.name());
					for (TerminalEntry entry : view.entries()) {
						if (entry.inGroup(index)) {
							PropertyRegistry.of(entry.type()).forEach(def -> ids.add(def.id()));
						}
					}
				}
			}
		}
		if (targets.isEmpty()) {
			for (TerminalEntry entry : view.entries()) {
				PropertyRegistry.of(entry.type()).forEach(def -> ids.add(def.id()));
			}
		}
		String current = property();
		if (!current.isEmpty()) {
			ids.add(current);
		}
		return new ArrayList<>(ids);
	}

	private Component propertyLabel(String id) {
		if (id.isEmpty()) {
			return Component.translatable("gui.spacecraft.event.no_property");
		}
		GridProperties.Def grid = GridProperties.find(id);
		return Component.translatable(grid != null ? grid.labelKey() : "property.spacecraft." + id);
	}

	@Override
	protected void extractSettings(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x = leftPos;
		int y = topPos;
		graphics.text(font, Component.translatable("gui.spacecraft.event.property"), x + PAD, y + ROW1 + 2, TEXT_DIM, false);
		LogicUi.button(graphics, font, x + PROP_X, y + ROW1, 10, 12, Component.literal("<"), mouseX, mouseY, false, true);
		LogicUi.button(graphics, font, x + PROP_X + 12, y + ROW1, PROP_W - 24, 12, propertyLabel(property()), mouseX, mouseY, false, true);
		LogicUi.button(graphics, font, x + PROP_X + PROP_W - 10, y + ROW1, 10, 12, Component.literal(">"), mouseX, mouseY, false, true);
		boolean atMost = number(EventControllerBlockEntity.FIELD_COMPARATOR, 0) >= 1;
		LogicUi.button(graphics, font, x + CMP_X, y + ROW1, 18, 12, Component.literal(atMost ? "≤" : "≥"), mouseX, mouseY, false, true);
		LogicUi.button(graphics, font, x + OK_X, y + ROW1, 30, 12, Component.translatable("gui.spacecraft.actions.ok"), mouseX, mouseY, false, true);
		boolean all = number(EventControllerBlockEntity.FIELD_COMBINE, 0) >= 1;
		graphics.text(font, Component.translatable("gui.spacecraft.event.combine"), x + PAD, y + ROW2 + 2, TEXT_DIM, false);
		LogicUi.button(graphics, font, x + PROP_X, y + ROW2, PROP_W, 12, Component.translatable(all ? "gui.spacecraft.event.all" : "gui.spacecraft.event.any"),
			mouseX, mouseY, false, true);
		int count = custom.getIntOr("count", 0);
		String read = custom.contains("value") ? TerminalText.format(property(), custom.getDoubleOr("value", 0.0), propertyDef()) : "—";
		graphics.text(font, Component.translatable("gui.spacecraft.event.reading", read, count), x + CMP_X, y + ROW2 + 2, TEXT_DIM, false);
		graphics.text(font, Component.translatable("gui.spacecraft.event.targets"), x + PAD, y + ROW3 + 2, TEXT_DIM, false);
		ClientTerminal.View view = ClientTerminal.view(menu.containerId);
		List<ActionTarget> targets = targets();
		int cx = PROP_X;
		for (ActionTarget target : targets) {
			String label = TerminalText.target(target, view).getString();
			int width = Math.min(70, font.width(label) + 14);
			LogicUi.chip(graphics, font, x + cx, y + ROW3, width, label, AMBER_DIM, TEXT, mouseX, mouseY);
			graphics.text(font, "×", x + cx + width - 7, y + ROW3 + 2, BAD, false);
			cx += width + 3;
		}
		if (targets.size() < EventControllerBlockEntity.MAX_TARGETS) {
			LogicUi.chip(graphics, font, x + cx, y + ROW3, addWidth(), Component.translatable("gui.spacecraft.event.target_add").getString(), GOOD, GOOD,
				mouseX, mouseY);
		}
	}

	private int addWidth() {
		return font.width(Component.translatable("gui.spacecraft.event.target_add")) + 8;
	}

	private @Nullable PropertyDef propertyDef() {
		String id = property();
		ClientTerminal.View view = ClientTerminal.view(menu.containerId);
		for (ActionTarget target : targets()) {
			if (target instanceof ActionTarget.BlockRef block && view.get(block.blockId()) instanceof TerminalEntry entry) {
				PropertyDef def = PropertyRegistry.find(entry.type(), id);
				if (def != null) {
					return def;
				}
			}
		}
		return null;
	}

	@Override
	protected boolean clickSettings(MouseButtonEvent event) {
		double mx = event.x();
		double my = event.y();
		List<String> properties = properties();
		if (inArea(PROP_X, ROW1, 10, 12, mx, my) || inArea(PROP_X + PROP_W - 10, ROW1, 10, 12, mx, my) || inArea(PROP_X + 12, ROW1, PROP_W - 24, 12, mx, my)) {
			if (!properties.isEmpty()) {
				int index = properties.indexOf(property());
				int delta = inArea(PROP_X, ROW1, 10, 12, mx, my) ? -1 : 1;
				String next = properties.get(Math.floorMod(index + delta, properties.size()));
				send(EventControllerBlockEntity.FIELD_PROPERTY, new ConfigValue.Text(next));
			}
			return true;
		}
		if (inArea(CMP_X, ROW1, 18, 12, mx, my)) {
			send(EventControllerBlockEntity.FIELD_COMPARATOR, new ConfigValue.Num(number(EventControllerBlockEntity.FIELD_COMPARATOR, 0) >= 1 ? 0 : 1));
			return true;
		}
		if (inArea(OK_X, ROW1, 30, 12, mx, my)) {
			return applyThreshold();
		}
		if (inArea(PROP_X, ROW2, PROP_W, 12, mx, my)) {
			send(EventControllerBlockEntity.FIELD_COMBINE, new ConfigValue.Num(number(EventControllerBlockEntity.FIELD_COMBINE, 0) >= 1 ? 0 : 1));
			return true;
		}
		ClientTerminal.View view = ClientTerminal.view(menu.containerId);
		List<ActionTarget> targets = targets();
		int cx = PROP_X;
		for (int i = 0; i < targets.size(); i++) {
			int width = Math.min(70, font.width(TerminalText.target(targets.get(i), view).getString()) + 14);
			if (inArea(cx, ROW3, width, 11, mx, my)) {
				send(EventControllerBlockEntity.FIELD_TARGET_REMOVE, new ConfigValue.Num(i));
				return true;
			}
			cx += width + 3;
		}
		if (targets.size() < EventControllerBlockEntity.MAX_TARGETS && inArea(cx, ROW3, addWidth(), 11, mx, my)) {
			editor.pickTarget(true, target -> send(EventControllerBlockEntity.FIELD_TARGET_ADD,
				new ConfigValue.Text(EventControllerBlockEntity.encode(target))));
			click();
			return true;
		}
		return false;
	}

	private boolean applyThreshold() {
		if (sendThreshold()) {
			click();
		}
		return true;
	}

	/** Envoie le seuil tapé ; faux si ce n'est pas un nombre. */
	private boolean sendThreshold() {
		ConfigValue typed = typedNumber(threshold, EventControllerBlockEntity.FIELD_THRESHOLD);
		if (typed != null) {
			ClientBlockScreens.send(menu.containerId, EventControllerBlockEntity.FIELD_THRESHOLD, typed);
		}
		return typed != null;
	}

	@Override
	protected boolean sendTyped() {
		return threshold.getValue().equals(shownThreshold) || sendThreshold();
	}

	@Override
	protected boolean confirm(EditBox box) {
		return box == threshold && applyThreshold();
	}
}
