package com.spacecraft.client.preview;

import com.spacecraft.blueprint.composition.BlockRole;
import com.spacecraft.blueprint.composition.BlueprintComposition;
import com.spacecraft.blueprint.preview.CompositionGrid;
import com.spacecraft.blueprint.preview.PreviewLayout;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.SESound;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import org.joml.Matrix3x2fStack;
import org.jspecify.annotations.Nullable;

/**
 * Composition du plan dans le panneau d'aperçu (P9_DESIGN §9.9, composition) : dessin de la bande des rôles sous la vue, du
 * bouton bascule de l'en-tête et de la grille qui remplace la vue 3D. Les clics et la molette passent par {@link PreviewPanel},
 * qui garde ses règles (appuis avalés, relâchement du même bouton avalé) ; la géométrie de la grille est {@link CompositionGrid}.
 *
 * <p><b>Bande.</b> Une case de {@value CompositionGrid#SLOT} px par rôle présent, dans l'ordre des rôles : icône du bloc
 * représentatif, nombre de blocs en surimpression comme une pile (en demi-taille dès 100, abrégé au-delà de 9 999 : « 12k »),
 * infobulle « rôle : n blocs ».
 * S'il y a plus de rôles que de cases, la dernière case dit « +n » et son infobulle liste les rôles cachés (les derniers dans
 * l'ordre d'affichage, les moins parlants).
 *
 * <p><b>Grille.</b> Cases de coffre sur le fond du panneau, un bloc par case, triés par rôle puis par nombre ; infobulle : nom
 * du bloc, rôle, nombre exact ; barre de défilement à droite quand tout ne tient pas. Un bloc sans objet (eau, feu…) s'affiche
 * comme un « ? ».
 */
public final class CompositionView {
	/** Côté du bouton bascule, à droite de l'en-tête. */
	public static final int BUTTON = 18;
	/** Cases de coffre : bords (ombre en haut à gauche, lumière en bas à droite), fond, fond survolé. */
	static final int SLOT_SHADOW = 0xFF373737;
	static final int SLOT_LIGHT = 0xFFFFFFFF;
	static final int SLOT_FILL = 0xFF8B8B8B;
	static final int SLOT_HOVER = 0xFFC5C5C5;
	static final int SCROLL_TRACK = 0xFF8B8B8B;
	static final int SCROLL_THUMB = 0xFF555555;
	static final int COUNT = 0xFFFFFFFF;

	/**
	 * Infobulle de l'image en cours (survol de la bande, du bouton ou de la grille), dessinée par {@link #drawTooltip} à la fin du
	 * panneau. Pas d'infobulle différée du jeu ({@code setTooltipForNextFrame}) : le panneau se dessine après que l'écran a déjà
	 * vidé les siennes, elle serait perdue. Fil du client.
	 */
	private static @Nullable List<Component> tooltip;

	/** Icônes des blocs et du bouton (pile d'un objet), gardées jusqu'à la déconnexion. */
	private static final Map<ItemLike, ItemStack> ICONS = new IdentityHashMap<>();

	private CompositionView() {
	}

	static void clear() {
		ICONS.clear();
		tooltip = null;
	}

	/** Début d'une image du panneau : aucune infobulle. */
	static void beginFrame() {
		tooltip = null;
	}

	private static void tooltip(List<Component> lines) {
		tooltip = lines;
	}

	/** Fin d'une image du panneau : infobulle de la composition, s'il y en a une, par-dessus tout (comme celles du jeu). */
	static void drawTooltip(GuiGraphicsExtractor graphics, Font font, int mouseX, int mouseY) {
		List<Component> lines = tooltip;
		tooltip = null;
		if (lines == null || lines.isEmpty()) {
			return;
		}
		graphics.nextStratum();
		graphics.tooltip(font, lines.stream().map(Component::getVisualOrderText).map(ClientTooltipComponent::create).toList(), mouseX, mouseY,
			DefaultTooltipPositioner.INSTANCE, null);
	}

	// --- Bouton --------------------------------------------------------------------------------------------

	/** Bord gauche du bouton bascule. */
	public static int buttonX(PreviewLayout layout) {
		return layout.x() + layout.width() - PreviewLayout.PADDING - BUTTON;
	}

