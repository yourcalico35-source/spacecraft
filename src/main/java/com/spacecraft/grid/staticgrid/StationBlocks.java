package com.spacecraft.grid.staticgrid;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * Blocs de station, pour les foreuses ({@code DrillRules}) : une station est une grille statique ({@link StaticGrid}), composante
 * connexe de membres de grille posés dans le monde qui contient au moins une block entity du mod. Un bloc vanilla de
 * construction ({@code #spacecraft:grid_member}) qui lui est relié en fait partie ; isolé (village, ruine, maison vanilla, ou
 * collé à une armure sans block entity), il n'en fait pas partie.
 * <p>
 * Retard de l'index (revue M4 du chantier des foreuses) : un bloc posé contre une seule grille y est indexé au passage suivant
 * (au plus un tick) ; tout autre changement ({@link StaticGridManager} : bloc qui relie deux grilles, fusion ; bloc posé contre
 * un membre qui n'est encore dans aucune grille, comme un composant sans block entity ; grille qui s'étend dans un chunk de
 * frontière qui vient de devenir accessible) n'est indexé qu'à la reconstruction de la grille, au moins
 * {@link StaticGridManager#REBUILD_COOLDOWN} ticks après sa construction, plus si le plafond multijoueur
 * ({@link StaticGridManager#rebuildCellsPerTick}) la reporte. Pendant ce délai, ces cases restent forables. Les cases d'une
 * grille tronquée au-delà de {@code GridMembership#MAX_GRID_BLOCKS} ne sont jamais indexées : elles restent forables.
 */
public final class StationBlocks {
	private StationBlocks() {
	}

	/**
	 * La position est-elle indexée par une grille statique ? Lecture de l'index sans passage ({@code flush}) ni création de
	 * gestionnaire, en O(1) : un outil qui la demande en plein tick ne reconstruit aucune grille. Un bloc relié à une station
	 * pendant le tick courant n'est vu qu'au passage suivant, soit au plus un tick de retard (début du tick du niveau).
	 */
	public static boolean isStationBlock(ServerLevel level, BlockPos pos) {
		StaticGridManager manager = StaticGridManager.existing(level);
		return manager != null && manager.indexedGrid(pos.asLong()) != null;
	}
}
