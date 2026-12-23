package com.spacecraft.client.construction;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.MassFormat;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.power.PowerRatings;
import com.spacecraft.network.payload.ConstructionShortcutPayload;
import com.spacecraft.ship.physics.BlockMass;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;

/**
 * Palette de l'outil de construction (P4_DESIGN §8.3) : les blocs déclarés, groupés par catégorie (armure, logistique,
 * production, énergie, survie, vaisseau). Infobulle : nom, description (une phrase en italique gris), poids, production maximale
 * (blocs qui fournissent de l'électricité), temps de soudure, seuil de fonctionnement et composants. Un clic sélectionne (validé par le serveur) et ferme ; G ou Échap ferment. Le jeu n'est pas mis
 * en pause.
 *
 * <p>Groupes de variantes, à la SE (ARMOR_SHAPES_DESIGN §5.5) : seules les têtes de groupe sont montrées (cube d'armure
 * léger, lourd), marquées d'un coin ambre ; un clic sur une tête la sélectionne et déplie juste dessous une ligne avec ses
 * formes, un clic sur une forme la sélectionne et ferme. La catégorie armure garde ainsi une seule ligne repliée. La
 * palette s'ouvre dépliée sur le groupe du bloc sélectionné. Plus haute que l'écran (échelle d'interface élevée), elle se
 * colle en haut et défile à la molette.
 *
 * <p>Barre d'action (raccourcis de construction, à la Space Engineers ; P4_DESIGN §8.5) : les 9 emplacements de la barre sont
 * montrés en bas de l'écran, fixes (hors défilement). On glisse un bloc de la palette sur un emplacement (ou touche 1 à 9 sur
 * un bloc survolé) : le serveur y crée un raccourci ({@link ConstructionShortcuts}). Un raccourci se glisse vers un autre
 * emplacement (échange avec un autre raccourci) ; glissé hors de la barre, ou clic droit dessus, il est supprimé. Les vrais
 * objets sont grisés et ne se déplacent pas d'ici. Le clic simple sur un bloc garde son rôle (sélection de l'objet tenu). Le
 * client n'envoie que des demandes et affiche l'inventaire tel que le serveur le renvoie ; le son vient du serveur (clic si la
 * demande est acceptée, note grave si elle est refusée). Une demande sans effet (même bloc déjà dans l'emplacement) n'est pas
 * envoyée, et la répétition du clavier ne renvoie pas la touche 1 à 9 : la limite de débit reste aux vrais gestes.
 */
public final class ConstructionPaletteScreen extends Screen {
	private static final int PANEL = 0xF02B3036;
	private static final int PANEL_INSET = 0xFF22262B;
	private static final int EDGE = 0xFF59616B;
	private static final int CELL = 0xFF181B1F;
	private static final int CELL_EDGE = 0xFF434A53;
	private static final int VARIANT_CELL = 0xFF20252B;
	private static final int AMBER = 0xFFFFB000;
	private static final int AMBER_DIM = 0xFF7A5A12;
	private static final int LABEL = 0xFF8D97A1;
	private static final int WARN = 0xFFE0674F;
	private static final int HOVER = 0x60FFFFFF;
	/** Voile des vrais objets de la barre (grisés : ils ne se déplacent pas depuis la palette). */
	private static final int REAL_ITEM_VEIL = 0xB0181B1F;
	/** Liseré de l'emplacement sélectionné de la barre (objet en main). */
	private static final int SELECTED_EDGE = 0xFFC9D1D9;

	private static final int COLUMNS = 9;
	private static final int CELL_SIZE = 20;
	private static final int PADDING = 8;
	private static final int LABEL_WIDTH = 78;
	/** Marge au bord de l'écran et entre la palette et la barre. */
	private static final int MARGIN = 4;
	/** Hauteur du panneau de la barre d'action : emplacements, puis une ligne d'aide. */
	private static final int TOOLBAR_HEIGHT = 4 + CELL_SIZE + 3 + 9 + 4;
	/** Déplacement (pixels d'interface) au-delà duquel un appui devient un glisser. */
	private static final double DRAG_THRESHOLD = 3.0;
	/** Largeur (pixels d'interface) à laquelle la description d'un bloc est coupée dans l'infobulle. */
	private static final int DESCRIPTION_WIDTH = 200;

