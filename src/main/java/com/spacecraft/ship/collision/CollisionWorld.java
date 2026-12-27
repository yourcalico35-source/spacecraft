package com.spacecraft.ship.collision;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.jspecify.annotations.Nullable;

/**
 * Monde vu par les collisions vaisseau↔monde, en coordonnées de blocs monde. Les accès ne chargent jamais de
 * chunk (règle R5) : un chunk absent est « indisponible », ce qui se distingue de l'air.
 *
 * <p>Implémentations : {@link LevelCollisionWorld} (Minecraft) et un monde synthétique pour les tests JUnit.
 * Une instance peut garder en cache des chunks : elle ne vit que le temps d'un tick.
 */
public interface CollisionWorld extends ShapeSource {
	/** État d'une région du monde. */
	enum Region {
		/** Au moins un chunk de la région n'est pas disponible (non chargé) : rien n'y est connu. */
		UNAVAILABLE,
		/** Toutes les sections de la région sont vides (que de l'air) ou hors des limites verticales du monde. */
		EMPTY,
		/** Des blocs peuvent s'y trouver. */
		BLOCKS
	}

	/**
	 * Phase large : examine la région de blocs {@code [min, max]} (bornes incluses), au grain des sections 16³.
	 * Doit être bon marché : appelée à chaque tick pour tout vaisseau éveillé.
	 */
	Region scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ);

	/**
	 * Boîtes de collision du bloc monde {@code (x, y, z)} ; {@link BlockBoxes#UNKNOWN} si son chunk est
	 * indisponible, {@link BlockBoxes#EMPTY} hors des limites verticales.
	 */
	@Override
	BlockBoxes boxesAt(int x, int y, int z);

	/**
	 * États de la section 16³ du bloc monde {@code (x, y, z)}, pour la relire d'un coup ({@link WorldRegionCache}) : sauf formes
	 * dynamiques, ils doivent donner les mêmes boîtes que {@link #boxesAt}. Null si ce monde n'a pas de sections (mondes synthétiques) ou
	 * si celle-ci n'est pas lisible (chunk indisponible, hors des limites verticales) : elle est alors lue case par case.
	 */
	default @Nullable PalettedContainer<BlockState> statesAt(int x, int y, int z) {
		return null;
	}

	/**
	 * Surface du bloc monde {@code (x, y, z)} pour les roues (WHEELS_DESIGN, « Gravité et environnements ») : neutre par défaut
	 * (mondes synthétiques, chunk indisponible, air). Lue seulement par les roues, jamais par les contacts de coque.
	 */
	default Surface surfaceAt(int x, int y, int z) {
		return Surface.NEUTRAL;
	}

	/**
	 * Surface d'un bloc vue par une roue : facteur d'adhérence (multiplie le μ de la roue) et résistance au roulement ajoutée
	 * (coefficient sans unité, ajouté au {@code C_rr} de la roue).
	 *
	 * @param grip    adhérence {@code clamp((1 − friction)/0,4, 0,05, 1)} : 1 pour un bloc ordinaire (friction vanilla 0,6),
	 *                0,05 pour la glace (0,98), 0,5 pour le bloc de slime (0,8)
	 * @param rolling roulement ajouté {@code 0,25·(1 − facteur de vitesse)} : 0,15 pour le sable des âmes et le miel (0,4)
	 */
	record Surface(double grip, double rolling) {
		/** Bloc ordinaire (et tout ce qui n'est pas un bloc connu) : adhérence pleine, aucun roulement ajouté. */
		public static final Surface NEUTRAL = new Surface(1.0, 0.0);
		/** Frottement vanilla d'un bloc ordinaire ({@code BlockBehaviour.Properties}). */
		private static final float DEFAULT_FRICTION = 0.6F;

		/** Surface d'après le frottement et le facteur de vitesse vanilla d'un bloc ({@link #NEUTRAL} pour un bloc ordinaire). */
		public static Surface of(float friction, float speedFactor) {
			if (friction == DEFAULT_FRICTION && speedFactor == 1.0F) {
				return NEUTRAL;
			}
			double grip = Math.clamp((1.0 - friction) / 0.4, 0.05, 1.0);
			double rolling = Math.max(0.0, 0.25 * (1.0 - speedFactor));
			return new Surface(grip, rolling);
		}

		/**
		 * Surface d'un état de bloc ({@code Block#getFriction}, {@code Block#getSpeedFactor}, propres au bloc) : une par bloc, gardée
		 * (lue par roue et par sous-pas, sans allocation sur la glace, le slime, le sable des âmes ou le miel).
		 */
		public static Surface of(BlockState state) {
			return BY_BLOCK.computeIfAbsent(state.getBlock(), block -> of(block.getFriction(), block.getSpeedFactor()));
		}

		/** Surfaces par bloc (lues par les fils du serveur et du client). */
		private static final java.util.Map<net.minecraft.world.level.block.Block, Surface> BY_BLOCK = new java.util.concurrent.ConcurrentHashMap<>();
	}
}
