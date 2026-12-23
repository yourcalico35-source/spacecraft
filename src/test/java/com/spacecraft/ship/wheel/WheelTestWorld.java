package com.spacecraft.ship.wheel;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.ChunkPos;

/**
 * Monde synthétique des tests de roues (comme {@code SyntheticCollisionWorld} du paquet des collisions) : blocs et surfaces
 * donnés par des fonctions, chunks déclarables indisponibles, phase large exacte (régions de test petites).
 */
final class WheelTestWorld implements CollisionWorld {
	@FunctionalInterface
	interface Blocks {
		BlockBoxes at(int x, int y, int z);
	}

	@FunctionalInterface
	interface Surfaces {
		Surface at(int x, int y, int z);
	}

	private final Blocks blocks;
	private Surfaces surfaces = (x, y, z) -> Surface.NEUTRAL;
	private final LongOpenHashSet unavailableChunks = new LongOpenHashSet();

	WheelTestWorld(Blocks blocks) {
		this.blocks = blocks;
	}

	/** Sol plein sous {@code topY} (exclu) : la surface est à {@code y = topY}. */
	static WheelTestWorld floor(int topY) {
		return new WheelTestWorld((x, y, z) -> y < topY ? BlockBoxes.FULL : BlockBoxes.EMPTY);
	}

	WheelTestWorld surfaces(Surfaces surfaces) {
		this.surfaces = surfaces;
		return this;
	}

	WheelTestWorld markUnavailable(int chunkX, int chunkZ) {
		unavailableChunks.add(ChunkPos.pack(chunkX, chunkZ));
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
		if (unavailableChunks.contains(ChunkPos.pack(x >> 4, z >> 4))) {
			return BlockBoxes.UNKNOWN;
		}
		return blocks.at(x, y, z);
	}

	@Override
	public Surface surfaceAt(int x, int y, int z) {
		return blocks.at(x, y, z).isEmpty() ? Surface.NEUTRAL : surfaces.at(x, y, z);
	}
}
