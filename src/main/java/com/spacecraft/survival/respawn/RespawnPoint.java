package com.spacecraft.survival.respawn;

import com.spacecraft.grid.GridContext;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/** Block entity qui peut servir de point de réapparition (salle médicale, kit de survie). */
public interface RespawnPoint {
	/** Ce bloc est-il une station de réapparition ? Faux pour une machine de la même classe qui n'en est pas une (assembleur). */
	default boolean isRespawnStation() {
		return true;
	}

	/**
	 * Case d'arrivée (pieds) dans le repère de la grille : devant la face avant, sinon au-dessus, deux blocs libres ; null
	 * s'il n'y a pas de place ou si ce bloc n'est pas une station de réapparition.
	 */
	@Nullable BlockPos respawnCell(GridContext context);

	/**
	 * La station peut faire réapparaître : fonctionnelle, avec une source d'énergie sur sa grille ou une grille reliée, ou une partie
	 * de sa construction pas chargée où elle pourrait se trouver ({@code SuitStation#respawnPowered}).
	 */
	boolean respawnAvailable(GridContext context);

	/** Lacet local du joueur qui réapparaît (il regarde la station). */
	float respawnYaw();
}
