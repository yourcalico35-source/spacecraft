package com.spacecraft.client.tabs;

import com.mojang.blaze3d.platform.cursor.CursorTypes;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.sound.UiSounds;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

/**
 * Barre d'onglets « Inventaire | GPS | Groupe » (docs/SOCIAL_DESIGN.md §1), au-dessus du panneau de l'inventaire vanilla
 * (survie et créatif) et des écrans {@link TabbedScreen}. Trois onglets de 26 × 32, centrés sur le panneau ; icônes : coffre,
 * boussole, visage du joueur ; infobulle traduite ; pastille rouge du nombre d'invitations reçues (Groupe) ou de points reçus
 * (GPS).
 *
 * <p><b>Habillage</b> ({@link Skin}) selon le panneau sous la barre, mêmes dimensions et même place : sur l'inventaire, les
 * sprites vanilla des onglets créatifs ({@code container/creative_inventory/tab_top_[un]selected_2}), raccordés au panneau
 * gris ; sur les écrans GPS et Groupe, des onglets acier dessinés comme ceux du terminal de grille ({@link LogicUi}) :
 * l'onglet choisi, liseré ambre en haut, a la couleur du panneau et ouvre son bord ; les autres, plus sombres et 2 pixels plus
 * bas, restent derrière.
 *
 * <p><b>Placement</b> relu à chaque image ({@link Anchor}) : le livre de recettes déplace le panneau sans refaire
 * {@code init}. Comme les onglets créatifs, l'onglet est posé 28 pixels au-dessus de la ligne d'appui ; l'onglet choisi
 * déborde sur la bordure du panneau (il s'y raccorde : 4 pixels sur le panneau gris, 1 sur le panneau acier), les autres sont
 * coupés à la ligne (ils passent « derrière »). En créatif, la ligne d'appui est le haut des onglets créatifs et rien ne déborde. Bornée en haut de
 * l'écran (petite fenêtre, grande échelle : onglets raccourcis plutôt que hors de l'écran).
 *
 * <p><b>Clics</b> : {@link #handleClick} prend tout clic sur la barre, quel que soit le bouton (vanilla jetterait sinon
 * l'objet tenu, {@code slotId = -999} hors du panneau), et le relâchement qui suit ({@link #handleRelease}), même hors de la
 * barre. Seul le clic gauche sur un autre onglet agit. Barre inerte si elle n'a pas été dessinée à la dernière image de son
 * écran ({@link #newFrame}, numéro d'image et non durée : une saccade ne la rend pas inerte) — livre de recettes ouvert dans une
 * fenêtre étroite : vanilla ne dessine alors pas les widgets de l'écran.
 */
public final class InventoryTabBar extends AbstractWidget {
	public static final int TAB_WIDTH = 26;
	public static final int TAB_HEIGHT = 32;
	private static final int GAP = 1;
	/** Hauteur visible au-dessus de la ligne d'appui, et débord de l'onglet choisi sous elle. */
	public static final int RISE = 28;
	private static final int MERGE = 4;
	private static final Identifier SELECTED = Identifier.withDefaultNamespace("container/creative_inventory/tab_top_selected_2");
	private static final Identifier UNSELECTED = Identifier.withDefaultNamespace("container/creative_inventory/tab_top_unselected_2");
	/** Icône de l'onglet GPS ({@code textures/gui/sprites/tabs/gps.png}). */
	private static final Identifier GPS_ICON = Identifier.fromNamespaceAndPath("spacecraft", "tabs/gps");
	/** Icône de l'onglet Groupe ({@code textures/gui/sprites/tabs/group.png}). */
	private static final Identifier GROUP_ICON = Identifier.fromNamespaceAndPath("spacecraft", "tabs/group");
	private static final int BADGE = 0xFFD8312A;
	private static final int BADGE_EDGE = 0xFF5A0D0A;
	/** Retrait du haut d'un onglet acier non choisi (il passe derrière l'onglet choisi). */
	private static final int SUNK = 2;

	/** Ligne d'appui de la barre : centre horizontal, ordonnée du bas des onglets, débord de l'onglet choisi. */
	public record Anchor(int centerX, int lineY, boolean mergeSelected) {
	}

	/** Habillage des onglets, selon le panneau qu'ils surmontent ; débord de l'onglet choisi sur le bord du panneau. */
	public enum Skin {
		/** Sprites vanilla, sur le panneau gris de l'inventaire : l'onglet choisi recouvre ses 4 pixels de bordure. */
		VANILLA(MERGE),
		/** Onglets acier du terminal, sur les écrans GPS et Groupe : l'onglet choisi ouvre le bord d'un pixel du panneau. */
		TERMINAL(1);

