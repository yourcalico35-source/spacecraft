package com.spacecraft.ship.collision;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.jspecify.annotations.Nullable;

/**
 * Monde de test fait de vraies sections vanilla ({@link PalettedContainer}) entre deux limites verticales, avec des chunks déclarables
 * indisponibles : lu exactement comme {@link LevelCollisionWorld}, sans serveur. {@link #boxesAt} lit une case par
 * {@code PalettedContainer#get} (la référence), {@link #statesAt} donne la section entière, sauf {@link #cellByCell}.
 */
final class SectionTestWorld implements CollisionWorld {
	private static final Strategy<BlockState> STRATEGY = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);

	/** Contenu d'une section tirée au hasard : un cas par forme de palette et par raccourci de {@link WorldRegionCache}. */
	enum Recipe {
		AIR, ONLY_STONE, ONLY_WATER, ONLY_SLAB, ONLY_BAMBOO, NO_COLLISION, ALL_FULL, LAYERS, CAVES, MIXED, DYNAMIC, FIVE_BITS, EIGHT_BITS, GLOBAL
	}

	final int minY;
	final int maxY;
	/** Vrai : pas de lecture par section, comme un monde synthétique. */
	boolean cellByCell;
	private final Long2ObjectOpenHashMap<PalettedContainer<BlockState>> sections = new Long2ObjectOpenHashMap<>();
	/** Sections dont au moins un bloc n'est pas de l'air. */
	private final LongOpenHashSet filled = new LongOpenHashSet();
	private final LongOpenHashSet unavailableChunks = new LongOpenHashSet();

	/** @param minY première case du monde, @param maxY dernière (limites de section) */
	SectionTestWorld(int minY, int maxY) {
		if ((minY & 15) != 0 || (maxY & 15) != 15) {
			throw new IllegalArgumentException("limites de section attendues : " + minY + " à " + maxY);
		}
		this.minY = minY;
		this.maxY = maxY;
	}

	SectionTestWorld markUnavailable(int chunkX, int chunkZ) {
		unavailableChunks.add(ChunkPos.pack(chunkX, chunkZ));
		return this;
	}

	SectionTestWorld set(int x, int y, int z, BlockState state) {
		long key = key(x, y, z);
		PalettedContainer<BlockState> section = sections.get(key);
		if (section == null) {
			section = new PalettedContainer<>(Blocks.AIR.defaultBlockState(), STRATEGY);
			sections.put(key, section);
		}
		section.getAndSetUnchecked(x & 15, y & 15, z & 15, state);
		if (!state.isAir()) {
			filled.add(key);
		}
		return this;
	}

	/** Section d'une seule valeur (stockage de 0 bit). */
	SectionTestWorld uniform(int sectionX, int sectionY, int sectionZ, BlockState state) {
		long key = SectionPos.asLong(sectionX, sectionY, sectionZ);
		sections.put(key, new PalettedContainer<>(state, STRATEGY));
		if (!state.isAir()) {
			filled.add(key);
		}
		return this;
	}

	/** Remplit la section d'après une recette tirée au hasard. */
	void fill(int sectionX, int sectionY, int sectionZ, Recipe recipe, Random random) {
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState water = Blocks.WATER.defaultBlockState();
		BlockState slab = Blocks.STONE_SLAB.defaultBlockState();
		BlockState bamboo = Blocks.BAMBOO.defaultBlockState();
		switch (recipe) {
			case AIR -> { }
			case ONLY_STONE -> uniform(sectionX, sectionY, sectionZ, stone);
			case ONLY_WATER -> uniform(sectionX, sectionY, sectionZ, water);
			case ONLY_SLAB -> uniform(sectionX, sectionY, sectionZ, slab);
			case ONLY_BAMBOO -> uniform(sectionX, sectionY, sectionZ, bamboo);
			case NO_COLLISION -> scatter(sectionX, sectionY, sectionZ, random, List.of(air, water, Blocks.SHORT_GRASS.defaultBlockState(),
				Blocks.POPPY.defaultBlockState()));
			case ALL_FULL -> scatter(sectionX, sectionY, sectionZ, random, List.of(stone, Blocks.DIRT.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState()));
			case LAYERS -> {
				int height = random.nextInt(17);
				for (int i = 0; i < 4096; i++) {
					int y = i >> 8;
					put(sectionX, sectionY, sectionZ, i, y < height - 1 ? stone : y == height - 1 ? slab : air);
				}
			}
			case CAVES -> {
				// Roche percée de poches d'air : cubes pleins, faces libres de toutes sortes.
				uniform(sectionX, sectionY, sectionZ, stone);
				for (int hole = 0; hole < 12; hole++) {
					int cx = random.nextInt(16);
					int cy = random.nextInt(16);
					int cz = random.nextInt(16);
					int radius = random.nextInt(4);
					for (int i = 0; i < 4096; i++) {
						int dx = (i & 15) - cx;
						int dy = (i >> 8) - cy;
						int dz = (i >> 4 & 15) - cz;
						if (dx * dx + dy * dy + dz * dz <= radius * radius) {
							put(sectionX, sectionY, sectionZ, i, air);
						}
					}
				}
			}
			case MIXED -> scatter(sectionX, sectionY, sectionZ, random, List.of(air, air, air, stone, stone, slab, water, Blocks.OAK_FENCE.defaultBlockState(),
				Blocks.OAK_STAIRS.defaultBlockState(), Blocks.HOPPER.defaultBlockState(), Blocks.BREWING_STAND.defaultBlockState()));
			case DYNAMIC -> scatter(sectionX, sectionY, sectionZ, random, List.of(air, air, stone, bamboo, Blocks.POINTED_DRIPSTONE.defaultBlockState(),
				Blocks.SHULKER_BOX.defaultBlockState(), Blocks.SCAFFOLDING.defaultBlockState(), Blocks.POWDER_SNOW.defaultBlockState()));
			case FIVE_BITS -> scatter(sectionX, sectionY, sectionZ, random, variety(24, random));
			case EIGHT_BITS -> scatter(sectionX, sectionY, sectionZ, random, variety(200, random));
			case GLOBAL -> scatter(sectionX, sectionY, sectionZ, random, variety(600, random));
		}
	}

	private void scatter(int sectionX, int sectionY, int sectionZ, Random random, List<BlockState> states) {
		// Chaque état paraît au moins une fois (la palette a la taille voulue), puis tirage.
		for (int i = 0; i < 4096; i++) {
			put(sectionX, sectionY, sectionZ, i, i < states.size() ? states.get(i) : states.get(random.nextInt(states.size())));
		}
	}

	private void put(int sectionX, int sectionY, int sectionZ, int index, BlockState state) {
		set((sectionX << 4) + (index & 15), (sectionY << 4) + (index >> 8), (sectionZ << 4) + (index >> 4 & 15), state);
	}

	/** {@code count} états différents : air, cubes, dalles, escaliers. */
	private static List<BlockState> variety(int count, Random random) {
		List<BlockState> pool = new ArrayList<>();
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			if (state.getBlock() instanceof StairBlock || state.getBlock() instanceof SlabBlock || state.getBlock().getStateDefinition().getPossibleStates().size() == 1) {
				pool.add(state);
			}
		}
		java.util.Collections.shuffle(pool, random);
		List<BlockState> states = new ArrayList<>(pool.subList(0, count - 1));
		states.add(Blocks.AIR.defaultBlockState());
		return states;
	}

	/** Stockage de même contenu, d'une classe que le mod ne connaît pas (celle d'un autre mod). */
	static final class OtherStorage extends SimpleBitStorage {
		OtherStorage(BitStorage source) {
			super(source.getBits(), source.getSize(), source.getRaw().clone());
		}
	}

	/** Remplace le stockage de la section par un {@link OtherStorage}, comme le ferait un mod. */
	void replaceStorage(int sectionX, int sectionY, int sectionZ) {
		long key = SectionPos.asLong(sectionX, sectionY, sectionZ);
		Object data = SectionStates.data(sections.get(key));
		try {
			Method configuration = data.getClass().getDeclaredMethod("configuration");
			configuration.setAccessible(true);
			@SuppressWarnings("unchecked")
			Constructor<PalettedContainer<BlockState>> constructor = (Constructor<PalettedContainer<BlockState>>) (Constructor<?>) PalettedContainer.class
				.getDeclaredConstructor(Strategy.class, Configuration.class, BitStorage.class, Palette.class);
			constructor.setAccessible(true);
			sections.put(key, constructor.newInstance(STRATEGY, configuration.invoke(data), new OtherStorage(SectionStates.storage(data)), SectionStates.palette(data)));
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("conteneur de section", e);
		}
	}

	/** Bits par case du stockage de la section (contrôle des recettes). */
	int bits(int sectionX, int sectionY, int sectionZ) {
		return sections.get(SectionPos.asLong(sectionX, sectionY, sectionZ)).bitsPerEntry();
	}

	private static long key(int x, int y, int z) {
		return SectionPos.asLong(x >> 4, y >> 4, z >> 4);
	}

	@Override
	public Region scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		int lowY = Math.max(minY, this.minY);
		int highY = Math.min(maxY, this.maxY);
		boolean blocks = false;
		for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
			for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
				if (unavailableChunks.contains(ChunkPos.pack(cx, cz))) {
					return Region.UNAVAILABLE;
				}
				for (int sy = lowY >> 4; lowY <= highY && sy <= highY >> 4; sy++) {
					blocks |= filled.contains(SectionPos.asLong(cx, sy, cz));
				}
			}
		}
		return blocks ? Region.BLOCKS : Region.EMPTY;
	}

	@Override
	public BlockBoxes boxesAt(int x, int y, int z) {
		if (y < minY || y > maxY) {
			return BlockBoxes.EMPTY;
		}
		if (unavailableChunks.contains(ChunkPos.pack(x >> 4, z >> 4))) {
			return BlockBoxes.UNKNOWN;
		}
		PalettedContainer<BlockState> section = sections.get(key(x, y, z));
		return section == null ? BlockBoxes.EMPTY : BlockBoxes.of(section.get(x & 15, y & 15, z & 15), new BlockPos(x, y, z));
	}

	@Override
	public @Nullable PalettedContainer<BlockState> statesAt(int x, int y, int z) {
		if (cellByCell || y < minY || y > maxY || unavailableChunks.contains(ChunkPos.pack(x >> 4, z >> 4))) {
			return null;
		}
		return sections.get(key(x, y, z));
	}
}
