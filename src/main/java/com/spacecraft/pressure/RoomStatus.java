package com.spacecraft.pressure;

/** État d'une pièce. */
public enum RoomStatus {
	/** Étanche : elle garde son O2. */
	SEALED,
	/** Non étanche : son O2 est perdu, une bouche ne la remplit pas. */
	LEAKING,
	/** Recalcul impossible pour l'instant (chunk inaccessible) : état et O2 figés jusqu'au prochain calcul. */
	PENDING;

	private static final RoomStatus[] VALUES = values();

	public static RoomStatus byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : PENDING;
	}
}
