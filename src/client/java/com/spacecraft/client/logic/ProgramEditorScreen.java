package com.spacecraft.client.logic;

import com.mojang.serialization.Codec;
import com.spacecraft.client.screen.SEScreen;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.program.ProgramCodecs;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.registry.SESound;
import com.spacecraft.script.CompiledScript;
import com.spacecraft.script.ScriptCompiler;
import com.spacecraft.script.ScriptError;
import com.spacecraft.script.ScriptLimits;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Éditeur du bloc programmable (P9_DESIGN §10.3) : code ({@link CodeEditor}), vérification locale avec le même compilateur
 * que le serveur (au fil de la frappe et par « Vérifier »), « Enregistrer » ({@code ProgramSourcePayload}, Ctrl + S),
 * fréquence, « Exécuter » avec un argument, « Arrêter », « Réinitialiser » (réglages du payload générique), état, sortie
 * et erreur du dernier lancement (état d'écran du serveur), et un panneau latéral : blocs, groupes et types de la
 * construction (un clic insère {@code block("…")}, {@code group("…")} ou {@code blocks("…")}), ou l'aide des fonctions.
 * Rien n'est appliqué localement : le serveur valide et recompile tout.
 */
public class ProgramEditorScreen extends SEScreen<LogicBlockMenu>
		implements SettingsCopyBar.Host, ClientTerminal.Listener, ClientPrograms.SourceListener {
	public static final int WIDTH = 400;
	public static final int HEIGHT = 239;
	private static final int PAD = 8;
	/** « Copier » et « Coller », en haut à droite, sur la ligne de l'état. */
	private static final int COPY_X = WIDTH - PAD - SettingsCopyBar.WIDTH;
	private static final int TOOLBAR_Y = 32;
	public static final int EDITOR_Y = 48;
	private static final int EDITOR_W = 266;
	private static final int EDITOR_H = 108;
	private static final int SIDE_X = 280;
	private static final int SIDE_W = 112;
	private static final int TAB_W = SIDE_W / 3;
	private static final int TAB_BLOCKS = 0;
	private static final int TAB_VARIABLES = 1;
	private static final int TAB_HELP = 2;
	private static final int RUN_Y = 161;
	public static final int OUTPUT_Y = 178;
	private static final int OUTPUT_H = 55;
	private static final int ROW = 10;
	private static final long CHECK_DELAY_MS = 400L;

	/** Aide : signatures, insérées au clic (nom et parenthèse). */
	private static final List<String> HELP = List.of("block(name)", "group(name)", "blocks(type)", "me()", "get(block, prop)", "count(block, item)",
		"craft(machine, item, n)", "queued(machine, item)", "filtered(sorter, item)",
		"write(screen, value)", "bar(screen, 0..1)", "color(screen, name)", "size(screen, 1..3)", "clear(screen)",
		"act(block, action, arg)", "grid(prop)", "gridact(action, arg)", "name(block)", "kind(block)", "exists(block)", "arg()", "tick()", "echo(value)",
		"abs(x)", "min(a, b)", "max(a, b)", "floor(x)", "ceil(x)", "round(x, d)", "sqrt(x)", "pow(a, b)", "sin(x)", "cos(x)", "tan(x)",
		"atan2(y, x)", "pi()", "clamp(x, lo, hi)", "len(v)", "str(v)", "num(v)", "sub(s, i, j)", "find(s, t)", "split(s, sep)", "typeof(v)");

	private record SideItem(String label, String insert, boolean header) {
	}

	private CompoundTag state = new CompoundTag();
	private CompoundTag custom = new CompoundTag();
	private boolean hasState;
	private @Nullable String serverSource;
	private String draft = "";
	private boolean dirty;
	private CodeEditor editor;
	private EditBox argument;
	private @Nullable ScriptError localError;
	private @Nullable Component checkMessage;
	private long checkDue = -1L;
	private int sideTab = TAB_BLOCKS;
	private int sideScroll;
	private int outputScroll;
	private List<SideItem> sideItems = List.of();
	private int sideVersion = -1;
	private final SettingsCopyBar settings;

	public ProgramEditorScreen(LogicBlockMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
		settings = new SettingsCopyBar(menu.containerId, COPY_X, 17, new SettingsCopyBar.NoticeArea(4, 17, COPY_X - 9, 1));
		CompoundTag known = ClientBlockScreens.state(menu.containerId);
		if (known != null) {
			read(known);
		}
		String source = ClientPrograms.source(menu.containerId);
		if (source != null) {
			serverSource = source;
			draft = source;
		}
	}

	// --- État ------------------------------------------------------------------------------------------------------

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
	}

	/**
	 * Un texte modifié et pas enregistré arrête « Copier » (le serveur copierait l'ancien programme) comme « Coller » (il remplacerait
	 * celui du bloc sous un texte que l'éditeur garde) : au joueur de l'enregistrer d'abord.
	 */
	private @Nullable Component beforeCopy(BlockSettingsPayload.Op op) {
		return dirty ? Component.translatable("gui.spacecraft.config.unsaved_program") : null;
	}

	@Override
	public int terminalContainerId() {
		return menu.containerId;
	}

	@Override
	public void onTerminal(ClientTerminal.View view) {
		sideVersion = -1;
	}

	@Override
	public int sourceContainerId() {
		return menu.containerId;
	}

	@Override
	public void onSource(String source) {
		boolean replace = !dirty;
		serverSource = source;
		if (replace) {
			draft = source;
			if (editor != null) {
				editor.setText(source);
			}
		}
		dirty = !draft.equals(source);
		localError = null;
		checkMessage = null;
	}

	private void read(CompoundTag newState) {
		state = newState;
		custom = newState.getCompoundOrEmpty(BlockConfigService.CUSTOM);
		hasState = true;
	}

	private ProgrammableBlockEntity.State programState() {
		String name = custom.getStringOr(ProgrammableBlockEntity.STATE_KEY, "EMPTY");
		for (ProgrammableBlockEntity.State value : ProgrammableBlockEntity.State.values()) {
			if (value.name().equals(name)) {
				return value;
			}
		}
		return ProgrammableBlockEntity.State.EMPTY;
	}

	private @Nullable ScriptError serverError() {
		return custom.read(ProgrammableBlockEntity.ERROR_KEY, ProgramCodecs.ERROR).orElse(null);
	}

	private List<String> output() {
		return custom.read(ProgrammableBlockEntity.OUTPUT_KEY, ProgramCodecs.OUTPUT).orElse(List.of());
	}

	private int frequencyIndex() {
		for (BlockConfigService.FieldValue value : BlockConfigService.values(state)) {
			if (value.id() == ProgrammableBlockEntity.FIELD_FREQUENCY && value.value() instanceof ConfigValue.Num num) {
				return (int) Math.round(num.value());
			}
		}
		return 0;
	}

	private ScriptLimits limits() {
		ScriptLimits base = ScriptLimits.DEFAULT;
		int chars = custom.getIntOr(ProgrammableBlockEntity.MAX_CHARS_KEY, base.maxSourceChars());
		int lines = custom.getIntOr(ProgrammableBlockEntity.MAX_LINES_KEY, base.maxSourceLines());
		return new ScriptLimits(Math.max(1, chars), Math.max(1, lines), base.maxDepth(), base.maxExprHeight(), base.maxIdentifier(), base.maxString(),
			base.maxVariables(), base.maxPersist(), base.stepsPerRun(), base.actionsPerRun(), base.memoryPerRun(), base.maxList(), base.outputLines(),
			base.outputLineLength(), base.screensPerRun());
	}

	/** Message traduit d'une erreur, avec sa position. */
	public static Component describe(ScriptError error) {
		Component message = Component.translatable(error.translationKey(), error.args().toArray());
		if (error.line() <= 0) {
			return message;
		}
		return error.column() > 0 ? Component.translatable("gui.spacecraft.program.error.at", error.line(), error.column(), message)
			: Component.translatable("gui.spacecraft.program.error.line", error.line(), message);
	}

	// --- Disposition -----------------------------------------------------------------------------------------------

	@Override
	protected void init() {
		super.init();
		editor = new CodeEditor(font, leftPos + PAD, topPos + EDITOR_Y, EDITOR_W, EDITOR_H);
		ScriptLimits limits = limits();
		editor.setLimits(limits.maxSourceChars(), limits.maxSourceLines());
		editor.setText(draft);
		editor.setOnChange(text -> {
			draft = text;
			dirty = serverSource == null ? !text.isEmpty() : !text.equals(serverSource);
			checkDue = Util.getMillis() + CHECK_DELAY_MS;
			checkMessage = null;
		});
		addRenderableWidget(editor);
		argument = new EditBox(font, leftPos + 62, topPos + RUN_Y, 96, 12, Component.translatable("gui.spacecraft.program.argument"));
		argument.setMaxLength(64);
		addRenderableWidget(argument);
		setFocused(editor);
		recheck(false);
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
		ClientPrograms.forget(menu.containerId);
	}

	@Override
	protected void containerTick() {
		super.containerTick();
		if (checkDue >= 0 && Util.getMillis() >= checkDue) {
			recheck(false);
		}
		if (editor != null) {
			ScriptError shown = shownError();
			editor.setErrorLine(shown == null ? -1 : shown.line());
		}
	}

	/** Compile localement ; {@code announce} : message « Aucune erreur » en cas de succès. */
	private void recheck(boolean announce) {
		checkDue = -1L;
		localError = null;
		checkMessage = null;
		if (draft.isBlank()) {
			return;
		}
		try {
			CompiledScript script = ScriptCompiler.compile(draft, limits());
			if (announce) {
				checkMessage = Component.translatable("gui.spacecraft.program.check.ok", script.statementCount(), script.persistNames().size());
			}
		} catch (ScriptError e) {
			localError = e;
		}
	}

	/** Erreur à montrer : celle de la vérification locale, sinon celle du serveur si le texte est celui du serveur. */
	private @Nullable ScriptError shownError() {
		if (localError != null) {
			return localError;
		}
		return dirty ? null : serverError();
	}

	private void click() {
		if (minecraft != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), 1.0F));
		}
	}

	private void save() {
		recheck(false);
		ClientPrograms.save(menu.containerId, draft);
		click();
	}

	// --- Panneau latéral -------------------------------------------------------------------------------------------

	private static String quoted(String value) {
		return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	private List<String> variables() {
		return custom.read(ProgrammableBlockEntity.VARIABLES_KEY, Codec.STRING.listOf()).orElse(List.of());
	}

	private List<SideItem> sideItems() {
		if (sideTab == TAB_VARIABLES) {
			List<SideItem> items = new ArrayList<>();
			for (String line : variables()) {
				int equals = line.indexOf(" = ");
				items.add(new SideItem(line, equals > 0 ? line.substring(0, equals) : line, false));
			}
			return items;
		}
		if (sideTab == TAB_HELP) {
			List<SideItem> items = new ArrayList<>();
			for (String signature : HELP) {
				items.add(new SideItem(signature, signature.substring(0, signature.indexOf('(') + 1), false));
			}
			return items;
		}
		ClientTerminal.View view = ClientTerminal.view(menu.containerId);
		if (view.version() == sideVersion) {
			return sideItems;
		}
		sideVersion = view.version();
		List<SideItem> items = new ArrayList<>();
		List<String> groups = view.header().groups();
		if (!groups.isEmpty()) {
			items.add(new SideItem(Component.translatable("gui.spacecraft.program.side.groups").getString(), "", true));
			for (String group : groups) {
				items.add(new SideItem(group, "group(" + quoted(group) + ")", false));
			}
		}
		TreeMap<String, String> named = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		TreeSet<String> types = new TreeSet<>();
		for (TerminalEntry entry : view.entries()) {
			if (!entry.name().isEmpty()) {
				named.putIfAbsent(entry.name(), entry.name());
			}
			types.add(BlockSuccessors.typeId(entry.block()).getPath());
		}
		if (!named.isEmpty()) {
			items.add(new SideItem(Component.translatable("gui.spacecraft.program.side.named").getString(), "", true));
			named.values().forEach(name -> items.add(new SideItem(name, "block(" + quoted(name) + ")", false)));
		}
		if (!types.isEmpty()) {
			items.add(new SideItem(Component.translatable("gui.spacecraft.program.side.types").getString(), "", true));
			types.forEach(type -> items.add(new SideItem(type, "blocks(" + quoted(type) + ")", false)));
		}
		sideItems = items;
		return items;
	}

	private int sideRows() {
		return (EDITOR_H - 14) / ROW;
	}

	// --- Dessin ----------------------------------------------------------------------------------------------------

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x = leftPos;
		int y = topPos;
		settings.extract(graphics, font, x, y, mouseX, mouseY);
		graphics.fill(x + PAD, y + TOOLBAR_Y - 3, x + WIDTH - PAD, y + TOOLBAR_Y - 2, AMBER_DIM);
		LogicUi.button(graphics, font, x + PAD, y + TOOLBAR_Y, 56, 12, Component.translatable("gui.spacecraft.program.check"), mouseX, mouseY, false, true);
		LogicUi.button(graphics, font, x + PAD + 62, y + TOOLBAR_Y, 70, 12, Component.translatable("gui.spacecraft.program.save"), mouseX, mouseY, dirty,
			true);
		int frequency = frequencyIndex();
		ProgrammableBlockEntity.Frequency value = ProgrammableBlockEntity.Frequency.values()[Math.clamp(frequency, 0, 3)];
		LogicUi.button(graphics, font, x + WIDTH - PAD - 78, y + TOOLBAR_Y, 78, 12, Component.translatable(value.labelKey()), mouseX, mouseY,
			value != ProgrammableBlockEntity.Frequency.NONE, true);
		// Panneau latéral : onglets puis liste.
		int sideY = y + EDITOR_Y;
		String[] tabs = {"gui.spacecraft.program.side.blocks", "gui.spacecraft.program.side.variables", "gui.spacecraft.program.side.help"};
		for (int i = 0; i < tabs.length; i++) {
			LogicUi.tab(graphics, font, x + SIDE_X + i * TAB_W, sideY, i == tabs.length - 1 ? SIDE_W - i * TAB_W : TAB_W - 1,
				Component.translatable(tabs[i]), sideTab == i, mouseX, mouseY);
		}
		LogicUi.well(graphics, x + SIDE_X, sideY + 13, SIDE_W, EDITOR_H - 13);
		List<SideItem> items = sideItems();
		sideScroll = Math.clamp(sideScroll, 0, Math.max(0, items.size() - sideRows()));
		if (items.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.program.side.empty"), x + SIDE_X + 3, sideY + 16, TEXT_DIM, false);
		}
		for (int i = 0; i < sideRows() && sideScroll + i < items.size(); i++) {
			SideItem item = items.get(sideScroll + i);
			int ry = sideY + 15 + i * ROW;
			boolean hovered = !item.header() && LogicUi.inside(x + SIDE_X, ry - 1, SIDE_W, ROW, mouseX, mouseY);
			if (hovered) {
				graphics.fill(x + SIDE_X, ry - 1, x + SIDE_X + SIDE_W, ry + ROW - 1, LogicUi.AMBER_DIM);
			}
			graphics.text(font, LogicUi.trim(font, item.label(), SIDE_W - 6), x + SIDE_X + (item.header() ? 2 : 5), ry,
				item.header() ? AMBER : sideTab == TAB_HELP ? LogicUi.CYAN : TEXT, false);
		}
		LogicUi.scrollbar(graphics, x + SIDE_X + SIDE_W - 3, sideY + 14, EDITOR_H - 15, sideScroll, sideRows(), items.size());
		// Lancement.
		LogicUi.button(graphics, font, x + 164, y + RUN_Y, 62, 12, Component.translatable("gui.spacecraft.program.run"), mouseX, mouseY, false, true);
		LogicUi.button(graphics, font, x + 230, y + RUN_Y, 58, 12, Component.translatable("gui.spacecraft.program.stop"), mouseX, mouseY,
			programState() == ProgrammableBlockEntity.State.STOPPED, true);
		LogicUi.button(graphics, font, x + 292, y + RUN_Y, WIDTH - PAD - 292, 12, Component.translatable("gui.spacecraft.program.reset"), mouseX, mouseY,
			false, true);
		// Sortie et erreurs.
		LogicUi.well(graphics, x + PAD, y + OUTPUT_Y, WIDTH - 2 * PAD, OUTPUT_H);
		List<Component> lines = new ArrayList<>();
		List<Integer> colors = new ArrayList<>();
		ScriptError error = shownError();
		if (error != null) {
			lines.add(describe(error));
			colors.add(BAD);
		} else if (checkMessage != null) {
			lines.add(checkMessage);
			colors.add(GOOD);
		}
		List<String> output = output();
		for (String line : output) {
			lines.add(Component.literal(line));
			colors.add(TEXT);
		}
		if (lines.isEmpty()) {
			lines.add(Component.translatable("gui.spacecraft.program.output.empty"));
			colors.add(TEXT_DIM);
		}
		int rows = OUTPUT_H / ROW;
		outputScroll = Math.clamp(outputScroll, 0, Math.max(0, lines.size() - rows));
		// Par défaut, les dernières lignes ; la molette remonte.
		int first = Math.max(0, lines.size() - rows - outputScroll);
		if (error != null || checkMessage != null) {
			first = outputScroll == 0 ? 0 : first;
		}
		for (int i = 0; i < rows && first + i < lines.size(); i++) {
			String text = LogicUi.trim(font, lines.get(first + i).getString(), WIDTH - 2 * PAD - 8);
			graphics.text(font, text, x + PAD + 3, y + OUTPUT_Y + 3 + i * ROW, colors.get(first + i), false);
		}
		LogicUi.scrollbar(graphics, x + WIDTH - PAD - 3, y + OUTPUT_Y + 1, OUTPUT_H - 2, Math.max(0, lines.size() - rows - outputScroll), rows,
			lines.size());
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		String name = state.getStringOr(BlockConfigService.NAME, "");
		graphics.text(font, name.isEmpty() ? title : Component.literal(name), titleLabelX, titleLabelY, AMBER, false);
		if (!hasState) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.loading"), PAD, 18, TEXT_DIM, false);
			return;
		}
		Component status;
		int color;
		ProgrammableBlockEntity.State programState = programState();
		if (!state.getBooleanOr(BlockConfigService.FUNCTIONAL, true)) {
			status = Component.translatable("gui.spacecraft.config.status.damaged");
			color = BAD;
		} else if (!state.getBooleanOr(BlockConfigService.ENABLED, true)) {
			status = Component.translatable("gui.spacecraft.config.status.off");
			color = TEXT_DIM;
		} else if (programState == ProgrammableBlockEntity.State.OFF || !custom.getBooleanOr("powered", false)
			&& programState == ProgrammableBlockEntity.State.READY) {
			status = Component.translatable("gui.spacecraft.logic.unpowered");
			color = BAD;
		} else {
			int runs = custom.getIntOr(ProgrammableBlockEntity.RUNS_KEY, 0);
			String key = switch (programState) {
				case EMPTY -> "gui.spacecraft.program.status.empty";
				case READY -> runs > 0 ? "gui.spacecraft.program.status.ran" : "gui.spacecraft.program.status.ready";
				case COMPILE_ERROR -> "gui.spacecraft.program.status.compile_error";
				case ERROR -> "gui.spacecraft.program.status.error";
				case STOPPED -> "gui.spacecraft.program.status.stopped";
				case DISABLED -> "gui.spacecraft.program.status.disabled";
				case OFF -> "gui.spacecraft.logic.unpowered";
			};
			status = Component.translatable(key);
			color = switch (programState) {
				case READY -> GOOD;
				case EMPTY, STOPPED -> TEXT_DIM;
				default -> BAD;
			};
		}
		if (!settings.showsNotice()) {
			graphics.text(font, status, PAD, 18, color, false);
			Component stats = Component.translatable("gui.spacecraft.program.stats", custom.getIntOr(ProgrammableBlockEntity.STEPS_KEY, 0),
				custom.getIntOr(ProgrammableBlockEntity.ACTIONS_KEY, 0), custom.getIntOr(ProgrammableBlockEntity.RUNS_KEY, 0));
			String shown = LogicUi.trim(font, stats.getString(), COPY_X - 2 * PAD - 8 - font.width(status));
			graphics.text(font, shown, COPY_X - PAD - font.width(shown), 18, TEXT_DIM, false);
		}
		if (dirty) {
			graphics.text(font, Component.translatable("gui.spacecraft.program.modified"), PAD + 138, TOOLBAR_Y + 2, AMBER, false);
		}
		Component frequency = Component.translatable("gui.spacecraft.program.frequency");
		graphics.text(font, frequency, WIDTH - PAD - 82 - font.width(frequency), TOOLBAR_Y + 2, TEXT_DIM, false);
		graphics.text(font, Component.translatable("gui.spacecraft.program.argument"), PAD, RUN_Y + 2, TEXT_DIM, false);
	}

	// --- Interactions ----------------------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (settings.mouseClicked(event, this::beforeCopy)) {
			return true;
		}
		if (event.button() == 0) {
			double mx = event.x();
			double my = event.y();
			if (inArea(PAD, TOOLBAR_Y, 56, 12, mx, my)) {
				recheck(true);
				click();
				return true;
			}
			if (inArea(PAD + 62, TOOLBAR_Y, 70, 12, mx, my)) {
				save();
				return true;
			}
			if (inArea(WIDTH - PAD - 78, TOOLBAR_Y, 78, 12, mx, my) && hasState) {
				int next = (frequencyIndex() + (event.hasShiftDown() ? 3 : 1)) % ProgrammableBlockEntity.Frequency.values().length;
				ClientBlockScreens.send(menu.containerId, ProgrammableBlockEntity.FIELD_FREQUENCY, new ConfigValue.Num(next));
				click();
				return true;
			}
			if (inArea(164, RUN_Y, 62, 12, mx, my)) {
				ClientBlockScreens.send(menu.containerId, ProgrammableBlockEntity.FIELD_RUN, new ConfigValue.Text(argument.getValue()));
				click();
				return true;
			}
			if (inArea(230, RUN_Y, 58, 12, mx, my)) {
				ClientBlockScreens.send(menu.containerId, ProgrammableBlockEntity.FIELD_STOP, new ConfigValue.Bool(true));
				click();
				return true;
			}
			if (inArea(292, RUN_Y, WIDTH - PAD - 292, 12, mx, my)) {
				ClientBlockScreens.send(menu.containerId, ProgrammableBlockEntity.FIELD_RESET, new ConfigValue.Bool(true));
				click();
				return true;
			}
			if (inArea(SIDE_X, EDITOR_Y, SIDE_W, 12, mx, my)) {
				sideTab = Math.clamp((int) ((mx - leftPos - SIDE_X) / TAB_W), 0, 2);
				sideScroll = 0;
				sideVersion = -1;
				click();
				return true;
			}
			if (inArea(SIDE_X, EDITOR_Y + 14, SIDE_W, EDITOR_H - 14, mx, my)) {
				int row = (int) ((my - topPos - EDITOR_Y - 14) / ROW);
				List<SideItem> items = sideItems();
				int index = sideScroll + row;
				if (row >= 0 && row < sideRows() && index < items.size() && !items.get(index).header()) {
					editor.insert(items.get(index).insert());
					setFocused(editor);
					click();
				}
				return true;
			}
			ScriptError error = shownError();
			if (error != null && error.line() > 0 && inArea(PAD, OUTPUT_Y, WIDTH - 2 * PAD, ROW + 3, mx, my)) {
				editor.goToLine(error.line());
				setFocused(editor);
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (inArea(SIDE_X, EDITOR_Y + 14, SIDE_W, EDITOR_H - 14, mouseX, mouseY)) {
			sideScroll = Math.max(0, sideScroll - (int) Math.signum(scrollY) * 2);
			return true;
		}
		if (inArea(PAD, OUTPUT_Y, WIDTH - 2 * PAD, OUTPUT_H, mouseX, mouseY)) {
			outputScroll = Math.max(0, outputScroll + (int) Math.signum(scrollY));
			return true;
		}
		// Un écran de conteneur de Minecraft garde la molette pour ses emplacements et ne la donne pas à ses éléments : l'éditeur la
		// reçoit d'ici.
		if (editor != null && editor.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (CodeEditor.controlDown(event) && event.key() == GLFW.GLFW_KEY_S) {
			save();
			return true;
		}
		if (event.isEscape()) {
			onClose();
			return true;
		}
		if (getFocused() == argument) {
			if (event.isConfirmation()) {
				ClientBlockScreens.send(menu.containerId, ProgrammableBlockEntity.FIELD_RUN, new ConfigValue.Text(argument.getValue()));
				click();
				return true;
			}
			return argument.keyPressed(event) || argument.canConsumeInput() || super.keyPressed(event);
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	/** Première ligne du programme affichée, à partir de 1 (tests). */
	public int firstVisibleLine() {
		return editor.firstVisibleLine();
	}

	/** Décalage horizontal du programme, en pixels d'interface (tests). */
	public int horizontalScroll() {
		return editor.horizontalScroll();
	}

	/** Texte de l'éditeur (tests). */
	public String editorText() {
		return draft;
	}

	/** Le texte diffère-t-il de la source enregistrée (tests) ? */
	public boolean isDirty() {
		return dirty;
	}

	/** Clé de l'erreur montrée (vérification locale ou serveur), vide sans erreur (tests). */
	public String shownErrorKey() {
		ScriptError error = shownError();
		return error == null ? "" : error.key();
	}

	/** Lignes de sortie reçues du serveur (tests). */
	public List<String> outputLines() {
		return output();
	}

	/** Liste du panneau latéral : libellés (tests). */
	public List<String> sideLabels() {
		return sideItems().stream().map(SideItem::label).toList();
	}
}
