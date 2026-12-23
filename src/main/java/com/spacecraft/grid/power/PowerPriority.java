package com.spacecraft.grid.power;

import java.util.Locale;

/**
 * Classes de consommateurs, servies dans l'ordre de déclaration (la première est prioritaire).
 * En pénurie, une classe n'est alimentée qu'une fois les précédentes entièrement servies.
 */
public enum PowerPriority {
	LIFE_SUPPORT,
	DEFENSE,
	THRUSTERS,
	UTILITY,
	FACTORY,
	CHARGING;

	private static final PowerPriority[] VALUES = values();

	public static int count() {
		return VALUES.length;
	}

	public static PowerPriority byOrdinal(int ordinal) {
		return VALUES[ordinal];
	}

	/** Suffixe des clés de traduction ({@code priority.spacecraft.<id>}). */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}
}
