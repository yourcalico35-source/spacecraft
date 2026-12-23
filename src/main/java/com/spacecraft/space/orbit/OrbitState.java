package com.spacecraft.space.orbit;

/**
 * État orbital d'un vaisseau, transmis au HUD du pilote ({@code PilotStatusPayload#orbitState}) : l'ordre des constantes
 * est celui du réseau (octet), ne pas le changer.
 */
public enum OrbitState {
	/** Loin des seuils. */
	NONE,
	/** Le seuil approche : la destination est préchargée. */
	APPROACH,
	/** Seuil franchi, chunks de destination pas encore prêts. */
	WAITING,
	/** Seuil franchi, aucune place libre à l'arrivée (terrain, autre vaisseau). */
	OBSTRUCTED,
	/** Vaisseau trop grand pour que ses chunks de destination soient tous chargés. */
	TOO_LARGE,
	/** Destination hors de la bordure du monde. */
	OUTSIDE_BORDER;

	private static final OrbitState[] VALUES = values();

	public static OrbitState byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : NONE;
	}

	/** Vrai si le vaisseau a franchi le seuil et attend de pouvoir passer. */
	public boolean isWaiting() {
		return this != NONE && this != APPROACH;
	}
}
