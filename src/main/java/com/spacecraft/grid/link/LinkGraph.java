package com.spacecraft.grid.link;

import com.spacecraft.grid.BlockGrid;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Connecteurs verrouillés vus par {@link PowerLinks} et {@link ConveyorLinks} : chaque connecteur a une clé stable, une
 * grille courante (relue à chaque appel : une grille statique est remplacée quand elle est refaite), une position sur cette
 * grille et un partenaire. En jeu : {@link GridLinkTable} ; en test : une table synthétique.
 *
 * @param <K> clé d'un connecteur
 */
public interface LinkGraph<K> {
	/** Change à chaque modification de l'ensemble des liens. */
	int version();

	/** Connecteurs verrouillés portés par cette grille. */
	List<K> connectorsOn(BlockGrid grid);

	/** Connecteur en face, ou null. */
	@Nullable K partner(K connector);

	/** Grille courante du connecteur, ou null (non chargée, pas encore construite). */
	@Nullable BlockGrid gridOf(K connector);

	/** Position du connecteur sur sa grille (locale pour un vaisseau, monde pour une grille statique). */
	BlockPos posOf(K connector);
}
