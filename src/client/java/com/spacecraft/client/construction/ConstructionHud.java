package com.spacecraft.client.construction;

import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.projection.ProjectionTargeting;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.GrinderItem;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionState;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * HUD de construction (P4_DESIGN §8.1), à droite du réticule, visible avec une soudeuse, une meuleuse ou l'outil de
 * construction en main. Même famille visuelle que le HUD du pilote (panneau acier, accents ambre), compact : il reste
 * au-dessus du message de barre d'action et de la barre rapide, même dans une petite fenêtre.
 * <ul>
 *   <li>Soudeuse et meuleuse : bloc visé et palier, barre d'intégrité avec le repère du seuil critique (vert au-dessus,
 *       orange en dessous, rouge si endommagé), composants {@code monté/total} et nombre en inventaire ; la prochaine unité
 *       requise est surlignée, un composant qui manque est en rouge. À la meuleuse : unités récupérables.</li>
 *   <li>Outil de construction : bloc sélectionné, orientation imposée, coût complet avec l'inventaire, disponibilité de la
 *       première unité ; pour un bloc orientable, légende de la rotation à la Space Engineers (ARMOR_SHAPES_DESIGN) : par axe, sa
 *       couleur (celle du repère dessiné autour de l'aperçu), son nom et ses touches « + » (sens de la flèche) et « − », libellés
 *       des touches réellement liées ; un axe sans effet sur le bloc est grisé.</li>
 * </ul>
 * Le détail vient de {@link ClientConstructionInfo} ; un bloc complet s'affiche sans attendre (100 %).
 */
public final class ConstructionHud implements HudElement {
	private static final int PANEL = 0xC82B3036;
	private static final int PANEL_INSET = 0xD822262B;
	private static final int EDGE = 0xFF59616B;
	private static final int AMBER = 0xFFFFB000;
	private static final int AMBER_DIM = 0xFF7A5A12;
	private static final int HIGHLIGHT = 0x607A5A12;
	private static final int LABEL = 0xFF8D97A1;
	private static final int TEXT = 0xFFDCE1E6;
	private static final int GOOD = 0xFF7BCB6A;
	private static final int WARN = 0xFFF0A030;
	private static final int BAD = 0xFFE5583F;
	private static final int TRACK = 0xFF15181B;
	/** Axe sans effet sur le bloc affiché (légende). */

	/** Largeur minimale ; le panneau s'élargit pour ses textes, dans la place libre à droite du réticule ({@link #width}). */
	private static final int WIDTH = 170;
	private static final int PADDING = 4;
	private static final int HEADER = 12;
	private static final int LINE = 10;
	/** Hauteur d'une ligne de composant (icône réduite à 10 px). */
	private static final int ROW = 11;
	private static final float ICON_SCALE = 0.625F;
	/** Décalage du panneau à droite du réticule (pixels à l'échelle de Minecraft, {@link ModUiScale#minecraftPixels}). */
	private static final int CROSSHAIR_GAP = 14;
	/** Espace réservé en bas : barre rapide, jauges et message de barre d'action (pixels à l'échelle de Minecraft). */
	private static final int BOTTOM_RESERVE = 72;
	/** Colonne de l'inventaire, à droite du compte {@code monté/total}. */
	private static final int INVENTORY_COLUMN = 42;
	/** Bandeau : place prise autour du titre et de l'étiquette. */
	private static final int TITLE_MARGIN = 14;
	/** Place de l'icône à gauche d'un nom. */
	private static final int ICON = 13;
	/** Marge entre le panneau et le bord droit de l'écran. */
	private static final int EDGE_MARGIN = 4;
	/** Un nom de bloc trop long pour la place libre passe sur deux lignes. */
	private static final int NAME_LINES = 2;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.gui.hud.isHidden() || minecraft.gui.screen() != null) {
			return;
		}
		ItemStack held = player.getMainHandItem();
		if (held.getItem() instanceof WelderItem || held.getItem() instanceof GrinderItem) {
			ConstructionClient.Aim aim = ConstructionClient.aim(minecraft);
			// Case projetée visée (P9, lot 5) : c'est elle que vise l'outil ; son panneau est celui des projections.
			if (aim != null && Constructible.is(aim.state()) && ProjectionTargeting.current() == null) {
				targetPanel(graphics, minecraft.font, player, aim, held.getItem() instanceof GrinderItem);
			}
		} else if (held.getItem() instanceof ConstructionToolItem) {
			selectionPanel(graphics, minecraft.font, player, held);
		}
	}

	// --- Soudeuse et meuleuse -----------------------------------------------------------------------

	private static void targetPanel(GuiGraphicsExtractor graphics, Font font, LocalPlayer player, ConstructionClient.Aim aim, boolean grinding) {
		BlockState state = aim.state();
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null) {
			return;
		}
		BuildStage stage = BuildStage.of(state);
		ConstructionState current = stage == BuildStage.COMPLETE ? ConstructionRules.full(def) : ClientConstructionInfo.get(aim.shipId(), aim.pos());
		List<Item> items = distinctItems(def);
		int x0 = graphics.guiWidth() / 2 + ModUiScale.minecraftPixels(CROSSHAIR_GAP);
		Component name = state.getBlock().getName();
		Component tag = Component.translatable("stage.spacecraft." + stage.getSerializedName());
		int width = width(graphics, x0, Math.max(TITLE_MARGIN + font.width(name) + font.width(tag), itemsWidth(font, def, items, !grinding)));
		List<FormattedCharSequence> title = nameLines(font, name, width - TITLE_MARGIN - font.width(tag));
		int header = HEADER + (title.size() - 1) * LINE;
		int fixed = header + PADDING + LINE + LINE + LINE + PADDING;
		int rows = Math.min(items.size(), maxRows(graphics, fixed));
		int height = fixed + rows * ROW;
		int y0 = top(graphics, height);
		frame(graphics, font, x0, y0, width, height, title, tag, stageColor(stage));
		int y = y0 + header + PADDING;
		if (current == null) {
			graphics.text(font, Component.translatable("hud.spacecraft.construction.waiting"), x0 + PADDING, y, LABEL, false);
			return;
		}
		float ratio = current.integrity() / def.maxIntegrity();
		float critical = def.criticalIntegrity() / def.maxIntegrity();
		boolean functional = ConstructionRules.isFunctional(def, current, stage);
		int barColor = stage == BuildStage.DAMAGED ? BAD : functional ? GOOD : WARN;
		integrityBar(graphics, x0 + PADDING, y + 1, width - 50, ratio, critical, barColor);
		String percent = PowerFormat.percent(ratio);
		graphics.text(font, percent, x0 + width - PADDING - font.width(percent), y, TEXT, false);
		y += LINE;
		Component status = functional ? Component.translatable("hud.spacecraft.construction.functional")
			: Component.translatable("hud.spacecraft.construction.not_functional", PowerFormat.percent(critical));
		graphics.text(font, status, x0 + PADDING, y, functional ? GOOD : WARN, false);
		y += LINE;
		graphics.text(font, Component.translatable(grinding ? "hud.spacecraft.construction.recoverable" : "hud.spacecraft.construction.components"),
			x0 + PADDING, y, LABEL, false);
		y += LINE;
		Item next = !grinding && current.mounted() < def.unitCount() ? def.unit(current.mounted()) : null;
		for (int index = 0; index < rows; index++) {
			Item item = items.get(index);
			int mounted = def.mountedOf(item, current.mounted());
			int total = def.totalOf(item);
			if (item == next) {
				graphics.fill(x0 + 1, y - 1, x0 + width - 1, y + ROW - 1, HIGHLIGHT);
			}
			String count = grinding ? String.valueOf(mounted) : mounted + "/" + total;
			itemRow(graphics, font, item, count, mounted == total ? GOOD : TEXT, x0, y, width);
			if (!grinding) {
				int inventory = player.getInventory().countItem(item);
				boolean lacking = inventory < total - mounted && !player.hasInfiniteMaterials();
				String inv = String.valueOf(inventory);
				graphics.text(font, inv, x0 + width - PADDING - font.width(inv), y + 1, lacking ? BAD : LABEL, false);
			}
			y += ROW;
		}
	}

	// --- Outil de construction ----------------------------------------------------------------------

	private static void selectionPanel(GuiGraphicsExtractor graphics, Font font, LocalPlayer player, ItemStack held) {
		Block block = ConstructionToolItem.selectedBlock(ConstructionClient.effectiveSelection(held));
		ConstructionDefinition def = block == null ? null : ConstructionDefinitions.get(block);
		int x0 = graphics.guiWidth() / 2 + ModUiScale.minecraftPixels(CROSSHAIR_GAP);
		// Outil ou raccourci de construction (barre d'action) : même panneau, titre de l'objet tenu.
		Component title = Component.translatable(held.getItem().getDescriptionId());
		if (block == null || def == null) {
			int height = HEADER + PADDING + LINE + LINE + PADDING;
			int y0 = top(graphics, height);
			frame(graphics, font, x0, y0, WIDTH, height, nameLines(font, title, WIDTH - TITLE_MARGIN), Component.empty(), LABEL);
			graphics.text(font, Component.translatable("hud.spacecraft.construction.no_selection"), x0 + PADDING, y0 + HEADER + PADDING, WARN, false);
			graphics.text(font, Component.translatable("hud.spacecraft.construction.hint", ModKeyMappings.CONSTRUCTION_PALETTE.getTranslatedKeyMessage()),
				x0 + PADDING, y0 + HEADER + PADDING + LINE, LABEL, false);
			return;
		}
		// Sélection en attente comprise : l'orientation demandée s'affiche sans attendre le serveur.
		ConstructionSelection selection = ConstructionClient.effectiveSelection(held);
		Optional<Direction> facing = selection == null ? Optional.empty() : selection.facing();
		ConstructionRotation.Kind kind = ConstructionRotation.kind(block);
		// Bloc orientable : ligne d'aide avec les touches réelles (« Retour arrière : auto · G : palette ») ; le panneau s'élargit pour elle.
		Component hint = kind == ConstructionRotation.Kind.NONE
			? Component.translatable("hud.spacecraft.construction.hint", ModKeyMappings.CONSTRUCTION_PALETTE.getTranslatedKeyMessage())
			: Component.translatable("hud.spacecraft.construction.hint.rotation", ModKeyMappings.ROTATE_AUTO.getTranslatedKeyMessage(),
				ModKeyMappings.CONSTRUCTION_PALETTE.getTranslatedKeyMessage());
		// Ligne d'orientation d'un bloc à 24 orientations (« Face avant : ouest, rotation 3 ») : le panneau s'élargit aussi pour elle.
		Component orientationLine = kind == ConstructionRotation.Kind.SHAPE ? shapeOrientationLine(block, selection) : null;
		Component ready = Component.translatable("hud.spacecraft.construction.ready", Component.translatable(def.unit(0).getDescriptionId()));
		List<Item> items = distinctItems(def);
		int lines = Math.max(font.width(ready), Math.max(font.width(hint), orientationLine == null ? 0 : font.width(orientationLine)));
		int width = width(graphics, x0, Math.max(PADDING + Math.max(lines, ICON + font.width(block.getName())) + PADDING, itemsWidth(font, def, items, false)));
		List<FormattedCharSequence> name = nameLines(font, block.getName(), width - PADDING - ICON - PADDING);
		int fixed = HEADER + PADDING + ROW + (name.size() - 1) * LINE + LINE + LINE + LINE + PADDING
			+ (kind == ConstructionRotation.Kind.NONE ? 0 : LINE);
		int rows = Math.min(items.size(), maxRows(graphics, fixed));
		int height = fixed + rows * ROW;
		int y0 = top(graphics, height);
		frame(graphics, font, x0, y0, width, height, nameLines(font, title, width - TITLE_MARGIN), Component.empty(), LABEL);
		int y = y0 + HEADER + PADDING;
		icon(graphics, block.asItem(), x0 + PADDING, y);
		for (FormattedCharSequence line : name) {
			graphics.text(font, line, x0 + PADDING + ICON, y + 1, AMBER, false);
			y += LINE;
		}
		y += ROW - LINE;
		if (orientationLine != null) {
			graphics.text(font, orientationLine, x0 + PADDING, y, TEXT, false);
			y += LINE;
		} else if (kind == ConstructionRotation.Kind.FACING) {
			graphics.text(font, Component.translatable("hud.spacecraft.construction.facing", Component.translatable(ConstructionToolItem.facingKey(facing))),
				x0 + PADDING, y, TEXT, false);
			y += LINE;
		}
		graphics.text(font, Component.translatable("hud.spacecraft.construction.cost"), x0 + PADDING, y, LABEL, false);
		y += LINE;
		for (int index = 0; index < rows; index++) {
			Item item = items.get(index);
			int total = def.totalOf(item);
			int inventory = player.getInventory().countItem(item);
			itemRow(graphics, font, item, "×" + total, TEXT, x0, y, width);
			String inv = String.valueOf(inventory);
			graphics.text(font, inv, x0 + width - PADDING - font.width(inv), y + 1,
				inventory >= total || player.hasInfiniteMaterials() ? LABEL : WARN, false);
			y += ROW;
		}
		Item first = def.unit(0);
		boolean inHand = player.hasInfiniteMaterials() || player.getInventory().countItem(first) > 0;
		graphics.text(font, ready, x0 + PADDING, y, inHand ? GOOD : BAD, false);
		y += LINE;
		graphics.text(font, hint, x0 + PADDING, y, LABEL, false);
	}

	// --- Dessin ---------------------------------------------------------------------------------------

	/**
	 * Ligne d'orientation d'un bloc à 24 orientations. Bloc à face et roulis : face et rotation imposées (« Face avant : haut,
	 * rotation 2 », touches de rotation), face seule (sélection d'avant le roulis : roulis de la pose automatique), ou « auto ».
	 * Autre bloc (forme d'armure, porte de hangar, bloc à empreinte, panneau solaire) : orientation imposée ou « auto ».
	 */
	private static Component shapeOrientationLine(Block block, @Nullable ConstructionSelection selection) {
		Optional<ShapeOrientation> orientation = selection == null ? Optional.empty() : selection.orientation();
		Optional<Direction> facing = selection == null ? Optional.empty() : selection.facing();
		if (block instanceof FacingRollBlock) {
			if (orientation.isPresent()) {
				return Component.translatable("hud.spacecraft.construction.facing_roll",
					Component.translatable(ConstructionToolItem.facingKey(Optional.of(orientation.get().north()))), FacingRoll.roll(orientation.get()));
			}
			if (facing.isPresent()) {
				return Component.translatable("hud.spacecraft.construction.facing", Component.translatable(ConstructionToolItem.facingKey(facing)));
			}
		}
		boolean forced = orientation.isPresent() || facing.isPresent();
		return Component.translatable("hud.spacecraft.construction.orientation",
			Component.translatable(forced ? "hud.spacecraft.construction.orientation.forced" : ConstructionToolItem.facingKey(Optional.empty())));
	}

	/** Lignes de composants qui tiennent au-dessus de la réserve du bas (au moins une). */
	private static int maxRows(GuiGraphicsExtractor graphics, int fixedHeight) {
		return Math.max(1, (graphics.guiHeight() - ModUiScale.minecraftPixels(BOTTOM_RESERVE) - 4 - fixedHeight) / ROW);
	}

	/** Haut du panneau : centré sur le réticule, remonté si nécessaire pour laisser libre le bas de l'écran. */
	private static int top(GuiGraphicsExtractor graphics, int height) {
		int centered = graphics.guiHeight() / 2 - height / 2;
		return Math.max(4, Math.min(centered, graphics.guiHeight() - ModUiScale.minecraftPixels(BOTTOM_RESERVE) - height));
	}

	/** Icône d'objet réduite (10 px). */
	private static void icon(GuiGraphicsExtractor graphics, Item item, int x, int y) {
		graphics.pose().pushMatrix();
		graphics.pose().translate(x, y);
		graphics.pose().scale(ICON_SCALE, ICON_SCALE);
		graphics.item(new ItemStack(item), 0, 0);
		graphics.pose().popMatrix();
	}

	/** Largeur du panneau posé en {@code x0} : celle de son contenu, dans la place libre jusqu'au bord de l'écran, {@link #WIDTH} au moins. */
	private static int width(GuiGraphicsExtractor graphics, int x0, int content) {
		return Math.max(WIDTH, Math.min(content, graphics.guiWidth() - EDGE_MARGIN - x0));
	}

	/** Largeur qu'il faut aux lignes de composants, comptes les plus longs compris : elle ne bouge pas pendant la soudure. */
	private static int itemsWidth(Font font, ConstructionDefinition def, List<Item> items, boolean mounted) {
		int widest = 0;
		for (Item item : items) {
			int total = def.totalOf(item);
			widest = Math.max(widest, font.width(Component.translatable(item.getDescriptionId())) + font.width(mounted ? total + "/" + total : "×" + total));
		}
		return PADDING + ICON + widest + PADDING + INVENTORY_COLUMN;
	}

	/** Nom sur une ligne, ou deux s'il ne tient pas dans {@code width}. */
	private static List<FormattedCharSequence> nameLines(Font font, Component name, int width) {
		List<FormattedCharSequence> lines = font.split(name, width);
		return lines.size() > NAME_LINES ? lines.subList(0, NAME_LINES) : lines;
	}

	/** Ligne d'un composant : icône, nom et compte ; le nom s'arrête avant le compte. */
	private static void itemRow(GuiGraphicsExtractor graphics, Font font, Item item, String count, int countColor, int x0, int y, int width) {
		icon(graphics, item, x0 + PADDING, y);
		int countLeft = x0 + width - INVENTORY_COLUMN - font.width(count);
		int nameLeft = x0 + PADDING + ICON;
		graphics.text(font, LogicUi.trim(font, Component.translatable(item.getDescriptionId()).getString(), countLeft - PADDING - nameLeft), nameLeft, y + 1,
			TEXT, false);
		graphics.text(font, count, countLeft, y + 1, countColor, false);
	}

	/** Panneau avec bandeau de titre (titre à gauche en ambre, étiquette à droite). */
	private static void frame(GuiGraphicsExtractor graphics, Font font, int x0, int y0, int width, int height, List<FormattedCharSequence> title,
		Component tag, int tagColor) {
		int header = HEADER + (title.size() - 1) * LINE;
		graphics.fill(x0, y0, x0 + width, y0 + height, PANEL);
		graphics.outline(x0, y0, width, height, EDGE);
		graphics.fill(x0 + 1, y0 + 1, x0 + width - 1, y0 + header, PANEL_INSET);
		graphics.fill(x0 + 1, y0 + header, x0 + width - 1, y0 + header + 1, AMBER_DIM);
		graphics.fill(x0 + 1, y0 + 1, x0 + 3, y0 + header, AMBER);
		for (int line = 0; line < title.size(); line++) {
			graphics.text(font, title.get(line), x0 + 6, y0 + 3 + line * LINE, AMBER, false);
		}
		graphics.text(font, tag, x0 + width - PADDING - font.width(tag), y0 + 3, tagColor, false);
	}

	/** Barre d'intégrité avec le repère du seuil critique. */
	private static void integrityBar(GuiGraphicsExtractor graphics, int x, int y, int width, float ratio, float critical, int color) {
		graphics.fill(x, y, x + width, y + 5, TRACK);
		int filled = Math.round(width * Math.clamp(ratio, 0.0F, 1.0F));
		if (filled > 0) {
			graphics.fill(x, y, x + filled, y + 5, color);
		}
		int mark = x + Math.round(width * Math.clamp(critical, 0.0F, 1.0F));
		graphics.fill(mark, y - 2, mark + 1, y + 7, TEXT);
	}

	private static int stageColor(BuildStage stage) {
		return switch (stage) {
			case COMPLETE -> GOOD;
			case PARTIAL -> AMBER;
			case DAMAGED -> BAD;
			case FRAME -> LABEL;
		};
	}

	/** Objets de la liste, dans l'ordre de leur première apparition. */
	private static List<Item> distinctItems(ConstructionDefinition def) {
		List<Item> items = new ArrayList<>();
		for (int i = 0; i < def.unitCount(); i++) {
			if (!items.contains(def.unit(i))) {
				items.add(def.unit(i));
			}
		}
		return items;
	}
}