		private final int merge;

		Skin(int merge) {
			this.merge = merge;
		}
	}

	private final InventoryTabs.Tab selected;
	private final Skin skin;
	private final Supplier<Anchor> anchor;
	/** Numéro de la dernière image de l'écran, et de la dernière où la barre a été dessinée. */
	private int frame;
	private int shownFrame = -1;
	private boolean pressed;
	private int top;
	private int lineY;
	private boolean merge;

	public InventoryTabBar(InventoryTabs.Tab selected, Skin skin, Supplier<Anchor> anchor) {
		super(0, 0, InventoryTabs.Tab.values().length * (TAB_WIDTH + GAP) - GAP, RISE, Component.translatable("gui.spacecraft.tabs.bar"));
		this.selected = selected;
		this.skin = skin;
		this.anchor = anchor;
		layout();
	}

	public InventoryTabs.Tab selected() {
		return selected;
	}

	public Skin skin() {
		return skin;
	}

	/** Position recalculée (à chaque image et avant chaque clic). */
	private void layout() {
		Anchor current = anchor.get();
		lineY = current.lineY();
		merge = current.mergeSelected();
		top = Math.max(0, lineY - RISE);
		setX(current.centerX() - width / 2);
		setY(top);
		height = Math.max(0, lineY - top);
	}

	/** Abscisse de l'onglet {@code tab}. */
	public int tabX(InventoryTabs.Tab tab) {
		return getX() + tab.ordinal() * (TAB_WIDTH + GAP);
	}

	/** Centre de l'onglet {@code tab} (tests client : vrais clics). */
	public int[] tabCenter(InventoryTabs.Tab tab) {
		layout();
		return new int[] {tabX(tab) + TAB_WIDTH / 2, top + Math.max(1, (lineY - top) / 2)};
	}

	/** Onglet sous la souris, ou null. */
	public InventoryTabs.@Nullable Tab tabAt(double mouseX, double mouseY) {
		if (mouseY < top || mouseY >= lineY) {
			return null;
		}
		for (InventoryTabs.Tab tab : InventoryTabs.Tab.values()) {
			int x = tabX(tab);
			if (mouseX >= x && mouseX < x + TAB_WIDTH) {
				return tab;
			}
		}
		return null;
	}

	/** Nouvelle image de l'écran porteur (avant son dessin) : la barre devra y être dessinée pour rester active. */
	public void newFrame() {
		frame++;
	}

	private boolean shown() {
		return shownFrame == frame;
	}

	@Override
	public boolean isMouseOver(double mouseX, double mouseY) {
		return shown() && tabAt(mouseX, mouseY) != null;
	}

	/**
	 * Clic sur la barre : pris quel que soit le bouton ; le clic gauche sur un autre onglet l'ouvre. Faux si le clic n'est pas
	 * sur la barre (l'écran le traite).
	 */
	public boolean handleClick(MouseButtonEvent event) {
		if (!shown()) {
			return false;
		}
		layout();
		InventoryTabs.Tab tab = tabAt(event.x(), event.y());
		if (tab == null) {
			return false;
		}
		pressed = true;
		if (event.button() == 0 && tab != selected) {
			Minecraft minecraft = Minecraft.getInstance();
			playDownSound(minecraft.getSoundManager());
			InventoryTabs.open(minecraft, tab);
		}
		return true;
	}

	/** Relâchement qui suit un clic pris par la barre (même hors d'elle) : pris aussi. */
	public boolean handleRelease(MouseButtonEvent event) {
		if (pressed) {
			pressed = false;
			return true;
		}
		return shown() && tabAt(event.x(), event.y()) != null;
	}

	/** Glissement commencé sur la barre : pris (pas de répartition d'objets). */
	public boolean swallowsDrag() {
		return pressed;
	}

	@Override
	public void playDownSound(SoundManager sounds) {
		UiSounds.click(sounds);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		// Les clics passent par handleClick (événement d'écran de Fabric, avant l'écran) ; rien à faire ici.
		return false;
	}

