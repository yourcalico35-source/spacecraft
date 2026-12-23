package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.options.controls.KeyBindsList;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.network.chat.Component;

/**
 * Menu « Commandes » de Minecraft : le nom de chaque touche du mod tient à gauche du bouton de la touche, en anglais et en français.
 * Mise en page vanilla ({@code KeyBindsList}) : rangée de 340 px, bouton de la touche (75 px) et « Réinitialiser » (50 px) calés à
 * droite contre la barre de défilement ; le nom part du bord gauche de la rangée (+ 2 px) et la marque de conflit se dessine 6 px à
 * gauche du bouton : un nom plus large que {@value #MAX_NAME_WIDTH} px déborde sur le bouton. Capture {@code keys_01_commandes_mod}
 * (liste défilée jusqu'aux touches du mod).
 */
public class KeyBindingsClientGameTest implements FabricClientGameTest {
	/** Largeur maximale d'un nom de touche (px de l'interface) : 340 − 75 − 5 − 50 − 10 + 8 (barre) − 2 (marge) − 6 (conflit) − 10. */
	private static final int MAX_NAME_WIDTH = 190;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		List<String> tooWide = context.computeOnClient(minecraft -> {
			Font font = minecraft.font;
			ClientLanguage french = ClientLanguage.loadFrom(minecraft.getResourceManager(), List.of("en_us", "fr_fr"), false);
			List<String> problems = new ArrayList<>();
			int count = 0;
			for (KeyMapping key : minecraft.options.keyMappings) {
				if (key.getCategory() != ModKeyMappings.CATEGORY) {
					continue;
				}
				count++;
				int english = font.width(Component.translatable(key.getName()));
				String frenchName = french.getOrDefault(key.getName(), key.getName());
				int frenchWidth = font.width(frenchName);
				SpaceCraft.LOGGER.info("[KeyBindings] {} : anglais {} px, français {} px (« {} »)", key.getName(), english, frenchWidth, frenchName);
				if (english > MAX_NAME_WIDTH) {
					problems.add(key.getName() + " (anglais, " + english + " px)");
				}
				if (frenchWidth > MAX_NAME_WIDTH) {
					problems.add(key.getName() + " (français, " + frenchWidth + " px)");
				}
			}
			if (count == 0) {
				problems.add("aucune touche du mod trouvée dans les options");
			}
			return problems;
		});
		if (!tooWide.isEmpty()) {
			throw new AssertionError("noms de touches trop larges pour le menu des commandes : " + tooWide);
		}

		// Le fournisseur s'exécute sur le fil du client : options lues directement.
		context.setScreen(() -> new KeyBindsScreen(null, Minecraft.getInstance().options));
		context.waitForScreen(KeyBindsScreen.class);
		context.runOnClient(minecraft -> {
			for (GuiEventListener child : minecraft.gui.screen().children()) {
				if (child instanceof KeyBindsList list) {
					list.setScrollAmount(list.maxScrollAmount());
				}
			}
		});
		context.waitTicks(2);
		Shots.take(context, "keys_01_commandes_mod");
		context.setScreen(() -> null);
	}
}
