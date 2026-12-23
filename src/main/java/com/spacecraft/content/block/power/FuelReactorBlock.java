package com.spacecraft.content.block.power;

import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Bloc de réacteur à uranium (P6B_DESIGN §5) : le petit (2×2×2) et le grand (3×3×3), tous deux {@link ReactorBlock}. La block entity
 * ({@code ReactorBlockEntity}) y lit sa définition ; les deux portent l'état visible {@link ReactorBlock#ACTIVE}.
 */
public interface FuelReactorBlock {
	/** Sortie maximale et nombre d'emplacements de ce réacteur. */
	BlockDefinitions.ReactorDefinition definition();
}
