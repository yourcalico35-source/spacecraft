package com.spacecraft.pressure;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Monde synthétique pour le solveur : des {@link BlockState} réels posés case par case (ou par couches ASCII), une règle
 * d'exposition (heightmap {@code WORLD_SURFACE} calculé comme dans le monde, boîte de vaisseau, ou jamais), et des chunks
 * déclarés inaccessibles (une case y répond « inconnu » sans être lue). Compte les lectures.
 */
final class SyntheticRoomSpace implements RoomSpace {
	enum Exposure {
		/** Au-dessus du plus haut bloc non air de la colonne (comme le heightmap du monde). */
		SURFACE,
		/** Hors de la boîte [min, max] (vaisseau). */
		BOUNDS,
		/** Jamais : grotte ou Nether sans ciel. */
		NONE
	}

	private final Long2ObjectOpenHashMap<BlockState> blocks = new Long2ObjectOpenHashMap<>();
	private final Long2IntOpenHashMap columnTop = new Long2IntOpenHashMap();
	private final LongOpenHashSet unavailable = new LongOpenHashSet();
	private Exposure exposure = Exposure.SURFACE;
	private int minX;
	private int minY;
	private int minZ;
	private int maxX;
	private int maxY;
	private int maxZ;
	private AirtightProfile profile = AirtightProfile.EMPTY;
	private @Nullable LeakReason reason;
	/** Lectures demandées par le solveur (y compris celles qui répondent « inconnu », jamais lues). */
	int probes;

	SyntheticRoomSpace() {
		columnTop.defaultReturnValue(Integer.MIN_VALUE);
	}

	SyntheticRoomSpace exposure(Exposure exposure) {
		this.exposure = exposure;
		return this;
	}

	/** Exposition par boîte (vaisseau), bornes incluses. */
	SyntheticRoomSpace bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		this.exposure = Exposure.BOUNDS;
		this.minX = minX;
		this.minY = minY;
		this.minZ = minZ;
		this.maxX = maxX;
		this.maxY = maxY;
		this.maxZ = maxZ;
		return this;
	}

	SyntheticRoomSpace unavailable(int chunkX, int chunkZ) {
		unavailable.add(ChunkPos.pack(chunkX, chunkZ));
		return this;
	}

	SyntheticRoomSpace available(int chunkX, int chunkZ) {
		unavailable.remove(ChunkPos.pack(chunkX, chunkZ));
		return this;
	}

	SyntheticRoomSpace set(int x, int y, int z, BlockState state) {
		long key = BlockPos.asLong(x, y, z);
		if (state.isAir()) {
			blocks.remove(key);
			recomputeColumn(x, z);
		} else {
			blocks.put(key, state);
			long column = ChunkPos.pack(x, z);
			columnTop.put(column, Math.max(columnTop.get(column), y));
		}
		return this;
	}

	SyntheticRoomSpace fill(int x0, int y0, int z0, int x1, int y1, int z1, BlockState state) {
		for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) {
			for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++) {
				for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
					set(x, y, z, state);
				}
			}
		}
		return this;
	}

	/** Coquille creuse (parois de l'épaisseur d'un bloc) de la boîte donnée. */
	SyntheticRoomSpace shell(int x0, int y0, int z0, int x1, int y1, int z1, BlockState wall) {
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					if (x == x0 || x == x1 || y == y0 || y == y1 || z == z0 || z == z1) {
						set(x, y, z, wall);
					}
				}
			}
		}
		return this;
	}

	/**
	 * Couches ASCII de bas en haut ; dans une couche, une ligne par z croissant, un caractère par x croissant. Les caractères
	 * absents de la légende (espace, point) sont de l'air.
	 */
	SyntheticRoomSpace layers(int originX, int originY, int originZ, Map<Character, BlockState> legend, String[]... layers) {
		for (int dy = 0; dy < layers.length; dy++) {
			for (int dz = 0; dz < layers[dy].length; dz++) {
				String row = layers[dy][dz];
				for (int dx = 0; dx < row.length(); dx++) {
					BlockState state = legend.get(row.charAt(dx));
					set(originX + dx, originY + dy, originZ + dz, state == null ? Blocks.AIR.defaultBlockState() : state);
				}
			}
		}
		return this;
	}

	private void recomputeColumn(int x, int z) {
		int top = Integer.MIN_VALUE;
		for (Long2ObjectOpenHashMap.Entry<BlockState> entry : blocks.long2ObjectEntrySet()) {
			long key = entry.getLongKey();
			if (BlockPos.getX(key) == x && BlockPos.getZ(key) == z) {
				top = Math.max(top, BlockPos.getY(key));
			}
		}
		long column = ChunkPos.pack(x, z);
		if (top == Integer.MIN_VALUE) {
			columnTop.remove(column);
		} else {
			columnTop.put(column, top);
		}
	}

	BlockState get(int x, int y, int z) {
		BlockState state = blocks.get(BlockPos.asLong(x, y, z));
		return state == null ? Blocks.AIR.defaultBlockState() : state;
	}

	@Override
	public int probe(long pos) {
		probes++;
		int x = BlockPos.getX(pos);
		int y = BlockPos.getY(pos);
		int z = BlockPos.getZ(pos);
		if (unavailable.contains(ChunkPos.pack(x >> 4, z >> 4))) {
			return UNKNOWN;
		}
		switch (exposure) {
			case BOUNDS -> {
				if (x < minX || y < minY || z < minZ || x > maxX || y > maxY || z > maxZ) {
					profile = AirtightProfile.EMPTY;
					reason = LeakReason.BOUNDS;
					return CELL;
				}
				reason = null;
			}
			case SURFACE -> reason = y > columnTop.get(ChunkPos.pack(x, z)) ? LeakReason.SKY : null;
			case NONE -> reason = null;
		}
		BlockState state = blocks.get(pos);
		profile = state == null ? AirtightProfile.EMPTY : Airtightness.profile(state);
		return CELL;
	}

	@Override
	public AirtightProfile profile() {
		return profile;
	}

	@Override
	public boolean exposed() {
		return reason != null;
	}

	@Override
	public @Nullable LeakReason exposedReason() {
		return reason;
	}

	@Override
	public long chunkOf(long pos) {
		return ChunkPos.pack(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4);
	}
}
