package com.spacecraft.client.logic;

import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.config.ConfigValue;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran du panneau de boutons (P9_DESIGN §6.5) : libellés des quatre boutons (disposés comme sur la face avant : 1 et 2 en
 * haut, 3 et 4 en bas), « utilisable par tous », et la liste d'actions de chaque bouton (un onglet par bouton ; le titre de
 * l'éditeur rappelle que toutes les actions d'un bouton partent ensemble).
 */
public class ButtonPanelScreen extends LogicBlockScreen {
	private static final int ROW1 = SETTINGS_Y + 2;
	private static final int ROW2 = SETTINGS_Y + 17;
	private static final int ROW3 = SETTINGS_Y + 33;
	private static final int BOX_W = 120;

	private final List<EditBox> labels = new ArrayList<>();
	/** Libellés écrits dans les cases par l'écran : tout autre texte vient du joueur. */
	private final String[] shownLabels = new String[ButtonPanelBlockEntity.BUTTONS];

	public ButtonPanelScreen(LogicBlockMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title);
	}

	@Override
	protected int listCount() {
		return ButtonPanelBlockEntity.BUTTONS;
	}

	@Override
	protected Component listTitle(int index) {
		String label = label(index);
		return label.isEmpty() ? Component.translatable("gui.spacecraft.button.list." + index) : Component.literal((index + 1) + " · " + label);
	}

	/**
	 * Titre de l'éditeur : le bouton et le rappel que ses emplacements ne sont pas d'autres boutons (retour de jeu du
	 * 2026-10-22) : toutes ses actions partent ensemble quand on appuie sur ce bouton.
	 */
	@Override
	protected Component editorTitle(int index) {
		String label = label(index);
		return Component.translatable("gui.spacecraft.button.editor_title", label.isEmpty() ? Integer.toString(index + 1) : (index + 1) + " · " + label);
	}

	@Override
	protected int settingsHeight() {
		return 46;
	}

	@Override
	protected Component status() {
		return Component.translatable(bool(ButtonPanelBlockEntity.FIELD_ANYONE) ? "gui.spacecraft.button.status.anyone" : "gui.spacecraft.button.status.crew");
	}

	private String label(int index) {
		return value(ButtonPanelBlockEntity.FIELD_LABEL + index) instanceof ConfigValue.Text text ? text.value() : "";
	}

	private static int boxX(int index) {
		return PAD + 12 + (index % 2) * (BOX_W + 26);
	}

	private static int boxY(int index) {
		return index < 2 ? ROW1 : ROW2;
	}

	@Override
	protected void initSettings() {
		labels.clear();
		for (int i = 0; i < ButtonPanelBlockEntity.BUTTONS; i++) {
			EditBox box = new EditBox(font, leftPos + boxX(i), topPos + boxY(i), BOX_W, 12, Component.translatable("gui.spacecraft.button.label." + i));
			box.setMaxLength(ButtonPanelBlockEntity.LABEL_MAX);
			box.setHint(Component.translatable("gui.spacecraft.button.label_hint", i + 1));
			addRenderableWidget(box);
			labels.add(box);
			showLabel(i);
		}
	}

	@Override
	protected void onStateRead() {
		for (int i = 0; i < labels.size(); i++) {
			if (!labels.get(i).isFocused()) {
				showLabel(i);
			}
		}
	}

	private void showLabel(int index) {
		labels.get(index).setValue(label(index));
		shownLabels[index] = labels.get(index).getValue();
	}

	@Override
	protected void extractSettings(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		for (int i = 0; i < ButtonPanelBlockEntity.BUTTONS; i++) {
			graphics.text(font, Integer.toString(i + 1), leftPos + boxX(i) - 10, topPos + boxY(i) + 2, AMBER, false);
		}
		boolean anyone = bool(ButtonPanelBlockEntity.FIELD_ANYONE);
		LogicUi.button(graphics, font, leftPos + PAD, topPos + ROW3, 150, 12, Component.translatable(anyone ? "gui.spacecraft.button.anyone.on"
			: "gui.spacecraft.button.anyone.off"), mouseX, mouseY, anyone, true);
		LogicUi.button(graphics, font, leftPos + WIDTH - PAD - 110, topPos + ROW3, 110, 12, Component.translatable("gui.spacecraft.button.apply_labels"),
			mouseX, mouseY, false, true);
	}

	@Override
	protected boolean clickSettings(MouseButtonEvent event) {
		if (inArea(PAD, ROW3, 150, 12, event.x(), event.y())) {
			send(ButtonPanelBlockEntity.FIELD_ANYONE, new ConfigValue.Bool(!bool(ButtonPanelBlockEntity.FIELD_ANYONE)));
			return true;
		}
		if (inArea(WIDTH - PAD - 110, ROW3, 110, 12, event.x(), event.y())) {
			sendTyped();
			click();
			return true;
		}
		return false;
	}

	/** Envoie les libellés tapés ; une case que le joueur n'a pas touchée peut montrer un libellé changé depuis par un autre. */
	@Override
	protected boolean sendTyped() {
		for (int i = 0; i < labels.size(); i++) {
			if (!labels.get(i).getValue().equals(shownLabels[i])) {
				ClientBlockScreens.send(menu.containerId, ButtonPanelBlockEntity.FIELD_LABEL + i, new ConfigValue.Text(labels.get(i).getValue()));
			}
		}
		return true;
	}

	@Override
	protected boolean confirm(EditBox box) {
		int index = labels.indexOf(box);
		if (index < 0) {
			return false;
		}
		send(ButtonPanelBlockEntity.FIELD_LABEL + index, new ConfigValue.Text(box.getValue()));
		return true;
	}
}