	/** Case de la palette : bloc, position à l'écran, et tête de groupe à variantes (dépliable). */
	private record Cell(Block block, ConstructionDefinition definition, int x, int y, boolean groupLeader, boolean variant) {
		boolean contains(double mouseX, double mouseY) {
			return mouseX >= x && mouseX < x + CELL_SIZE && mouseY >= y && mouseY < y + CELL_SIZE;
		}
	}

	/** Ligne d'une catégorie (ou d'un groupe déplié) : libellé et position. */
	private record Row(Component label, int y) {
	}

	/**
	 * Appui gauche en cours : bloc d'une case de la palette ({@code fromSlot} −1) ou raccourci d'un emplacement de la barre
	 * ({@code fromSlot} 0 à 8), point d'appui, et glisser commencé.
	 */
	private static final class Press {
		final Block block;
		final @Nullable Cell cell;
		final int fromSlot;
		final double startX;
		final double startY;
		boolean dragging;

		Press(Block block, @Nullable Cell cell, int fromSlot, double startX, double startY) {
			this.block = block;
			this.cell = cell;
			this.fromSlot = fromSlot;
			this.startX = startX;
			this.startY = startY;
		}

		void track(double mouseX, double mouseY) {
			if (!dragging && Math.abs(mouseX - startX) + Math.abs(mouseY - startY) > DRAG_THRESHOLD) {
				dragging = true;
			}
		}
	}

	private final InteractionHand hand;
	private final List<Cell> cells = new ArrayList<>();
	private final List<Row> rows = new ArrayList<>();
	/** Tête du groupe déplié, ou null. */
	private @Nullable Block expanded;
	private boolean expandedChosen;
	private int left;
	private int top;
	private int panelWidth;
	private int panelHeight;
	/** Haut du panneau de la barre d'action (fixe, en bas de l'écran). */
	private int toolbarTop;
	/** Défilement vertical (pixels) quand la palette est plus haute que l'écran. */
	private int scroll;
	private int maxScroll;
	private @Nullable Press press;
	/** Case de la palette survolée à la dernière image (touches 1 à 9). */
	private @Nullable Cell hoveredCell;
	/** Touches enfoncées (la répétition du clavier rappelle {@link #keyPressed} sans relâchement). */
	private final Set<Integer> heldKeys = new HashSet<>();

	public ConstructionPaletteScreen(InteractionHand hand) {
		super(Component.translatable("gui.spacecraft.palette.title"));
		this.hand = hand;
	}

	@Override
	protected void init() {
		if (!expandedChosen) {
			// Ouverture : déplier le groupe du bloc sélectionné (une forme d'armure rouvre la ligne de ses formes).
			expandedChosen = true;
			Block selected = minecraft == null || minecraft.player == null ? null : ConstructionToolItem.selectedBlock(minecraft.player.getItemInHand(hand));
			if (selected != null) {
				Block leader = ConstructionDefinitions.leader(selected);
				expanded = ConstructionDefinitions.variants(leader).isEmpty() ? null : leader;
			}
		}
		layout();
	}

