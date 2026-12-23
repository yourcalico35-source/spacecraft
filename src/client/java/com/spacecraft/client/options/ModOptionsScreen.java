package com.spacecraft.client.options;

import com.spacecraft.client.ModUiScale;
import com.spacecraft.core.UiScaleRule;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.Component;

/**
 * Page « Options de SpaceCraft » (menu Options, bouton « SpaceCraft… ») : échelle des écrans du mod et échelle de son HUD
 * ({@link ModUiScale}), avec les mêmes boutons et le même maximum que l'échelle de l'interface de Minecraft. La page est un écran du
 * mod : elle prend tout de suite l'échelle choisie. Chaque changement est enregistré aussitôt.
 */
public final class ModOptionsScreen extends OptionsSubScreen {
	/** Libellé du bouton du menu Options. */
	public static final Component BUTTON = Component.translatable("options.spacecraft.button");
	private static final Component TITLE = Component.translatable("options.spacecraft.title");

	private final OptionInstance<Integer> screenScale = scale("options.spacecraft.screen_scale", ModUiScale.screens(), ModUiScale::setScreens);
	private final OptionInstance<Integer> hudScale = scale("options.spacecraft.hud_scale", ModUiScale.hud(), ModUiScale::setHud);

	public ModOptionsScreen(Screen lastScreen, Options options) {
		super(lastScreen, options, TITLE);
	}

	@Override
	protected void addOptions() {
		if (list != null) {
			list.addBig(screenScale);
			list.addBig(hudScale);
		}
	}

	/**
	 * Option d'échelle, partie du choix enregistré : le donner par {@code set} le ramènerait au maximum de la fenêtre du moment et
	 * l'enregistrerait ainsi.
	 */
	private static OptionInstance<Integer> scale(String key, int choice, IntConsumer save) {
		return new OptionInstance<>(key, OptionInstance.cachedConstantTooltip(Component.translatable(key + ".tooltip")),
			(caption, value) -> value == UiScaleRule.SAME_AS_MINECRAFT ? Component.translatable("options.spacecraft.same_as_minecraft")
				: Component.literal(Integer.toString(value)),
			new OptionInstance.ClampingLazyMaxIntRange(UiScaleRule.SAME_AS_MINECRAFT, ModOptionsScreen::maxScale, Integer.MAX_VALUE - 1), choice,
			save::accept);
	}

	/** Plus grande échelle de la fenêtre, comme pour l'option de Minecraft. */
	private static int maxScale() {
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.getWindow().calculateScale(0, minecraft.isEnforceUnicode());
	}
}
