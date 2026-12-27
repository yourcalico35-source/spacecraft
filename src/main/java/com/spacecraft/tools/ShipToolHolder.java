package com.spacecraft.tools;

/** Bloc qui porte un outil de vaisseau, à l'une ou l'autre taille ({@link ShipToolBlock}, {@link LargeShipToolBlock}). */
public interface ShipToolHolder {
	ShipToolKind kind();
}
