package com.spacecraft.space;

import com.spacecraft.space.slice.SpaceSliceLevels;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Règles communes à toute la pile de l'espace (P6C_DESIGN §D.4) : un niveau « comme l'espace » est l'une des tranches
 * ({@code spacecraft:space}, {@code space_up1…7}, {@code space_down1…7}) ou une dimension qui en joue le rôle par la surcharge
 * de test ({@link com.spacecraft.core.TestHooks#sliceLevels()}). Y valent : gravité naturelle nulle (entités, vaisseaux),
 * air irrespirable et vide (propulseurs), pas de pluie (M12), pas de disque sombre sous l'horizon (M13), solaire spatial
 * (par le type de dimension partagé, sans lumière du ciel), eau et lave figées ({@link #fluidsFrozen}, mixins C18 et C19),
 * plantes qui ne poussent que dans une pièce respirable du monde ({@link SpaceGrowth}, mixins C20 et C21).
 *
 * <p>Ce qui est propre à la tranche 0 (Terre, astéroïde de départ, transitions orbitales) compare au contraire la clé à
 * {@link SpaceDimensions#SPACE}. Sûr depuis tous les fils, client compris (indice déduit du nom de la clé).
 */
public final class SpaceRules {
	private SpaceRules() {
	}

	/** Le niveau est une tranche de l'espace (ou en joue le rôle en test). */
	public static boolean isSpaceLike(Level level) {
		return SpaceSliceLevels.isSlice(level.dimension());
	}

	/** La dimension est une tranche de l'espace (ou en joue le rôle en test). */
	public static boolean isSpaceLike(ResourceKey<Level> dimension) {
		return SpaceSliceLevels.isSlice(dimension);
	}

	/**
	 * Eau et lave figées (mixins C18 et C19) : ni tic planifié de fluide (écoulement, assèchement, création de source, lave sur
	 * l'eau), ni tic aléatoire de fluide (feu de la lave), ni mélange à la pose ou au changement d'un voisin. Les seaux posent
	 * et reprennent les sources comme d'habitude ; une source posée ne coule pas.
	 */
	public static boolean fluidsFrozen(Level level) {
		return isSpaceLike(level);
	}
}
