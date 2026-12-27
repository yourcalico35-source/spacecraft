package com.spacecraft.content.block.life;

import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.gas.GasType;

/** Réservoir de gaz, à l'une ou l'autre taille ({@link GasTankBlock}, {@link LargeGasTankBlock}) : ce que lit sa block entity. */
public interface GasTank {
	/** Gaz stocké. */
	GasType gas();

	/** Contenance et masse. */
	BlockDefinitions.GasTankDefinition definition();
}
