package com.spacecraft.client.render;

import net.minecraft.core.SectionPos;

/**
 * Recentrage des sections de rendu sur la caméra (mixin M25 sur {@code RotatingSectionStorage#repositionCenter}, P6C_DESIGN
 * « À-coups tous les 16 blocs (2026-12-25) ») : quelles colonnes restent en place quand la caméra change de section.
 *
 * <p>Le stockage est une grille de {@code (2r + 1)²} colonnes : la colonne {@code (gridX, gridZ)} porte la seule colonne de
 * sections de la zone affichée qui lui est congrue modulo {@code 2r + 1}. Une colonne de la nouvelle zone qui était déjà dans
 * l'ancienne est donc au même endroit de la grille, avec les mêmes sections : il n'y a rien à y relire. La hauteur n'entre pas dans
 * ce calcul : un changement de Y seul ne déplace aucune section.
 */
public final class SectionColumns {
	/**
	 * Propriété système de mesure : {@code -Dspacecraft.vanillaSectionReposition=true} rend le chemin vanilla (avant/après) ; le mixin
	 * n'est alors pas appliqué ({@code SpaceCraftClientMixinPlugin}).
	 */
	public static final String VANILLA_PROPERTY = "spacecraft.vanillaSectionReposition";
	/**
	 * Au-delà, le centre est celui d'un stockage jamais placé ({@code Integer.MIN_VALUE}) ou n'a pas de sens : la zone déborderait
	 * des entiers. Le monde s'arrête bien avant (moins de 2 millions de sections).
	 */
	private static final int CENTER_LIMIT = 1 << 22;

	/** Raccourci M25 actif (thread de rendu) ; faux le temps d'une comparaison dans les tests. */
	public static boolean enabled = true;

	private SectionColumns() {
	}

	/**
	 * La colonne de sections ({@code x}, {@code z}) de la nouvelle zone était-elle déjà dans la zone de rayon {@code radius} autour
	 * de l'ancien centre ? Faux si cet ancien centre n'a jamais été placé : tout est alors à remplir.
	 */
	public static boolean inPlace(SectionPos oldCenter, int radius, int x, int z) {
		int centerX = oldCenter.x();
		int centerZ = oldCenter.z();
		return centerX >= -CENTER_LIMIT && centerX <= CENTER_LIMIT && centerZ >= -CENTER_LIMIT && centerZ <= CENTER_LIMIT
			&& Math.abs((long) x - centerX) <= radius && Math.abs((long) z - centerZ) <= radius;
	}
}
