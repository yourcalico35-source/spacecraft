package com.spacecraft.logic.screen;

import org.jspecify.annotations.Nullable;

/**
 * Bandeau d'un écran (SCREENS_DESIGN §1) : la page affichée n'est plus tenue à jour par le programme qui l'a écrite. Elle reste
 * lisible, grisée. Écrit par son rang dans les paquets et les sauvegardes : ne pas changer l'ordre.
 */
public enum ScreenNotice {
	NONE,
	/** Programme arrêté, vidé, détruit, sans énergie ou désactivé par le serveur. */
	STOPPED,
	/** Programme en erreur. */
	ERROR;

	private static final ScreenNotice[] VALUES = values();

	/** Bandeau de ce rang, ou null. */
	public static @Nullable ScreenNotice byIndex(int index) {
		return index >= 0 && index < VALUES.length ? VALUES[index] : null;
	}

	/** Clé du texte du bandeau (sans objet pour {@link #NONE}). */
	public String textKey() {
		return this == ERROR ? "gui.spacecraft.screen.notice.error" : "gui.spacecraft.screen.notice.stopped";
	}
}
