package com.spacecraft.client.logic;

import com.spacecraft.client.remote.RemoteControlListScreen;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.terminal.EnergyTable;
import com.spacecraft.logic.terminal.GridPalette;
import com.spacecraft.logic.terminal.GridSlots;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.logic.terminal.GroupChoice;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalHeader;
import com.spacecraft.logic.terminal.TerminalSelection;
import com.spacecraft.logic.terminal.TerminalUsage;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import com.spacecraft.network.payload.TerminalPowerPayload;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntPredicate;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;

/**
 * Terminal de grille (P9_DESIGN §6.8, touche K) : liste filtrable et triable des blocs de la construction (état, valeur
 * principale), panneau de détail du bloc choisi (état, détaillé pour les blocs qui le précisent — outils de vaisseau : cargo
 * plein, « Manque : … » — ; renommer, groupes, marche/arrêt, actions sans argument, « Configurer… » qui ouvre son écran à
 * distance) et, ouvert assis, l'onglet « Barre d'outils » du poste ({@link ActionListEditor}) ; au bout de la rangée des onglets, le
 * bouton « Commandes à distance » ({@link RemoteControlListScreen}, REMOTE_CONTROL_DESIGN lot 4 ; bouton « Caméras », lot 6B). Le
 * contenu arrive par {@code GridTerminalPayload} ({@link ClientTerminal}), les modifications partent par
 * {@code TerminalEditPayload} et {@code ActionListEditPayload} ; rien n'est appliqué localement.
 *
 * <p>Grilles reliées (2026-10-22) : le nom de chaque bloc a la couleur de sa grille ({@link GridPalette} : blanc pour la
 * grille de l'ancre, puis orange, bleu, vert…, stable tant que l'écran est ouvert) ; sous la liste, une légende donne le nom
 * de chaque grille qui a des blocs listés, dans sa couleur ; un clic sur une grille de la légende n'affiche qu'elle (un
 * second clic, tout).
 *
 * <p>Groupes en un clic et sélection multiple (2026-12-21) : un clic choisit un bloc, Ctrl+clic en ajoute ou en retire un,
 * Maj+clic prend la plage depuis l'ancre, le dernier bloc choisi par un clic simple ou un Ctrl+clic (un Maj+clic ne la déplace
 * pas ; {@link TerminalSelection}) ; la sélection reste dans la liste affichée : un bloc disparu ou filtré est oublié. La
 * section « Groupes » du détail propose chaque groupe de la construction en pastille ({@link GroupChoice}), dans l'ordre
 * alphabétique : une pastille ne change pas de place quand son état change. Son état se lit à ses couleurs et à son signe :
 * « × » rouge quand tous les blocs choisis y sont (un clic les en retire), « + » ambre quand certains y sont, « + » vert quand
 * aucun n'y est (un clic les y ajoute tous). Le champ de groupe filtre les pastilles et nomme un groupe à ajouter
 * (« Ajouter », Entrée) : un nom égal à la casse près à celui d'un groupe de la construction reprend ce groupe. Les pastilles
 * qui ne tiennent pas sont comptées par un repère « +N ». Plusieurs blocs choisis : le détail ne montre que leur nombre et les
 * groupes, et la modification part en un seul {@code TerminalGroupsPayload}.
 *
 * <p>Puissance des propulseurs (2026-12-22) : quand tous les blocs choisis sont des propulseurs, un seul ou plusieurs, une ligne
 * donne leur limite de puissance (l'intervalle si elles diffèrent) entre « − » et « + », qui décalent chacun de
 * {@value ThrusterBlockEntity#POWER_LIMIT_NUDGE} % dans ses bornes ; un clic sur la jauge, dessous, leur donne à tous la même valeur
 * ({@code TerminalPowerPayload}).
 *
 * <p>Énergie (2026-12-22) : l'onglet « Énergie » donne le bilan de la construction (production, consommation du moment et au plus,
 * batteries), puis une ligne par type d'appareil, du plus gourmand au moins gourmand ; un clic sur un type montre ses appareils, un clic
 * sur un appareil le choisit dans l'onglet des blocs. La légende des grilles filtre les deux onglets. Dans le détail, la puissance du
 * bloc choisi est à droite de son état ; celle de plusieurs blocs, à droite de leur nombre. Toutes les valeurs viennent du serveur
 * ({@code TerminalUsagePayload}, {@link EnergyTable}) et ne comptent que les blocs que le joueur peut commander.
 */
public class TerminalScreen extends AbstractContainerScreen<GridTerminalMenu> implements ClientTerminal.Listener {
	private static final int WIDTH = 400;
	private static final int HEIGHT = 226;
	private static final int PAD = 8;
	private static final int TABS_Y = 17;
	private static final int TOP = 33;
	private static final int LIST_W = 194;
	private static final int LIST_Y = 49;
	private static final int ROW = 11;
	private static final int DETAIL_X = 210;
	private static final int DETAIL_W = WIDTH - DETAIL_X - PAD;
	/** Ligne du nom à renommer (champ et bouton), sous le nom, le type et l'état du bloc choisi. */
	private static final int RENAME_Y = 60;
	/** Section des groupes : ligne du libellé, du champ (position et largeur dans le détail) et du bouton « Ajouter ». */
	private static final int GROUPS_Y = 92;
	private static final int GROUP_FIELD_X = 48;
	private static final int GROUP_FIELD_W = 84;
	private static final int ADD_W = 46;
	/** Pastilles des groupes : premier rang, pas d'un rang, rangs pour un bloc choisi (au-dessus des actions) et pour plusieurs. */
	private static final int CHIPS_Y = 108;
	private static final int CHIP_PITCH = 13;
	private static final int CHIP_ROWS = 3;
	private static final int CHIP_ROWS_MULTI = 8;
	/**
	 * Puissance des propulseurs choisis : ligne d'un seul propulseur (sous les groupes, à la place des actions) et de plusieurs
	 * (au-dessus des groupes) ; largeur des boutons « − » et « + » et de la valeur entre eux ; jauge sous la ligne.
	 */
	private static final int POWER_Y = 150;
	private static final int POWER_Y_MULTI = 56;
	private static final int POWER_BUTTON_W = 14;
	private static final int POWER_VALUE_W = 60;
	private static final int POWER_LESS_X = DETAIL_W - 2 * POWER_BUTTON_W - POWER_VALUE_W;
	private static final int POWER_MORE_X = DETAIL_W - POWER_BUTTON_W;
	private static final int GAUGE_DY = 16;
	private static final int GAUGE_H = 8;
	/** Actions communes, déjà proposées par le bouton de marche/arrêt. */
	private static final Set<String> ON_OFF_ACTIONS = Set.of("onoff", "on", "off");
	/** Légende des grilles : pas d'une ligne, lignes au plus, largeur minimale d'une pastille coupée. */
	private static final int LEGEND_LINE = 13;
	private static final int LEGEND_LINES = 2;
	private static final int LEGEND_CHIP_MIN = 40;
	/** Bouton « Commandes à distance » (REMOTE_CONTROL_DESIGN, lot 4), au bout de la rangée des onglets : largeur et hauteur. */
	private static final int REMOTE_W = 116;
	private static final int REMOTE_H = 10;
	/** Largeur du bouton « Caméras » (lot 6B), à gauche de celui des commandes à distance. */
	private static final int CAMERAS_W = 56;
	/** Écart entre un texte du détail et la puissance à sa droite. */
	private static final int USAGE_GAP = 6;
	/** Fin du signalement des blocs d'autrui (relatif au panneau), à gauche de ces deux boutons. */
	private static final int FOREIGN_END = WIDTH - PAD - REMOTE_W - CAMERAS_W - 12;
	/** Onglets : marge autour du libellé et écart entre deux onglets. */
	private static final int TAB_PAD = 12;
	private static final int TAB_GAP = 3;
	/**
	 * Onglet « Énergie » : pas des trois lignes du bilan, abscisses de leur jauge et de leur valeur, haut de la liste (sur toute la
	 * largeur) ; colonnes d'une ligne : fin du nom, appareils en marche, part de la consommation, bord droit de la puissance.
	 */
	private static final int ENERGY_LINE = 11;
	private static final int ENERGY_GAUGE_X = 82;
	private static final int ENERGY_GAUGE_W = 150;
	private static final int ENERGY_VALUE_X = ENERGY_GAUGE_X + ENERGY_GAUGE_W + 8;
	private static final int ENERGY_LIST_Y = 70;
	private static final int ENERGY_W = WIDTH - 2 * PAD;
	private static final int ENERGY_NAME_END = 170;
	private static final int ENERGY_ACTIVE_X = 176;
	private static final int ENERGY_SHARE_X = 246;
	private static final int ENERGY_SHARE_W = 34;
	private static final int ENERGY_POWER_END = ENERGY_W - 8;

	private enum Sort {
		NAME, TYPE, STATE
	}

	/** Onglets, dans l'ordre affiché ; la barre d'outils seulement assis à un poste. */
	public enum Tab {
		BLOCKS, ENERGY, TOOLBAR
	}

	/** Onglet placé (relatif au panneau). */
	private record TabSlot(Tab tab, Component label, int x, int width) {
	}

	private Tab tab = Tab.BLOCKS;
	private Sort sort = Sort.NAME;
	private @Nullable EditBox filter;
	private @Nullable EditBox rename;
	private @Nullable EditBox group;
	private @Nullable ActionListEditor toolbarEditor;
	private List<TerminalEntry> shown = List.of();
	/** Identifiants des blocs de {@link #shown}, dans le même ordre : les lignes de la sélection. */
	private long[] shownIds = new long[0];
	private int shownVersion = -1;
	private String shownFilter = "";
	private Sort shownSort = Sort.NAME;
	private int scroll;
	/** Blocs choisis : toujours un sous-ensemble de la liste affichée ({@link #shown()}). */
	private final TerminalSelection selection = new TerminalSelection(TerminalGroupsPayload.MAX_BLOCKS);
	/** Bloc dont le champ de nom porte le nom (0 : aucun) : le champ est rempli quand le bloc seul choisi change. */
	private long renameTarget;
	/** Emplacement de la seule grille affichée (clic sur la légende), ou −1 : toutes. */
	private int gridFilter = -1;
	private int shownGridFilter = -1;
	/** Légende : pastilles placées, premier rang affiché (pages), version et page de son calcul. */
	private List<LegendChip> legend = List.of();
	private int legendPage;
	private int legendVersion = -1;
	private int legendShownPage = -1;
	/** Onglet « Énergie » : lignes, types dépliés, défilement ; réceptions, filtre et dépliage de leur calcul. */
	private List<EnergyTable.Line> energyLines = List.of();
	private final Set<Block> openTypes = new HashSet<>();
	private int openTypesVersion;
	private int energyScroll;
	private int[] energyKey = new int[0];
	/** Curseur sur la liste d'énergie à la dernière image : ses lignes gardent alors leur place. */
	private boolean energyHovered;

