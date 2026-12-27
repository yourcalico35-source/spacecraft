package com.spacecraft.client.logic;

import com.spacecraft.client.screen.SEScreen;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.LogicBlockEntity;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.registry.SESound;
import java.util.Arrays;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;

/**
 * Base des écrans propres des blocs logiques (P9, lot 2) : en-tête (nom, état), zone des réglages propres (sous-classe),
 * onglets des listes d'actions et éditeur de liste ({@link ActionListEditor}). L'état vient de
 * {@code BlockScreenStatePayload} (réglages, listes), la construction de {@code GridTerminalPayload} ; les réglages partent
 * par {@code BlockConfigPayload}, les listes par {@code ActionListEditPayload}. Rien n'est appliqué localement. « Copier » et
 * « Coller » ({@link SettingsCopyBar}) sont en haut à droite, sur la ligne de l'état ; ils reportent les réglages et les listes.
 */
public abstract class LogicBlockScreen extends SEScreen<LogicBlockMenu> implements SettingsCopyBar.Host, ClientTerminal.Listener {
	protected static final int WIDTH = 320;
	protected static final int HEIGHT = 229;
	protected static final int PAD = 8;
	protected static final int SETTINGS_Y = 33;
	private static final int COPY_X = WIDTH - PAD - SettingsCopyBar.WIDTH;

	protected CompoundTag state = new CompoundTag();
	protected CompoundTag custom = new CompoundTag();
	protected boolean hasState;
	private ActionList[] lists;
	private int activeList;
	protected ActionListEditor editor;
	private final SettingsCopyBar settings;

	protected LogicBlockScreen(LogicBlockMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
		settings = new SettingsCopyBar(menu.containerId, COPY_X, 17, new SettingsCopyBar.NoticeArea(4, 17, COPY_X - 9, 1));
		lists = new ActionList[listCount()];
		Arrays.fill(lists, ActionList.EMPTY);
		CompoundTag known = ClientBlockScreens.state(menu.containerId);
		if (known != null) {
			read(known);
		}
	}

	// --- À fournir par les sous-classes -----------------------------------------------------------------

	/** Nombre de listes d'actions du bloc. */
	protected abstract int listCount();

	/** Titre de la liste {@code index}. */
	protected abstract Component listTitle(int index);

	/** Titre de l'éditeur quand il montre la liste {@code index} ; par défaut, celui de son onglet. */
	protected Component editorTitle(int index) {
		return listTitle(index);
	}

	/** Hauteur de la zone des réglages propres (sous l'en-tête). */
	protected abstract int settingsHeight();

	/** Champs de saisie des réglages (dans {@code init}). */
	protected void initSettings() {
	}

	/** Dessin des réglages (coordonnées relatives au panneau : ajouter {@code leftPos}/{@code topPos}). */
	protected abstract void extractSettings(GuiGraphicsExtractor graphics, int mouseX, int mouseY);

	/** Clic dans les réglages ; vrai s'il est pris. */
	protected abstract boolean clickSettings(MouseButtonEvent event);

	/** Ligne d'état sous le titre. */
	protected abstract Component status();

	/** L'état a changé (sans changement de structure). */
	protected void onStateRead() {
	}

	/** Envoie ce qui est tapé et pas encore appliqué, avant « Copier » ; faux si ce n'est pas un nombre. */
	protected boolean sendTyped() {
		return true;
	}

	// --- État ------------------------------------------------------------------------------------------------

	@Override
	public int stateContainerId() {
		return menu.containerId;
	}

	@Override
	public SettingsCopyBar settingsCopy() {
		return settings;
	}

	@Override
	public void onState(CompoundTag newState) {
		settings.read(newState);
		read(newState);
		onStateRead();
		if (editor != null) {
			// Même liste : le titre suit les réglages reçus (libellé d'un bouton), sans quitter la saisie en cours.
			editor.setList(activeList, editorTitle(activeList), false);
		}
	}

	@Override
	public int terminalContainerId() {
		return menu.containerId;
	}

	@Override
	public void onTerminal(ClientTerminal.View view) {
		if (editor != null) {
			editor.refresh();
		}
	}

	private void read(CompoundTag newState) {
		state = newState;
		custom = newState.getCompoundOrEmpty(BlockConfigService.CUSTOM);
		hasState = true;
		lists = LogicBlockEntity.readLists(custom, listCount());
	}

	protected ActionList list(int index) {
		return index >= 0 && index < lists.length ? lists[index] : ActionList.EMPTY;
	}

	/** Valeur d'un champ du schéma dans l'état reçu, ou null. */
	protected @Nullable ConfigValue value(int fieldId) {
		for (BlockConfigService.FieldValue value : BlockConfigService.values(state)) {
			if (value.id() == fieldId) {
				return value.value();
			}
		}
		return null;
	}

	protected double number(int fieldId, double fallback) {
		return value(fieldId) instanceof ConfigValue.Num num ? num.value() : fallback;
	}

	protected boolean bool(int fieldId) {
		return value(fieldId) instanceof ConfigValue.Bool bool && bool.value();
	}

	/** Nombre tapé dans la case d'un champ, borné à ce champ, ou null s'il est illisible (la case passe au rouge). */
	protected @Nullable ConfigValue typedNumber(EditBox box, int fieldId) {
		Double typed = BlockConfigScreen.parseNumber(box.getValue());
		ConfigField field = BlockConfigService.schema(state).field(fieldId);
		box.setTextColor(typed == null ? BAD : TEXT);
		return typed == null ? null : new ConfigValue.Num(field == null ? typed : Math.clamp(typed, field.min(), field.max()));
	}