	@Override
	public @Nullable ComponentPath nextFocusPath(FocusNavigationEvent event) {
		// Pas de focus au clavier : la recherche du créatif et les champs des écrans gardent le leur.
		return null;
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		layout();
		shownFrame = frame;
		Minecraft minecraft = Minecraft.getInstance();
		Font font = minecraft.font;
		InventoryTabs.Tab hovered = tabAt(mouseX, mouseY);
		// Barre bornée en haut de l'écran : l'onglet garde son bord supérieur et perd le bas de son fond.
		int spriteY = top;
		int iconY = spriteY + Math.min(9, Math.max(3, lineY - spriteY - 18));
		for (InventoryTabs.Tab tab : InventoryTabs.Tab.values()) {
			int x = tabX(tab);
			boolean chosen = tab == selected;
			int clip = chosen && merge ? lineY + skin.merge : lineY;
			graphics.enableScissor(x, top, x + TAB_WIDTH, clip);
			if (skin == Skin.VANILLA) {
				graphics.blitSprite(RenderPipelines.GUI_TEXTURED, chosen ? SELECTED : UNSELECTED, x, spriteY, TAB_WIDTH, TAB_HEIGHT);
			} else {
				terminalTab(graphics, x, spriteY, clip, chosen, tab == hovered);
			}
			icon(graphics, minecraft, tab, x + 5, iconY);
			graphics.disableScissor();
			int count = InventoryTabs.badge(tab);
			if (count > 0) {
				badge(graphics, font, x + TAB_WIDTH - 2, Math.max(2, top), count);
			}
		}
		if (hovered != null) {
			if (hovered != selected) {
				graphics.requestCursor(CursorTypes.POINTING_HAND);
			}
			graphics.setTooltipForNextFrame(font, InventoryTabs.tooltip(hovered), mouseX, mouseY);
		}
	}

	/**
	 * Onglet acier (habillage {@link Skin#TERMINAL}) de {@code y} à {@code bottom} (exclus : la ligne d'appui, ou le pixel
	 * suivant pour l'onglet choisi, qui ouvre le bord du panneau) : bords clair à gauche et sombre à droite, comme le panneau.
	 * Choisi : liseré ambre en haut, corps de la couleur du panneau, qui efface le bord supérieur du panneau entre ses deux côtés
	 * (le côté gauche, clair, continue ce bord). Sinon : creux, 2 pixels plus bas ; survolé, éclairci, liseré ambre sombre.
	 */
	private void terminalTab(GuiGraphicsExtractor graphics, int x, int y, int bottom, boolean chosen, boolean hovered) {
		int right = x + TAB_WIDTH;
		int y0 = chosen ? y : y + SUNK;
		graphics.fill(x + 1, y0, right - 1, y0 + 1, chosen ? LogicUi.AMBER : hovered ? LogicUi.AMBER_DIM : LogicUi.EDGE_LIGHT);
		graphics.fill(x, y0 + 1, x + 1, bottom, LogicUi.EDGE_LIGHT);
		graphics.fill(right - 1, y0 + 1, right, Math.min(bottom, lineY), LogicUi.EDGE_DARK);
		graphics.fill(x + 1, y0 + 1, right - 1, bottom, chosen ? LogicUi.PANEL : hovered ? LogicUi.ROW_HOVER : LogicUi.PANEL_INSET);
	}

	/**
	 * Icône 16 × 16 : coffre, épingle de localisation ambre sur son anneau ({@link #GPS_ICON}, plutôt que la boussole vanilla), trois silhouettes
	 * ({@link #GROUP_ICON}, plutôt que le visage du skin du joueur) : icônes génériques du mod, retours du joueur du 2026-10-22.
	 */
	private static void icon(GuiGraphicsExtractor graphics, Minecraft minecraft, InventoryTabs.Tab tab, int x, int y) {
		switch (tab) {
			case INVENTORY -> graphics.item(new ItemStack(Items.CHEST), x, y);
			case GPS -> graphics.blitSprite(RenderPipelines.GUI_TEXTURED, GPS_ICON, x, y, 16, 16);
			case GROUP -> graphics.blitSprite(RenderPipelines.GUI_TEXTURED, GROUP_ICON, x, y, 16, 16);
		}
	}

	/** Pastille rouge à droite du haut de l'onglet : le nombre (« 9+ » au-delà). */
	private static void badge(GuiGraphicsExtractor graphics, Font font, int right, int y, int count) {
		String text = count > 9 ? "9+" : Integer.toString(count);
		int width = Math.max(9, font.width(text) + 4);
		int x0 = right - width + 3;
		int y0 = y - 2;
		graphics.fill(x0 + 1, y0, x0 + width - 1, y0 + 10, BADGE_EDGE);
		graphics.fill(x0, y0 + 1, x0 + width, y0 + 9, BADGE_EDGE);
		graphics.fill(x0 + 1, y0 + 1, x0 + width - 1, y0 + 9, BADGE);
		graphics.text(font, text, x0 + (width - font.width(text)) / 2 + 1, y0 + 1, 0xFFFFFFFF, false);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		output.add(NarratedElementType.TITLE, Component.translatable("gui.spacecraft.tabs.bar_narration", InventoryTabs.tooltip(selected)));
	}
}
