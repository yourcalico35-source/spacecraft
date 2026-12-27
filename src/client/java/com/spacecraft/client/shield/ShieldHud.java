package com.spacecraft.client.shield;

import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.remote.RemoteHud;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.shield.ShieldGeneratorBlockEntity.Phase;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/** Intégrité du bouclier dans le cockpit, juste sous le panneau du vaisseau (appelé par {@code ShipHudElement}). */
public final class ShieldHud {
	private static final String GUI = "gui.spacecraft.shield.hud";
	/** {@code VITALS} : hauteur de la barre d'objets, des cœurs et des bulles d'air, en bas de l'écran. */
	private static final int GAP = 4, SLOTS = 20, VITALS = 50;

	private ShieldHud() {
	}

	public static void draw(GuiGraphicsExtractor g, Font font, ShipEntity ship, int x, int y) {
		ShieldRenderer.Shield shield = ShieldRenderer.of(ship);
		if (shield == null) {
			return;
		}
		Phase phase = shield.phase();
		int height = HudPalette.panelHeight(2);
		y += GAP;
		if (y + height > g.guiHeight() - VITALS) { // écran trop bas : à droite des panneaux, en haut, plutôt que sur les cœurs
			x += HudPalette.WIDTH + GAP;
			y = ClientRemoteView.hasSession() ? RemoteHud.bottom() + GAP : HudPalette.MARGIN; // le panneau de la commande à distance est là
		}
		HudPalette.panel(g, font, x, y, height, Component.translatable(GUI));
		double charge = phase == Phase.OFF ? 0 : shield.charge;
		boolean bad = phase == Phase.BROKEN || phase == Phase.STARVED;
		int tint = 0xFF000000 | ShieldRenderer.tint(charge);
		String percent = (int) Math.ceil(charge * 100 - 0.05) + " %";
		int px = x + HudPalette.PADDING, right = x + HudPalette.WIDTH - HudPalette.PADDING, row = y + HudPalette.TITLE + HudPalette.PADDING;
		g.text(font, percent, right - font.width(percent), row, phase == Phase.OFF ? HudPalette.LABEL : charge <= 0 ? HudPalette.BAD : tint, false);
		// Une jauge en vingt cases, qui se vident une à une.
		int slot = 5;
		for (int i = 0; i < SLOTS; i++) {
			boolean full = charge * SLOTS > i + 0.02;
			g.fill(px + i * slot, row + 1, px + i * slot + slot - 1, row + 7, full ? tint : HudPalette.TRACK);
		}
		Component said = switch (phase) {
			case OFF -> Component.translatable(GUI + ".off");
			case UP -> Component.translatable(GUI + ".up");
			case CHARGING -> Component.translatable(GUI + ".charging");
			case BROKEN -> Component.translatable(GUI + ".broken", shield.seconds());
			case STARVED -> Component.translatable(GUI + ".power");
		};
		g.text(font, said, px, row + HudPalette.ROW + 1, bad ? HudPalette.BAD : HudPalette.LABEL, false);
	}
}