	/** Dispose les cases : par catégorie, les têtes de groupe (et blocs seuls), puis la ligne du groupe déplié. */
	private void layout() {
		cells.clear();
		rows.clear();
		List<ConstructionDefinitions.Entry> leaders = new ArrayList<>();
		for (ConstructionDefinitions.Entry entry : ConstructionDefinitions.declared()) {
			if (entry.isLeader()) {
				leaders.add(entry);
			}
		}
		List<ConstructionDefinitions.Entry> variants = expanded == null ? List.of() : ConstructionDefinitions.variants(expanded);
		panelWidth = Math.max(PADDING * 2 + LABEL_WIDTH + COLUMNS * CELL_SIZE,
			PADDING * 2 + Math.max(Math.max(font.width(Component.translatable("gui.spacecraft.palette.hint")),
				font.width(ConstructionRotation.paletteHint())), Math.max(font.width(Component.translatable("gui.spacecraft.palette.toolbar.hint")),
				font.width(Component.translatable("gui.spacecraft.palette.toolbar.need_tool")))));
		// Hauteur : titre, puis par catégorie autant de lignes de cases que nécessaire, plus les lignes du groupe déplié.
		int lines = 0;
		ConstructionDefinitions.Category previous = null;
		int inCategory = 0;
		for (ConstructionDefinitions.Entry entry : leaders) {
			if (entry.category() != previous) {
				previous = entry.category();
				inCategory = 0;
				lines++;
			} else if (inCategory % COLUMNS == 0) {
				lines++;
			}
			inCategory++;
		}
		int variantLines = (variants.size() + COLUMNS - 1) / COLUMNS;
		lines += variantLines;
		int hints = variants.isEmpty() ? 1 : 2;
		panelHeight = 18 + lines * (CELL_SIZE + 2) + PADDING + 12 * hints;
		left = (width - panelWidth) / 2;
		// Barre d'action fixe en bas de l'écran ; la palette occupe la place au-dessus.
		toolbarTop = height - MARGIN - TOOLBAR_HEIGHT;
		int available = paletteBottom() - MARGIN;
		// Palette plus haute que la place (échelle d'interface élevée) : collée en haut, défilement à la molette.
		maxScroll = Math.max(0, panelHeight - available);
		scroll = Math.clamp(scroll, 0, maxScroll);
		top = maxScroll > 0 ? MARGIN - scroll : MARGIN + (available - panelHeight) / 2;
		int y = top + 18 - (CELL_SIZE + 2);
		previous = null;
		inCategory = 0;
		ConstructionDefinitions.Category expandedCategory = null;
		for (ConstructionDefinitions.Entry entry : leaders) {
			if (entry.block() == expanded) {
				expandedCategory = entry.category();
			}
		}
		for (int index = 0; index < leaders.size(); index++) {
			ConstructionDefinitions.Entry entry = leaders.get(index);
			if (entry.category() != previous || inCategory % COLUMNS == 0) {
				y += CELL_SIZE + 2;
				if (entry.category() != previous) {
					rows.add(new Row(Component.translatable("gui.spacecraft.palette.category." + entry.category().name().toLowerCase(Locale.ROOT)), y));
					inCategory = 0;
				}
				previous = entry.category();
			}
			int x = left + PADDING + LABEL_WIDTH + (inCategory % COLUMNS) * CELL_SIZE;
			boolean groupLeader = !ConstructionDefinitions.variants(entry.block()).isEmpty();
			cells.add(new Cell(entry.block(), entry.definition(), x, y, groupLeader, false));
			inCategory++;
			boolean lastOfCategory = index + 1 == leaders.size() || leaders.get(index + 1).category() != entry.category();
			if (lastOfCategory && entry.category() == expandedCategory) {
				// Ligne(s) des formes du groupe déplié, juste sous sa catégorie.
				for (int v = 0; v < variants.size(); v++) {
					if (v % COLUMNS == 0) {
						y += CELL_SIZE + 2;
						if (v == 0) {
							rows.add(new Row(Component.translatable("gui.spacecraft.palette.variants"), y));
						}
					}
					ConstructionDefinitions.Entry variant = variants.get(v);
					cells.add(new Cell(variant.block(), variant.definition(), left + PADDING + LABEL_WIDTH + (v % COLUMNS) * CELL_SIZE, y, false, true));
				}
			}
		}
	}

	/** Bas de la zone visible de la palette (au-dessus de la barre d'action). */
	private int paletteBottom() {
		return toolbarTop - MARGIN;
	}

	/** Haut des emplacements de la barre d'action. */
	private int toolbarCellY() {
		return toolbarTop + 4;
	}

	private int toolbarCellX(int slot) {
		return left + PADDING + LABEL_WIDTH + slot * CELL_SIZE;
	}

