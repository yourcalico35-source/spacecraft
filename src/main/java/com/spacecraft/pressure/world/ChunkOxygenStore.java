package com.spacecraft.pressure.world;

import com.spacecraft.SpaceCraft;
import com.spacecraft.pressure.OxygenStore;
import com.spacecraft.registry.ModAttachments;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Enregistrements d'O2 dans l'attachement de chunk {@code spacecraft:room_oxygen} (persistant, non synchronisé), sur le
 * modèle de {@code ChunkConstructionStore} : modification en place, {@code markUnsaved}, carte vide retirée. Lectures et
 * écritures non chargeantes (R5).
 */
public final class ChunkOxygenStore implements OxygenStore {
	private final ServerLevel level;

	public ChunkOxygenStore(ServerLevel level) {
		this.level = level;
	}

	@Override
	public void write(long seed, double litres, boolean old) {
		LevelChunk chunk = chunkOf(seed);
		if (chunk == null) {
			// Invariant : le chunk de la graine d'une pièce vivante est chargé ; on ne fait que le signaler.
			SpaceCraft.LOGGER.warn("O2 de pièce non enregistré en {} : chunk de la graine inaccessible", BlockPos.of(seed).toShortString());
			return;
		}
		write(chunk, seed, litres, old);
	}

	@Override
	public void erase(long seed) {
		LevelChunk chunk = chunkOf(seed);
		if (chunk != null) {
			erase(chunk, seed);
		}
	}

	public static void write(LevelChunk chunk, long seed, double litres, boolean old) {
		ChunkRoomOxygen records = chunk.getAttached(ModAttachments.CHUNK_ROOM_OXYGEN);
		if (records == null) {
			records = new ChunkRoomOxygen();
			chunk.setAttached(ModAttachments.CHUNK_ROOM_OXYGEN, records);
		}
		if (records.put(seed, litres, old)) {
			chunk.markUnsaved();
		}
	}

	public static void erase(LevelChunk chunk, long seed) {
		ChunkRoomOxygen records = chunk.getAttached(ModAttachments.CHUNK_ROOM_OXYGEN);
		if (records != null && records.remove(seed)) {
			if (records.isEmpty()) {
				chunk.removeAttached(ModAttachments.CHUNK_ROOM_OXYGEN);
			}
			chunk.markUnsaved();
		}
	}

	/** Enregistrements d'un chunk, ou null. */
	public static @Nullable ChunkRoomOxygen records(LevelChunk chunk) {
		return chunk.getAttached(ModAttachments.CHUNK_ROOM_OXYGEN);
	}

	private @Nullable LevelChunk chunkOf(long seed) {
		return level.getChunkSource().getChunkNow(BlockPos.getX(seed) >> 4, BlockPos.getZ(seed) >> 4);
	}
}
