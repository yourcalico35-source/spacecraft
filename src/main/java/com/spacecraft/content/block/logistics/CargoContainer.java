package com.spacecraft.content.block.logistics;

/** Conteneur cargo, à l'une ou l'autre taille ({@link CargoContainerBlock}, {@link LargeCargoContainerBlock}). */
public interface CargoContainer {
	/** Rangées de neuf emplacements. */
	int rows();
}
