package com.spacecraft.client.logic;

import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.GridActions;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.network.payload.ActionListEditPayload;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import org.jspecify.annotations.Nullable;

/**
 * Éditeur d'une liste de 9 actions (P9_DESIGN §6.7), commun aux écrans des blocs logiques et à l'onglet « Barre d'outils »
 * du terminal. Quatre étapes dans la même zone : les 9 emplacements (clic : modifier, × : effacer), le choix de la cible
 * dans la construction reçue ({@link ClientTerminal} : grille, groupes, blocs ; filtre par nom), le choix de l'action parmi
 * celles que déclare la cible, puis l'argument (oui/non, nombre ou texte) s'il y en a un. Chaque choix complet part par
 * {@link ActionListEditPayload} ; la liste affichée est celle que renvoie le serveur. Sert aussi à choisir une cible seule
 * ({@link #pickTarget}, cibles du contrôleur d'événements).
 */
public final class ActionListEditor {
	private static final int ROW = 11;

	private enum Mode {
		SLOTS, TARGET, ACTION, ARG
	}

	/** Ligne d'une liste de choix. */
	private record Choice(Component label, Component detail, @Nullable ActionTarget target, @Nullable ActionDef action) {
	}

	private final Font font;
	private final IntSupplier containerId;
	private final Supplier<ClientTerminal.View> view;
	private final Supplier<ActionList> list;
	private final EditBox filter;
	private final EditBox argBox;
	private int listIndex;
	private boolean allowsEquip;
	private Component title = Component.empty();
	private int x;
	private int y;
	private int width;
	private int height;
	private Mode mode = Mode.SLOTS;
	private int slot = -1;
	private @Nullable ActionTarget target;
	private @Nullable ActionDef action;
	private int scroll;
	private List<Choice> choices = List.of();
	private @Nullable Consumer<ActionTarget> externalPick;
	private boolean externalAllowsGrid;

	public ActionListEditor(Font font, IntSupplier containerId, Supplier<ClientTerminal.View> view, Supplier<ActionList> list) {
		this.font = font;
		this.containerId = containerId;
		this.view = view;
		this.list = list;
		this.filter = new EditBox(font, 0, 0, 100, 12, Component.translatable("gui.spacecraft.actions.filter"));
		this.filter.setHint(Component.translatable("gui.spacecraft.actions.filter"));
		this.filter.setMaxLength(32);
		this.filter.setResponder(text -> refreshChoices());
		this.argBox = new EditBox(font, 0, 0, 100, 12, Component.translatable("gui.spacecraft.actions.value"));
		this.argBox.setMaxLength(ActionArg.MAX_TEXT);
		syncWidgets();
	}

	/** Champs de saisie à ajouter à l'écran (dans {@code init}). */
	public List<EditBox> widgets() {
		return List.of(filter, argBox);
	}

	/** Zone de l'éditeur (coordonnées absolues). */
	public void layout(int x, int y, int width, int height) {
		this.x = x;
		this.y = y;
		this.width = width;
		this.height = height;
		filter.setX(x);
		filter.setY(y + 12);
		filter.setWidth(width - 4);
		argBox.setX(x);
		argBox.setY(y + 26);
		argBox.setWidth(Math.min(120, width - 60));
		syncWidgets();
	}

	/** Liste éditée (index chez le bloc porteur), son titre, et l'action {@code equip} permise ou non. */
	public void setList(int index, Component title, boolean allowsEquip) {
		if (index != listIndex) {
			back();
		}
		this.listIndex = index;
		this.title = title;
		this.allowsEquip = allowsEquip;
	}

	public boolean isBusy() {
		return mode != Mode.SLOTS;
	}

	/** Choix d'une cible seule (rendue à {@code onPick}), sans action ni envoi de liste. */
	public void pickTarget(boolean allowGrid, Consumer<ActionTarget> onPick) {
		externalPick = onPick;
		externalAllowsGrid = allowGrid;
		slot = -1;
		enter(Mode.TARGET);
	}

	/** Retour à la liste des emplacements. */
	public void back() {
		externalPick = null;
		target = null;
		action = null;
		enter(Mode.SLOTS);
	}

	/** La construction reçue a changé : listes de choix refaites. */
	public void refresh() {
		if (mode == Mode.TARGET || mode == Mode.ACTION) {
			refreshChoices();
		}
	}

