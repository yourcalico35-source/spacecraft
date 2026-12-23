package com.spacecraft.grid;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.power.PowerNetwork;
import java.util.Collection;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Ensemble de blocs reliés (grille statique dans le monde ou vaisseau) partageant un réseau
 * électrique et des réseaux de convoyeurs. Rien n'est persisté : une grille se reconstruit à
 * partir de ses blocs, l'état durable (charge, inventaires) vit dans les block entities.
 */
public interface BlockGrid {
	/** Identifiant d'exécution, pour l'affichage et le débogage (change après un recalcul). */
	long id();

	/** Nombre de blocs membres. */
	int size();

	boolean contains(BlockPos gridPos);

	/** Block entities fonctionnelles de la grille. */
	Collection<SEBlockEntity> blockEntities();

	PowerNetwork power();

	/**
	 * Réseau de convoyeurs passant par ce bloc, ou null s'il n'est pas relié à un convoyeur/inventaire. Depuis P8 (lot B),
	 * réseau combiné si celui de la grille est relié à d'autres par des connecteurs verrouillés ({@code ConveyorLinks}).
	 */
	@Nullable ConveyorNetwork conveyorNetwork(BlockPos gridPos);

	/**
	 * Réseau de convoyeurs propre à cette grille à ce bloc, sans les grilles reliées par connecteur (P8, lot B) ; par défaut
	 * {@link #conveyorNetwork}, pour une grille qui ne partage rien.
	 */
	default @Nullable ConveyorNetwork ownConveyorNetwork(BlockPos gridPos) {
		return conveyorNetwork(gridPos);
	}
}
