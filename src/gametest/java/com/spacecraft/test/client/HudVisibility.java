package com.spacecraft.test.client;

import net.minecraft.client.Minecraft;

/**
 * Interface masquée (touche F1) des tests client. En 26.2, l'état n'est plus le champ {@code Options#hideGui} : il est porté par
 * le {@code Hud} ({@code isHidden}, {@code toggle}), qui n'a pas de mutateur direct ; on bascule donc seulement s'il diffère.
 */
public final class HudVisibility {
	private HudVisibility() {
	}

	/** Masque ({@code true}) ou affiche ({@code false}) l'interface, comme F1. À appeler sur le fil du client. */
	public static void hide(Minecraft minecraft, boolean hidden) {
		if (minecraft.gui.hud.isHidden() != hidden) {
			minecraft.gui.hud.toggle();
		}
	}
}
