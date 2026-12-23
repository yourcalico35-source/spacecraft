package com.spacecraft.grid.gas;

import java.util.Locale;

/** Gaz transportés par les réseaux de convoyeurs (litres). */
public enum GasType {
	OXYGEN,
	HYDROGEN;

	/** Suffixe des clés de traduction ({@code gas.spacecraft.<id>}). */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}
}