	private void enter(Mode next) {
		mode = next;
		scroll = 0;
		if (next == Mode.TARGET) {
			filter.setValue("");
		}
		if (next == Mode.ARG) {
			argBox.setValue("");
		}
		refreshChoices();
		syncWidgets();
	}

	private void syncWidgets() {
		filter.visible = mode == Mode.TARGET;
		filter.active = filter.visible;
		boolean typed = mode == Mode.ARG && action != null && action.arg().kind() != ActionArg.Kind.BOOL;
		argBox.visible = typed;
		argBox.active = typed;
		if (!filter.visible) {
			filter.setFocused(false);
		}
		if (!argBox.visible) {
			argBox.setFocused(false);
		}
	}

	private void refreshChoices() {
		ClientTerminal.View current = view.get();
		List<Choice> result = new ArrayList<>();
		if (mode == Mode.TARGET) {
			String needle = filter.getValue().toLowerCase(Locale.ROOT).trim();
			if (externalPick == null || externalAllowsGrid) {
				Component grid = Component.translatable("gui.spacecraft.actions.grid");
				if (matches(grid.getString(), needle)) {
					result.add(new Choice(grid, Component.empty(), ActionTarget.GridRef.INSTANCE, null));
				}
			}
			for (String group : current.header().groups()) {
				if (matches(group, needle)) {
					result.add(new Choice(Component.literal("[" + group + "]"), Component.translatable("gui.spacecraft.actions.group"),
						new ActionTarget.GroupRef(group), null));
				}
			}
			List<TerminalEntry> entries = current.entries();
			entries.sort((a, b) -> TerminalText.name(a).getString().compareToIgnoreCase(TerminalText.name(b).getString()));
			for (TerminalEntry entry : entries) {
				String name = TerminalText.name(entry).getString();
				if (entry.has(TerminalEntry.HAS_ACTIONS) || entry.has(TerminalEntry.EQUIPPABLE) || externalPick != null) {
					if (matches(name, needle)) {
						result.add(new Choice(Component.literal(name), member(current, entry), new ActionTarget.BlockRef(entry.blockId()), null));
					}
				}
			}
		} else if (mode == Mode.ACTION && target != null) {
			for (ActionDef def : actionsFor(target, current)) {
				result.add(new Choice(Component.translatable(def.labelKey()), argHint(def.arg()), target, def));
			}
		}
		choices = result;
		scroll = Math.max(0, Math.min(scroll, Math.max(0, choices.size() - visibleRows())));
	}

	private static boolean matches(String text, String needle) {
		return needle.isEmpty() || text.toLowerCase(Locale.ROOT).contains(needle);
	}

	/** Grille du bloc, dans sa couleur ({@code GridPalette}), s'il y en a plusieurs. */
	private static Component member(ClientTerminal.View view, TerminalEntry entry) {
		List<String> members = view.header().members();
		return members.size() > 1 && entry.member() < members.size() ? TerminalText.member(members.get(entry.member())).copy()
			.withColor(TerminalText.memberColor(view.header(), entry.member()) & 0xFFFFFF) : Component.empty();
	}

	/** Actions proposées pour une cible : déclarées par son type (groupe : par l'un de ses membres), plus {@code equip}. */
	private List<ActionDef> actionsFor(ActionTarget target, ClientTerminal.View view) {
		Map<String, ActionDef> defs = new LinkedHashMap<>();
		boolean equippable = false;
		switch (target) {
			case ActionTarget.GridRef grid -> GridActions.all().forEach(def -> defs.put(def.id(), def));
			case ActionTarget.BlockRef block -> {
				TerminalEntry entry = view.get(block.blockId());
				if (entry != null) {
					BlockActions.of(entry.type()).forEach(def -> defs.putIfAbsent(def.id(), def));
					equippable = entry.has(TerminalEntry.EQUIPPABLE);
				}
			}
			case ActionTarget.GroupRef group -> {
				int index = view.header().groupIndex(group.name());
				for (TerminalEntry entry : view.entries()) {
					if (entry.inGroup(index)) {
						BlockActions.of(entry.type()).forEach(def -> defs.putIfAbsent(def.id(), def));
						equippable |= entry.has(TerminalEntry.EQUIPPABLE);
					}
				}
			}
		}
		List<ActionDef> result = new ArrayList<>();
		if (allowsEquip && equippable) {
			result.add(new ActionDef(EquipService.EQUIP, EquipService.EQUIP_LABEL, ArgType.NONE, false, call -> false));
		}
		result.addAll(defs.values());
		return result;
	}

