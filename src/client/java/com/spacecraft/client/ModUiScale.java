package com.spacecraft.client;

import com.mojang.blaze3d.platform.Window;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.client.tabs.TabbedScreen;
import com.spacecraft.core.UiScaleRule;
import java.util.Map;
import java.util.Properties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.jspecify.annotations.Nullable;

/**
 * Échelle des interfaces du mod, choisie par le joueur dans Options &gt; SpaceCraft ({@code ModOptionsScreen}) : un réglage pour les
 * écrans du mod, un pour son HUD, gardés dans {@code config/spacecraft-client.properties} ({@value #KEY_SCREENS},
 * {@value #KEY_HUD}) ; 0, la valeur par défaut, suit l'échelle de Minecraft. Client seulement. Règle pure : {@link UiScaleRule}.
 *
 * <p><b>Écrans.</b> L'échelle de la fenêtre ({@link Window#setGuiScale}) est celle de l'écran ouvert : la souris, les infobulles, les
 * découpes, les objets et les aperçus 3D la lisent tous là, ils suivent donc sans correction. Elle est recalculée à partir de l'écran
 * et des options à chaque changement d'écran ({@code GuiMixin}) et à chaque redimensionnement ({@code MinecraftMixin}). Rien n'est
 * retenu pour être rendu plus tard : elle ne peut pas rester bloquée. Un écran de conteneur du mod trop grand pour la fenêtre prend
 * une échelle plus petite, où il tient, même sans réglage ; le choix enregistré ne change pas. Les écrans de Minecraft et des autres
 * mods gardent l'échelle de Minecraft, les onglets GPS et Groupe aussi : ils prolongent l'inventaire, et leur barre d'onglets
 * sauterait sous le curseur d'un onglet à l'autre.
 *
 * <p><b>Ce qui est dessiné autour d'un écran du mod</b> (HUD, notifications, sous-titres, F3) reste à l'échelle de Minecraft :
 * {@link #atMinecraftScale}. <b>HUD du mod</b> : {@link #atHudScale}, appelé par {@code ModHud#gated}. Les deux changent l'échelle de la
 * fenêtre le temps du dessin (largeur et hauteur lues par l'élément) et compensent par la transformation du dessin.
 *
 * <p>Thread client.
 */
public final class ModUiScale {
	public static final String KEY_SCREENS = "ui.screenScale";
	public static final String KEY_HUD = "ui.hudScale";
	private static final String MOD_SCREENS = "com.spacecraft.client.";

	private static int screens = UiScaleRule.SAME_AS_MINECRAFT;
	private static int hud = UiScaleRule.SAME_AS_MINECRAFT;
	/** Échelles de fenêtre décidées depuis le lancement : {@link #withScale} voit ainsi qu'une décision est tombée pendant un dessin. */
	private static int decisions;

	private ModUiScale() {
	}

	// --- Réglages ---------------------------------------------------------------------------------------------

	/** Relit les deux choix : « comme Minecraft » pour une clé absente ou invalide. */
	public static void reload() {
		Properties properties = ClientSettings.read();
		screens = UiScaleRule.parse(properties.getProperty(KEY_SCREENS));
		hud = UiScaleRule.parse(properties.getProperty(KEY_HUD));
	}

	/** Choix du joueur pour les écrans du mod ; 0 : comme Minecraft. */
	public static int screens() {
		return screens;
	}

	/** Choix du joueur pour le HUD du mod ; 0 : comme Minecraft. */
	public static int hud() {
		return hud;
	}

	/** Change et enregistre l'échelle des écrans du mod ; l'écran ouvert la prend tout de suite. */
	public static void setScreens(int choice) {
		screens = Math.max(UiScaleRule.SAME_AS_MINECRAFT, choice);
		ClientSettings.write(Map.of(KEY_SCREENS, Integer.toString(screens)));
		Minecraft.getInstance().resizeGui();
	}

	/** Change et enregistre l'échelle du HUD du mod ; il la prend à l'image suivante. */
	public static void setHud(int choice) {
		hud = Math.max(UiScaleRule.SAME_AS_MINECRAFT, choice);
		ClientSettings.write(Map.of(KEY_HUD, Integer.toString(hud)));
	}

	// --- Échelle de la fenêtre ----------------------------------------------------------------------------------

	/** Changement d'écran, après son affectation et avant son {@code init} ({@code GuiMixin}) ; null : retour au jeu. */
	public static void onScreenSet(Minecraft minecraft, @Nullable Screen screen) {
		decisions++;
		minecraft.getWindow().setGuiScale(scaleOf(minecraft, screen, minecraftScale(minecraft)));
	}