	/** Bord haut du bouton bascule. */
	public static int buttonY(PreviewLayout layout) {
		return layout.y() + (PreviewLayout.HEADER - BUTTON) / 2 + 1;
	}

	public static boolean inButton(PreviewLayout layout, double mouseX, double mouseY) {
		int x = buttonX(layout);
		int y = buttonY(layout);
		return mouseX >= x && mouseX < x + BUTTON && mouseY >= y && mouseY < y + BUTTON;
	}

	/** Bouton bascule : en relief pour la vue 3D, enfoncé (comme une case) quand la grille est affichée ; infobulle au survol. */
	static void button(GuiGraphicsExtractor graphics, Font font, PreviewLayout layout, boolean gridShown, int mouseX, int mouseY) {
		int x = buttonX(layout);
		int y = buttonY(layout);
		boolean hovered = inButton(layout, mouseX, mouseY);
		int topLeft = gridShown ? SLOT_SHADOW : PreviewPanel.HIGHLIGHT;
		int bottomRight = gridShown ? SLOT_LIGHT : PreviewPanel.SHADOW;
		int fill = gridShown ? SLOT_FILL : hovered ? 0xFFDADADA : PreviewPanel.BACKGROUND;
		graphics.fill(x, y, x + BUTTON, y + BUTTON, PreviewPanel.BORDER);
		graphics.fill(x + 1, y + 1, x + BUTTON - 1, y + BUTTON - 1, fill);
		graphics.fill(x + 1, y + 1, x + BUTTON - 2, y + 2, topLeft);
		graphics.fill(x + 1, y + 2, x + 2, y + BUTTON - 2, topLeft);
		graphics.fill(x + 2, y + BUTTON - 2, x + BUTTON - 1, y + BUTTON - 1, bottomRight);
		graphics.fill(x + BUTTON - 2, y + 2, x + BUTTON - 1, y + BUTTON - 2, bottomRight);
		if (gridShown && hovered) {
			graphics.fill(x + 2, y + 2, x + BUTTON - 2, y + BUTTON - 2, SLOT_HOVER);
		}
		graphics.item(icon(gridShown ? Items.SPYGLASS : Items.CHEST), x + 1, y + 1);
		if (hovered) {
			tooltip(gridShown
				? List.of(Component.translatable("gui.spacecraft.blueprint_preview.view_3d"),
					Component.translatable("gui.spacecraft.blueprint_preview.view_3d_hint").withStyle(ChatFormatting.GRAY))
				: List.of(Component.translatable("gui.spacecraft.blueprint_preview.composition"),
					Component.translatable("gui.spacecraft.blueprint_preview.composition_hint").withStyle(ChatFormatting.GRAY)));
		}
	}

