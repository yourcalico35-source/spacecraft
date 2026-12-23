package com.spacecraft.grid.conveyor;

import net.minecraft.world.item.Item;
import org.jspecify.annotations.Nullable;

/**
 * Passage d'un réseau de convoyeurs vers un autre (trieur, {@code ConveyorConnectable#isConveyorBoundary}) : il n'appartient à aucun
 * des deux réseaux, mais une <em>demande</em> (ingrédient réclamé par la file d'un assembleur) peut le traverser
 * ({@link ConveyorNetwork#request}). Connu des deux réseaux qu'il sépare ({@link ConveyorNetwork#gates}).
 */
public interface ConveyorGate {
	/**
	 * Réseau de l'autre côté, vu de {@code from}, si une demande de {@code item} peut traverser maintenant, dans un sens comme dans
	 * l'autre ; null sinon (passage fermé, hors service, sans énergie, objet hors filtre, côté non relié, ou même réseau des deux côtés).
	 */
	@Nullable ConveyorNetwork across(ConveyorNetwork from, Item item);
}