	/** Emplacement de la barre d'action sous la souris (0 à 8), sinon −1. */
	private int toolbarSlotAt(double mouseX, double mouseY) {
		int y = toolbarCellY();
		if (mouseY < y || mouseY >= y + CELL_SIZE) {
			return -1;
		}
		int x0 = toolbarCellX(0);
		if (mouseX < x0 || mouseX >= x0 + ConstructionShortcuts.SLOTS * CELL_SIZE) {
			return -1;
		}
		return (int) ((mouseX - x0) / CELL_SIZE);
	}

	/** Case de la palette sous la souris, dans la zone visible (pas sous la barre d'action), sinon null. */
	private @Nullable Cell cellAt(double mouseX, double mouseY) {
		if (mouseY >= paletteBottom()) {
			return null;
		}
		for (Cell cell : cells) {
			if (cell.contains(mouseX, mouseY)) {
				return cell;
			}
		}
		return null;
	}

	/** Centre d'une case de la palette (tests client), ou null si le bloc n'y est pas visible. */
	public double @Nullable [] cellCenter(Block block) {
		for (Cell cell : cells) {
			if (cell.block() == block && cell.y() + CELL_SIZE <= paletteBottom() && cell.y() >= 0) {
				return new double[] {cell.x() + CELL_SIZE / 2.0, cell.y() + CELL_SIZE / 2.0};
			}
		}
		return null;
	}

	/** Centre d'un emplacement de la barre d'action (tests client). */
	public double[] toolbarSlotCenter(int slot) {
		return new double[] {toolbarCellX(slot) + CELL_SIZE / 2.0, toolbarCellY() + CELL_SIZE / 2.0};
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		if (press != null) {
			press.track(mouseX, mouseY);
		}
		boolean dragging = press != null && press.dragging;
		// Palette, rognée au-dessus de la barre d'action (elle défile dessous à forte échelle d'interface).
		graphics.enableScissor(0, 0, width, paletteBottom());
		graphics.fill(left, top, left + panelWidth, top + panelHeight, PANEL);
		graphics.outline(left, top, panelWidth, panelHeight, EDGE);
		graphics.fill(left + 1, top + 1, left + panelWidth - 1, top + 13, PANEL_INSET);
		graphics.fill(left + 1, top + 13, left + panelWidth - 1, top + 14, AMBER_DIM);
		graphics.fill(left + 1, top + 1, left + 3, top + 13, AMBER);
		graphics.text(font, title, left + 7, top + 3, AMBER, false);
		for (Row row : rows) {
			graphics.text(font, row.label(), left + PADDING, row.y() + 6, LABEL, false);
		}
		Block selected = minecraft == null || minecraft.player == null ? null : ConstructionToolItem.selectedBlock(minecraft.player.getItemInHand(hand));
		Cell hovered = cellAt(mouseX, mouseY);
		hoveredCell = hovered;
		for (Cell cell : cells) {
			graphics.fill(cell.x() + 1, cell.y() + 1, cell.x() + CELL_SIZE - 1, cell.y() + CELL_SIZE - 1, cell.variant() ? VARIANT_CELL : CELL);
			boolean highlighted = cell.block() == selected || cell.groupLeader() && cell.block() == expanded;
			graphics.outline(cell.x(), cell.y(), CELL_SIZE, CELL_SIZE, highlighted ? AMBER : CELL_EDGE);
			graphics.item(new ItemStack(cell.block()), cell.x() + 2, cell.y() + 2);
			if (cell.groupLeader()) {
				// Marque des têtes de groupe : coin ambre en bas à droite (des formes se déplient dessous).
				int x1 = cell.x() + CELL_SIZE - 2;
				int y1 = cell.y() + CELL_SIZE - 2;
				for (int i = 0; i < 4; i++) {
					graphics.fill(x1 - 4 + i, y1 - 1 - i, x1, y1 - i, AMBER);
				}
			}
			if (cell == hovered && !dragging) {
				graphics.fill(cell.x() + 1, cell.y() + 1, cell.x() + CELL_SIZE - 1, cell.y() + CELL_SIZE - 1, HOVER);
			}
		}
		int hintY = top + panelHeight - 12;
		if (expanded != null && !ConstructionDefinitions.variants(expanded).isEmpty()) {
			graphics.text(font, ConstructionRotation.paletteHint(), left + PADDING, hintY - 12, AMBER, false);
		}
		graphics.text(font, Component.translatable("gui.spacecraft.palette.hint"), left + PADDING, hintY, LABEL, false);
		graphics.disableScissor();

		int hoveredSlot = extractToolbar(graphics, mouseX, mouseY, dragging);
		if (dragging) {
			// Bloc glissé sous la souris, par-dessus tout.
			graphics.item(new ItemStack(press.block), mouseX - 8, mouseY - 8);
		} else if (hovered != null) {
			graphics.setTooltipForNextFrame(font, tooltip(hovered), Optional.empty(), mouseX, mouseY);
		} else if (hoveredSlot >= 0) {
			List<Component> lines = toolbarTooltip(hoveredSlot);
			if (!lines.isEmpty()) {
				graphics.setTooltipForNextFrame(font, lines, Optional.empty(), mouseX, mouseY);
			}
		}
	}