	/** Redimensionnement ({@code MinecraftMixin}) : échelle de la fenêtre, à partir de celle que Minecraft vient de calculer. */
	public static int onResize(Minecraft minecraft, int minecraftScale) {
		decisions++;
		return scaleOf(minecraft, minecraft.gui.screen(), minecraftScale);
	}

	/** Cet écran suit-il le réglage ? Les écrans du mod, sauf les onglets GPS et Groupe. */
	public static boolean appliesTo(@Nullable Screen screen) {
		return screen != null && !(screen instanceof TabbedScreen) && screen.getClass().getName().startsWith(MOD_SCREENS);
	}

	/** Échelle des menus et du HUD de Minecraft : son option, bornée par la fenêtre ({@code Minecraft#resizeGui}). */
	public static int minecraftScale(Minecraft minecraft) {
		return bounded(minecraft, minecraft.options.guiScale().get());
	}

	private static int bounded(Minecraft minecraft, int choice) {
		return minecraft.getWindow().calculateScale(choice, minecraft.isEnforceUnicode());
	}

	private static int scaleOf(Minecraft minecraft, @Nullable Screen screen, int minecraftScale) {
		if (!appliesTo(screen)) {
			return minecraftScale;
		}
		int scale = UiScaleRule.chosen(screens, minecraftScale, choice -> bounded(minecraft, choice));
		if (screen instanceof AbstractContainerScreen<?>) {
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) screen;
			Window window = minecraft.getWindow();
			return UiScaleRule.fit(scale, window.getWidth(), window.getHeight(), minecraft.isEnforceUnicode(), panel.spacecraft$imageWidth(),
				panel.spacecraft$imageHeight());
		}
		return scale;
	}

	// --- Dessin à une autre échelle -------------------------------------------------------------------------------

	/** Dessine un élément de Minecraft à son échelle, même quand l'écran ouvert est à celle du mod. */
	public static void atMinecraftScale(GuiGraphicsExtractor graphics, Runnable body) {
		Minecraft minecraft = Minecraft.getInstance();
		if (appliesTo(minecraft.gui.screen())) {
			withScale(minecraft, graphics, minecraftScale(minecraft), body);
		} else {
			body.run();
		}
	}

	/** Dessine un élément du HUD du mod à l'échelle choisie pour lui. */
	public static void atHudScale(GuiGraphicsExtractor graphics, Runnable body) {
		if (hud == UiScaleRule.SAME_AS_MINECRAFT) {
			body.run();
		} else {
			Minecraft minecraft = Minecraft.getInstance();
			withScale(minecraft, graphics, bounded(minecraft, hud), body);
		}
	}

	/**
	 * Place prise par le HUD de Minecraft (barre rapide, jauges, réticule), donnée en pixels d'interface à son échelle, pour un
	 * élément du HUD du mod en cours de dessin.
	 */
	public static int minecraftPixels(int pixels) {
		if (hud == UiScaleRule.SAME_AS_MINECRAFT) {
			return pixels;
		}
		Minecraft minecraft = Minecraft.getInstance();
		return UiScaleRule.convert(pixels, minecraftScale(minecraft), minecraft.getWindow().getGuiScale());
	}

	/** Hauteur de la fenêtre en pixels d'interface à l'échelle de Minecraft : celle où il place son HUD. */
	public static int minecraftHeight() {
		Minecraft minecraft = Minecraft.getInstance();
		return Math.ceilDiv(minecraft.getWindow().getHeight(), minecraftScale(minecraft));
	}

	/**
	 * Exécute {@code body} avec la fenêtre à l'échelle {@code scale} : il lit la largeur et la hauteur de cette échelle, et la
	 * transformation le ramène aux pixels de l'image en cours. L'échelle d'avant est rendue même si {@code body} échoue ; si un
	 * écran s'est ouvert ou fermé pendant ce temps, ou si la fenêtre a changé, c'est l'échelle qui vaut maintenant.
	 */
	private static void withScale(Minecraft minecraft, GuiGraphicsExtractor graphics, int scale, Runnable body) {
		Window window = minecraft.getWindow();
		int before = window.getGuiScale();
		if (scale == before) {
			body.run();
			return;
		}
		int decided = decisions;
		float ratio = (float) scale / before;
		graphics.pose().pushMatrix();
		try {
			graphics.pose().scale(ratio, ratio);
			window.setGuiScale(scale);
			body.run();
		} finally {
			graphics.pose().popMatrix();
			window.setGuiScale(decided == decisions ? before : scaleOf(minecraft, minecraft.gui.screen(), minecraftScale(minecraft)));
		}
	}
}
