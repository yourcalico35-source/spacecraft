package com.spacecraft.client.suit.look.model;

import net.minecraft.util.Mth;

/**
 * Mouvement du casque repliable, d'après l'addon SpaceCraft Suit de Maxou : ses plaques rétrécissent, s'illuminent et filent vers
 * l'oreille, en commençant par le museau. La fermeture est le même film à l'envers. Des nombres seulement, testés par {@code HelmetFoldTest}.
 */
public final class HelmetFold {
	/** Part de l'animation que dure le repli d'une seule plaque. */
	private static final float SOFTNESS = 0.3F;
	/** Boîtier derrière l'oreille, en unités de modèle. */
	private static final float EAR_Y = -4.4F;
	private static final float EAR_Z = 1.9F;
	/** Trajet (unités) de la plaque la plus éloignée. */
	private static final float FARTHEST = 14.5F;
	/** Part du chemin vers l'oreille qu'une plaque parcourt avant de disparaître. */
	private static final float SLIDE = 0.35F;
	/** Écart à la surface à mi-repli, en blocs. */
	private static final float LIFT = 0.9F / 16.0F;
	/** Sous cette part, une plaque ne se voit plus : elle n'est pas dessinée. */
	public static final float GONE = 0.02F;

	private HelmetFold() {
	}

	/** Proximité de l'oreille, de 0 (part la première) à 1 (part la dernière), un peu irrégulière d'une plaque à l'autre. */
	static float near(float x, float y, float z, int seed) {
		float distance = Math.abs(z - EAR_Z) + Math.abs(y - EAR_Y) * 0.5F + (5.0F - Math.min(5.0F, Math.abs(x))) * 0.5F;
		int noise = seed * 374761393;
		noise = (noise ^ noise >>> 13) * 1274126177;
		float jitter = ((noise >>> 16 & 255) / 255.0F - 0.5F) * 0.16F;
		return 1.0F - Mth.clamp(distance / FARTHEST + jitter, 0.0F, 1.0F);
	}

	/** @param open 0 casque formé, 1 casque replié */
	static float formed(float open, float near) {
		return Mth.clamp(1.0F - (open * (1.0F + SOFTNESS) - near) / SOFTNESS, 0.0F, 1.0F);
	}

	static float slideY(float y, float formed) {
		return (EAR_Y / 16.0F - y) * SLIDE * (1.0F - formed);
	}

	static float slideZ(float z, float formed) {
		return (EAR_Z / 16.0F - z) * SLIDE * (1.0F - formed);
	}

	/** Écart à la surface (blocs) d'une plaque en chemin : nul en place comme au bout. */
	public static float lift(float formed) {
		return LIFT * Mth.sin(Mth.PI * formed);
	}

	/** Part de la couleur chaude, de 0 (en place) à 1. */
	public static float heat(float formed) {
		return Math.min(1.0F, (1.0F - formed) * 1.6F);
	}
}
