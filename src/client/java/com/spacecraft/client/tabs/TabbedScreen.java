package com.spacecraft.client.tabs;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.logic.LogicUi;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Écran d'un onglet de l'inventaire (GPS, Groupe ; docs/SOCIAL_DESIGN.md §1) : écran sans menu serveur, qui ne met pas le
 * jeu en pause, sous la même barre {@link InventoryTabBar}, au même endroit que dans l'inventaire : le haut du panneau est
 * celui du panneau de l'inventaire ({@code (hauteur − 166) / 2}), sa hauteur s'adapte à la fenêtre.
 *
 * <p><b>Style</b> du terminal de grille (touche K ; {@link LogicUi}) : panneau acier, bandeau du titre ambre (compte en gris
 * à droite), sous-onglets et filets ambre, listes {@link RowList}, boutons {@link LogicButton}, champs de saisie vanilla de
 * 12 pixels, avis de la dernière action en bas (vert : fait, rouge : refus) ; fond du jeu assombri sans flou, comme
 * l'inventaire. L'onglet choisi de la barre se raccorde au panneau ({@link InventoryTabBar.Skin#TERMINAL}).
 *
 * <p>Touches : Échap, la touche d'inventaire vanilla, I ({@link ModKeyMappings#INVENTORY}) et le raccourci de l'onglet
 * ferment l'écran, sauf si un champ de texte a le focus et accepte la saisie (même test que {@link ModKeyMappings#typing}) :
 * la lettre est pour lui, Échap lui retire seulement le focus.
 */
public abstract class TabbedScreen extends Screen {
	/** Hauteur du panneau de l'inventaire vanilla : même ligne d'appui pour la barre. */
	private static final int INVENTORY_HEIGHT = 166;
	protected static final int MAX_WIDTH = 320;
	protected static final int MAX_HEIGHT = 200;
	/** Marge intérieure du panneau. */
	protected static final int PAD = 8;
	/** Rangée des sous-onglets, sous le bandeau du titre (comme les onglets du terminal), relative au haut du panneau. */
	protected static final int TABS_Y = 17;
	/** Haut du contenu sous la rangée des sous-onglets et son filet. */
	protected static final int CONTENT_Y = 33;
	/** Hauteur d'un bouton (intérieur, cadre d'un pixel autour) et d'un champ de saisie. */
	protected static final int ROW_H = 12;
	/** Pas entre deux rangées de boutons. */
	protected static final int ROW_STEP = 17;

	private final InventoryTabs.Tab tab;
	private InventoryTabBar bar;
	protected int left;
	protected int top;
	protected int panelWidth;
	protected int panelHeight;

	protected TabbedScreen(InventoryTabs.Tab tab, Component title) {
		super(title);
		this.tab = tab;
	}

	public InventoryTabs.Tab tab() {
		return tab;
	}

	public InventoryTabBar bar() {
		return bar;
	}

	/** Raccourci de cet onglet (non assigné par défaut). */
	protected abstract KeyMapping shortcut();

	@Override
	protected void init() {
		panelWidth = Math.min(MAX_WIDTH, width - 8);
		top = Math.max(InventoryTabBar.RISE, (height - INVENTORY_HEIGHT) / 2);
		panelHeight = Math.max(60, Math.min(MAX_HEIGHT, height - top - 4));
		left = (width - panelWidth) / 2;
		bar = new InventoryTabBar(tab, InventoryTabBar.Skin.TERMINAL, () -> new InventoryTabBar.Anchor(width / 2, top, true));
		addRenderableWidget(bar);
		initContents();
	}

	/** Widgets de l'écran (panneau déjà placé : {@link #left}, {@link #top}, {@link #panelWidth}, {@link #panelHeight}). */
	protected abstract void initContents();

	/** Ordonnée (absolue) de la rangée de boutons du bas, au-dessus de l'avis de la dernière action. */
	protected int bottomRow() {
		return top + panelHeight - 30;
	}

	/** Bouton au style du terminal, ajouté à l'écran (intérieur de {@link #ROW_H} pixels de haut). */
	protected LogicButton addButton(int x, int y, int width, Component label, Runnable action) {
		return addRenderableWidget(LogicButton.button(x, y, width, ROW_H, label, button -> action.run()));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		if (bar != null) {
			bar.newFrame();
		}
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		LogicUi.panel(graphics, left, top, panelWidth, panelHeight);
		LogicUi.header(graphics, left, top, panelWidth);
		int titleWidth = panelWidth - 2 * PAD;
		Component info = headerInfo();
		if (info != null) {
			String text = LogicUi.trim(font, info.getString(), panelWidth / 2 - PAD);
			int infoWidth = font.width(text);
			graphics.text(font, text, left + panelWidth - PAD - infoWidth, top + 5, LogicUi.TEXT_DIM, false);
			titleWidth -= infoWidth + 8;
		}
		graphics.text(font, LogicUi.trim(font, title.getString(), titleWidth), left + PAD, top + 6, LogicUi.AMBER, false);
	}

	/** Texte gris à droite du bandeau du titre (un compte, comme celui du terminal), ou null. */
	protected @Nullable Component headerInfo() {
		return null;
	}

	/** Filet ambre (sous une rangée d'onglets ou d'en-tête), de {@code x1} à {@code x2}, coordonnées absolues. */
	protected static void rule(GuiGraphicsExtractor graphics, int x1, int y, int x2) {
		graphics.fill(x1, y, x2, y + 1, LogicUi.AMBER_DIM);
	}

	/** Libellé de section, gris (comme « Groupes » ou « Actions » au terminal), coupé à {@code width}. */
	protected void label(GuiGraphicsExtractor graphics, Component text, int x, int y, int width) {
		graphics.text(font, LogicUi.trim(font, text.getString(), width), x, y, LogicUi.TEXT_DIM, false);
	}

	/**
	 * Avis de la dernière action, en bas du panneau : vert si l'action est faite, rouge si elle est refusée (couleurs des états
	 * du terminal) ; coupé à la largeur, entier en infobulle au survol.
	 */
	protected void extractNotice(GuiGraphicsExtractor graphics, @Nullable Component notice, boolean refusal, int mouseX, int mouseY) {
		if (notice != null) {
			LogicUi.text(graphics, font, notice.getString(), left + PAD, top + panelHeight - 12, panelWidth - 2 * PAD, refusal ? LogicUi.BAD : LogicUi.GOOD,
				false, mouseX, mouseY);
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (bar != null && bar.handleClick(event)) {
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (bar != null && bar.handleRelease(event)) {
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (ModKeyMappings.typing(this)) {
			if (event.isEscape()) {
				setFocused(null);
				return true;
			}
			return super.keyPressed(event) || getFocused() instanceof EditBox;
		}
		if (event.isEscape() || minecraft.options.keyInventory.matches(event) || ModKeyMappings.INVENTORY.matches(event) || shortcut().matches(event)) {
			onClose();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	/** Fond du jeu assombri sans flou, comme l'inventaire et le terminal : changer d'onglet ne fait pas clignoter le flou. */
	@Override
	public boolean isInGameUi() {
		return true;
	}
}
