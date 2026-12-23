package com.spacecraft.grid.construction;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModAttachments;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Entrées de construction des blocs du monde (P4_DESIGN §3.2) : attachement Fabric de chunk persistant et <b>non</b>
 * synchronisé, sauvegardé dans le NBT du chunk, donc atomiquement avec ses blocs. Lectures et écritures non chargeantes
 * (règle R5) : un chunk absent se lit « complet » et ne s'écrit pas.
 */
public final class ChunkConstructionStore {
	private ChunkConstructionStore() {
	}

	/** Entrée stockée pour ce bloc, ou null (bloc complet, ou chunk non chargé). */
	public static @Nullable ConstructionState get(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = chunkNow(level, pos);
		return chunk == null ? null : get(chunk, pos);
	}

	public static @Nullable ConstructionState get(LevelChunk chunk, BlockPos pos) {
		ChunkConstruction entries = chunk.getAttached(ModAttachments.CHUNK_CONSTRUCTION);
		return entries == null ? null : entries.get(pos.asLong());
	}

	/** Écrit ({@code null} : retire) l'entrée ; faux si le chunk n'est pas chargé (rien n'est écrit, avertissement). */
	public static boolean put(ServerLevel level, BlockPos pos, @Nullable ConstructionState state) {
		LevelChunk chunk = chunkNow(level, pos);
		if (chunk == null) {
			if (state != null) {
				SpaceCraft.LOGGER.warn("Entrée de construction non écrite en {} : chunk non chargé", pos.toShortString());
			}
			return false;
		}
		put(chunk, pos, state);
		return true;
	}

	/**
	 * Écriture en place dans la carte du chunk, puis marquage manuel : {@code setAttached} ne marque le chunk modifié que si
	 * la valeur change au sens d'{@code equals}, ce qui n'est jamais le cas d'une valeur mutable modifiée en place. Une
	 * carte vidée est retirée (NBT propre).
	 */
	public static void put(LevelChunk chunk, BlockPos pos, @Nullable ConstructionState state) {
		ChunkConstruction entries = chunk.getAttached(ModAttachments.CHUNK_CONSTRUCTION);
		if (state == null) {
			if (entries != null && entries.put(pos.asLong(), null)) {
				if (entries.isEmpty()) {
					chunk.removeAttached(ModAttachments.CHUNK_CONSTRUCTION);
				}
				chunk.markUnsaved();
			}
			return;
		}
		if (entries == null) {
			entries = new ChunkConstruction();
			chunk.setAttached(ModAttachments.CHUNK_CONSTRUCTION, entries);
		}
		if (entries.put(pos.asLong(), state)) {
			chunk.markUnsaved();
		}
	}

	/** Mixin M11 : le bloc de {@code pos} a changé, son entrée (s'il en avait une) ne le concerne plus. */
	public static void purge(LevelChunk chunk, BlockPos pos) {
		put(chunk, pos, null);
	}

	private static @Nullable LevelChunk chunkNow(ServerLevel level, BlockPos pos) {
		return level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
	}
}
