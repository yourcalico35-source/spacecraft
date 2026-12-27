package com.spacecraft.client.projection;

import com.spacecraft.blueprint.BlueprintFileNames;
import com.spacecraft.blueprint.BlueprintIndex;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProjectorMenu;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.logic.SettingsCopyBar;
import com.spacecraft.client.screen.SEScreen;
import com.spacecraft.client.tabs.RowList;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.CommonConfig;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.network.payload.BlueprintUploadPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;

/**
 * Écran du projecteur (P9_DESIGN §9.4) : plan chargé (nom, auteur, blocs), bilan plan ↔ réalité (construits, à souder, à
 * construire, en attente d'appui, conflits, blocs en trop, blocs vanilla, parties mobiles qui attendent leur tête), décalage par axe (±1, ±5 avec Maj), rotation par
 * quarts de tour autour de chaque axe, marche/arrêt et retrait du plan. Tout part par {@code BlockConfigPayload} et l'écran
 * suit l'état renvoyé par le serveur : rien n'est appliqué localement. Sans plan, il rappelle comment en charger un.
 *
 * <p>Seule exception, la rangée « Couches » (P9_DESIGN §9.11), commune à tous : elle répond aussitôt et passe par
 * {@link ClientProjections#setLayers}, avec le droit de bâtir la projection et non de configurer le bloc ; grisée tant que ce client
 * n'a pas la projection (à l'arrêt, sans énergie, trop loin).
 *
 * <p>Sur un serveur distant (bibliothèque côté client, 2026-12-05, D1-B), un bouton « Bibliothèque » ouvre dans l'écran même un
 * panneau des plans du PC (recherche, liste, « Charger ») : le plan choisi part au serveur pour ce projecteur
 * ({@link ClientBlueprintLibrary#upload}), sans fermer le menu ; le panneau garde les touches tapées dans sa recherche (la
 * touche de l'inventaire ne ferme pas l'écran). En solo, le dossier est celui du serveur intégré : pas de bouton.
 */
public class ProjectorScreen extends SEScreen<ProjectorMenu> implements SettingsCopyBar.Host {
	private static final int WIDTH = 256;
	private static final int HEIGHT = 233;
	private static final int PAD = 8;
	/** « Copier » et « Coller » ({@link SettingsCopyBar}), en haut à droite, sur la ligne de l'état. */
	private static final int COPY_X = WIDTH - PAD - SettingsCopyBar.WIDTH;
	private static final int PLAN_Y = 35;
	private static final int REPORT_Y = 61;
	private static final int OFFSET_Y = 135;
	private static final int ROTATION_Y = 155;
	private static final int LAYER_LABEL_Y = 171;
	private static final int LAYER_Y = 181;
	private static final int BUTTONS_Y = 199;
	private static final int HINT_Y = 217;
	private static final int AXIS_W = 78;
	/** Rangée des couches, relative à {@link #PAD} : début et largeur du bouton de chaque affichage, puis « − », numéro et « + ». */
	private static final int[] MODE_X = {0, 40, 108};
	private static final int[] MODE_W = {36, 64, 46};
	private static final int LAYER_DOWN_X = 158;
	private static final int LAYER_UP_X = 224;
	/** Boutons du bas sur un serveur distant : marche et retrait (libellés courts), « Bibliothèque », séparés de 4. */
	private static final int REMOTE_TOGGLE_W = 98;
	private static final int REMOTE_LIBRARY_W = 72;
	private static final int REMOTE_LIBRARY_X = PAD + REMOTE_TOGGLE_W + 4;
	private static final int REMOTE_CLEAR_W = WIDTH - 2 * PAD - REMOTE_TOGGLE_W - REMOTE_LIBRARY_W - 8;
	private static final int LIBRARY_LIST_Y = PLAN_Y + 16;
	private static final int LIBRARY_ROWS = (ROTATION_Y - 4 - LIBRARY_LIST_Y) / RowList.ROW;