	public TerminalScreen(GridTerminalMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
	}

	private ClientTerminal.View view() {
		return ClientTerminal.view(menu.containerId);
	}

	/** Blocs choisis, dans l'ordre affiché. */
	private List<TerminalEntry> selectedEntries() {
		List<TerminalEntry> entries = shown();
		if (selection.isEmpty()) {
			return List.of();
		}
		List<TerminalEntry> picked = new ArrayList<>(selection.size());
		for (TerminalEntry entry : entries) {
			if (selection.contains(entry.blockId())) {
				picked.add(entry);
			}
		}
		return picked;
	}

	/** Le bloc choisi s'il est seul (renommer, marche/arrêt, « Configurer… », actions), sinon null. */
	private @Nullable TerminalEntry selectedEntry() {
		List<TerminalEntry> picked = selectedEntries();
		return picked.size() == 1 ? picked.getFirst() : null;
	}

	@Override
	public int terminalContainerId() {
		return menu.containerId;
	}

	@Override
	public void onTerminal(ClientTerminal.View view) {
		if (toolbarEditor != null) {
			toolbarEditor.refresh();
		}
		if (tab == Tab.TOOLBAR && !view.header().seated()) {
			setTab(Tab.BLOCKS);
		}
		// La réception peut réduire la sélection à un bloc (les autres ont disparu) : le champ de nom le suit d'abord.
		syncFields();
		TerminalEntry entry = selectedEntry();
		if (entry != null && rename != null && !rename.isFocused()) {
			rename.setValue(entry.name());
		}
	}

	@Override
	protected void init() {
		super.init();
		filter = new EditBox(font, leftPos + PAD, topPos + TOP, LIST_W - 52, 12, Component.translatable("gui.spacecraft.terminal.filter"));
		filter.setHint(Component.translatable("gui.spacecraft.terminal.filter"));
		filter.setMaxLength(32);
		addRenderableWidget(filter);
		rename = new EditBox(font, leftPos + DETAIL_X, topPos + RENAME_Y, DETAIL_W - 64, 12, Component.translatable("gui.spacecraft.config.name"));
		rename.setMaxLength(CommonFields.NAME_MAX);
		rename.setHint(Component.translatable("gui.spacecraft.config.name_hint"));
		addRenderableWidget(rename);
		group = new EditBox(font, leftPos + DETAIL_X + GROUP_FIELD_X, topPos + GROUPS_Y, GROUP_FIELD_W, 12,
			Component.translatable("gui.spacecraft.config.group_add"));
		group.setMaxLength(CommonFields.GROUP_NAME_MAX);
		group.setHint(Component.translatable("gui.spacecraft.terminal.group_hint"));
		addRenderableWidget(group);
		toolbarEditor = new ActionListEditor(font, () -> menu.containerId, this::view, this::toolbar);
		toolbarEditor.layout(leftPos + PAD, topPos + TOP, WIDTH - 2 * PAD, HEIGHT - TOP - 6);
		toolbarEditor.setList(0, Component.translatable("gui.spacecraft.toolbar.title"), true);
		for (EditBox box : toolbarEditor.widgets()) {
			addRenderableWidget(box);
		}
		// Champ de nom neuf : setTab le remplit du nom du bloc seul choisi.
		renameTarget = 0L;
		// Commandes à distance (lot 4) : l'écran des drones joignables, assis ou non.
		addRenderableWidget(LogicButton.button(leftPos + WIDTH - PAD - REMOTE_W - 1, topPos + TABS_Y, REMOTE_W, REMOTE_H,
			Component.translatable("gui.spacecraft.remote.open"), button -> openRemoteControls(RemoteControlListScreen.Tab.DRONES)));
		// Caméras (lot 6B) : le même écran, sur l'onglet des caméras locales et liées par antenne.
		addRenderableWidget(LogicButton.button(leftPos + WIDTH - PAD - REMOTE_W - CAMERAS_W - 5, topPos + TABS_Y, CAMERAS_W, REMOTE_H,
			Component.translatable("gui.spacecraft.remote.open_cameras"), button -> openRemoteControls(RemoteControlListScreen.Tab.CAMERAS)));
		setTab(tab);
	}

	/** Ferme le terminal (le serveur l'oublie) et ouvre l'écran des commandes à distance sur l'onglet {@code tab}. */
	private void openRemoteControls(RemoteControlListScreen.Tab tab) {
		if (minecraft == null || minecraft.player == null) {
			return;
		}
		minecraft.player.closeContainer();
		minecraft.gui.setScreen(new RemoteControlListScreen(tab));
	}

	private ActionList toolbar() {
		return view().header().toolbar().orElse(ActionList.EMPTY);
	}

	private void setTab(Tab next) {
		tab = next;
		boolean blocks = tab == Tab.BLOCKS;
		show(filter, blocks);
		syncFields();
		if (toolbarEditor != null) {
			boolean toolbar = tab == Tab.TOOLBAR;
			if (!toolbar) {
				toolbarEditor.back();
			}
			for (EditBox box : toolbarEditor.widgets()) {
				if (!toolbar) {
					box.visible = false;
					box.active = false;
					box.setFocused(false);
				}
			}
		}
	}

	/**
	 * Champs du détail selon la sélection : le nom pour un seul bloc choisi, le groupe dès qu'un bloc l'est. Le champ de nom est
	 * rempli quand le bloc seul choisi change (clic, ou filtre et réception qui réduisent la sélection à un bloc) : un bloc n'est
	 * jamais renommé avec le nom d'un autre.
	 */
	private void syncFields() {
		boolean blocks = tab == Tab.BLOCKS;
		List<TerminalEntry> picked = selectedEntries();
		TerminalEntry single = picked.size() == 1 ? picked.getFirst() : null;
		show(rename, blocks && single != null);
		show(group, blocks && !picked.isEmpty());
		long target = single == null ? 0L : single.blockId();
		if (target != renameTarget) {
			renameTarget = target;
			if (single != null && rename != null) {
				rename.setValue(single.name());
			}
		}
	}

	/** Montre ou cache un champ ; caché, il perd le focus. */
	private void show(@Nullable EditBox box, boolean visible) {
		if (box == null) {
			return;
		}
		box.visible = visible;
		box.active = visible;
		if (!visible && box.isFocused()) {
			box.setFocused(false);
			if (getFocused() == box) {
				setFocused(null);
			}
		}
	}

	@Override
	public void removed() {
		super.removed();
		ClientTerminal.forget(menu.containerId);
	}

	// --- Liste -----------------------------------------------------------------------------------------------

	private List<TerminalEntry> shown() {
		ClientTerminal.View view = view();
		legend();
		String needle = filter == null ? "" : filter.getValue().toLowerCase(Locale.ROOT).trim();
		if (view.version() != shownVersion || !needle.equals(shownFilter) || sort != shownSort || gridFilter != shownGridFilter) {
			List<TerminalEntry> list = new ArrayList<>();
			TerminalHeader header = view.header();
			for (TerminalEntry entry : view.entries()) {
				if (gridFilter >= 0 && header.slot(entry.member()) != gridFilter) {
					continue;
				}
				if (needle.isEmpty() || TerminalText.name(entry).getString().toLowerCase(Locale.ROOT).contains(needle)
					|| groupsOf(entry, header).stream().anyMatch(name -> name.toLowerCase(Locale.ROOT).contains(needle))) {
					list.add(entry);
				}
			}
			Comparator<TerminalEntry> byName = Comparator.comparing(entry -> TerminalText.name(entry).getString().toLowerCase(Locale.ROOT));
			list.sort(switch (sort) {
				case NAME -> byName;
				case TYPE -> Comparator.<TerminalEntry, String>comparing(entry -> BuiltInRegistries.BLOCK.getKey(entry.block()).getPath()).thenComparing(byName);
				case STATE -> Comparator.comparingInt(TerminalScreen::stateRank).thenComparing(byName);
			});
			shown = list;
			// La sélection suit la liste affichée : un bloc disparu ou filtré est oublié, et ne revient pas.
			shownIds = new long[list.size()];
			for (int i = 0; i < shownIds.length; i++) {
				shownIds[i] = list.get(i).blockId();
			}
			selection.retain(shownIds);
			shownVersion = view.version();
			shownFilter = needle;
			shownSort = sort;
			shownGridFilter = gridFilter;
			scroll = Math.max(0, Math.min(scroll, Math.max(0, shown.size() - rows(LIST_Y))));
		}
		return shown;
	}

	private static int stateRank(TerminalEntry entry) {
		if (!entry.has(TerminalEntry.FUNCTIONAL)) {
			return 0;
		}
		if (!entry.has(TerminalEntry.ENABLED)) {
			return 1;
		}
		return entry.has(TerminalEntry.WORKING) ? 3 : 2;
	}

	private static int stateColor(TerminalEntry entry) {
		if (entry.has(TerminalEntry.WORKING) && entry.status().bad()) {
			// Utilisé mais empêché (outil de vaisseau : cargo plein, composant manquant, sans énergie).
			return LogicUi.BAD;
		}
		return switch (stateRank(entry)) {
			case 0 -> LogicUi.BAD;
			case 1 -> LogicUi.TEXT_DIM;
			case 2 -> LogicUi.AMBER;
			default -> LogicUi.GOOD;
		};
	}

	private static List<String> groupsOf(TerminalEntry entry, TerminalHeader header) {
		List<String> result = new ArrayList<>();
		for (int i = 0; i < header.groups().size(); i++) {
			if (entry.inGroup(i)) {
				result.add(header.groups().get(i));
			}
		}
		return result;
	}

	/** Lignes visibles d'une liste dont le haut est à {@code listY}, la légende dessous. */
	private int rows(int listY) {
		return (HEIGHT - listY - 8 - legendHeight()) / ROW;
	}

	/** Haut de la liste de l'onglet affiché. */
	private int listY() {
		return tab == Tab.ENERGY ? ENERGY_LIST_Y : LIST_Y;
	}

	// --- Légende des grilles ---------------------------------------------------------------------------------

	/** Grille de la légende : emplacement de couleur, libellé, blocs listés. */
	private record LegendGrid(int slot, String label, int blocks) {
	}

	/**
	 * Pastille placée sous la liste (relative au coin de la légende) ; {@code grid} null : « grilles suivantes » ({@code next} :
	 * premier rang de la page suivante).
	 */
	private record LegendChip(@Nullable LegendGrid grid, String text, int x, int y, int width, int next) {
	}

