package com.spacecraft.ship.collision;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.ChunkPos;

/**
 * Monde synthétique pour les tests : les blocs sont donnés par une fonction (sol infini, escalier, mur…), et des
 * chunks peuvent être déclarés indisponibles. La phase large est exacte (chaque bloc de la région est examiné),
 * plus fine que le grain des sections du monde réel : les régions des tests restent petites.
 */
final class SyntheticCollisionWorld implements CollisionWorld {
	@FunctionalInterface
	interface Blocks {
		BlockBoxes at(int x, int y, int z);
	}

	private final Blocks blocks;
	private final LongOpenHashSet unavailableChunks = new LongOpenHashSet();
	/** Nombre d'appels à {@link #boxesAt} (contrôle de la phase large). */
	long lookups;

	SyntheticCollisionWorld(Blocks blocks) {
		this.blocks = blocks;
	}

	/** Sol plein sous {@code topY} (exclu) : la surface est à {@code y = topY}. */
	static SyntheticCollisionWorld floor(int topY) {
		return new SyntheticCollisionWorld((x, y, z) -> y < topY ? BlockBoxes.FULL : BlockBoxes.EMPTY);
	}

	SyntheticCollisionWorld markUnavailable(int chunkX, int chunkZ) {
		unavailableChunks.add(ChunkPos.pack(chunkX, chunkZ));
		return this;
	}

	SyntheticCollisionWorld markAvailable(int chunkX, int chunkZ) {
		unavailableChunks.remove(ChunkPos.pack(chunkX, chunkZ));
		return this;
	}

	@Override
	public Region scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
			for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
				if (unavailableChunks.contains(ChunkPos.pack(cx, cz))) {
					return Region.UNAVAILABLE;
				}
			}
		}
		for (int x = minX; x <= maxX; x++) {
			for (int y = minY; y <= maxY; y++) {
				for (int z = minZ; z <= maxZ; z++) {
					if (!blocks.at(x, y, z).isEmpty()) {
						return Region.BLOCKS;
					}
				}
			}
		}
		return Region.EMPTY;
	}

	@Override
	public BlockBoxes boxesAt(int x, int y, int z) {
		lookups++;
		if (unavailableChunks.contains(ChunkPos.pack(x >> 4, z >> 4))) {
			return BlockBoxes.UNKNOWN;
		}
		return blocks.at(x, y, z);
	}
}
