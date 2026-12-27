package com.spacecraft.ship.collision;

import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Blocs d'un vaisseau vus comme une grille de collision, en coordonnées locales. Les dernières sections lues sont gardées
 * (petit cache direct de {@value #CACHE_SIZE} entrées : la phase étroite lit des cases voisines, parfois de part et d'autre
 * d'une limite de section, P8 lot A), tant que le stockage n'a pas changé ({@link ShipBlockStorage#modificationCount}).
 * Thread du stockage uniquement.
 */
public final class ShipShapes implements ShapeSource {
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	private static final int CACHE_SIZE = 8;

	private final ShipBlockStorage storage;
	private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
	private final long[] cachedKeys = new long[CACHE_SIZE];
	private final ShipSection[] cachedSections = new ShipSection[CACHE_SIZE];
	private final boolean[] cachedValid = new boolean[CACHE_SIZE];
	private long cachedModification = -1;

	public ShipShapes(ShipBlockStorage storage) {
		this.storage = storage;
	}

	@Override
	public BlockBoxes boxesAt(int x, int y, int z) {
		BlockState state = stateAt(x, y, z);
		return state.isAir() ? BlockBoxes.EMPTY : BlockBoxes.of(state, cursor.set(x, y, z));
	}

	/** Bloc de la case, air compris. */
	public BlockState stateAt(int x, int y, int z) {
		long modification = storage.modificationCount();
		if (modification != cachedModification) {
			java.util.Arrays.fill(cachedValid, false);
			cachedModification = modification;
		}
		long key = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
		int slot = (int) ((key ^ key >>> 21 ^ key >>> 42) & (CACHE_SIZE - 1));
		ShipSection section;
		if (cachedValid[slot] && cachedKeys[slot] == key) {
			section = cachedSections[slot];
		} else {
			section = storage.section(key);
			cachedKeys[slot] = key;
			cachedSections[slot] = section;
			cachedValid[slot] = true;
		}
		return section == null ? AIR : section.get(x & 15, y & 15, z & 15);
	}
}