	protected boolean powered() {
		return custom.getBooleanOr("powered", false);
	}

	/** Envoie un réglage (validé par le serveur). */
	protected void send(int fieldId, ConfigValue value) {
		ClientBlockScreens.send(menu.containerId, fieldId, value);
		click();
	}

	protected void click() {
		if (minecraft != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), 1.0F));
		}
	}

	// --- Disposition -----------------------------------------------------------------------------------------

	private int tabsY() {
		return SETTINGS_Y + settingsHeight() + 2;
	}

	private int editorY() {
		return tabsY() + (listCount() > 1 ? 16 : 2);
	}

	@Override
	protected void init() {
		super.init();
		editor = new ActionListEditor(font, () -> menu.containerId, () -> ClientTerminal.view(menu.containerId), () -> list(activeList));
		editor.layout(leftPos + PAD, topPos + editorY(), WIDTH - 2 * PAD, HEIGHT - editorY() - 6);
		editor.setList(activeList, editorTitle(activeList), false);
		for (EditBox box : editor.widgets()) {
			addRenderableWidget(box);
		}
		initSettings();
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
	public void removed() {
		super.removed();
		ClientBlockScreens.forget(menu.containerId);
		ClientTerminal.forget(menu.containerId);
	}

	// --- Dessin ----------------------------------------------------------------------------------------------

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		settings.extract(graphics, font, leftPos, topPos, mouseX, mouseY);
		graphics.fill(leftPos + PAD, topPos + SETTINGS_Y - 3, leftPos + WIDTH - PAD, topPos + SETTINGS_Y - 2, AMBER_DIM);
		extractSettings(graphics, mouseX, mouseY);
		if (listCount() > 1) {
			int tabWidth = (WIDTH - 2 * PAD) / listCount();
			for (int i = 0; i < listCount(); i++) {
				LogicUi.tab(graphics, font, leftPos + PAD + i * tabWidth, topPos + tabsY(), tabWidth - 2, listTitle(i), i == activeList, mouseX, mouseY);
			}
		} else {
			graphics.fill(leftPos + PAD, topPos + tabsY(), leftPos + WIDTH - PAD, topPos + tabsY() + 1, AMBER_DIM);
		}
		editor.extract(graphics, mouseX, mouseY);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		String name = state.getStringOr(BlockConfigService.NAME, "");
		graphics.text(font, name.isEmpty() ? title : Component.literal(name), titleLabelX, titleLabelY, AMBER, false);
		if (!hasState) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.loading"), PAD, 18, TEXT_DIM, false);
			return;
		}
		if (settings.showsNotice()) {
			return;
		}
		Component status;
		int color;
		if (!state.getBooleanOr(BlockConfigService.FUNCTIONAL, true)) {
			status = Component.translatable("gui.spacecraft.config.status.damaged");
			color = BAD;
		} else if (!state.getBooleanOr(BlockConfigService.ENABLED, true)) {
			status = Component.translatable("gui.spacecraft.config.status.off");
			color = TEXT_DIM;
		} else if (!powered()) {
			status = Component.translatable("gui.spacecraft.logic.unpowered");
			color = BAD;
		} else {
			status = status();
			color = GOOD;
		}
		graphics.text(font, LogicUi.trim(font, status.getString(), COPY_X - PAD - 5), PAD, 18, color, false);
	}

	// --- Interactions ----------------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (settings.mouseClicked(event, this::beforeCopy)) {
			return true;
		}
		if (event.button() == 0 && hasState) {
			if (listCount() > 1 && !editor.isBusy()) {
				int tabWidth = (WIDTH - 2 * PAD) / listCount();
				for (int i = 0; i < listCount(); i++) {
					if (inArea(PAD + i * tabWidth, tabsY(), tabWidth - 2, 12, event.x(), event.y())) {
						activeList = i;
						editor.setList(i, editorTitle(i), false);
						click();
						return true;
					}
				}
			}
			if (editor.mouseClicked(event)) {
				click();
				// Le clic retire aussi le focus des champs de saisie.
				super.mouseClicked(event, doubleClick);
				return true;
			}
			if (clickSettings(event)) {
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	/** « Copier » : la saisie en cours part d'abord. « Coller » : les cases la lâchent, pour montrer les valeurs collées. */
	private @Nullable Component beforeCopy(BlockSettingsPayload.Op op) {
		boolean sent = op == BlockSettingsPayload.Op.PASTE || sendTyped();
		if (sent) {
			setFocused(null);
		}
		if (op == BlockSettingsPayload.Op.PASTE) {
			onStateRead();
		}
		return sent ? null : Component.translatable("gui.spacecraft.config.bad_number");
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		return editor.mouseScrolled(mouseX, mouseY, scrollY) || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (editor.keyPressed(event)) {
			return true;
		}
		if (event.isEscape()) {
			onClose();
			return true;
		}
		if (getFocused() instanceof EditBox box) {
			if (event.isConfirmation() && confirm(box)) {
				click();
				return true;
			}
			return box.keyPressed(event) || box.canConsumeInput() || super.keyPressed(event);
		}
		return super.keyPressed(event);
	}

	/** Entrée dans un champ des réglages ; vrai si elle est prise. */
	protected boolean confirm(EditBox box) {
		return false;
	}
}
