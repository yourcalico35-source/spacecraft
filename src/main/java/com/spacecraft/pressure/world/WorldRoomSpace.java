package com.spacecraft.pressure.world;

import com.spacecraft.pressure.AirtightProfile;
import com.spacecraft.pressure.Airtightness;
import com.spacecraft.pressure.LeakReason;
import com.spacecraft.pressure.RoomSpace;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jspecify.annotations.Nullable;

/**
 * Cases du monde pour le solveur (P7_DESIGN §4.1, §4.3), lecture non chargeante (R5) avec un cache du dernier chunk.
 *
 * <p><b>Extérieur.</b> Une case est exposée au-dessus du heightmap {@code WORLD_SURFACE} de sa colonne (plus haut bloc non
 * air), sous le fond ou au-dessus du sommet du monde. Sans faux positif : en remontant la colonne d'une case d'une pièce
 * réellement étanche, on rencontre forcément une face fermée, portée par un bloc non air au niveau de la case ou au-dessus,
 * donc la case est sous le heightmap. Sans faux négatif : au-dessus du heightmap, il n'y a que de l'air jusqu'au ciel. On
 * n'utilise pas {@code MOTION_BLOCKING} (un plafond étanche mais « non solide » donnerait une fausse fuite) ni la lumière du
 * ciel (absente de la dimension espace). Grottes et Nether : le plafond de volume sert de filet.
 */
public final class WorldRoomSpace implements RoomSpace {
	private final ServerLevel level;
	private final Function<BlockState, AirtightProfile> rule;
	private final int minY;
	private final int maxY;
	private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
	private long lastChunkKey = Long.MIN_VALUE;
	private @Nullable LevelChunk lastChunk;
	private AirtightProfile profile = AirtightProfile.EMPTY;
	private @Nullable LeakReason reason;

	public WorldRoomSpace(ServerLevel level) {
		this(level, Airtightness::profile);
	}

	/** Vue avec une autre règle de profil ({@link Airtightness#oldProfile}). */
	WorldRoomSpace(ServerLevel level, Function<BlockState, AirtightProfile> rule) {
		this.level = level;
		this.rule = rule;
		this.minY = level.getMinY();
		this.maxY = level.getMaxY();
	}

	@Override
	public int probe(long pos) {
		int y = BlockPos.getY(pos);
		if (y < minY) {
			profile = AirtightProfile.EMPTY;
			reason = LeakReason.VOID;
			return CELL;
		}
		if (y > maxY) {
			profile = AirtightProfile.EMPTY;
			reason = LeakReason.SKY;
			return CELL;
		}
		int x = BlockPos.getX(pos);
		int z = BlockPos.getZ(pos);
		LevelChunk chunk = chunk(x >> 4, z >> 4);
		if (chunk == null) {
			return UNKNOWN;
		}
		profile = rule.apply(chunk.getBlockState(cursor.set(x, y, z)));
		reason = y > chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) ? LeakReason.SKY : null;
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

	private @Nullable LevelChunk chunk(int chunkX, int chunkZ) {
		long key = ChunkPos.pack(chunkX, chunkZ);
		if (key != lastChunkKey) {
			lastChunkKey = key;
			lastChunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
		}
		return lastChunk;
	}
}