	/**
	 * Barre d'action, fixe en bas : les 9 emplacements tels que le serveur les a rendus (raccourcis en clair avec leur repère,
	 * vrais objets grisés), l'emplacement visé par un glisser en ambre, et la ligne d'aide (ou l'avertissement « il faut un
	 * outil » en survie). Renvoie l'emplacement survolé, ou −1.
	 */
	private int extractToolbar(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean dragging) {
		LocalPlayer player = minecraft == null ? null : minecraft.player;
		if (player == null) {
			return -1;
		}
		Inventory inventory = player.getInventory();
		graphics.fill(left, toolbarTop, left + panelWidth, toolbarTop + TOOLBAR_HEIGHT, PANEL);
		graphics.outline(left, toolbarTop, panelWidth, TOOLBAR_HEIGHT, EDGE);
		graphics.fill(left + 1, toolbarTop + 1, left + 3, toolbarTop + TOOLBAR_HEIGHT - 1, AMBER);
		int cellY = toolbarCellY();
		graphics.text(font, Component.translatable("gui.spacecraft.palette.toolbar"), left + PADDING, cellY + 6, LABEL, false);
		int hoveredSlot = toolbarSlotAt(mouseX, mouseY);
		for (int slot = 0; slot < ConstructionShortcuts.SLOTS; slot++) {
			int x = toolbarCellX(slot);
			ItemStack stack = inventory.getItem(slot);
			boolean shortcut = ConstructionShortcuts.isShortcut(stack);
			boolean lifted = dragging && press.fromSlot == slot;
			graphics.fill(x + 1, cellY + 1, x + CELL_SIZE - 1, cellY + CELL_SIZE - 1, CELL);
			int edge = dragging && slot == hoveredSlot ? AMBER : slot == inventory.getSelectedSlot() ? SELECTED_EDGE : CELL_EDGE;
			graphics.outline(x, cellY, CELL_SIZE, CELL_SIZE, edge);
			if (!stack.isEmpty() && !lifted) {
				graphics.item(stack, x + 2, cellY + 2);
				graphics.itemDecorations(font, stack, x + 2, cellY + 2);
				if (!shortcut) {
					graphics.fill(x + 1, cellY + 1, x + CELL_SIZE - 1, cellY + CELL_SIZE - 1, REAL_ITEM_VEIL);
				}
			}
			if (slot == hoveredSlot && !dragging && shortcut) {
				graphics.fill(x + 1, cellY + 1, x + CELL_SIZE - 1, cellY + CELL_SIZE - 1, HOVER);
			}
		}
		boolean needTool = !player.hasInfiniteMaterials() && !ConstructionShortcuts.hasRealTool(player);
		graphics.text(font, Component.translatable(needTool ? "gui.spacecraft.palette.toolbar.need_tool" : "gui.spacecraft.palette.toolbar.hint"),
			left + PADDING, cellY + CELL_SIZE + 3, needTool ? WARN : LABEL, false);
		return hoveredSlot;
	}

