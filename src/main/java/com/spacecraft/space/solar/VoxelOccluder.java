package com.spacecraft.space.solar;

/**
 * Grille de voxels vue par un rayon solaire ({@link SolarRaycast}) : monde (lecture non chargeante) ou blocs d'un
 * vaisseau (repère local). Java pur, testable sans Minecraft.
 */
@FunctionalInterface
public interface VoxelOccluder {
	/** Le voxel laisse passer la lumière : le rayon continue. */
	int CLEAR = 0;
	/** Le voxel arrête la lumière : ombre. */
	int BLOCKED = 1;
	/** Rien à lire plus loin (chunk absent, sortie du haut du monde, hors du vaisseau) : le rayon s'arrête, dégagé. */
	int END_CLEAR = 2;

	/** État du voxel (x, y, z) : {@link #CLEAR}, {@link #BLOCKED} ou {@link #END_CLEAR}. */
	int sample(int x, int y, int z);
}
