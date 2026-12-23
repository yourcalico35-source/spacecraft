package com.spacecraft.client.logic;

import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Confirmation au style du terminal de grille : petit panneau acier centré, titre ambre dans le bandeau, message clair sur
 * plusieurs lignes, boutons « Oui » et « Non » ({@link LogicButton}). Reste un {@link ConfirmScreen} : même rappel, Échap
 * vaut « Non », mêmes libellés {@code gui.yes} / {@code gui.no}.
 */
public class LogicConfirmScreen extends ConfirmScreen {
	private static final int MAX_WIDTH = 260;
	private static final int PAD = 8;
	private static final int LINE = 10;
	private static final int BUTTON_WIDTH = 64;
	private static final int BUTTON_HEIGHT = 12;

	private final Component message;
	private List<FormattedCharSequence> lines = List.of();
	private int boxX;
	private int boxY;
	private int boxWidth;
	private int boxHeight;

	public LogicConfirmScreen(BooleanConsumer callback, Component title, Component message) {
		super(callback, title, message);
		this.message = message;
	}

	@Override
	protected void init() {
		// Pas de ConfirmScreen#init (colonne vanilla centrée) : boîte du terminal, mêmes boutons et même rappel.
		boxWidth = Math.min(MAX_WIDTH, width - 16);
		lines = font.split(message, boxWidth - 2 * PAD);
		boxHeight = 22 + lines.size() * LINE + 8 + BUTTON_HEIGHT + 10;
		boxX = (width - boxWidth) / 2;
		boxY = (height - boxHeight) / 2;
		int buttonY = boxY + boxHeight - 10 - BUTTON_HEIGHT;
		int buttonsX = boxX + (boxWidth - 2 * BUTTON_WIDTH - 8) / 2;
		yesButton = addRenderableWidget(LogicButton.button(buttonsX, buttonY, BUTTON_WIDTH, BUTTON_HEIGHT, yesButtonComponent, b -> callback.accept(true)));
		noButton = addRenderableWidget(LogicButton.button(buttonsX + BUTTON_WIDTH + 8, buttonY, BUTTON_WIDTH, BUTTON_HEIGHT, noButtonComponent,
			b -> callback.accept(false)));
	}

	@Override
	protected void repositionElements() {
		rebuildWidgets();
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		LogicUi.panel(graphics, boxX, boxY, boxWidth, boxHeight);
		LogicUi.header(graphics, boxX, boxY, boxWidth);
		graphics.text(font, LogicUi.trim(font, title.getString(), boxWidth - 2 * PAD), boxX + PAD, boxY + 6, LogicUi.AMBER, false);
		for (int i = 0; i < lines.size(); i++) {
			graphics.text(font, lines.get(i), boxX + PAD, boxY + 22 + i * LINE, LogicUi.TEXT, false);
		}
	}

	/** Fond du jeu assombri sans flou, comme le terminal et l'inventaire. */
	@Override
	public boolean isInGameUi() {
		return true;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
