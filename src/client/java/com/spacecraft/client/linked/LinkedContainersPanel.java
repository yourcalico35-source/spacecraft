package com.spacecraft.client.linked;

import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.client.preview.PreviewPanel;
import com.spacecraft.client.sound.UiSounds;
import com.spacecraft.content.menu.linked.LinkedPanelLayout;
import com.spacecraft.network.payload.LinkedContainersPayload;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/**
 * Panneau « Conteneurs reliés », à gauche de la fenêtre d'un conteneur ({@link LinkedPanelLayout}), au style des fenêtres du jeu : une
 * ligne par conteneur, avec l'objet le plus abondant dans une case, le nom et une barre de remplissage ; sans place, les cases seules.
 * Clic : ce conteneur s'ouvre à la place. Molette ou barre de défilement pour une longue liste ; au-delà de ce que le serveur envoie, une
 * dernière ligne compte les autres.
 *
 * <p><b>Dessin.</b> Avant la pile tenue au curseur et les infobulles du jeu ({@code ScreenEvents.afterForeground}) : elles passent dessus.
 *
 * <p><b>Souris</b>, comme {@code PreviewPanel} : un appui dans le panneau est avalé, et le relâchement du même bouton aussi, où qu'il ait
 * lieu. Le jeu y verrait sinon un clic hors de la fenêtre, et jetterait la pile tenue au curseur. Un appui fait dans la fenêtre et relâché
 * ici lui revient ({@link #shields}).
 */
public final class LinkedContainersPanel {
	private static final int TITLE = 0xFF404040;
	private static final int NAME = 0xFF404040;
	private static final int WARNING = 0xFF9C1C1C;
	/** Ligne des conteneurs non listés. */
	private static final int MORE = 0xFF555555;
	private static final int SLOT_FILL = 0xFF8B8B8B;
	private static final int SLOT_SHADOW = 0xFF373737;
	private static final int LIGHT = 0xFFFFFFFF;
	private static final int ROW_HOVER = 0xFFDEDEDE;
	/** Voile d'une case survolée, comme dans le jeu. */
	private static final int SLOT_HOVER = 0x80FFFFFF;
	private static final int BAR_TRACK = 0xFF373737;
	/** Barre de remplissage : de la place, presque plein (trois quarts des cases), plus une case libre. */
	private static final int BAR_ROOM = 0xFF6FBF4A;
	private static final int BAR_NEARLY = 0xFFE8B04A;
	private static final int BAR_FULL = 0xFFD2503C;
	private static final int BAR = 3;

	/** Boutons dont l'appui a été avalé par le panneau (bit {@code 1 << bouton}) : leur relâchement l'est aussi. */
	private static int held;
	/** Barre de défilement tenue au bouton gauche. */
	private static boolean draggingBar;

	private static final Map<Item, ItemStack> ICONS = new IdentityHashMap<>();

	private LinkedContainersPanel() {
	}