	/**
	 * Pastilles de la légende, refaites à chaque réception : la grille de l'ancre, puis chaque grille qui a des blocs listés,
	 * par emplacement (ordre d'apparition, stable) ; rien s'il n'y a qu'une grille. Au plus {@value #LEGEND_LINES} lignes ;
	 * au-delà, une pastille « +N » montre les suivantes. Le filtre d'une grille qui n'a plus de blocs listés est levé.
	 */
	private List<LegendChip> legend() {
		ClientTerminal.View view = view();
		if (view.version() == legendVersion && legendPage == legendShownPage) {
			return legend;
		}
		legendVersion = view.version();
		TerminalHeader header = view.header();
		int[] counts = new int[header.members().size()];
		for (TerminalEntry entry : view.entries()) {
			if (entry.member() >= 0 && entry.member() < counts.length) {
				counts[entry.member()]++;
			}
		}
		List<LegendGrid> grids = new ArrayList<>();
		for (int m = 0; m < counts.length; m++) {
			if (m == 0 || counts[m] > 0) {
				grids.add(new LegendGrid(header.slot(m), TerminalText.member(header.members().get(m)).getString(), counts[m]));
			}
		}
		grids.sort(Comparator.comparingInt(LegendGrid::slot));
		if (grids.size() < 2) {
			grids = List.of();
		}
		int filtered = gridFilter;
		if (filtered >= 0 && grids.stream().noneMatch(grid -> grid.slot() == filtered)) {
			gridFilter = -1;
		}
		if (legendPage >= grids.size()) {
			legendPage = 0;
		}
		legendShownPage = legendPage;
		legend = layoutLegend(grids, legendPage);
		return legend;
	}

	/** Place les pastilles depuis le rang {@code start} ; une pastille « +N » (« « » : retour au début) si tout ne tient pas. */
	private List<LegendChip> layoutLegend(List<LegendGrid> grids, int start) {
		if (grids.isEmpty()) {
			return List.of();
		}
		List<LegendChip> all = placeLegend(grids, start, 0);
		if (start == 0 && all.size() == grids.size()) {
			return all;
		}
		int reserve = font.width("+" + grids.size()) + 8;
		List<LegendChip> chips = new ArrayList<>(placeLegend(grids, start, reserve + 3));
		int end = start + chips.size();
		int x = 0;
		int y = (LEGEND_LINES - 1) * LEGEND_LINE;
		for (LegendChip chip : chips) {
			if (chip.y() == y) {
				x = chip.x() + chip.width() + 3;
			}
		}
		chips.add(new LegendChip(null, end < grids.size() ? "+" + (grids.size() - end) : "«", x, y, reserve, end < grids.size() ? end : 0));
		return chips;
	}

	/**
	 * Pastilles qui tiennent depuis {@code start}, à leur largeur naturelle (nom entier), la dernière ligne raccourcie de
	 * {@code reserve} pixels ; un nom n'est coupé que s'il ne tient pas seul sur sa ligne.
	 */
	private List<LegendChip> placeLegend(List<LegendGrid> grids, int start, int reserve) {
		List<LegendChip> chips = new ArrayList<>();
		int x = 0;
		int line = 0;
		for (int i = start; i < grids.size(); i++) {
			LegendGrid grid = grids.get(i);
			int width = Math.min(LIST_W, font.width(grid.label()) + 14);
			if (x > 0 && x + width > legendLimit(line, reserve)) {
				line++;
				x = 0;
			}
			if (line >= LEGEND_LINES) {
				break;
			}
			width = Math.min(width, legendLimit(line, reserve) - x);
			if (width < LEGEND_CHIP_MIN) {
				break;
			}
			chips.add(new LegendChip(grid, LogicUi.trim(font, grid.label(), width - 13), x, line * LEGEND_LINE, width, 0));
			x += width + 3;
		}
		return chips;
	}

	/** Largeur utilisable de la ligne {@code line} de la légende (la dernière, moins {@code reserve}). */
	private static int legendLimit(int line, int reserve) {
		return LIST_W - (line == LEGEND_LINES - 1 ? reserve : 0);
	}

	/** Hauteur réservée à la légende sous la liste (0 sans légende). */
	private int legendHeight() {
		int lines = 0;
		for (LegendChip chip : legend()) {
			lines = Math.max(lines, chip.y() / LEGEND_LINE + 1);
		}
		return lines == 0 ? 0 : lines * LEGEND_LINE + 2;
	}

	/** Haut de la légende (relatif au panneau). */
	private int legendTop() {
		return listY() + rows(listY()) * ROW + 4;
	}

	private void extractLegend(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		List<LegendChip> chips = legend();
		int x0 = leftPos + PAD;
		int y0 = topPos + legendTop();
		LegendChip hovered = null;
		for (LegendChip chip : chips) {
			int x = x0 + chip.x();
			int y = y0 + chip.y();
			boolean over = LogicUi.inside(x, y, chip.width(), 11, mouseX, mouseY);
			if (over) {
				hovered = chip;
			}
			LegendGrid grid = chip.grid();
			if (grid == null) {
				LogicUi.chip(graphics, font, x, y, chip.width(), chip.text(), LogicUi.EDGE_LIGHT, LogicUi.TEXT_DIM, mouseX, mouseY);
				continue;
			}
			int color = GridPalette.color(grid.slot());
			boolean active = gridFilter == grid.slot();
			boolean dimmed = gridFilter >= 0 && !active;
			graphics.fill(x - 1, y - 1, x + chip.width() + 1, y + 12, over ? LogicUi.AMBER : active ? color : LogicUi.EDGE_DARK);
			graphics.fill(x, y, x + chip.width(), y + 11, active ? LogicUi.ROW_ALT : LogicUi.PANEL_INSET);
			graphics.fill(x + 3, y + 3, x + 8, y + 8, color);
			graphics.text(font, chip.text(), x + 11, y + 2, dimmed ? LogicUi.TEXT_DIM : color, false);
		}
		if (hovered != null) {
			graphics.setTooltipForNextFrame(font, legendTooltip(hovered), Optional.empty(), mouseX, mouseY);
		}
	}

	private List<Component> legendTooltip(LegendChip chip) {
		LegendGrid grid = chip.grid();
		if (grid == null) {
			return List.of(Component.translatable("gui.spacecraft.terminal.legend.more"));
		}
		List<Component> lines = new ArrayList<>();
		lines.add(Component.literal(grid.label()).withColor(GridPalette.color(grid.slot()) & 0xFFFFFF));
		if (grid.slot() == GridSlots.ROOT) {
			lines.add(Component.translatable("gui.spacecraft.terminal.legend.current").withStyle(ChatFormatting.GRAY));
		}
		lines.add(Component.translatable("gui.spacecraft.terminal.legend.blocks", grid.blocks()).withStyle(ChatFormatting.GRAY));
		lines.add(Component.translatable(gridFilter == grid.slot() ? "gui.spacecraft.terminal.legend.all" : "gui.spacecraft.terminal.legend.only")
			.withStyle(ChatFormatting.DARK_GRAY));
		return lines;
	}

	/** Clic sur la légende : filtre d'une grille (ou levée du filtre), ou page suivante ; vrai si une pastille est touchée. */
	private boolean clickLegend(double mouseX, double mouseY) {
		int top = legendTop();
		for (LegendChip chip : legend()) {
			if (!inArea(PAD + chip.x(), top + chip.y(), chip.width(), 11, mouseX, mouseY)) {
				continue;
			}
			LegendGrid grid = chip.grid();
			if (grid == null) {
				legendPage = chip.next();
			} else {
				gridFilter = gridFilter == grid.slot() ? -1 : grid.slot();
				scroll = 0;
				energyScroll = 0;
			}
			return true;
		}
		return false;
	}

	/** Filtre de grille courant (emplacement ; −1 : toutes ; tests). */
	public int gridFilter() {
		return gridFilter;
	}

	/** Grilles de la légende affichée, dans l'ordre : libellé et emplacement de couleur (tests). */
	public List<Map.Entry<String, Integer>> legendGrids() {
		return legend().stream().filter(chip -> chip.grid() != null).map(chip -> Map.entry(chip.grid().label(), chip.grid().slot())).toList();
	}

	/** Centre de la pastille de légende de l'emplacement {@code slot}, en coordonnées de l'interface, ou null (tests). */
	public int @Nullable [] legendChipCenter(int slot) {
		int top = legendTop();
		for (LegendChip chip : legend()) {
			if (chip.grid() != null && chip.grid().slot() == slot) {
				return new int[] {leftPos + PAD + chip.x() + chip.width() / 2, topPos + top + chip.y() + 5};
			}
		}
		return null;
	}

	/** Centre du signalement des blocs d'autrui, en coordonnées de l'interface, ou null s'il n'est pas affiché (tests). */
	public int @Nullable [] foreignCenter() {
		TerminalHeader header = view().header();
		if (header.foreign() <= 0) {
			return null;
		}
		return new int[] {leftPos + FOREIGN_END - font.width(foreignText(header)) / 2, topPos + TABS_Y + 3 + 4};
	}

	// --- Onglets ---------------------------------------------------------------------------------------------

	/** Onglets proposés, à la largeur de leur libellé : la rangée finit aux boutons « Caméras » et « Commandes à distance ». */
	private List<TabSlot> tabs() {
		List<TabSlot> slots = new ArrayList<>(Tab.values().length);
		int x = PAD;
		for (Tab each : Tab.values()) {
			if (each == Tab.TOOLBAR && !view().header().seated()) {
				continue;
			}
			Component label = Component.translatable("gui.spacecraft.terminal.tab." + each.name().toLowerCase(Locale.ROOT));
			int width = font.width(label) + TAB_PAD;
			slots.add(new TabSlot(each, label, x, width));
			x += width + TAB_GAP;
		}
		return slots;
	}

	/** Onglet affiché (tests). */
	public Tab tab() {
		return tab;
	}

	/** Centre de l'onglet {@code wanted}, en coordonnées de l'interface, ou null s'il n'est pas proposé (tests). */
	public int @Nullable [] tabCenter(Tab wanted) {
		for (TabSlot slot : tabs()) {
			if (slot.tab() == wanted) {
				return new int[] {leftPos + slot.x() + slot.width() / 2, topPos + TABS_Y + LogicUi.TAB_HEIGHT / 2};
			}
		}
		return null;
	}

