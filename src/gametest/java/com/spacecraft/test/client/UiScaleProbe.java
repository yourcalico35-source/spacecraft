package com.spacecraft.test.client;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.jspecify.annotations.Nullable;

/**
 * Échelle à laquelle un élément a vraiment été dessiné à la dernière image ({@code UiScaleProbeMixin}, au début de son
 * {@code extractRenderState}) : le HUD, les notifications, les sous-titres et F3 de Minecraft, et la combinaison du mod.
 * Ne note rien hors de {@link #recording}.
 */
public final class UiScaleProbe {
	/**
	 * @param scale échelle lue sur la fenêtre par l'élément
	 * @param drawn échelle à l'écran : transformation du dessin × échelle de l'image
	 * @param width largeur d'interface lue par l'élément
	 */
	public record Sample(int scale, float drawn, int width) {
	}

	private static final Map<Class<?>, Sample> SAMPLES = new ConcurrentHashMap<>();
	public static volatile boolean recording;

	private UiScaleProbe() {
	}

	/** Appelé par le mixin de test, pendant l'extraction de l'image. */
	public static void record(Class<?> element, GuiGraphicsExtractor graphics) {
		if (recording) {
			Minecraft minecraft = Minecraft.getInstance();
			int frame = minecraft.gameRenderer.gameRenderState().windowRenderState.guiScale;
			SAMPLES.put(element, new Sample(minecraft.getWindow().getGuiScale(), graphics.pose().m00() * frame, graphics.guiWidth()));
		}
	}

	/** Oublie les mesures : la prochaine lecture vient d'une image dessinée après cet appel. */
	public static void clear() {
		SAMPLES.clear();
	}

	public static @Nullable Sample of(Class<?> element) {
		return SAMPLES.get(element);
	}
}