	static void attach(AbstractContainerScreen<?> screen) {
		ScreenEvents.afterForeground(screen).register((current, graphics, mouseX, mouseY, partialTick) -> extract(screen, graphics, mouseX, mouseY));
		ScreenEvents.remove(screen).register(current -> {
			held = 0;
			draggingBar = false;
		});
		ScreenMouseEvents.allowMouseClick(screen).register((current, event) -> {
			LinkedPanelLayout layout = layout(screen).orElse(null);
			LinkedContainersPayload list = LinkedContainersClient.list(screen.getMenu().containerId);
			if (layout == null || list == null || !layout.contains(event.x(), event.y())) {
				return true;
			}
			held |= bit(event.button());
			if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
				int index = layout.indexAt(event.x(), event.y(), LinkedContainersClient.scroll(layout));
				if (layout.inScrollbar(event.x(), event.y())) {
					draggingBar = true;
					LinkedContainersClient.scrollTo(layout, layout.scrollAt(event.y()));
				} else if (index >= 0 && index < list.entries().size() && LinkedContainersClient.open(list, list.entries().get(index))) {
					UiSounds.click(Minecraft.getInstance().getSoundManager());
				}
			}
			return false;
		});
		ScreenMouseEvents.allowMouseDrag(screen).register((current, event, dx, dy) -> {
			if ((held & bit(event.button())) == 0) {
				return true;
			}
			if (draggingBar) {
				layout(screen).ifPresent(layout -> LinkedContainersClient.scrollTo(layout, layout.scrollAt(event.y())));
			}
			return false;
		});
		ScreenMouseEvents.allowMouseRelease(screen).register((current, event) -> {
			int bit = bit(event.button());
			if ((held & bit) == 0) {
				return true;
			}
			held &= ~bit;
			if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
				draggingBar = false;
			}
			return false;
		});
		ScreenMouseEvents.allowMouseScroll(screen).register((current, mouseX, mouseY, horizontal, vertical) -> {
			LinkedPanelLayout layout = layout(screen).orElse(null);
			if (layout == null || !layout.contains(mouseX, mouseY)) {
				return true;
			}
			LinkedContainersClient.scrollBy(layout, vertical);
			return false;
		});
	}

	/** Bit du bouton dans {@link #held} ; 0 pour un bouton hors de 0 à 31 (jamais retenu). */
	private static int bit(int button) {
		return button >= 0 && button < Integer.SIZE ? 1 << button : 0;
	}

	/** Disposition du panneau de cet écran s'il a une liste et qu'il y a la place, sinon vide. */
	public static Optional<LinkedPanelLayout> layout(AbstractContainerScreen<?> screen) {
		LinkedContainersPayload list = LinkedContainersClient.list(screen.getMenu().containerId);
		return list == null ? Optional.empty() : LinkedPanelLayout.compute(screen.width, screen.height,
			((AbstractContainerScreenAccessor) screen).spacecraft$leftPos(), list.entries().size(), list.omitted());
	}

	/** Le point est-il sur le panneau de cet écran, ou entre lui et la fenêtre ? Le jeu n'y jette rien ({@code AbstractContainerScreenMixin}). */
	public static boolean shields(AbstractContainerScreen<?> screen, double mouseX, double mouseY) {
		return layout(screen).filter(layout -> layout.shields(mouseX, mouseY)).isPresent();
	}

	private static void extract(AbstractContainerScreen<?> screen, GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		if (LinkedContainersClient.gone(screen.getMenu().containerId)) {
			gone(screen, graphics);
		}
		LinkedPanelLayout layout = layout(screen).orElse(null);
		LinkedContainersPayload list = LinkedContainersClient.list(screen.getMenu().containerId);
		if (layout == null || list == null) {
			return;
		}
		Font font = Minecraft.getInstance().font;
		PreviewPanel.window(graphics, layout.x(), layout.y(), layout.width(), layout.height());
		if (layout.wide()) {
			String title = Component.translatable("gui.spacecraft.linked_containers.title").getString();
			graphics.text(font, ellipsize(font, title, layout.width() - 2 * LinkedPanelLayout.PADDING), layout.listX(), layout.y() + 6, TITLE, false);
		}
		int scroll = LinkedContainersClient.scroll(layout);
		int hovered = draggingBar ? -1 : layout.indexAt(mouseX, mouseY, scroll);
		for (int row = 0; row < layout.rows(); row++) {
			int index = scroll + row;
			int y = layout.listY() + row * LinkedPanelLayout.ROW;
			if (index >= list.entries().size()) {
				more(graphics, font, layout, list.omitted(), y);
				continue;
			}
			LinkedContainersPayload.Entry entry = list.entries().get(index);
			row(graphics, font, layout, entry, y, index == hovered, entry.blockId() == list.current());
		}
		if (layout.scrollable()) {
			int x = layout.scrollbarX();
			int thumb = layout.thumbY(scroll);
			graphics.fill(x, layout.listY(), x + LinkedPanelLayout.SCROLLBAR, layout.listY() + layout.scrollbarHeight(), SLOT_SHADOW);
			graphics.fill(x, thumb, x + LinkedPanelLayout.SCROLLBAR, thumb + layout.thumbHeight(), LIGHT);
			graphics.fill(x + 1, thumb + 1, x + LinkedPanelLayout.SCROLLBAR, thumb + layout.thumbHeight(), SLOT_FILL);
		}
		// Pas d'infobulle avec une pile au curseur, comme dans le jeu : elle cacherait les lignes où la porter.
		if (hovered >= 0 && screen.getMenu().getCarried().isEmpty()) {
			if (hovered < list.entries().size()) {
				graphics.setComponentTooltipForNextFrame(font, tooltip(list.entries().get(hovered)), mouseX, mouseY);
			} else if (!layout.wide()) {
				graphics.setTooltipForNextFrame(font, moreText(list.omitted()), mouseX, mouseY);
			}
		}
	}

	/**
	 * Avis « n'est plus relié », au-dessus de la fenêtre et devant elle s'il manque de place, sans cacher de case. La barre d'action, elle,
	 * est derrière la fenêtre dès que l'interface est grande (échelle automatique en 1920 × 1080). Affiché même si le panneau a disparu.
	 */
	private static void gone(AbstractContainerScreen<?> screen, GuiGraphicsExtractor graphics) {
		AbstractContainerScreenAccessor window = (AbstractContainerScreenAccessor) screen;
		Font font = Minecraft.getInstance().font;
		int edge = LinkedPanelLayout.EDGE;
		int padding = LinkedPanelLayout.PADDING;
		String text = ellipsize(font, Component.translatable("message.spacecraft.linked_containers.gone").getString(), screen.width - 2 * (edge + padding));
		int width = font.width(text) + 2 * padding;
		int height = font.lineHeight + 2 * padding - 1;
		int x = Math.clamp(window.spacecraft$leftPos() + (window.spacecraft$imageWidth() - width) / 2, edge, screen.width - edge - width);
		int y = Math.max(edge, window.spacecraft$topPos() - height - edge);
		PreviewPanel.window(graphics, x, y, width, height);
		graphics.text(font, text, x + padding, y + padding, WARNING, false);
	}

	/** Dernière ligne : les conteneurs que la liste ne montre pas. En réduit, leur nombre seul, ou des points s'il ne tient pas. */
	private static void more(GuiGraphicsExtractor graphics, Font font, LinkedPanelLayout layout, int omitted, int y) {
		if (layout.wide()) {
			String text = ellipsize(font, moreText(omitted).getString(), layout.rowWidth() - 6);
			graphics.text(font, text, layout.listX() + 3, y + 5, MORE, false);
			return;
		}
		String text = "+" + omitted;
		if (font.width(text) > layout.rowWidth()) {
			text = "…";
		}
		graphics.text(font, text, layout.listX() + (layout.rowWidth() - font.width(text)) / 2, y + 5, MORE, false);
	}

	private static Component moreText(int omitted) {
		return omitted == 1 ? Component.translatable("gui.spacecraft.linked_containers.more_one")
			: Component.translatable("gui.spacecraft.linked_containers.more", omitted);
	}

	/** Ligne d'un conteneur : case et icône, puis nom et barre ; en réduit, barre verticale à droite de la case, claire si elle est ouverte. */
	private static void row(GuiGraphicsExtractor graphics, Font font, LinkedPanelLayout layout, LinkedContainersPayload.Entry entry, int y,
		boolean hovered, boolean current) {
		int x0 = layout.listX();
		int x1 = x0 + layout.rowWidth();
		int y1 = y + LinkedPanelLayout.SLOT;
		int slot = x0 + LinkedPanelLayout.SLOT;
		if (current && layout.wide()) {
			// Ligne enfoncée, comme une case.
			graphics.fill(x0, y, x1, y1, SLOT_FILL);
			graphics.fill(x0, y, x1 - 1, y + 1, SLOT_SHADOW);
			graphics.fill(x0, y, x0 + 1, y1 - 1, SLOT_SHADOW);
			graphics.fill(x0 + 1, y1 - 1, x1, y1, LIGHT);
			graphics.fill(x1 - 1, y + 1, x1, y1, LIGHT);
		} else {
			if (hovered) {
				graphics.fill(x0, y, x1, y1, ROW_HOVER);
			}
			graphics.fill(x0, y, slot - 1, y + 1, SLOT_SHADOW);
			graphics.fill(x0, y + 1, x0 + 1, y1 - 1, SLOT_SHADOW);
			graphics.fill(x0 + 1, y1 - 1, slot, y1, LIGHT);
			graphics.fill(slot - 1, y + 1, slot, y1 - 1, LIGHT);
			graphics.fill(x0 + 1, y + 1, slot - 1, y1 - 1, current ? LIGHT : SLOT_FILL);
		}
		graphics.item(icon(entry.main() == Items.AIR ? entry.block().asItem() : entry.main()), x0 + 1, y + 1);
		int color = entry.used() >= entry.size() ? BAR_FULL : entry.used() * 4 >= entry.size() * 3 ? BAR_NEARLY : BAR_ROOM;
		if (layout.wide()) {
			int left = x0 + LinkedPanelLayout.SLOT + 3;
			int right = x1 - 3;
			graphics.text(font, ellipsize(font, entry.name().getString(), right - left), left, y + 3, current ? LIGHT : NAME, current);
			graphics.fill(left, y1 - 2 - BAR, right, y1 - 2, BAR_TRACK);
			graphics.fill(left, y1 - 2 - BAR, left + filled(entry, right - left), y1 - 2, color);
		} else {
			graphics.fill(x1 - 2, y, x1, y1, BAR_TRACK);
			graphics.fill(x1 - 2, y1 - filled(entry, LinkedPanelLayout.SLOT), x1, y1, color);
			if (hovered) {
				graphics.fill(x0 + 1, y + 1, slot - 1, y1 - 1, SLOT_HOVER);
			}
		}
	}

	/** Longueur remplie d'une barre de {@code length} px : au moins 1 px dès qu'une case est prise, pleine seulement si toutes le sont. */
	private static int filled(LinkedContainersPayload.Entry entry, int length) {
		if (entry.used() <= 0 || entry.size() <= 0) {
			return 0;
		}
		return entry.used() >= entry.size() ? length : Math.clamp((long) length * entry.used() / entry.size(), 1, Math.max(1, length - 1));
	}

	private static List<Component> tooltip(LinkedContainersPayload.Entry entry) {
		List<Component> lines = new ArrayList<>();
		lines.add(entry.name());
		lines.add(Component.translatable("gui.spacecraft.linked_containers.slots", entry.used(), entry.size()).withStyle(ChatFormatting.GRAY));
		if (entry.main() != Items.AIR) {
			lines.add(Component.translatable("gui.spacecraft.linked_containers.mostly", icon(entry.main()).getHoverName()).withStyle(ChatFormatting.GRAY));
		}
		BlockPos pos = entry.pos();
		lines.add(Component.translatable(entry.aboard() ? "gui.spacecraft.linked_containers.position_aboard" : "gui.spacecraft.linked_containers.position",
			pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.DARK_GRAY));
		return lines;
	}

	private static ItemStack icon(Item item) {
		return ICONS.computeIfAbsent(item, ItemStack::new);
	}

	private static String ellipsize(Font font, String text, int width) {
		return font.width(text) <= width ? text : font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))) + "…";
	}
}