	private static Component argHint(ArgType arg) {
		return switch (arg.kind()) {
			case NONE -> Component.empty();
			case BOOL -> Component.translatable("gui.spacecraft.actions.arg.bool");
			case NUMBER -> Component.translatable("gui.spacecraft.actions.arg.number", format(arg.min()), format(arg.max()));
			case TEXT -> Component.translatable("gui.spacecraft.actions.arg.text");
		};
	}

	private static String format(double value) {
		return value == Math.rint(value) ? Long.toString((long) value) : String.format(Locale.ROOT, "%.2f", value);
	}

	private int visibleRows() {
		int top = mode == Mode.TARGET ? 27 : 13;
		return Math.max(1, (height - top) / ROW);
	}

	private int listTop() {
		return y + (mode == Mode.TARGET ? 27 : 13);
	}

	// --- Dessin ------------------------------------------------------------------------------------------

	public void extract(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		ClientTerminal.View current = view.get();
		switch (mode) {
			case SLOTS -> extractSlots(graphics, current, mouseX, mouseY);
			case TARGET, ACTION -> extractChoices(graphics, mouseX, mouseY);
			case ARG -> extractArg(graphics, mouseX, mouseY);
		}
	}

	private void extractSlots(GuiGraphicsExtractor graphics, ClientTerminal.View current, int mouseX, int mouseY) {
		graphics.text(font, LogicUi.trim(font, title.getString(), width - (current.received() ? 0 : 64)), x, y + 1, LogicUi.AMBER, false);
		if (!current.received()) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.loading"), x + width - 60, y + 1, LogicUi.TEXT_DIM, false);
		}
		ActionList actions = list.get();
		int top = y + 12;
		LogicUi.well(graphics, x, top, width, ActionList.SIZE * ROW);
		for (int i = 0; i < ActionList.SIZE; i++) {
			int rowY = top + i * ROW;
			boolean hovered = LogicUi.inside(x, rowY, width - 12, ROW, mouseX, mouseY);
			graphics.fill(x, rowY, x + width, rowY + ROW, hovered ? LogicUi.AMBER_DIM : i % 2 == 0 ? LogicUi.PANEL_INSET : LogicUi.ROW_ALT);
			graphics.text(font, Integer.toString(i + 1), x + 3, rowY + 2, LogicUi.AMBER, false);
			Optional<ActionSlot> entry = actions.get(i);
			if (entry.isEmpty()) {
				graphics.text(font, Component.translatable("gui.spacecraft.actions.empty"), x + 14, rowY + 2, LogicUi.TEXT_DIM, false);
				continue;
			}
			ActionSlot value = entry.get();
			boolean missing = value.target() instanceof ActionTarget.BlockRef block && current.received() && current.get(block.blockId()) == null;
			int half = (width - 30) / 2;
			graphics.text(font, LogicUi.trim(font, TerminalText.target(value.target(), current).getString(), half - 4), x + 14, rowY + 2,
				missing ? LogicUi.BAD : LogicUi.TEXT, false);
			graphics.text(font, LogicUi.trim(font, TerminalText.action(value, current).getString(), half), x + 14 + half, rowY + 2, LogicUi.CYAN, false);
			boolean clearHovered = LogicUi.inside(x + width - 11, rowY, 11, ROW, mouseX, mouseY);
			graphics.text(font, "×", x + width - 8, rowY + 2, clearHovered ? LogicUi.AMBER : LogicUi.BAD, false);
			if (hovered) {
				LogicUi.explain(graphics, font, TerminalText.labelKey(value, current), half, mouseX, mouseY);
			}
		}
	}

	private void extractChoices(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		Component header = mode == Mode.TARGET
			? externalPick != null ? Component.translatable("gui.spacecraft.actions.pick_target_only")
				: Component.translatable("gui.spacecraft.actions.pick_target", slot + 1)
			: Component.translatable("gui.spacecraft.actions.pick_action", target == null ? Component.empty() : TerminalText.target(target, view.get()));
		graphics.text(font, LogicUi.trim(font, header.getString(), width - 54), x, y + 1, LogicUi.AMBER, false);
		LogicUi.button(graphics, font, x + width - 46, y - 1, 46, 11, Component.translatable("gui.spacecraft.actions.back"), mouseX, mouseY, false, true);
		int top = listTop();
		int rows = visibleRows();
		LogicUi.well(graphics, x, top, width - 4, rows * ROW);
		if (choices.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.actions.none"), x + 4, top + 2, LogicUi.TEXT_DIM, false);
		}
		for (int i = 0; i < rows && scroll + i < choices.size(); i++) {
			Choice choice = choices.get(scroll + i);
			int rowY = top + i * ROW;
			boolean hovered = LogicUi.inside(x, rowY, width - 4, ROW, mouseX, mouseY);
			graphics.fill(x, rowY, x + width - 4, rowY + ROW, hovered ? LogicUi.AMBER_DIM : i % 2 == 0 ? LogicUi.PANEL_INSET : LogicUi.ROW_ALT);
			String detail = choice.detail().getString();
			int detailWidth = detail.isEmpty() ? 0 : Math.min(font.width(detail), (width - 8) / 3);
			graphics.text(font, LogicUi.trim(font, choice.label().getString(), width - 14 - detailWidth), x + 3, rowY + 2, LogicUi.TEXT, false);
			if (detailWidth > 0) {
				String shown = LogicUi.trim(font, detail, detailWidth);
				TextColor color = choice.detail().getStyle().getColor();
				graphics.text(font, shown, x + width - 7 - font.width(shown), rowY + 2, color != null ? 0xFF000000 | color.getValue() : LogicUi.TEXT_DIM,
					false);
			}
			if (hovered && choice.action() != null) {
				LogicUi.explain(graphics, font, choice.action().labelKey(), width - 14 - detailWidth, mouseX, mouseY);
			}
		}
		LogicUi.scrollbar(graphics, x + width - 3, top, rows * ROW, scroll, rows, choices.size());
	}

	private void extractArg(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		if (action == null) {
			return;
		}
		graphics.text(font, Component.translatable("gui.spacecraft.actions.pick_value", Component.translatable(action.labelKey())), x, y + 1,
			LogicUi.AMBER, false);
		LogicUi.button(graphics, font, x + width - 46, y - 1, 46, 11, Component.translatable("gui.spacecraft.actions.back"), mouseX, mouseY, false, true);
		graphics.text(font, argHint(action.arg()), x, y + 14, LogicUi.TEXT_DIM, false);
		if (action.arg().kind() == ActionArg.Kind.BOOL) {
			LogicUi.button(graphics, font, x, y + 26, 50, 12, Component.translatable("gui.spacecraft.config.yes"), mouseX, mouseY, false, true);
			LogicUi.button(graphics, font, x + 56, y + 26, 50, 12, Component.translatable("gui.spacecraft.config.no"), mouseX, mouseY, false, true);
		} else {
			LogicUi.button(graphics, font, argBox.getX() + argBox.getWidth() + 6, y + 26, 40, 12, Component.translatable("gui.spacecraft.config.apply"),
				mouseX, mouseY, false, true);
		}
	}

	// --- Interactions ----------------------------------------------------------------------------------------

	public boolean mouseClicked(MouseButtonEvent event) {
		if (event.button() != 0 || !LogicUi.inside(x, y - 2, width, height + 2, event.x(), event.y())) {
			return false;
		}
		return switch (mode) {
			case SLOTS -> clickSlots(event.x(), event.y());
			case TARGET, ACTION -> clickChoices(event.x(), event.y());
			case ARG -> clickArg(event.x(), event.y());
		};
	}

	private boolean clickSlots(double mouseX, double mouseY) {
		int top = y + 12;
		for (int i = 0; i < ActionList.SIZE; i++) {
			int rowY = top + i * ROW;
			if (LogicUi.inside(x + width - 11, rowY, 11, ROW, mouseX, mouseY) && list.get().get(i).isPresent()) {
				send(i, Optional.empty());
				return true;
			}
			if (LogicUi.inside(x, rowY, width - 12, ROW, mouseX, mouseY)) {
				slot = i;
				externalPick = null;
				enter(Mode.TARGET);
				return true;
			}
		}
		return false;
	}

	private boolean clickChoices(double mouseX, double mouseY) {
		if (LogicUi.inside(x + width - 46, y - 1, 46, 11, mouseX, mouseY)) {
			if (mode == Mode.ACTION) {
				enter(Mode.TARGET);
			} else {
				back();
			}
			return true;
		}
		int top = listTop();
		int rows = visibleRows();
		for (int i = 0; i < rows && scroll + i < choices.size(); i++) {
			if (LogicUi.inside(x, top + i * ROW, width - 4, ROW, mouseX, mouseY)) {
				choose(choices.get(scroll + i));
				return true;
			}
		}
		return LogicUi.inside(x, top, width, rows * ROW, mouseX, mouseY);
	}

	private void choose(Choice choice) {
		if (mode == Mode.TARGET && choice.target() != null) {
			if (externalPick != null) {
				Consumer<ActionTarget> callback = externalPick;
				back();
				callback.accept(choice.target());
				return;
			}
			target = choice.target();
			enter(Mode.ACTION);
			return;
		}
		if (mode == Mode.ACTION && choice.action() != null && target != null) {
			action = choice.action();
			if (action.arg().kind() == ActionArg.Kind.NONE) {
				send(slot, Optional.of(new ActionSlot(target, action.id(), ActionArg.NONE)));
				back();
			} else {
				enter(Mode.ARG);
			}
		}
	}

	private boolean clickArg(double mouseX, double mouseY) {
		if (action == null || target == null) {
			back();
			return true;
		}
		if (LogicUi.inside(x + width - 46, y - 1, 46, 11, mouseX, mouseY)) {
			enter(Mode.ACTION);
			return true;
		}
		if (action.arg().kind() == ActionArg.Kind.BOOL) {
			if (LogicUi.inside(x, y + 26, 50, 12, mouseX, mouseY)) {
				commit(new ActionArg.Bool(true));
				return true;
			}
			if (LogicUi.inside(x + 56, y + 26, 50, 12, mouseX, mouseY)) {
				commit(new ActionArg.Bool(false));
				return true;
			}
			return true;
		}
		if (LogicUi.inside(argBox.getX() + argBox.getWidth() + 6, y + 26, 40, 12, mouseX, mouseY)) {
			commitTyped();
			return true;
		}
		return false;
	}

	private void commitTyped() {
		if (action == null) {
			return;
		}
		if (action.arg().kind() == ActionArg.Kind.NUMBER) {
			try {
				double value = Double.parseDouble(argBox.getValue().trim().replace(',', '.'));
				if (!action.arg().accepts(new ActionArg.Num(value))) {
					argBox.setTextColor(LogicUi.BAD);
					return;
				}
				commit(new ActionArg.Num(value));
			} catch (NumberFormatException e) {
				argBox.setTextColor(LogicUi.BAD);
			}
		} else {
			commit(new ActionArg.Text(argBox.getValue()));
		}
	}

	private void commit(ActionArg arg) {
		if (target != null && action != null) {
			send(slot, Optional.of(new ActionSlot(target, action.id(), arg)));
		}
		argBox.setTextColor(LogicUi.TEXT);
		back();
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
		if ((mode != Mode.TARGET && mode != Mode.ACTION) || !LogicUi.inside(x, y, width, height, mouseX, mouseY)) {
			return false;
		}
		int max = Math.max(0, choices.size() - visibleRows());
		scroll = Math.max(0, Math.min(max, scroll - (int) Math.signum(scrollY) * 3));
		return true;
	}

	/** Entrée dans la saisie de l'argument : valider ; Échap : revenir. Vrai si la touche est prise. */
	public boolean keyPressed(KeyEvent event) {
		if (mode == Mode.ARG && argBox.isFocused() && event.isConfirmation()) {
			commitTyped();
			return true;
		}
		if (event.isEscape() && mode != Mode.SLOTS) {
			back();
			return true;
		}
		return false;
	}

	private void send(int slotIndex, Optional<ActionSlot> value) {
		if (slotIndex >= 0 && ClientPlayNetworking.canSend(ActionListEditPayload.TYPE)) {
			ClientPlayNetworking.send(new ActionListEditPayload(containerId.getAsInt(), listIndex, slotIndex, value));
		}
	}
}