	private CompoundTag state = new CompoundTag();
	private CompoundTag custom = new CompoundTag();
	private boolean hasState;
	private final SettingsCopyBar settings;
	/** Panneau « Bibliothèque » ouvert (serveur distant). */
	private boolean libraryOpen;
	private boolean libraryReading;
	private final RowList<BlueprintIndex.Entry> libraryPlans = new RowList<>(BlueprintIndex.Entry::id, this::paintPlan);
	private @Nullable EditBox librarySearch;

	public ProjectorScreen(ProjectorMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
		settings = new SettingsCopyBar(menu.containerId, COPY_X, 17, new SettingsCopyBar.NoticeArea(4, 17, COPY_X - 9, 1));
		CompoundTag known = ClientBlockScreens.state(menu.containerId);
		if (known != null) {
			read(known);
		}
	}

	@Override
	protected void init() {
		super.init();
		if (!remote()) {
			librarySearch = null;
			return;
		}
		String query = librarySearch != null ? librarySearch.getValue() : "";
		librarySearch = new EditBox(font, leftPos + PAD, topPos + PLAN_Y, WIDTH - 2 * PAD, 12, Component.translatable("gui.spacecraft.blueprint_library.search"));
		librarySearch.setHint(Component.translatable("gui.spacecraft.blueprint_library.search"));
		librarySearch.setMaxLength(64);
		librarySearch.setValue(query);
		librarySearch.setResponder(text -> refreshLibrary());
		librarySearch.visible = libraryOpen;
		addRenderableWidget(librarySearch);
		libraryPlans.place(leftPos + PAD, topPos + LIBRARY_LIST_Y, WIDTH - 2 * PAD, LIBRARY_ROWS * RowList.ROW);
		refreshLibrary();
	}

	/** Serveur distant : les plans du joueur sont sur son PC (panneau « Bibliothèque »). */
	private boolean remote() {
		return minecraft != null && ClientBlueprintLibrary.isRemote(minecraft);
	}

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

	private void read(CompoundTag newState) {
		state = newState;
		custom = newState.getCompoundOrEmpty(BlockConfigService.CUSTOM);
		hasState = true;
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
	}

	private boolean hasPlan() {
		return custom.contains(ProjectorBlockEntity.PLAN_NAME);
	}

	/** Position et rotation se règlent sur un plan : sans lui, le serveur refuse le collage. */
	private @Nullable Component beforeCopy(BlockSettingsPayload.Op op) {
		return op == BlockSettingsPayload.Op.PASTE && !hasPlan() ? Component.translatable("gui.spacecraft.config.no_plan") : null;
	}

	private @Nullable ConfigValue value(int fieldId) {
		for (BlockConfigService.FieldValue value : BlockConfigService.values(state)) {
			if (value.id() == fieldId) {
				return value.value();
			}
		}
		return null;
	}

	private int number(int fieldId) {
		return value(fieldId) instanceof ConfigValue.Num num ? (int) Math.round(num.value()) : 0;
	}

	private void send(int fieldId, ConfigValue value) {
		ClientBlockScreens.send(menu.containerId, fieldId, value);
		playClick();
	}