	/** Bruit de clic des boutons du jeu. */
	static void click() {
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), 1.0F));
	}

	// --- Bande ---------------------------------------------------------------------------------------------

	/** Cases de la bande pour {@code roles} rôles dans le panneau {@code layout} (case « +n » comprise). */
	public static int bandCells(PreviewLayout layout, int roles) {
		int capacity = Math.max(1, (layout.width() - 2 * PreviewLayout.PADDING) / CompositionGrid.SLOT);
		return Math.min(roles, capacity);
	}

	/** Bord gauche de la première case de la bande (rangée centrée dans le panneau). */
	public static int bandX(PreviewLayout layout, int cells) {
		return layout.x() + (layout.width() - cells * CompositionGrid.SLOT) / 2;
	}

	/** Bord haut des cases de la bande. */
	public static int bandY(PreviewLayout layout) {
		return layout.summaryY() + (PreviewLayout.SUMMARY - CompositionGrid.SLOT) / 2;
	}

	/** Bande des rôles sous la vue ; infobulle de la case survolée. */
	static void band(GuiGraphicsExtractor graphics, Font font, PreviewLayout layout, BlueprintComposition composition, int mouseX, int mouseY) {
		List<BlueprintComposition.RoleTotal> roles = composition.roles();
		if (roles.isEmpty()) {
			return;
		}
		int cells = bandCells(layout, roles.size());
		int shown = cells < roles.size() ? cells - 1 : cells;
		int x0 = bandX(layout, cells);
		int y = bandY(layout);
		for (int i = 0; i < cells; i++) {
			int x = x0 + i * CompositionGrid.SLOT;
			boolean hovered = mouseX >= x && mouseX < x + CompositionGrid.SLOT && mouseY >= y && mouseY < y + CompositionGrid.SLOT;
			slot(graphics, x, y, hovered);
			if (i < shown) {
				BlueprintComposition.RoleTotal role = roles.get(i);
				icon(graphics, font, role.representative(), role.count(), x + 1, y + 1);
				if (hovered) {
					tooltip(List.of(roleCount(role.role(), role.count())));
				}
			} else {
				String more = "+" + (roles.size() - shown);
				graphics.text(font, more, x + (CompositionGrid.SLOT - font.width(more)) / 2, y + 5, COUNT, true);
				if (hovered) {
					List<Component> lines = new ArrayList<>();
					for (BlueprintComposition.RoleTotal hidden : roles.subList(shown, roles.size())) {
						lines.add(roleCount(hidden.role(), hidden.count()));
					}
					tooltip(lines);
				}
			}
		}
	}

	/** « Rôle : n blocs ». */
	static Component roleCount(BlockRole role, int count) {
		Component name = Component.translatable(role.translationKey());
		return count == 1 ? Component.translatable("gui.spacecraft.blueprint_preview.role_count_one", name)
			: Component.translatable("gui.spacecraft.blueprint_preview.role_count", name, count);
	}

	// --- Grille --------------------------------------------------------------------------------------------

	/**
	 * Grille de la composition à la place de la vue 3D, défilée de {@code scroll} lignes (borné ici) ; infobulle du bloc survolé.
	 * Rend le défilement borné.
	 */
	static int grid(GuiGraphicsExtractor graphics, Font font, PreviewLayout layout, BlueprintComposition composition, int scroll, int mouseX,
		int mouseY) {
		CompositionGrid grid = CompositionGrid.in(layout);
		List<BlueprintComposition.Entry> entries = composition.entries();
		int count = entries.size();
		int clamped = grid.clampScroll(scroll, count);
		int vx = layout.viewX();
		int vy = layout.viewY();
		graphics.fill(vx, vy, vx + layout.viewSize(), vy + layout.viewSize(), PreviewPanel.BACKGROUND);
		int hovered = layout.inView(mouseX, mouseY) ? grid.indexAt(mouseX, mouseY, clamped, count) : -1;
		int first = clamped * grid.columns();
		for (int i = 0; i < grid.columns() * grid.rows(); i++) {
			int x = grid.slotX(i);
			int y = grid.slotY(i);
			int index = first + i;
			slot(graphics, x, y, index == hovered);
			if (index < count) {
				BlueprintComposition.Entry entry = entries.get(index);
				icon(graphics, font, entry.block(), entry.count(), x + 1, y + 1);
			}
		}
		int maxScroll = grid.maxScroll(count);
		if (maxScroll > 0) {
			int right = grid.x() + grid.columns() * CompositionGrid.SLOT;
			int margin = vx + layout.viewSize() - right;
			int bx = right + Math.max(1, (margin - 3) / 2);
			int top = grid.y();
			int height = grid.rows() * CompositionGrid.SLOT;
			int thumb = Math.max(8, height * grid.rows() / grid.totalRows(count));
			int thumbY = top + (height - thumb) * clamped / maxScroll;
			graphics.fill(bx, top, bx + 3, top + height, SCROLL_TRACK);
			graphics.fill(bx, thumbY, bx + 3, thumbY + thumb, SCROLL_THUMB);
		}
		if (hovered >= 0) {
			BlueprintComposition.Entry entry = entries.get(hovered);
			List<Component> lines = new ArrayList<>(List.of(entry.block().getName(),
				Component.translatable(entry.role().translationKey()).withStyle(ChatFormatting.GRAY),
				blocks(entry.count()).copy().withStyle(ChatFormatting.GRAY)));
			addComponents(lines, BlueprintComposition.components(List.of(entry)));
			tooltip(lines);
		}
		return clamped;
	}

	/** La grille du panneau {@code layout} défile (tout ne tient pas). */
	static boolean scrollable(PreviewLayout layout, BlueprintComposition composition) {
		return CompositionGrid.in(layout).maxScroll(composition.entries().size()) > 0;
	}

	/** Infobulle des composants à souder pour tout le plan ; rien si aucun de ses blocs ne se soude. */
	static void components(BlueprintComposition composition) {
		List<BlueprintComposition.ComponentTotal> components = composition.components();
		if (!components.isEmpty()) {
			List<Component> lines = new ArrayList<>();
			lines.add(Component.translatable("gui.spacecraft.blueprint_preview.components"));
			addComponents(lines, components);
			tooltip(lines);
		}
	}

	private static void addComponents(List<Component> lines, List<BlueprintComposition.ComponentTotal> components) {
		for (BlueprintComposition.ComponentTotal component : components) {
			lines.add(Component.translatable("gui.spacecraft.blueprint_preview.component_count", component.count(),
				Component.translatable(component.item().getDescriptionId())).withStyle(ChatFormatting.GRAY));
		}
	}

	/** « n blocs » (« 1 bloc »). */
	static Component blocks(int count) {
		return count == 1 ? Component.translatable("gui.spacecraft.blueprint_preview.blocks_one")
			: Component.translatable("gui.spacecraft.blueprint_preview.blocks", count);
	}

	// --- Cases et icônes -----------------------------------------------------------------------------------

	/** Case de coffre de {@value CompositionGrid#SLOT} px en ({@code x}, {@code y}). */
	static void slot(GuiGraphicsExtractor graphics, int x, int y, boolean hovered) {
		int size = CompositionGrid.SLOT;
		graphics.fill(x, y, x + size - 1, y + 1, SLOT_SHADOW);
		graphics.fill(x, y + 1, x + 1, y + size - 1, SLOT_SHADOW);
		graphics.fill(x + 1, y + size - 1, x + size, y + size, SLOT_LIGHT);
		graphics.fill(x + size - 1, y + 1, x + size, y + size - 1, SLOT_LIGHT);
		graphics.fill(x + 1, y + 1, x + size - 1, y + size - 1, hovered ? SLOT_HOVER : SLOT_FILL);
	}

	/** Icône du bloc (16 px en {@code x}, {@code y}) et nombre en surimpression, comme une pile ; « ? » pour un bloc sans objet. */
	static void icon(GuiGraphicsExtractor graphics, Font font, Block block, int count, int x, int y) {
		ItemStack stack = icon(block);
		if (stack.isEmpty()) {
			graphics.fill(x + 2, y + 2, x + 14, y + 14, PreviewPanel.SHADOW);
			graphics.text(font, "?", x + 8 - font.width("?") / 2, y + 4, COUNT, false);
		} else {
			graphics.item(stack, x, y);
		}
		if (count > 1) {
			String text = compact(count);
			if (count < 100) {
				graphics.text(font, text, x + 17 - font.width(text), y + 9, COUNT, true);
			} else {
				// Trois chiffres et plus : demi-taille, comme dans les mods de stockage ; en taille normale, le nombre prendrait toute
				// la case et se collerait à celui de la case voisine (« 5 » puis « 159 » se lisent « 5159 »).
				Matrix3x2fStack pose = graphics.pose();
				pose.pushMatrix();
				pose.translate(x + 17, y + 17 - font.lineHeight / 2.0F);
				pose.scale(0.5F, 0.5F);
				graphics.text(font, text, -font.width(text), 0, COUNT, true);
				pose.popMatrix();
			}
		}
	}

	/** Pile de l'objet du bloc ou de l'objet {@code like} (tête d'articulation, sans objet : celui de sa base) ; vide pour un autre bloc sans objet. */
	private static ItemStack icon(ItemLike like) {
		return ICONS.computeIfAbsent(like, key -> new ItemStack(key instanceof JointHeadBlock head ? ModBlocks.MECHANICAL.stream()
			.filter(block -> block instanceof JointBase base && base.kind() == head.kind()).findFirst().orElse(head) : key));
	}

	/** Nombre sur une case : en entier jusqu'à 9 999 (demi-taille dès 100), puis abrégé : « 12k », « 3M ». */
	static String compact(int count) {
		if (count < 10_000) {
			return Integer.toString(count);
		}
		if (count < 1_000_000) {
			return count / 1000 + "k";
		}
		return count / 1_000_000 + "M";
	}
}
