package com.spacecraft.survival.look;

import java.util.Locale;
import net.minecraft.network.chat.Component;

/** Aspect de la peinture d'une pièce de la tenue. L'ordre est celui de la sauvegarde et du réseau : ajouter à la fin. */
public enum Finish {
	MATTE, METAL, WORN, CAMO;

	public static final Finish[] ALL = values();

	/** Finition de ce numéro ; mate s'il est inconnu (données d'une autre version). */
	public static Finish of(int index) {
		return index >= 0 && index < ALL.length ? ALL[index] : MATTE;
	}

	public Component title() {
		return Component.translatable("gui.spacecraft.look.finish." + name().toLowerCase(Locale.ROOT));
	}
}
