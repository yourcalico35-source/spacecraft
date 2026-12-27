package com.spacecraft.client.logic;

import com.spacecraft.client.sound.UiSounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;

/**
 * Bouton-widget au style du terminal de grille : un vrai {@link Button} (clavier, focus, narration, clics des tests) dessiné
 * comme les boutons du terminal ({@link LogicUi#button}) ou comme ses onglets ({@link LogicUi#tab}).
 *
 * <p>Les bornes du widget sont l'intérieur du bouton, comme les coordonnées passées à {@link LogicUi#button} : le cadre
 * déborde d'un pixel tout autour ; un onglet occupe exactement ses bornes ({@value LogicUi#TAB_HEIGHT} pixels de haut). Le
 * survol est celui de la souris, ou le focus quand on navigue au clavier. Un onglet choisi est inactif : ni clic, ni main.
 */
public class LogicButton extends Button {
	private final boolean tab;
	private boolean lit;

	protected LogicButton(int x, int y, int width, int height, Component label, OnPress onPress, boolean tab) {
		super(x, y, width, height, label, onPress, DEFAULT_NARRATION);
		this.tab = tab;
	}

	/** Bouton dont l'intérieur est le rectangle donné (le cadre déborde d'un pixel). */
	public static LogicButton button(int x, int y, int width, int height, Component label, OnPress onPress) {
		return new LogicButton(x, y, width, height, label, onPress, false);
	}

	/** Onglet de {@value LogicUi#TAB_HEIGHT} pixels de haut ; choisi, il est inactif. */
	public static LogicButton tab(int x, int y, int width, Component label, boolean selected, OnPress onPress) {
		LogicButton button = new LogicButton(x, y, width, LogicUi.TAB_HEIGHT, label, onPress, true);
		button.setLit(selected);
		return button;
	}

	/** Bouton allumé (cadre vert, comme la marche d'un bloc au terminal), ou onglet choisi. */
	public boolean lit() {
		return lit;
	}

	public void setLit(boolean lit) {
		this.lit = lit;
		if (tab) {
			active = !lit;
		}
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		Minecraft minecraft = Minecraft.getInstance();
		boolean hovered = isHovered() || isFocused() && minecraft.getLastInputType().isKeyboard();
		if (tab) {
			LogicUi.tab(graphics, minecraft.font, getX(), getY(), getWidth(), getMessage(), lit, hovered && active);
		} else {
			LogicUi.button(graphics, minecraft.font, getX(), getY(), getWidth(), getHeight(), getMessage(), hovered, lit, active);
		}
	}

	@Override
	public void playDownSound(SoundManager sounds) {
		UiSounds.click(sounds);
	}

	@Override
	protected void handleCursor(GuiGraphicsExtractor graphics) {
		// Onglet choisi : rien à cliquer, pas de curseur « interdit » non plus.
		if (!(tab && lit)) {
			super.handleCursor(graphics);
		}
	}
}
