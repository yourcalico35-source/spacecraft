package com.spacecraft.pressure;

/** Cause d'une fuite (pièce non étanche). */
public enum LeakReason {
	/** Ouverture vers une colonne à l'air libre (au-dessus du heightmap {@code WORLD_SURFACE}, ou au-dessus du monde). */
	SKY,
	/** Ouverture sous le fond du monde. */
	VOID,
	/** À bord : ouverture vers l'extérieur de la boîte des blocs du vaisseau. */
	BOUNDS,
	/** Volume au-delà de {@link PressureSettings#maxRoomCells} : grotte, hangar trop grand, Nether. */
	TOO_LARGE;

	private static final LeakReason[] VALUES = values();

	public static LeakReason byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : SKY;
	}

	/** Une fuite par une ouverture réelle (pas par la taille) : elle a des brèches, elle peut souffler. */
	public boolean hasBreach() {
		return this != TOO_LARGE;
	}
}