	private void playClick() {
		if (minecraft != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), 1.0F));
		}
	}

	/** Projection de ce projecteur chez ce client, ou null s'il ne l'a pas. */
	private ClientProjections.@Nullable Projection projection() {
		return custom.contains(ProjectorBlockEntity.GRID_POS) ? ClientProjections.byKey(custom.getIntOr(ProjectorBlockEntity.GRID_SHIP,
			ProjectionPayload.WORLD), BlockPos.of(custom.getLongOr(ProjectorBlockEntity.GRID_POS, 0L))) : null;
	}

	// --- Dessin ----------------------------------------------------------------------------------------------

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x = leftPos;
		int y = topPos;
		settings.extract(graphics, font, x, y, mouseX, mouseY);
		graphics.fill(x + PAD, y + PLAN_Y - 3, x + WIDTH - PAD, y + PLAN_Y - 2, AMBER_DIM);
		if (!hasState) {
			return;
		}
		if (libraryOpen) {
			extractLibrary(graphics, x, y, mouseX, mouseY);
			extractBottomButtons(graphics, x, y, mouseX, mouseY);
			return;
		}
		if (!hasPlan()) {
			int line = 0;
			for (var part : font.split(Component.translatable("gui.spacecraft.projector.none"), WIDTH - 2 * PAD)) {
				graphics.text(font, part, x + PAD, y + PLAN_Y + 4 + line * 10, TEXT_DIM, false);
				line++;
			}
		} else {
			extractPlan(graphics, x, y, mouseX, mouseY);
		}
		boolean plan = hasPlan();
		graphics.fill(x + PAD, y + OFFSET_Y - 12, x + WIDTH - PAD, y + OFFSET_Y - 11, AMBER_DIM);
		graphics.text(font, Component.translatable("gui.spacecraft.projector.offset"), x + PAD, y + OFFSET_Y - 10, TEXT_DIM, false);
		String[] axes = {"X", "Y", "Z"};
		for (int i = 0; i < 3; i++) {
			int ax = x + PAD + i * (AXIS_W + 4);
			graphics.text(font, axes[i], ax, y + OFFSET_Y + 2, TEXT_DIM, false);
			LogicUi.button(graphics, font, ax + 10, y + OFFSET_Y, 16, 12, Component.literal("−"), mouseX, mouseY, false, plan);
			String v = Integer.toString(number(ProjectorBlockEntity.FIELD_OFFSET_X + i));
			graphics.text(font, v, ax + 10 + 16 + (30 - font.width(v)) / 2, y + OFFSET_Y + 2, plan ? TEXT : TEXT_DIM, false);
			LogicUi.button(graphics, font, ax + 10 + 16 + 30, y + OFFSET_Y, 16, 12, Component.literal("+"), mouseX, mouseY, false, plan);
		}
		Component[] rotate = {Component.translatable("gui.spacecraft.projector.rotate_x"), Component.translatable("gui.spacecraft.projector.rotate_y"),
			Component.translatable("gui.spacecraft.projector.rotate_z")};
		for (int i = 0; i < 3; i++) {
			LogicUi.button(graphics, font, x + PAD + i * 56, y + ROTATION_Y, 52, 12, rotate[i], mouseX, mouseY, false, plan);
		}
		int rotation = number(ProjectorBlockEntity.FIELD_ROTATION);
		LogicUi.button(graphics, font, x + PAD + 3 * 56, y + ROTATION_Y, 60, 12, Component.translatable("gui.spacecraft.projector.reset_rotation"),
			mouseX, mouseY, false, plan && rotation != 0);
		extractLayers(graphics, x, y, mouseX, mouseY);
		extractBottomButtons(graphics, x, y, mouseX, mouseY);
	}

	/** Couches montrées : affichage, numéro et ce qu'il y reste à construire ; les touches en infobulle du libellé. */
	private void extractLayers(GuiGraphicsExtractor graphics, int x, int y, int mouseX, int mouseY) {
		ClientProjections.Projection projection = projection();
		boolean known = projection != null;
		ProjectionLayers layers = known ? projection.layers() : ProjectionLayers.ALL;
		Component up = ModKeyMappings.PROJECTION_LAYER_UP.getTranslatedKeyMessage();
		Component down = ModKeyMappings.PROJECTION_LAYER_DOWN.getTranslatedKeyMessage();
		int right = x + WIDTH - PAD;
		if (known) {
			Component remaining = Component.translatable("gui.spacecraft.projector.layer_remaining", projection.layerRemaining());
			right -= font.width(remaining);
			graphics.text(font, remaining, right, y + LAYER_LABEL_Y, projection.layerRemaining() == 0 ? GOOD : TEXT, false);
		}
		int labelWidth = right - 4 - (x + PAD);
		String label = LogicUi.trim(font, Component.translatable("gui.spacecraft.projector.layers", up, down).getString(), labelWidth);
		graphics.text(font, label, x + PAD, y + LAYER_LABEL_Y, TEXT_DIM, false);
		if (inArea(PAD, LAYER_LABEL_Y - 1, labelWidth, 10, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, font.split(Component.translatable("gui.spacecraft.projector.layers_tooltip", up, down,
				ModKeyMappings.PROJECTION_LAYER_MODE.getTranslatedKeyMessage()), 200), mouseX, mouseY);
		}
		Component[] modes = {Component.translatable("gui.spacecraft.projector.layers_all"), Component.translatable("gui.spacecraft.projector.layers_single"),
			Component.translatable("gui.spacecraft.projector.layers_up_to")};
		for (ProjectionLayers.Mode mode : ProjectionLayers.Mode.values()) {
			int i = mode.ordinal();
			LogicUi.button(graphics, font, x + PAD + MODE_X[i], y + LAYER_Y, MODE_W[i], 12, modes[i], mouseX, mouseY, known && layers.mode() == mode, known);
		}
		LogicUi.button(graphics, font, x + PAD + LAYER_DOWN_X, y + LAYER_Y, 16, 12, Component.literal("−"), mouseX, mouseY, false, known);
		if (known) {
			String number = layers.layer() + "/" + projection.layerCount();
			int from = x + PAD + LAYER_DOWN_X + 16;
			graphics.text(font, number, from + (LAYER_UP_X - LAYER_DOWN_X - 16 - font.width(number)) / 2, y + LAYER_Y + 2,
				layers.mode() == ProjectionLayers.Mode.ALL ? TEXT_DIM : TEXT, false);
		}
		LogicUi.button(graphics, font, x + PAD + LAYER_UP_X, y + LAYER_Y, 16, 12, Component.literal("+"), mouseX, mouseY, false, known);
	}

	/** Marche/arrêt, « Bibliothèque » (serveur distant) et retrait du plan, puis le rappel des soudeuses. */
	private void extractBottomButtons(GuiGraphicsExtractor graphics, int x, int y, int mouseX, int mouseY) {
		boolean enabled = state.getBooleanOr(BlockConfigService.ENABLED, true);
		boolean remote = remote();
		int toggleWidth = remote ? REMOTE_TOGGLE_W : 116;
		int clearWidth = remote ? REMOTE_CLEAR_W : 116;
		String toggle = remote ? enabled ? "gui.spacecraft.projector.on_short" : "gui.spacecraft.projector.off_short"
			: enabled ? "gui.spacecraft.projector.on" : "gui.spacecraft.projector.off";
		LogicUi.button(graphics, font, x + PAD, y + BUTTONS_Y, toggleWidth, 12, Component.translatable(toggle), mouseX, mouseY, enabled, true);
		if (remote) {
			LogicUi.button(graphics, font, x + REMOTE_LIBRARY_X, y + BUTTONS_Y, REMOTE_LIBRARY_W, 12,
				Component.translatable("gui.spacecraft.projector.library"), mouseX, mouseY, libraryOpen, true);
		}
		LogicUi.button(graphics, font, x + WIDTH - PAD - clearWidth, y + BUTTONS_Y, clearWidth, 12,
			Component.translatable(remote ? "gui.spacecraft.projector.clear_short" : "gui.spacecraft.projector.clear"), mouseX, mouseY, false, hasPlan());
		String hint = LogicUi.trim(font, Component.translatable("gui.spacecraft.projector.hint").getString(), WIDTH - 2 * PAD);
		graphics.text(font, hint, x + PAD, y + HINT_Y, TEXT_DIM, false);
	}

	/** Panneau « Bibliothèque » : recherche (widget), plans du PC, « Charger » et « Retour ». */
	private void extractLibrary(GuiGraphicsExtractor graphics, int x, int y, int mouseX, int mouseY) {
		libraryPlans.extract(graphics, mouseX, mouseY);
		if (libraryPlans.items().isEmpty()) {
			libraryPlans.extractEmptyWrapped(graphics, font, Component.translatable(libraryReading ? "gui.spacecraft.blueprint_library.reading"
				: "gui.spacecraft.blueprint_library.empty"));
		}
		boolean sending = ClientBlueprintLibrary.uploading();
		Component load = Component.translatable(sending ? "gui.spacecraft.blueprint_library.sending" : "gui.spacecraft.projector.library_load");
		LogicUi.button(graphics, font, x + PAD, y + ROTATION_Y, 116, 12, load, mouseX, mouseY, false, libraryPlans.selected() != null && !sending);
		LogicUi.button(graphics, font, x + WIDTH - PAD - 116, y + ROTATION_Y, 116, 12, Component.translatable("gui.spacecraft.projector.library_back"),
			mouseX, mouseY, false, true);
	}

	/** Ligne du panneau : nom du plan, et son nombre de blocs à droite. */
	private void paintPlan(GuiGraphicsExtractor graphics, BlueprintIndex.Entry entry, int x, int y, int width, boolean selected, boolean hovered,
		int mouseX, int mouseY) {
		String blocks = Component.translatable("gui.spacecraft.projector.blocks", entry.info().blocks()).getString();
		int blocksWidth = font.width(blocks);
		LogicUi.text(graphics, font, entry.info().name(), x + 1, y, width - blocksWidth - 8, RowList.ink(TEXT, selected), false, mouseX, mouseY);
		graphics.text(font, blocks, x + width - blocksWidth, y, RowList.ink(TEXT_DIM, selected), false);
	}

	private void extractPlan(GuiGraphicsExtractor graphics, int x, int y, int mouseX, int mouseY) {
		String name = custom.getStringOr(ProjectorBlockEntity.PLAN_NAME, "");
		Component blocks = Component.translatable("gui.spacecraft.projector.blocks", custom.getIntOr(ProjectorBlockEntity.PLAN_BLOCKS, 0));
		graphics.text(font, LogicUi.trim(font, Component.translatable("gui.spacecraft.projector.plan", name).getString(), 160), x + PAD, y + PLAN_Y,
			AMBER, false);
		graphics.text(font, blocks, x + WIDTH - PAD - font.width(blocks), y + PLAN_Y, TEXT, false);
		String author = custom.getStringOr(ProjectorBlockEntity.PLAN_AUTHOR, "");
		Component by = Component.translatable("gui.spacecraft.projector.author", author.isEmpty() ? "?" : author,
			custom.getStringOr(ProjectorBlockEntity.PLAN_ID, ""));
		graphics.text(font, by, x + PAD, y + PLAN_Y + 11, TEXT_DIM, false);

		CompoundTag report = custom.getCompoundOrEmpty(ProjectorBlockEntity.REPORT);
		int total = report.getIntOr("total", 0);
		int built = report.getIntOr("built", 0);
		bar(graphics, x + PAD, y + REPORT_Y, WIDTH - 2 * PAD, 5, total == 0 ? 0.0F : (float) built / total, GOOD);
		int ry = y + REPORT_Y + 9;
		graphics.text(font, Component.translatable("gui.spacecraft.projector.built", built, total), x + PAD, ry, TEXT, false);
		line(graphics, x + PAD, ry + 11, "gui.spacecraft.projector.weld", report.getIntOr("weld", 0), AMBER);
		line(graphics, x + PAD + 120, ry + 11, "gui.spacecraft.projector.missing", report.getIntOr("missing", 0), 0xFF5AA8FF);
		line(graphics, x + PAD, ry + 22, "gui.spacecraft.projector.floating", report.getIntOr("floating", 0), TEXT_DIM);
		line(graphics, x + PAD + 120, ry + 22, "gui.spacecraft.projector.conflicts", report.getIntOr("conflicts", 0), BAD);
		if (report.getBooleanOr("extras_counted", true)) {
			line(graphics, x + PAD, ry + 33, "gui.spacecraft.projector.extras", report.getIntOr("extras", 0), 0xFFFF9A3C);
		} else {
			graphics.text(font, Component.translatable("gui.spacecraft.projector.extras_unknown"), x + PAD, ry + 33, TEXT_DIM, false);
		}
		line(graphics, x + PAD + 120, ry + 33, "gui.spacecraft.projector.indicative", report.getIntOr("indicative", 0), TEXT_DIM);
		int unknown = report.getIntOr("unknown", 0);
		if (unknown > 0) {
			line(graphics, x + PAD, ry + 44, "gui.spacecraft.projector.unknown", unknown, TEXT_DIM);
		}
		int waiting = report.getIntOr("waiting_parts", 0);
		if (waiting > 0) {
			// Parties mobiles (P9_DESIGN §9.12) : à la place des cases non chargées, ou à leur droite s'il y a les deux.
			int left = PAD + (unknown > 0 ? 120 : 0);
			String text = LogicUi.trim(font, ProjectionHud.waiting(waiting).getString(), WIDTH - PAD - left);
			graphics.text(font, text, x + left, ry + 44, AMBER, false);
			if (inArea(left, REPORT_Y + 9 + 43, font.width(text), 10, mouseX, mouseY)) {
				graphics.setTooltipForNextFrame(font, font.split(Component.translatable("gui.spacecraft.projector.waiting_tooltip"), 200), mouseX, mouseY);
			}
		}
	}

	/** Ligne « libellé : n », colorée si n > 0. */
	private void line(GuiGraphicsExtractor graphics, int x, int y, String key, int count, int color) {
		graphics.text(font, Component.translatable(key, count), x, y, count > 0 ? color : TEXT_DIM, false);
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
		} else {
			String key = custom.getStringOr(BlockConfigService.STATUS, "");
			String argument = custom.getStringOr(BlockConfigService.STATUS_ARG, "");
			status = key.isEmpty() ? Component.translatable("gui.spacecraft.config.status.working")
				: argument.isEmpty() ? Component.translatable(key) : Component.translatable(key, argument);
			color = custom.getBooleanOr(BlockConfigService.STATUS_BAD, false) ? BAD : custom.getBooleanOr(ProjectorBlockEntity.PROJECTING, false)
				? GOOD : TEXT_DIM;
		}
		graphics.text(font, LogicUi.trim(font, status.getString(), COPY_X - PAD - 5), PAD, 18, color, false);
	}

	// --- Interactions ----------------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (settings.mouseClicked(event, this::beforeCopy)) {
			return true;
		}
		if (event.button() == 0 && hasState && click(event)) {
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	private boolean click(MouseButtonEvent event) {
		double mx = event.x();
		double my = event.y();
		boolean plan = hasPlan();
		boolean remote = remote();
		int toggleWidth = remote ? REMOTE_TOGGLE_W : 116;
		int clearWidth = remote ? REMOTE_CLEAR_W : 116;
		if (inArea(PAD, BUTTONS_Y, toggleWidth, 12, mx, my)) {
			send(CommonConfig.ENABLED, new ConfigValue.Bool(!state.getBooleanOr(BlockConfigService.ENABLED, true)));
			return true;
		}
		if (remote && inArea(REMOTE_LIBRARY_X, BUTTONS_Y, REMOTE_LIBRARY_W, 12, mx, my)) {
			setLibraryOpen(!libraryOpen);
			return true;
		}
		if (plan && inArea(WIDTH - PAD - clearWidth, BUTTONS_Y, clearWidth, 12, mx, my)) {
			send(ProjectorBlockEntity.FIELD_CLEAR, new ConfigValue.Bool(true));
			return true;
		}
		if (libraryOpen) {
			return clickLibrary(event);
		}
		int step = event.hasShiftDown() ? 5 : 1;
		for (int i = 0; i < 3 && plan; i++) {
			int ax = PAD + i * (AXIS_W + 4);
			int field = ProjectorBlockEntity.FIELD_OFFSET_X + i;
			if (inArea(ax + 10, OFFSET_Y, 16, 12, mx, my)) {
				send(field, new ConfigValue.Num(number(field) - step));
				return true;
			}
			if (inArea(ax + 10 + 16 + 30, OFFSET_Y, 16, 12, mx, my)) {
				send(field, new ConfigValue.Num(number(field) + step));
				return true;
			}
		}
		Direction.Axis[] axes = Direction.Axis.values();
		for (int i = 0; i < 3 && plan; i++) {
			if (inArea(PAD + i * 56, ROTATION_Y, 52, 12, mx, my)) {
				AxisRotation current = AxisRotation.byIndex(number(ProjectorBlockEntity.FIELD_ROTATION));
				send(ProjectorBlockEntity.FIELD_ROTATION, new ConfigValue.Num(quarterTurn(axes[i]).compose(current).index()));
				return true;
			}
		}
		if (plan && inArea(PAD + 3 * 56, ROTATION_Y, 60, 12, mx, my)) {
			send(ProjectorBlockEntity.FIELD_ROTATION, new ConfigValue.Num(0));
			return true;
		}
		return clickLayers(mx, my, step);
	}

	/** Rangée des couches. */
	private boolean clickLayers(double mx, double my, int step) {
		ClientProjections.Projection projection = projection();
		if (projection == null) {
			return false;
		}
		ProjectionLayers layers = projection.layers();
		ProjectionLayers wanted = null;
		for (ProjectionLayers.Mode mode : ProjectionLayers.Mode.values()) {
			if (inArea(PAD + MODE_X[mode.ordinal()], LAYER_Y, MODE_W[mode.ordinal()], 12, mx, my)) {
				wanted = layers.withMode(mode);
			}
		}
		if (inArea(PAD + LAYER_DOWN_X, LAYER_Y, 16, 12, mx, my)) {
			wanted = layers.moved(-step, projection.layerCount());
		} else if (inArea(PAD + LAYER_UP_X, LAYER_Y, 16, 12, mx, my)) {
			wanted = layers.moved(step, projection.layerCount());
		}
		if (wanted == null) {
			return false;
		}
		ClientProjections.setLayers(projection, wanted);
		playClick();
		return true;
	}

	// --- Panneau « Bibliothèque » (serveur distant) ---------------------------------------------------------

	/** Ouvre ou ferme le panneau ; ouvert, le dossier du PC est relu (hors du fil de rendu) et la recherche prend le focus. */
	public void setLibraryOpen(boolean open) {
		if (!remote()) {
			return;
		}
		libraryOpen = open;
		if (librarySearch != null) {
			librarySearch.visible = open;
			setFocused(open ? librarySearch : null);
			librarySearch.setFocused(open);
		}
		if (open && minecraft != null) {
			libraryReading = true;
			ClientBlueprintLibrary.library(minecraft).refreshAsync().handle((report, error) -> {
				libraryReading = false;
				refreshLibrary();
				return null;
			});
			refreshLibrary();
		}
	}

	public boolean libraryOpen() {
		return libraryOpen;
	}

	/** Plans du PC qui répondent à la recherche (nom du plan ou du fichier), du plus récent au plus ancien. */
	private void refreshLibrary() {
		if (minecraft == null || !remote()) {
			return;
		}
		String query = librarySearch == null ? "" : BlueprintFileNames.key(librarySearch.getValue().strip());
		List<BlueprintIndex.Entry> shown = new ArrayList<>();
		for (BlueprintIndex.Entry entry : ClientBlueprintLibrary.library(minecraft).entries()) {
			if (query.isEmpty() || BlueprintFileNames.key(entry.info().name()).contains(query) || BlueprintFileNames.key(entry.stem()).contains(query)) {
				shown.add(entry);
			}
		}
		libraryPlans.setItems(shown);
		if (libraryPlans.selected() == null && !shown.isEmpty()) {
			libraryPlans.select(shown.getFirst());
		}
	}

	private boolean clickLibrary(MouseButtonEvent event) {
		double mx = event.x();
		double my = event.y();
		if (inArea(PAD, ROTATION_Y, 116, 12, mx, my)) {
			loadSelected();
			return true;
		}
		if (inArea(WIDTH - PAD - 116, ROTATION_Y, 116, 12, mx, my)) {
			setLibraryOpen(false);
			return true;
		}
		return libraryPlans.mouseClicked(mx, my);
	}

	/**
	 * Envoie le plan choisi au serveur pour ce projecteur ; le panneau se ferme quand le paquet est parti, et l'écran suit l'état
	 * renvoyé par le serveur (plan chargé, ou refus dans la barre d'action).
	 */
	public void loadSelected() {
		BlueprintIndex.Entry entry = libraryPlans.selected();
		if (entry == null || minecraft == null || ClientBlueprintLibrary.uploading()) {
			return;
		}
		ClientBlueprintLibrary.upload(minecraft, new BlueprintUploadPayload.Target.Projector(menu.containerId), entry.id()).thenAccept(sent -> {
			if (sent) {
				setLibraryOpen(false);
			}
		});
	}

	/** Liste du panneau « Bibliothèque » (tests client). */
	public RowList<BlueprintIndex.Entry> libraryList() {
		return libraryPlans;
	}

	/** État du bloc reçu : l'écran répond aux clics (tests client). */
	public boolean hasState() {
		return hasState;
	}

	/** Centre du bouton « Bibliothèque », en coordonnées de l'écran du jeu (tests client). */
	public int libraryButtonX() {
		return leftPos + REMOTE_LIBRARY_X + REMOTE_LIBRARY_W / 2;
	}

	public int libraryButtonY() {
		return topPos + BUTTONS_Y + 6;
	}

	/** Centre des boutons de la rangée des couches, en coordonnées de l'écran du jeu (tests client). */
	public int layerModeButtonX(ProjectionLayers.Mode mode) {
		return leftPos + PAD + MODE_X[mode.ordinal()] + MODE_W[mode.ordinal()] / 2;
	}

	public int layerDownButtonX() {
		return leftPos + PAD + LAYER_DOWN_X + 8;
	}

	public int layerUpButtonX() {
		return leftPos + PAD + LAYER_UP_X + 8;
	}

	public int layerButtonsY() {
		return topPos + LAYER_Y + 6;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (libraryOpen && libraryPlans.mouseScrolled(mouseX, mouseY, scrollY)) {
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	/**
	 * Panneau ouvert : Échap le ferme (l'écran reste), Entrée charge le plan choisi, et la recherche garde les touches tapées, y
	 * compris celle de l'inventaire, que l'écran d'un conteneur prendrait sinon pour « fermer » ({@code AbstractContainerScreen}).
	 */
	@Override
	public boolean keyPressed(KeyEvent event) {
		if (libraryOpen) {
			if (event.isEscape()) {
				setLibraryOpen(false);
				return true;
			}
			if (event.isConfirmation()) {
				loadSelected();
				return true;
			}
			if (librarySearch != null && librarySearch.isFocused()) {
				return librarySearch.keyPressed(event) || librarySearch.canConsumeInput() || super.keyPressed(event);
			}
		}
		return super.keyPressed(event);
	}

	/** Quart de tour direct autour de l'axe (X : Y → Z ; Y : Z → X ; Z : X → Y). */
	static AxisRotation quarterTurn(Direction.Axis axis) {
		Direction pole = Direction.fromAxisAndDirection(axis, Direction.AxisDirection.POSITIVE);
		Direction from = switch (axis) {
			case X -> Direction.UP;
			case Y -> Direction.SOUTH;
			case Z -> Direction.EAST;
		};
		Direction to = switch (axis) {
			case X -> Direction.SOUTH;
			case Y -> Direction.EAST;
			case Z -> Direction.UP;
		};
		for (AxisRotation rotation : AxisRotation.ALL) {
			if (rotation.apply(pole) == pole && rotation.apply(from) == to) {
				return rotation;
			}
		}
		return AxisRotation.IDENTITY;
	}
}