	/** Infobulle d'un emplacement de la barre : nom, puis ce qu'on peut en faire d'ici. */
	private List<Component> toolbarTooltip(int slot) {
		if (minecraft == null || minecraft.player == null) {
			return List.of();
		}
		ItemStack stack = minecraft.player.getInventory().getItem(slot);
		if (stack.isEmpty()) {
			return List.of();
		}
		boolean shortcut = ConstructionShortcuts.isShortcut(stack);
		return List.of(stack.getHoverName().copy().withStyle(shortcut ? ChatFormatting.GOLD : ChatFormatting.WHITE),
			Component.translatable(shortcut ? "gui.spacecraft.palette.toolbar.shortcut" : "gui.spacecraft.palette.toolbar.item")
				.withStyle(ChatFormatting.GRAY));
	}

	/** Lignes de l'infobulle de {@code block}, ou null s'il n'a pas de case montrée (tests). */
	public @Nullable List<Component> tooltipOf(Block block) {
		for (Cell cell : cells) {
			if (cell.block() == block) {
				return tooltip(cell);
			}
		}
		return null;
	}

	/**
	 * Nom, description (phrase coupée à {@value #DESCRIPTION_WIDTH} pixels, si elle est traduite ; en italique gris, pour la distinguer
	 * du temps de soudure, gris lui aussi), poids du bloc entier, puissance maximale fournie ({@link PowerRatings}), temps de soudure, seuil de fonctionnement, composants dans l'ordre de montage (groupes
	 * identiques réunis).
	 */
	private List<Component> tooltip(Cell cell) {
		ConstructionDefinition def = cell.definition();
		List<Component> lines = new ArrayList<>();
		lines.add(cell.block().getName().copy().withStyle(ChatFormatting.GOLD));
		String descriptionKey = ConstructionDefinitions.descriptionKey(cell.block());
		if (Language.getInstance().has(descriptionKey)) {
			for (FormattedText part : font.getSplitter().splitLines(Component.translatable(descriptionKey), DESCRIPTION_WIDTH, Style.EMPTY)) {
				lines.add(Component.literal(part.getString()).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
			}
		}
		lines.add(Component.translatable("gui.spacecraft.palette.mass", MassFormat.kilograms(BlockMass.whole(cell.block())))
			.withStyle(ChatFormatting.GRAY));
		double output = PowerRatings.maxOutputMW(cell.block());
		if (output > 0.0) {
			String key = cell.block() instanceof BatteryBlock ? "gui.spacecraft.palette.discharge" : "gui.spacecraft.palette.output";
			lines.add(Component.translatable(key, PowerFormat.megawatts(output)).withStyle(ChatFormatting.AQUA));
		}
		lines.add(Component.translatable("gui.spacecraft.palette.weld_time", String.format(Locale.ROOT, "%.1f", def.buildSeconds()))
			.withStyle(ChatFormatting.GRAY));
		lines.add(Component.translatable("gui.spacecraft.palette.critical", PowerFormat.percent(def.criticalIntegrity() / def.maxIntegrity()))
			.withStyle(ChatFormatting.GRAY));
		List<Item> seen = new ArrayList<>();
		for (int i = 0; i < def.unitCount(); i++) {
			if (!seen.contains(def.unit(i))) {
				seen.add(def.unit(i));
				lines.add(Component.literal(def.totalOf(def.unit(i)) + " × ").append(Component.translatable(def.unit(i).getDescriptionId()))
					.withStyle(ChatFormatting.WHITE));
			}
		}
		if (cell.groupLeader()) {
			lines.add(Component.translatable("gui.spacecraft.palette.shapes").withStyle(ChatFormatting.YELLOW));
		}
		return lines;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.button() == 0) {
			// L'action part au relâchement : un appui suivi d'un déplacement est un glisser, sinon un clic.
			Cell cell = cellAt(event.x(), event.y());
			if (cell != null) {
				press = new Press(cell.block(), cell, -1, event.x(), event.y());
				return true;
			}
			int slot = toolbarSlotAt(event.x(), event.y());
			if (slot >= 0) {
				Block block = shortcutBlock(slot);
				if (block != null) {
					press = new Press(block, null, slot, event.x(), event.y());
				}
				return true;
			}
		} else if (event.button() == 1) {
			int slot = toolbarSlotAt(event.x(), event.y());
			if (slot >= 0) {
				if (shortcutBlock(slot) != null) {
					ConstructionClient.sendShortcut(ConstructionShortcutPayload.remove(slot));
				}
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (press != null && event.button() == 0) {
			press.track(event.x(), event.y());
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		Press released = press;
		if (released == null || event.button() != 0) {
			return super.mouseReleased(event);
		}
		press = null;
		released.track(event.x(), event.y());
		int target = toolbarSlotAt(event.x(), event.y());
		if (released.dragging) {
			if (released.fromSlot < 0) {
				// Bloc de la palette lâché sur un emplacement : raccourci (un lâcher ailleurs ne fait rien).
				if (target >= 0) {
					createShortcut(target, released.block);
				}
			} else if (target < 0) {
				// Raccourci lâché hors de la barre : supprimé.
				ConstructionClient.sendShortcut(ConstructionShortcutPayload.remove(released.fromSlot));
			} else if (target != released.fromSlot) {
				ConstructionClient.sendShortcut(ConstructionShortcutPayload.move(released.fromSlot, target));
			}
			return true;
		}
		Cell cell = released.cell;
		if (cell != null && cell.contains(event.x(), event.y())) {
			if (cell.groupLeader()) {
				// Tête de groupe : sélection et dépliage (ou repliage) de ses formes, la palette reste ouverte.
				select(cell.block(), false);
				expanded = expanded == cell.block() ? null : cell.block();
				layout();
			} else {
				select(cell.block(), true);
			}
		}
		return true;
	}

	/** Demande de raccourci du bloc dans l'emplacement, sauf si ce raccourci y est déjà (demande sans effet, débit épargné). */
	private void createShortcut(int slot, Block block) {
		if (shortcutBlock(slot) != block) {
			ConstructionClient.sendShortcut(ConstructionShortcutPayload.create(slot, BuiltInRegistries.BLOCK.getKey(block)));
		}
	}

	/** Bloc du raccourci de l'emplacement de la barre, ou null (vide, vrai objet, bloc invalide). */
	private @Nullable Block shortcutBlock(int slot) {
		if (minecraft == null || minecraft.player == null) {
			return null;
		}
		ItemStack stack = minecraft.player.getInventory().getItem(slot);
		return ConstructionShortcuts.isShortcut(stack) ? ConstructionToolItem.selectedBlock(stack) : null;
	}

	/**
	 * Sélection envoyée au serveur, en gardant l'orientation imposée si elle est permise au nouveau bloc
	 * ({@link ConstructionToolItem#carried} : face et roulis entre blocs à face et roulis, face seule sinon).
	 */
	private void select(Block block, boolean close) {
		ConstructionSelection current = minecraft == null || minecraft.player == null ? null
			: ConstructionToolItem.selection(minecraft.player.getItemInHand(hand));
		ConstructionSelection carried = ConstructionToolItem.carried(current, block);
		ConstructionClient.select(hand, block, carried.facing(), carried.orientation());
		playClick();
		if (close) {
			onClose();
		}
	}

	private void playClick() {
		if (minecraft != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (maxScroll > 0 && scrollY != 0.0) {
			scroll = Math.clamp(scroll - (int) Math.round(scrollY * (CELL_SIZE + 2)), 0, maxScroll);
			layout();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (ModKeyMappings.CONSTRUCTION_PALETTE.matches(event)) {
			onClose();
			return true;
		}
		boolean repeat = !heldKeys.add(event.key());
		if (minecraft != null) {
			// Touche 1 à 9 sur un bloc survolé : raccourci dans cet emplacement (comme la barre d'outils de Space Engineers). Une
			// répétition du clavier (touche tenue) est avalée sans rien envoyer.
			for (int slot = 0; slot < ConstructionShortcuts.SLOTS; slot++) {
				if (minecraft.options.keyHotbarSlots[slot].matches(event)) {
					if (!repeat && hoveredCell != null && press == null) {
						createShortcut(slot, hoveredCell.block());
					}
					return true;
				}
			}
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		heldKeys.remove(event.key());
		return super.keyReleased(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