	// --- Dessin ----------------------------------------------------------------------------------------------

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		int x = leftPos;
		int y = topPos;
		LogicUi.panel(graphics, x, y, WIDTH, HEIGHT);
		LogicUi.header(graphics, x, y, WIDTH);
		TerminalHeader header = view().header();
		for (TabSlot slot : tabs()) {
			LogicUi.tallTab(graphics, font, x + slot.x(), y + TABS_Y, slot.width(), slot.label(), tab == slot.tab(), mouseX, mouseY);
		}
		graphics.fill(x + PAD, y + TABS_Y + 12, x + WIDTH - PAD, y + TABS_Y + 13, LogicUi.AMBER_DIM);
		extractForeign(graphics, header, mouseX, mouseY);
		if (tab == Tab.TOOLBAR && toolbarEditor != null) {
			toolbarEditor.extract(graphics, mouseX, mouseY);
			return;
		}
		extractCount(graphics);
		if (tab == Tab.ENERGY) {
			extractEnergy(graphics, mouseX, mouseY);
			return;
		}
		extractList(graphics, mouseX, mouseY);
		extractDetail(graphics, mouseX, mouseY);
	}

	/**
	 * Blocs d'autrui (audit du 2026-12-05, 2.B6) : au bout de la rangée des onglets, leur nombre en rouge (« ! N » si les onglets ne
	 * laissent pas la place), et au survol leur détail (type, position, poseur) ; rien s'il n'y en a pas.
	 */
	private void extractForeign(GuiGraphicsExtractor graphics, TerminalHeader header, int mouseX, int mouseY) {
		if (header.foreign() <= 0) {
			return;
		}
		Component text = foreignText(header);
		int width = font.width(text);
		int textX = leftPos + FOREIGN_END - width;
		int textY = topPos + TABS_Y + 3;
		graphics.text(font, text, textX, textY, LogicUi.BAD, false);
		if (LogicUi.inside(textX, textY - 2, width, 12, mouseX, mouseY)) {
			List<Component> lines = new ArrayList<>();
			lines.add(foreignLabel(header).withStyle(ChatFormatting.RED));
			lines.add(Component.translatable("gui.spacecraft.terminal.foreign.header").withStyle(ChatFormatting.GOLD));
			for (TerminalHeader.Foreign block : header.foreignBlocks()) {
				lines.add(Component.translatable("gui.spacecraft.terminal.foreign.entry", block.block().getName(), block.pos().getX(),
					block.pos().getY(), block.pos().getZ(), block.owner()));
			}
			if (header.foreign() > header.foreignBlocks().size()) {
				lines.add(Component.translatable("gui.spacecraft.terminal.foreign.more", header.foreign() - header.foreignBlocks().size())
					.withStyle(ChatFormatting.GRAY));
			}
			lines.add(Component.translatable("gui.spacecraft.terminal.foreign.hint").withStyle(ChatFormatting.GRAY));
			graphics.setTooltipForNextFrame(font, lines, Optional.empty(), mouseX, mouseY);
		}
	}

	private static MutableComponent foreignLabel(TerminalHeader header) {
		return Component.translatable("gui.spacecraft.terminal.foreign", header.foreign());
	}

	private Component foreignText(TerminalHeader header) {
		Component label = foreignLabel(header);
		TabSlot last = tabs().getLast();
		return FOREIGN_END - font.width(label) >= last.x() + last.width() + 4 ? label : Component.literal("! " + header.foreign());
	}

	/** Blocs et grilles de la construction, au bout du bandeau du titre. */
	private void extractCount(GuiGraphicsExtractor graphics) {
		ClientTerminal.View view = view();
		String count = Component.translatable("gui.spacecraft.terminal.count", view.size(), view.header().members().size()).getString()
			+ (view.header().truncated() ? " " + Component.translatable("gui.spacecraft.terminal.truncated", view.size()).getString() : "");
		graphics.text(font, count, leftPos + WIDTH - PAD - font.width(count), topPos + 5, LogicUi.TEXT_DIM, false);
	}

	private void extractList(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x = leftPos + PAD;
		int y = topPos + LIST_Y;
		LogicUi.button(graphics, font, x + LIST_W - 48, topPos + TOP, 48, 12, Component.translatable("gui.spacecraft.terminal.sort." +
			sort.name().toLowerCase(Locale.ROOT)), mouseX, mouseY, false, true);
		List<TerminalEntry> entries = shown();
		int rows = rows(LIST_Y);
		LogicUi.well(graphics, x, y, LIST_W, rows * ROW);
		ClientTerminal.View view = view();
		if (!view.received()) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.loading"), x + 4, y + 2, LogicUi.TEXT_DIM, false);
		} else if (entries.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.terminal.empty"), x + 4, y + 2, LogicUi.TEXT_DIM, false);
		}
		TerminalHeader header = view.header();
		for (int i = 0; i < rows && scroll + i < entries.size(); i++) {
			TerminalEntry entry = entries.get(scroll + i);
			int rowY = y + i * ROW;
			boolean hovered = LogicUi.inside(x, rowY, LIST_W - 4, ROW, mouseX, mouseY);
			boolean picked = selection.contains(entry.blockId());
			int background = picked ? LogicUi.AMBER_DIM : hovered ? LogicUi.ROW_HOVER : i % 2 == 0 ? LogicUi.PANEL_INSET : LogicUi.ROW_ALT;
			graphics.fill(x, rowY, x + LIST_W - 4, rowY + ROW, background);
			graphics.fill(x + 3, rowY + 4, x + 6, rowY + 7, stateColor(entry));
			String value = TerminalText.value(entry);
			int valueWidth = font.width(value);
			String name = TerminalText.name(entry).getString();
			// Couleur de la grille du bloc (blanc : celle de l'ancre) ; ombrée sur une ligne choisie, au fond ambre.
			graphics.text(font, LogicUi.trim(font, name, LIST_W - 18 - valueWidth), x + 9, rowY + 2, TerminalText.memberColor(header, entry.member()),
				picked);
			if (!value.isEmpty()) {
				graphics.text(font, value, x + LIST_W - 7 - valueWidth, rowY + 2, LogicUi.CYAN, false);
			}
		}
		LogicUi.scrollbar(graphics, x + LIST_W - 3, y, rows * ROW, scroll, rows, entries.size());
		extractLegend(graphics, mouseX, mouseY);
	}

	/** Détail : aide sans bloc choisi ; un bloc : son état et ses commandes ; plusieurs : leur nombre. Puis la section des groupes. */
	private void extractDetail(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x = leftPos + DETAIL_X;
		int y = topPos;
		List<TerminalEntry> picked = selectedEntries();
		if (picked.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.terminal.select"), x, y + TOP + 2, LogicUi.TEXT_DIM, false);
			graphics.text(font, LogicUi.trim(font, Component.translatable("gui.spacecraft.terminal.select.ctrl").getString(), DETAIL_W), x, y + 49,
				LogicUi.TEXT_DIM, false);
			graphics.text(font, LogicUi.trim(font, Component.translatable("gui.spacecraft.terminal.select.shift").getString(), DETAIL_W), x, y + 59,
				LogicUi.TEXT_DIM, false);
			return;
		}
		if (picked.size() == 1) {
			extractBlock(graphics, picked.getFirst(), mouseX, mouseY);
		} else {
			Component count = Component.translatable("gui.spacecraft.terminal.selection", picked.size());
			graphics.text(font, count, x, y + TOP - 1, LogicUi.AMBER, false);
			TerminalUsage.BlockUsage usage = EnergyTable.sum(view().usageBlocks(), picked);
			if (usage != null) {
				extractUsage(graphics, usage, font.width(count), y + TOP - 1, count, mouseX, mouseY);
			}
			graphics.text(font, LogicUi.trim(font, Component.translatable("gui.spacecraft.terminal.selection.hint").getString(), DETAIL_W), x,
				y + TOP + 8, LogicUi.TEXT_DIM, false);
		}
		extractGroups(graphics, picked, mouseX, mouseY);
		PowerRange power = powerRange(picked);
		if (power != null) {
			extractPower(graphics, power, powerY(picked), mouseX, mouseY);
		}
	}

	/**
	 * Le seul bloc choisi : nom, type et grille, état, « Renommer », marche/arrêt, « Configurer… », actions. Un propulseur n'a pas la
	 * section des actions : les siennes ({@code thrust_limit_inc}, {@code thrust_limit_dec}) sont les boutons de sa ligne de puissance.
	 */
	private void extractBlock(GuiGraphicsExtractor graphics, TerminalEntry entry, int mouseX, int mouseY) {
		int x = leftPos + DETAIL_X;
		int y = topPos;
		ClientTerminal.View view = view();
		graphics.text(font, LogicUi.trim(font, TerminalText.name(entry).getString(), DETAIL_W), x, y + TOP - 1, LogicUi.AMBER, false);
		String type = entry.block().getName().getString();
		TerminalHeader header = view.header();
		if (header.members().size() > 1 && entry.member() < header.members().size()) {
			// Type, puis le nom de la grille du bloc dans sa couleur.
			type = LogicUi.trim(font, type, DETAIL_W / 2) + " · ";
			graphics.text(font, type, x, y + TOP + 8, LogicUi.TEXT_DIM, false);
			String grid = TerminalText.member(header.members().get(entry.member())).getString();
			int gridX = x + font.width(type);
			graphics.text(font, LogicUi.trim(font, grid, DETAIL_W - (gridX - x)), gridX, y + TOP + 8, TerminalText.memberColor(header, entry.member()),
				false);
		} else {
			graphics.text(font, LogicUi.trim(font, type, DETAIL_W), x, y + TOP + 8, LogicUi.TEXT_DIM, false);
		}
		graphics.fill(x, y + TOP + 19, x + 4, y + TOP + 22, stateColor(entry));
		Component state = TerminalText.state(entry);
		TerminalUsage.BlockUsage usage = view.usageBlocks().get(entry.blockId());
		int stateWidth = DETAIL_W - 7;
		if (usage != null) {
			stateWidth -= extractUsage(graphics, usage, 7 + font.width(state), y + TOP + 17, state, mouseX, mouseY) + USAGE_GAP;
		}
		graphics.text(font, LogicUi.trim(font, state.getString(), stateWidth), x + 7, y + TOP + 17, stateTextColor(entry), false);
		LogicUi.button(graphics, font, x + DETAIL_W - 58, y + RENAME_Y, 58, 12, Component.translatable("gui.spacecraft.terminal.rename"), mouseX, mouseY,
			false, true);
		boolean onOff = entry.has(TerminalEntry.ON_OFF);
		boolean enabled = entry.has(TerminalEntry.ENABLED);
		LogicUi.button(graphics, font, x, y + 76, 84, 12, Component.translatable(!onOff ? "gui.spacecraft.config.no_on_off"
			: enabled ? "gui.spacecraft.config.turn_off" : "gui.spacecraft.config.turn_on"), mouseX, mouseY, onOff && enabled, onOff);
		LogicUi.button(graphics, font, x + DETAIL_W - 90, y + 76, 90, 12, Component.translatable("gui.spacecraft.terminal.configure"), mouseX, mouseY,
			false, true);
		if (entry.hasPowerLimit()) {
			return;
		}
		graphics.text(font, Component.translatable("gui.spacecraft.terminal.actions"), x, y + 148, LogicUi.TEXT_DIM, false);
		List<ActionDef> actions = actions(entry);
		if (actions.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.terminal.no_actions"), x, y + 160, LogicUi.TEXT_DIM, false);
		}
		for (int i = 0; i < actions.size(); i++) {
			int bx = x + (i % 2) * (DETAIL_W / 2 + 1);
			int by = y + 159 + (i / 2) * 15;
			LogicUi.button(graphics, font, bx, by, DETAIL_W / 2 - 2, 12, Component.translatable(actions.get(i).labelKey()), mouseX, mouseY, false, true);
		}
	}

	/**
	 * Puissance des blocs choisis, à droite d'une ligne du détail dont le texte {@code label} prend {@code used} pixels : du moment et
	 * au plus, ou du moment seulement si le reste ne tient pas. Au survol de la ligne : son texte entier et les deux valeurs. Rend la
	 * largeur dessinée.
	 */
	private int extractUsage(GuiGraphicsExtractor graphics, TerminalUsage.BlockUsage usage, int used, int textY, Component label, int mouseX,
		int mouseY) {
		int x = leftPos + DETAIL_X;
		boolean both = used + USAGE_GAP + powerWidth(usage.nowW(), usage.maxW(), true) <= DETAIL_W;
		int width = powerWidth(usage.nowW(), usage.maxW(), both);
		drawPower(graphics, usage.nowW(), usage.maxW(), both, x + DETAIL_W, textY);
		if (LogicUi.inside(x, textY - 1, DETAIL_W, 10, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, List.of(label, usageTooltip(usage.nowW(), usage.maxW())), Optional.empty(), mouseX, mouseY);
		}
		return width;
	}

	private static Component usageTooltip(long nowW, long maxW) {
		return Component.translatable("gui.spacecraft.terminal.energy.block.tooltip", TerminalText.watts(nowW), TerminalText.watts(maxW))
			.withStyle(ChatFormatting.GRAY);
	}

	private static String maxText(long maxW) {
		return " / " + TerminalText.watts(maxW);
	}

	private int powerWidth(long nowW, long maxW, boolean both) {
		return font.width(TerminalText.watts(nowW)) + (both ? font.width(maxText(maxW)) : 0);
	}

	/** Puissance du moment (cyan ; grise à zéro) et, si {@code both}, au plus (grise), finissant à l'abscisse {@code right}. */
	private void drawPower(GuiGraphicsExtractor graphics, long nowW, long maxW, boolean both, int right, int y) {
		String now = TerminalText.watts(nowW);
		int x = right - powerWidth(nowW, maxW, both);
		graphics.text(font, now, x, y, nowW > 0 ? LogicUi.CYAN : LogicUi.TEXT_DIM, false);
		if (both) {
			graphics.text(font, maxText(maxW), x + font.width(now), y, LogicUi.TEXT_DIM, false);
		}
	}

	/** Puissance affichée dans le détail pour les blocs choisis (« moment / au plus »), ou null s'ils n'en ont pas (tests). */
	public @Nullable String usageText() {
		TerminalUsage.BlockUsage usage = EnergyTable.sum(view().usageBlocks(), selectedEntries());
		return usage == null ? null : TerminalText.watts(usage.nowW()) + maxText(usage.maxW());
	}

	/** Couleur de la ligne d'état : celle du voyant, sauf « en marche » sans précision (texte clair). */
	private static int stateTextColor(TerminalEntry entry) {
		if (stateRank(entry) == 3 && entry.status().isEmpty()) {
			return LogicUi.TEXT;
		}
		return stateColor(entry);
	}

	/** Actions sans argument proposées (hors marche/arrêt, déjà au bouton), 8 au plus. */
	private static List<ActionDef> actions(TerminalEntry entry) {
		List<ActionDef> result = new ArrayList<>();
		for (ActionDef def : BlockActions.of(entry.type())) {
			if (def.arg().kind() == ActionArg.Kind.NONE && !ON_OFF_ACTIONS.contains(def.id()) && result.size() < 8) {
				result.add(def);
			}
		}
		return result;
	}

	// --- Énergie ---------------------------------------------------------------------------------------------

	/** Membres montrés : ceux de la grille choisie dans la légende, ou tous. */
	private IntPredicate shownMembers() {
		TerminalHeader header = view().header();
		int slot = gridFilter;
		return member -> slot < 0 || header.slot(member) == slot;
	}

	private EnergyTable.Totals energyTotals() {
		legend();
		return EnergyTable.totals(view().usageMembers(), view().usageTypes(), shownMembers());
	}

	/**
	 * Lignes de l'onglet, refaites à chaque réception, changement de filtre ou dépliage. Sous le curseur, une réception change les valeurs
	 * mais pas l'ordre ; il est refait dès que le curseur sort de la liste.
	 */
	private List<EnergyTable.Line> energyLines() {
		ClientTerminal.View view = view();
		legend();
		int[] key = {gridFilter, openTypesVersion, view.version(), view.usageVersion(), energyHovered ? 1 : 0};
		if (!Arrays.equals(key, energyKey)) {
			boolean sameList = energyKey.length == key.length && Arrays.equals(key, 0, 2, energyKey, 0, 2);
			energyKey = key;
			List<EnergyTable.Line> fresh = EnergyTable.lines(view.usageMembers(), view.usageTypes(), view.usageBlocks(), view.entries(), shownMembers(), openTypes::contains,
				block -> typeName(block).getString(), entry -> TerminalText.name(entry).getString());
			energyLines = energyHovered && sameList ? EnergyTable.keepOrder(energyLines, fresh) : fresh;
			energyScroll = Math.clamp(energyScroll, 0, Math.max(0, energyLines.size() - rows(ENERGY_LIST_Y)));
		}
		return energyLines;
	}

	/** Nom d'un type (null : la recharge des combinaisons). */
	private static Component typeName(@Nullable Block block) {
		return block == null ? Component.translatable("gui.spacecraft.terminal.energy.suits") : block.getName();
	}

	private void extractEnergy(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x = leftPos + PAD;
		int y = topPos + ENERGY_LIST_Y;
		ClientTerminal.View view = view();
		EnergyTable.Totals totals = energyTotals();
		if (view.usageReceived()) {
			extractBalance(graphics, totals, view.usagePartial(), mouseX, mouseY);
		}
		int rows = rows(ENERGY_LIST_Y);
		energyHovered = LogicUi.inside(x, y, ENERGY_W, rows * ROW, mouseX, mouseY);
		List<EnergyTable.Line> lines = energyLines();
		LogicUi.well(graphics, x, y, ENERGY_W, rows * ROW);
		if (!view.usageReceived()) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.loading"), x + 4, y + 2, LogicUi.TEXT_DIM, false);
		} else if (lines.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.terminal.energy.empty"), x + 4, y + 2, LogicUi.TEXT_DIM, false);
		}
		for (int i = 0; i < rows && energyScroll + i < lines.size(); i++) {
			extractEnergyLine(graphics, lines.get(energyScroll + i), i, totals.usedW(), mouseX, mouseY);
		}
		LogicUi.scrollbar(graphics, x + ENERGY_W - 3, y, rows * ROW, energyScroll, rows, lines.size());
		extractLegend(graphics, mouseX, mouseY);
	}

	/**
	 * Bilan : production, consommation, batteries ; pour chacune une jauge, la valeur, et une précision au survol. Compte partiel : les
	 * trois sont des minimums (« ≥ »), des producteurs et des batteries peuvent manquer comme des consommateurs.
	 */
	private void extractBalance(GuiGraphicsExtractor graphics, EnergyTable.Totals totals, boolean partial, int mouseX, int mouseY) {
		List<Component> production = new ArrayList<>();
		production.add(Component.translatable("gui.spacecraft.terminal.energy.production.tooltip"));
		List<Component> scope = new ArrayList<>();
		scope.add(Component.translatable("gui.spacecraft.terminal.energy.consumption.tooltip"));
		scope.add(Component.translatable("gui.spacecraft.terminal.energy.scope.tooltip").withStyle(ChatFormatting.GRAY));
		List<Component> battery = new ArrayList<>();
		if (totals.capacityWh() > 0) {
			battery.add(Component.literal(PowerFormat.megawattHoursOf(totals.storedWh() / 1.0E6, totals.capacityWh() / 1.0E6)));
		}
		if (partial) {
			for (List<Component> tooltip : List.of(production, scope, battery)) {
				tooltip.add(Component.translatable("gui.spacecraft.terminal.energy.partial").withStyle(ChatFormatting.RED));
			}
		}
		String least = partial ? "≥ " : "";
		balanceLine(graphics, 0, "production", ratio(totals.producedW(), totals.availableW()), LogicUi.GOOD, least + productionText(totals), production,
			mouseX, mouseY);
		balanceLine(graphics, 1, "consumption", ratio(totals.usedW(), totals.usedMaxW()), LogicUi.AMBER, least + consumptionText(totals), scope, mouseX,
			mouseY);
		balanceLine(graphics, 2, "battery", totals.chargeRatio(), LogicUi.CYAN, least + batteryText(totals), battery, mouseX, mouseY);
	}

	private void balanceLine(GuiGraphicsExtractor graphics, int line, String key, double ratio, int color, String value, List<Component> tooltip,
		int mouseX, int mouseY) {
		int x = leftPos + PAD;
		int y = topPos + TOP + line * ENERGY_LINE;
		graphics.text(font, Component.translatable("gui.spacecraft.terminal.energy." + key), x, y + 1, LogicUi.TEXT_DIM, false);
		LogicUi.well(graphics, x + ENERGY_GAUGE_X, y + 1, ENERGY_GAUGE_W, 7);
		graphics.fill(x + ENERGY_GAUGE_X, y + 1, x + ENERGY_GAUGE_X + (int) Math.round(ENERGY_GAUGE_W * Math.clamp(ratio, 0.0, 1.0)), y + 8, color);
		graphics.text(font, value, x + ENERGY_VALUE_X, y + 1, LogicUi.TEXT, false);
		if (!tooltip.isEmpty() && LogicUi.inside(x, y, ENERGY_W, ENERGY_LINE, mouseX, mouseY)) {
			graphics.setTooltipForNextFrame(font, tooltip, Optional.empty(), mouseX, mouseY);
		}
	}

	private static double ratio(long value, long max) {
		return max > 0 ? (double) value / max : 0.0;
	}

	private static String productionText(EnergyTable.Totals totals) {
		return TerminalText.watts(totals.producedW()) + maxText(totals.availableW());
	}

	private static String consumptionText(EnergyTable.Totals totals) {
		return TerminalText.watts(totals.usedW()) + maxText(totals.usedMaxW());
	}

	private static String batteryText(EnergyTable.Totals totals) {
		if (totals.capacityWh() == 0) {
			return Component.translatable("gui.spacecraft.terminal.energy.battery.none").getString();
		}
		long flow = totals.batteryFlowW();
		String charge = PowerFormat.percent(totals.chargeRatio());
		return flow == 0 ? Component.translatable("gui.spacecraft.terminal.energy.battery.idle", charge).getString()
			: Component.translatable(flow > 0 ? "gui.spacecraft.terminal.energy.battery.charging" : "gui.spacecraft.terminal.energy.battery.discharging",
				TerminalText.watts(Math.abs(flow)), charge).getString();
	}

	/**
	 * Une ligne : type (signe « + » ou « − » pour déplier, nombre, combien tirent de l'énergie, part de la consommation montrée), appareil
	 * d'un type déplié (en retrait, voyant d'état, nom à la couleur de sa grille), ou appareils que la liste du terminal n'a pas.
	 */
	private void extractEnergyLine(GuiGraphicsExtractor graphics, EnergyTable.Line line, int row, long totalW, int mouseX, int mouseY) {
		int x = leftPos + PAD;
		int y = topPos + ENERGY_LIST_Y + row * ROW;
		boolean clickable = line.kind() == EnergyTable.Kind.TYPE || line.kind() == EnergyTable.Kind.DEVICE;
		boolean hovered = LogicUi.inside(x, y, ENERGY_W - 4, ROW, mouseX, mouseY);
		boolean top = line.kind() == EnergyTable.Kind.TYPE || line.kind() == EnergyTable.Kind.SUITS;
		graphics.fill(x, y, x + ENERGY_W - 4, y + ROW, hovered && clickable ? LogicUi.ROW_HOVER : top ? LogicUi.ROW_ALT : LogicUi.PANEL_INSET);
		List<Component> tooltip = new ArrayList<>();
		switch (line.kind()) {
			case TYPE -> {
				boolean open = openTypes.contains(line.block());
				graphics.text(font, open ? "−" : "+", x + 3, y + 2, LogicUi.AMBER, false);
				String count = " ×" + line.count();
				String name = LogicUi.trim(font, typeName(line.block()).getString(), ENERGY_NAME_END - 11 - font.width(count));
				graphics.text(font, name, x + 11, y + 2, line.nowW() > 0 ? LogicUi.TEXT : LogicUi.TEXT_DIM, false);
				graphics.text(font, count, x + 11 + font.width(name), y + 2, LogicUi.TEXT_DIM, false);
				Component active = Component.translatable("gui.spacecraft.terminal.energy.active", line.active());
				graphics.text(font, LogicUi.trim(font, active.getString(), ENERGY_SHARE_X - ENERGY_ACTIVE_X - 3), x + ENERGY_ACTIVE_X, y + 2,
					LogicUi.TEXT_DIM, false);
				tooltip.add(typeName(line.block()).copy().append(count));
				tooltip.add(active.copy().withStyle(ChatFormatting.GRAY));
				tooltip.add(usageTooltip(line.nowW(), line.maxW()));
				tooltip.add(Component.translatable(open ? "gui.spacecraft.terminal.energy.type.close" : "gui.spacecraft.terminal.energy.type.open")
					.withStyle(ChatFormatting.DARK_GRAY));
			}
			case SUITS -> graphics.text(font, LogicUi.trim(font, typeName(null).getString(), ENERGY_SHARE_X - 14), x + 11, y + 2,
				line.nowW() > 0 ? LogicUi.TEXT : LogicUi.TEXT_DIM, false);
			case DEVICE -> {
				TerminalEntry entry = line.entry();
				graphics.fill(x + 14, y + 4, x + 17, y + 7, stateColor(entry));
				graphics.text(font, LogicUi.trim(font, TerminalText.name(entry).getString(), ENERGY_SHARE_X - 24), x + 21, y + 2,
					TerminalText.memberColor(view().header(), entry.member()), false);
				tooltip.add(TerminalText.name(entry));
				tooltip.add(TerminalText.state(entry).copy().withStyle(ChatFormatting.GRAY));
				tooltip.add(usageTooltip(line.nowW(), line.maxW()));
				tooltip.add(Component.translatable("gui.spacecraft.terminal.energy.device.tooltip").withStyle(ChatFormatting.DARK_GRAY));
			}
			case UNLISTED -> graphics.text(font, Component.translatable("gui.spacecraft.terminal.energy.unlisted", line.count()), x + 21, y + 2,
				LogicUi.TEXT_DIM, false);
		}
		if (top) {
			LogicUi.well(graphics, x + ENERGY_SHARE_X, y + 4, ENERGY_SHARE_W, 3);
			graphics.fill(x + ENERGY_SHARE_X, y + 4, x + ENERGY_SHARE_X + (int) Math.round(ENERGY_SHARE_W * ratio(line.nowW(), totalW)), y + 7,
				LogicUi.AMBER);
		}
		drawPower(graphics, line.nowW(), line.maxW(), true, x + ENERGY_POWER_END, y + 2);
		if (hovered && !tooltip.isEmpty()) {
			graphics.setTooltipForNextFrame(font, tooltip, Optional.empty(), mouseX, mouseY);
		}
	}

	/** Clic sur une ligne : déplie ou replie un type, ou choisit un appareil dans l'onglet des blocs. */
	private boolean clickEnergy(double mouseX, double mouseY) {
		List<EnergyTable.Line> lines = energyLines();
		for (int i = 0; i < rows(ENERGY_LIST_Y) && energyScroll + i < lines.size(); i++) {
			if (!inArea(PAD, ENERGY_LIST_Y + i * ROW, ENERGY_W - 4, ROW, mouseX, mouseY)) {
				continue;
			}
			EnergyTable.Line line = lines.get(energyScroll + i);
			if (line.kind() == EnergyTable.Kind.TYPE) {
				if (!openTypes.remove(line.block())) {
					openTypes.add(line.block());
				}
				openTypesVersion++;
				return true;
			}
			if (line.kind() == EnergyTable.Kind.DEVICE) {
				reveal(line.entry().blockId());
				return true;
			}
			return false;
		}
		return false;
	}

	/** Choisit le bloc {@code blockId} seul dans l'onglet des blocs et l'amène à l'écran ; un filtre par nom qui le cachait est vidé. */
	private void reveal(long blockId) {
		int index = indexOf(blockId);
		if (index < 0 && filter != null) {
			filter.setValue("");
			index = indexOf(blockId);
		}
		if (index >= 0) {
			selection.click(shownIds, index, false, false);
			int rows = rows(LIST_Y);
			if (index < scroll || index >= scroll + rows) {
				scroll = Math.clamp(index - rows / 2, 0, Math.max(0, shownIds.length - rows));
			}
		}
		setTab(Tab.BLOCKS);
	}

	/** Rang du bloc dans la liste affichée, ou −1. */
	private int indexOf(long blockId) {
		shown();
		for (int i = 0; i < shownIds.length; i++) {
			if (shownIds[i] == blockId) {
				return i;
			}
		}
		return -1;
	}

	/** Valeurs du bilan affiché : production, consommation, batteries (tests). */
	public List<String> energyBalance() {
		EnergyTable.Totals totals = energyTotals();
		return List.of(productionText(totals), consumptionText(totals), batteryText(totals));
	}

	/** Bilan des grilles montrées, en watts (tests). */
	public EnergyTable.Totals energyTotalsShown() {
		return energyTotals();
	}

	/** Lignes de l'onglet « Énergie », dans l'ordre (tests). */
	public List<EnergyTable.Line> energyLinesShown() {
		return List.copyOf(energyLines());
	}

	/** Centre de la ligne {@code index} de l'onglet « Énergie », en coordonnées de l'interface, ou null hors de l'écran (tests). */
	public int @Nullable [] energyLineCenter(int index) {
		int row = index - energyScroll;
		return row < 0 || row >= rows(ENERGY_LIST_Y) || index >= energyLines().size() ? null
			: new int[] {leftPos + PAD + ENERGY_W / 2, topPos + ENERGY_LIST_Y + row * ROW + ROW / 2};
	}

	// --- Puissance des propulseurs choisis -------------------------------------------------------------------

	/** Plus petite et plus grande limite de puissance (%) des propulseurs choisis. */
	private record PowerRange(int min, int max) {
		/** « 70 % », ou « 40–100 % » si elles diffèrent. */
		String text() {
			return (min == max ? "" : min + "–") + max + " %";
		}
	}

	/** Limites de puissance des blocs choisis, ou null si l'un d'eux n'est pas un propulseur (pas de ligne de puissance). */
	private static @Nullable PowerRange powerRange(List<TerminalEntry> picked) {
		int min = ThrusterBlockEntity.FULL_POWER_PCT;
		int max = 0;
		for (TerminalEntry entry : picked) {
			if (!entry.hasPowerLimit()) {
				return null;
			}
			min = Math.min(min, entry.powerLimit());
			max = Math.max(max, entry.powerLimit());
		}
		return picked.isEmpty() ? null : new PowerRange(min, max);
	}

	private static int powerY(List<TerminalEntry> picked) {
		return picked.size() == 1 ? POWER_Y : POWER_Y_MULTI;
	}

	/**
	 * Ligne de puissance : libellé, « − », valeur, « + », puis la jauge (pleine jusqu'à la plus petite limite, sombre jusqu'à la plus
	 * grande). « − » est inactif quand tous sont à 0 %, « + » quand tous sont à 100 %.
	 */
	private void extractPower(GuiGraphicsExtractor graphics, PowerRange power, int powerY, int mouseX, int mouseY) {
		int x = leftPos + DETAIL_X;
		int y = topPos + powerY;
		graphics.text(font, Component.translatable("gui.spacecraft.terminal.power"), x, y + 2, LogicUi.TEXT_DIM, false);
		LogicUi.button(graphics, font, x + POWER_LESS_X, y, POWER_BUTTON_W, 12, Component.literal("−"), mouseX, mouseY, false, power.max() > 0);
		LogicUi.button(graphics, font, x + POWER_MORE_X, y, POWER_BUTTON_W, 12, Component.literal("+"), mouseX, mouseY, false,
			power.min() < ThrusterBlockEntity.FULL_POWER_PCT);
		String text = power.text();
		graphics.text(font, text, x + POWER_LESS_X + POWER_BUTTON_W + (POWER_VALUE_W - font.width(text)) / 2, y + 2, LogicUi.CYAN, false);
		int gaugeY = y + GAUGE_DY;
		LogicUi.well(graphics, x, gaugeY, DETAIL_W, GAUGE_H);
		graphics.fill(x, gaugeY, x + DETAIL_W * power.max() / ThrusterBlockEntity.FULL_POWER_PCT, gaugeY + GAUGE_H, LogicUi.AMBER_DIM);
		graphics.fill(x, gaugeY, x + DETAIL_W * power.min() / ThrusterBlockEntity.FULL_POWER_PCT, gaugeY + GAUGE_H, LogicUi.AMBER);
		if (LogicUi.inside(x, gaugeY, DETAIL_W, GAUGE_H, mouseX, mouseY)) {
			int percent = gaugePercent(mouseX);
			int markX = x + (DETAIL_W - 1) * percent / ThrusterBlockEntity.FULL_POWER_PCT;
			graphics.fill(markX, gaugeY, markX + 1, gaugeY + GAUGE_H, LogicUi.TEXT);
			graphics.setTooltipForNextFrame(font, Component.translatable("gui.spacecraft.terminal.power.set", percent + " %"), mouseX, mouseY);
		}
	}

	/** Limite de puissance visée sur la jauge à l'abscisse {@code mouseX}, au pas de {@value ThrusterBlockEntity#POWER_LIMIT_STEP} %. */
	private int gaugePercent(double mouseX) {
		double fraction = (mouseX - leftPos - DETAIL_X) / (DETAIL_W - 1);
		int steps = ThrusterBlockEntity.FULL_POWER_PCT / ThrusterBlockEntity.POWER_LIMIT_STEP;
		return Math.clamp(Math.round(fraction * steps), 0, steps) * ThrusterBlockEntity.POWER_LIMIT_STEP;
	}

	/** Clic sur la ligne de puissance ; vrai si « − », « + » ou la jauge est touché. */
	private boolean clickPower(List<TerminalEntry> picked, double mouseX, double mouseY) {
		PowerRange power = powerRange(picked);
		if (power == null) {
			return false;
		}
		int y = powerY(picked);
		if (power.max() > 0 && inArea(DETAIL_X + POWER_LESS_X, y, POWER_BUTTON_W, 12, mouseX, mouseY)) {
			setPower(picked, true, -ThrusterBlockEntity.POWER_LIMIT_NUDGE);
			return true;
		}
		if (power.min() < ThrusterBlockEntity.FULL_POWER_PCT && inArea(DETAIL_X + POWER_MORE_X, y, POWER_BUTTON_W, 12, mouseX, mouseY)) {
			setPower(picked, true, ThrusterBlockEntity.POWER_LIMIT_NUDGE);
			return true;
		}
		if (inArea(DETAIL_X, y + GAUGE_DY, DETAIL_W, GAUGE_H, mouseX, mouseY)) {
			setPower(picked, false, gaugePercent(mouseX));
			return true;
		}
		return false;
	}

	/** Valeur affichée par la ligne de puissance, ou null si elle n'est pas affichée (tests). */
	public @Nullable String powerText() {
		PowerRange power = powerRange(selectedEntries());
		return power == null ? null : power.text();
	}

	/** Centre du bouton « − » ({@code more} faux) ou « + » de la ligne de puissance, en coordonnées de l'interface (tests). */
	public int[] powerButtonCenter(boolean more) {
		return new int[] {leftPos + DETAIL_X + (more ? POWER_MORE_X : POWER_LESS_X) + POWER_BUTTON_W / 2, topPos + powerY(selectedEntries()) + 6};
	}

	/** Point de la jauge de puissance qui vaut {@code percent} %, en coordonnées de l'interface (tests). */
	public int[] powerGaugePoint(int percent) {
		return new int[] {leftPos + DETAIL_X + (DETAIL_W - 1) * percent / ThrusterBlockEntity.FULL_POWER_PCT,
			topPos + powerY(selectedEntries()) + GAUGE_DY + GAUGE_H / 2};
	}

	// --- Groupes des blocs choisis ---------------------------------------------------------------------------

	/**
	 * Pastille d'un groupe de la construction, placée dans le détail (relative à son coin) ; {@code members} : blocs choisis
	 * qui y sont.
	 */
	private record GroupChip(String name, int members, int x, int y, int width) {
	}

	/** Pastilles placées, et nombre de groupes qui n'ont pas tenu (repère « +N » après la dernière pastille). */
	private record GroupLayout(List<GroupChip> chips, int hidden) {
	}

	/**
	 * Pastilles des groupes pour les blocs choisis {@code picked} : tous les groupes de la construction, dans l'ordre
	 * alphabétique ({@link GroupChoice} : une pastille garde sa place quand son état change), filtrés par le texte du champ de
	 * groupe ; 3 rangs pour un bloc (les actions sont dessous), 8 pour plusieurs.
	 */
	private GroupLayout groupLayout(List<TerminalEntry> picked) {
		if (picked.isEmpty()) {
			return new GroupLayout(List.of(), 0);
		}
		int[] masks = new int[picked.size()];
		for (int i = 0; i < masks.length; i++) {
			masks[i] = picked.get(i).groups();
		}
		List<GroupChoice> choices = GroupChoice.of(view().header().groups(), masks, group == null ? "" : group.getValue());
		int rows = picked.size() == 1 ? CHIP_ROWS : CHIP_ROWS_MULTI;
		List<GroupChip> all = placeGroups(choices, rows, 0);
		if (all.size() == choices.size()) {
			return new GroupLayout(all, 0);
		}
		// Tout ne tient pas : le dernier rang garde la place du repère « +N » (comme la légende des grilles).
		List<GroupChip> chips = placeGroups(choices, rows, font.width("+" + choices.size()) + 4);
		return new GroupLayout(chips, choices.size() - chips.size());
	}

	/**
	 * Pastilles qui tiennent sur {@code rows} rangs, à leur largeur naturelle (nom entier), le dernier rang raccourci de
	 * {@code reserve} pixels ; un nom n'est coupé que s'il ne tient pas seul sur son rang.
	 */
	private List<GroupChip> placeGroups(List<GroupChoice> choices, int rows, int reserve) {
		List<GroupChip> chips = new ArrayList<>();
		int x = 0;
		int row = 0;
		for (GroupChoice choice : choices) {
			int width = Math.min(DETAIL_W, font.width(choice.name()) + 14);
			if (x > 0 && x + width > groupLimit(row, rows, reserve)) {
				row++;
				x = 0;
			}
			if (row >= rows) {
				break;
			}
			width = Math.min(width, groupLimit(row, rows, reserve));
			chips.add(new GroupChip(choice.name(), choice.members(), x, CHIPS_Y + row * CHIP_PITCH, width));
			x += width + 3;
		}
		return chips;
	}

	/** Largeur utilisable du rang {@code row} des pastilles (le dernier, moins {@code reserve}). */
	private static int groupLimit(int row, int rows, int reserve) {
		return DETAIL_W - (row == rows - 1 ? reserve : 0);
	}

	/**
	 * Section « Groupes » : libellé, champ et « Ajouter » sur une ligne, puis les pastilles. Cadre ambre et « × » rouge : tous les
	 * blocs choisis y sont ; cadre ambre et « + » ambre : certains ; cadre gris et « + » vert : aucun.
	 */
	private void extractGroups(GuiGraphicsExtractor graphics, List<TerminalEntry> picked, int mouseX, int mouseY) {
		int x = leftPos + DETAIL_X;
		int y = topPos;
		graphics.text(font, Component.translatable("gui.spacecraft.config.groups"), x, y + GROUPS_Y + 2, LogicUi.TEXT_DIM, false);
		LogicUi.button(graphics, font, x + DETAIL_W - ADD_W, y + GROUPS_Y, ADD_W, 12, Component.translatable("gui.spacecraft.config.add"), mouseX, mouseY,
			false, true);
		GroupLayout layout = groupLayout(picked);
		if (layout.chips().isEmpty()) {
			if (group == null || group.getValue().isBlank()) {
				graphics.text(font, Component.translatable("gui.spacecraft.config.no_groups"), x, y + CHIPS_Y + 2, LogicUi.TEXT_DIM, false);
			}
			return;
		}
		int total = picked.size();
		GroupChip hovered = null;
		for (GroupChip chip : layout.chips()) {
			int cx = x + chip.x();
			int cy = y + chip.y();
			boolean all = chip.members() == total;
			boolean some = chip.members() > 0;
			// Le nom laisse la place du signe (comme la largeur naturelle : nom + 14).
			LogicUi.chip(graphics, font, cx, cy, chip.width(), LogicUi.trim(font, chip.name(), chip.width() - 14), some ? LogicUi.AMBER_DIM
				: LogicUi.EDGE_LIGHT, some ? LogicUi.TEXT : LogicUi.TEXT_DIM, mouseX, mouseY);
			graphics.text(font, all ? "×" : "+", cx + chip.width() - 7, cy + 2, all ? LogicUi.BAD : some ? LogicUi.AMBER : LogicUi.GOOD, false);
			if (LogicUi.inside(cx, cy, chip.width(), 11, mouseX, mouseY)) {
				hovered = chip;
			}
		}
		if (hovered != null) {
			graphics.setTooltipForNextFrame(font, groupTooltip(hovered, total), Optional.empty(), mouseX, mouseY);
		}
		if (layout.hidden() > 0) {
			GroupChip last = layout.chips().getLast();
			String more = "+" + layout.hidden();
			int moreX = x + last.x() + last.width() + 4;
			int moreY = y + last.y();
			graphics.text(font, more, moreX, moreY + 2, LogicUi.TEXT_DIM, false);
			if (LogicUi.inside(moreX, moreY, font.width(more), 11, mouseX, mouseY)) {
				graphics.setTooltipForNextFrame(font, Component.translatable("gui.spacecraft.terminal.group.more", layout.hidden()), mouseX, mouseY);
			}
		}
	}

	/** Infobulle d'une pastille : nom, blocs choisis qui y sont (s'il y en a plusieurs), effet du clic. */
	private static List<Component> groupTooltip(GroupChip chip, int total) {
		List<Component> lines = new ArrayList<>();
		lines.add(Component.literal(chip.name()));
		if (total >= 2) {
			lines.add(Component.translatable("gui.spacecraft.terminal.group.members", chip.members(), total).withStyle(ChatFormatting.GRAY));
		}
		lines.add(Component.translatable(chip.members() < total ? "gui.spacecraft.terminal.group.add" : "gui.spacecraft.terminal.group.remove")
			.withStyle(ChatFormatting.DARK_GRAY));
		return lines;
	}

	/** Identifiants des blocs choisis, dans l'ordre affiché (tests). */
	public long[] selection() {
		return selectedEntries().stream().mapToLong(TerminalEntry::blockId).toArray();
	}

	/** Centre de la ligne du bloc {@code blockId}, en coordonnées de l'interface, ou null s'il n'est pas à l'écran (tests). */
	public int @Nullable [] rowCenter(long blockId) {
		List<TerminalEntry> entries = shown();
		for (int i = 0; i < rows(LIST_Y) && scroll + i < entries.size(); i++) {
			if (entries.get(scroll + i).blockId() == blockId) {
				return new int[] {leftPos + PAD + (LIST_W - 4) / 2, topPos + LIST_Y + i * ROW + ROW / 2};
			}
		}
		return null;
	}

	/** Pastilles de groupe affichées, dans l'ordre : nom, et nombre de blocs choisis qui y sont (tests). */
	public List<Map.Entry<String, Integer>> groupChips() {
		return groupLayout(selectedEntries()).chips().stream().map(chip -> Map.entry(chip.name(), chip.members())).toList();
	}

	/** Centre de la pastille du groupe {@code name}, en coordonnées de l'interface, ou null si elle n'est pas affichée (tests). */
	public int @Nullable [] groupChipCenter(String name) {
		for (GroupChip chip : groupLayout(selectedEntries()).chips()) {
			if (chip.name().equals(name)) {
				return new int[] {leftPos + DETAIL_X + chip.x() + chip.width() / 2, topPos + chip.y() + 5};
			}
		}
		return null;
	}

	/** Groupes qui n'ont pas tenu dans la section, comptés par le repère « +N » (tests). */
	public int hiddenGroups() {
		return groupLayout(selectedEntries()).hidden();
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		graphics.text(font, title, titleLabelX, titleLabelY, LogicUi.AMBER, false);
		if (tab == Tab.TOOLBAR) {
			int equipped = view().header().equipped();
			if (equipped >= 0) {
				Component line = Component.translatable("gui.spacecraft.toolbar.equipped", equipped + 1);
				graphics.text(font, line, WIDTH - PAD - font.width(line), TOP + 1, LogicUi.AMBER, false);
			}
		}
	}

	// --- Interactions ----------------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		Tab before = tab;
		if (event.button() == 0 && handleClick(event)) {
			if (minecraft != null) {
				minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
			}
			if (tab == before) {
				super.mouseClicked(event, doubleClick);
			} else {
				// Ce clic a changé d'onglet : un champ qui vient d'apparaître sous le curseur ne le reçoit pas, un champ caché rend le clavier.
				setFocused(null);
			}
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	private boolean inArea(int x, int y, int width, int height, double mouseX, double mouseY) {
		return LogicUi.inside(leftPos + x, topPos + y, width, height, mouseX, mouseY);
	}

	private boolean handleClick(MouseButtonEvent event) {
		double mx = event.x();
		double my = event.y();
		for (TabSlot slot : tabs()) {
			if (inArea(slot.x(), TABS_Y, slot.width(), LogicUi.TAB_HEIGHT, mx, my)) {
				setTab(slot.tab());
				return true;
			}
		}
		if (tab == Tab.TOOLBAR) {
			return toolbarEditor != null && toolbarEditor.mouseClicked(event);
		}
		if (tab == Tab.ENERGY) {
			return clickLegend(mx, my) || clickEnergy(mx, my);
		}
		if (inArea(PAD + LIST_W - 48, TOP, 48, 12, mx, my)) {
			sort = Sort.values()[(sort.ordinal() + 1) % Sort.values().length];
			return true;
		}
		if (clickLegend(mx, my)) {
			return true;
		}
		List<TerminalEntry> entries = shown();
		for (int i = 0; i < rows(LIST_Y) && scroll + i < entries.size(); i++) {
			if (inArea(PAD, LIST_Y + i * ROW, LIST_W - 4, ROW, mx, my)) {
				// Clic simple : ce bloc seul ; Ctrl : il s'ajoute ou se retire ; Maj : la plage depuis l'ancre (le dernier bloc choisi
				// par un clic simple ou un Ctrl+clic), qui ne bouge pas.
				selection.click(shownIds, scroll + i, controlDown(event), shiftDown(event));
				setTab(Tab.BLOCKS);
				return true;
			}
		}
		// Le détail d'abord mis à jour : un filtre ou une réception a pu changer le bloc seul choisi depuis la dernière image, et
		// « Renommer » lit le champ de nom.
		syncFields();
		List<TerminalEntry> picked = selectedEntries();
		if (picked.isEmpty()) {
			return false;
		}
		// Groupes, pour un bloc comme pour plusieurs : une pastille ajoute son groupe à tous, ou le retire quand tous y sont.
		for (GroupChip chip : groupLayout(picked).chips()) {
			if (inArea(DETAIL_X + chip.x(), chip.y(), chip.width(), 11, mx, my)) {
				setGroup(picked, chip.members() < picked.size(), chip.name());
				return true;
			}
		}
		if (inArea(DETAIL_X + DETAIL_W - ADD_W, GROUPS_Y, ADD_W, 12, mx, my)) {
			addGroup(picked);
			return true;
		}
		if (clickPower(picked, mx, my)) {
			return true;
		}
		if (picked.size() != 1) {
			return false;
		}
		TerminalEntry entry = picked.getFirst();
		if (inArea(DETAIL_X + DETAIL_W - 58, RENAME_Y, 58, 12, mx, my) && rename != null) {
			edit(entry, TerminalEditPayload.RENAME, rename.getValue());
			return true;
		}
		if (entry.has(TerminalEntry.ON_OFF) && inArea(DETAIL_X, 76, 84, 12, mx, my)) {
			edit(entry, TerminalEditPayload.TOGGLE, "");
			return true;
		}
		if (inArea(DETAIL_X + DETAIL_W - 90, 76, 90, 12, mx, my)) {
			edit(entry, TerminalEditPayload.OPEN_SCREEN, "");
			return true;
		}
		if (entry.hasPowerLimit()) {
			return false;
		}
		List<ActionDef> actions = actions(entry);
		for (int i = 0; i < actions.size(); i++) {
			if (inArea(DETAIL_X + (i % 2) * (DETAIL_W / 2 + 1), 159 + (i / 2) * 15, DETAIL_W / 2 - 2, 12, mx, my)) {
				edit(entry, TerminalEditPayload.ACTION, actions.get(i).id());
				return true;
			}
		}
		return false;
	}

	/**
	 * Modificateurs d'un clic : ceux de l'évènement, ou l'état du clavier (les clics simulés des tests client ne portent pas de
	 * modificateurs ; même repli que {@link CodeEditor}).
	 */
	private static boolean controlDown(MouseButtonEvent event) {
		return event.hasControlDownWithQuirk() || Minecraft.getInstance().hasControlDown();
	}

	private static boolean shiftDown(MouseButtonEvent event) {
		return event.hasShiftDown() || Minecraft.getInstance().hasShiftDown();
	}

	/**
	 * Le groupe tapé dans le champ, ajouté aux blocs choisis ; le champ est vidé. Un nom égal à la casse près à celui d'un groupe
	 * de la construction reprend ce groupe : « foreuses » ne crée pas un second groupe à côté de « Foreuses » (le filtre des
	 * pastilles ignore déjà la casse).
	 */
	private void addGroup(List<TerminalEntry> picked) {
		if (group != null && !group.getValue().isBlank()) {
			setGroup(picked, true, resolveGroup(group.getValue()));
			group.setValue("");
		}
	}

	/**
	 * Nom à envoyer pour le groupe tapé {@code typed} : celui du groupe de la construction de même nom à la casse près (le nom
	 * exact s'il existe, sinon le premier de la table), ou {@code typed} tel quel pour un nouveau groupe. La comparaison porte
	 * sur le nom filtré comme le fera le serveur.
	 */
	private String resolveGroup(String typed) {
		String clean = CommonFields.sanitizeGroup(typed);
		List<String> groups = view().header().groups();
		if (clean.isEmpty() || groups.contains(clean)) {
			return typed;
		}
		for (String name : groups) {
			if (name.equalsIgnoreCase(clean)) {
				return name;
			}
		}
		return typed;
	}

	/**
	 * Ajoute le groupe {@code name} aux blocs choisis, ou l'en retire : un seul bloc par {@code TerminalEditPayload}, comme
	 * avant ; plusieurs en un lot ({@code TerminalGroupsPayload}, un seul jeton de débit). Rien n'est appliqué ici : le serveur
	 * filtre le nom, écarte les blocs interdits ou pleins, et renvoie la vue.
	 */
	private void setGroup(List<TerminalEntry> picked, boolean add, String name) {
		if (picked.isEmpty()) {
			return;
		}
		if (picked.size() == 1) {
			edit(picked.getFirst(), add ? TerminalEditPayload.GROUP_ADD : TerminalEditPayload.GROUP_REMOVE, name);
		} else if (ClientPlayNetworking.canSend(TerminalGroupsPayload.TYPE)) {
			ClientPlayNetworking.send(new TerminalGroupsPayload(menu.containerId, blockIds(picked), add, name));
		}
	}

	/**
	 * Limite de puissance des propulseurs choisis, en un paquet : {@code percent} pour tous, ou ajouté à celle de chacun
	 * ({@code relative} ; le serveur part de sa valeur, pas de celle de cette vue). Rien n'est appliqué ici.
	 */
	private void setPower(List<TerminalEntry> picked, boolean relative, int percent) {
		if (ClientPlayNetworking.canSend(TerminalPowerPayload.TYPE)) {
			ClientPlayNetworking.send(new TerminalPowerPayload(menu.containerId, blockIds(picked), relative, percent));
		}
	}

	private static List<Long> blockIds(List<TerminalEntry> picked) {
		return picked.stream().map(TerminalEntry::blockId).toList();
	}

	private void edit(TerminalEntry entry, int op, String arg) {
		if (ClientPlayNetworking.canSend(TerminalEditPayload.TYPE)) {
			ClientPlayNetworking.send(new TerminalEditPayload(menu.containerId, entry.blockId(), op, arg));
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (tab == Tab.TOOLBAR) {
			return toolbarEditor != null && toolbarEditor.mouseScrolled(mouseX, mouseY, scrollY) || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
		}
		if (tab == Tab.ENERGY) {
			int rows = rows(ENERGY_LIST_Y);
			if (inArea(PAD, ENERGY_LIST_Y, ENERGY_W, rows * ROW, mouseX, mouseY)) {
				energyScroll = Math.clamp(energyScroll - (int) Math.signum(scrollY) * 3, 0, Math.max(0, energyLines().size() - rows));
				return true;
			}
			return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
		}
		if (inArea(PAD, LIST_Y, LIST_W, rows(LIST_Y) * ROW, mouseX, mouseY)) {
			int max = Math.max(0, shown().size() - rows(LIST_Y));
			scroll = Math.max(0, Math.min(max, scroll - (int) Math.signum(scrollY) * 3));
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (tab == Tab.TOOLBAR && toolbarEditor != null && toolbarEditor.keyPressed(event)) {
			return true;
		}
		if (event.isEscape()) {
			onClose();
			return true;
		}
		if (getFocused() instanceof EditBox box) {
			if (event.isConfirmation()) {
				// Entrée : renomme le bloc seul choisi, ou ajoute le groupe tapé à tous les blocs choisis.
				TerminalEntry entry = selectedEntry();
				if (box == rename && entry != null) {
					edit(entry, TerminalEditPayload.RENAME, box.getValue());
					return true;
				}
				List<TerminalEntry> picked = selectedEntries();
				if (box == group && !picked.isEmpty()) {
					addGroup(picked);
					return true;
				}
			}
			return box.keyPressed(event) || box.canConsumeInput() || super.keyPressed(event);
		}
		return super.keyPressed(event);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		// Un filtre ou une réception a pu changer la sélection depuis la dernière image : les champs du détail la suivent.
		syncFields();
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
	}
}
