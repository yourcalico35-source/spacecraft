package com.spacecraft.client.hud;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.seat.WorldSeatEntity;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * Panneau du siège de commande d'une grille du monde (non assemblée), à la place du HUD du pilote : le joueur est assis mais
 * ne pilote rien. Il le dit (« pilotage : grille non assemblée »), rappelle la barre d'outils et le terminal du siège, et la
 * touche pour se lever. Siège passager : ni barre d'outils ni terminal, le panneau ne garde que la touche pour se lever. Même
 * place et même style que {@link ShipHudElement} (sous le panneau de la combinaison).
 */
public final class SeatHudElement implements HudElement {
	private static final int ROWS = 4;
	/** Siège passager : ce qu'il est, et la touche pour se lever. */
	private static final int PASSENGER_ROWS = 2;
	/** Écart vertical sous le panneau de la combinaison. */
	private static final int GAP = 4;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		WorldSeatEntity mount = ClientSeat.worldSeat();
		// Vue déportée (lot 4) : le HUD du drone prend la place ; le siège du corps n'est plus celui qu'on commande.
		if (mount == null || minecraft.gui.hud.isHidden() || ClientRemoteView.isViewing()) {
			return;
		}
		Font font = minecraft.font;
		int x0 = HudPalette.MARGIN;
		int suit = SuitHudElement.height(minecraft);
		int y0 = suit > 0 ? HudPalette.MARGIN + suit + GAP : HudPalette.MARGIN;
		boolean passenger = !ClientSeat.isAtControls();
		HudPalette.panel(graphics, font, x0, y0, HudPalette.panelHeight(passenger ? PASSENGER_ROWS : ROWS),
			Component.translatable("hud.spacecraft.seat.title"));
		int y = y0 + HudPalette.TITLE + HudPalette.PADDING;
		if (passenger) {
			row(graphics, font, y, Component.translatable("hud.spacecraft.seat.piloting"), Component.translatable("hud.spacecraft.seat.passenger"),
				HudPalette.LABEL);
			y += HudPalette.ROW;
			row(graphics, font, y, Component.translatable("hud.spacecraft.seat.stand_up"), minecraft.options.keyShift.getTranslatedKeyMessage(),
				HudPalette.AMBER);
			return;
		}
		row(graphics, font, y, Component.translatable("hud.spacecraft.seat.piloting"), Component.translatable("hud.spacecraft.seat.not_a_ship"),
			HudPalette.BAD);
		y += HudPalette.ROW;
		// Emplacements numérotés 1 à 9 comme la barre affichée (les touches réelles dépendent du clavier : « & » à « ç » en AZERTY).
		row(graphics, font, y, Component.translatable("hud.spacecraft.seat.toolbar"), Component.literal("1–9"), HudPalette.AMBER);
		y += HudPalette.ROW;
		row(graphics, font, y, Component.translatable("hud.spacecraft.seat.terminal"), ModKeyMappings.TERMINAL.getTranslatedKeyMessage(),
			HudPalette.AMBER);
		y += HudPalette.ROW;
		row(graphics, font, y, Component.translatable("hud.spacecraft.seat.stand_up"), minecraft.options.keyShift.getTranslatedKeyMessage(),
			HudPalette.AMBER);
	}

	private static void row(GuiGraphicsExtractor graphics, Font font, int y, Component label, Component value, int color) {
		graphics.text(font, label, HudPalette.MARGIN + HudPalette.PADDING, y, HudPalette.LABEL, false);
		graphics.text(font, value, HudPalette.MARGIN + HudPalette.WIDTH - HudPalette.PADDING - font.width(value), y, color, false);
	}
}
