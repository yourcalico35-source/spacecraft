package com.spacecraft.paint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.WorldPaintDeltaPayload;
import com.spacecraft.registry.ModAttachments;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Peinture des blocs du monde (docs/PAINT_DESIGN.md) : attachement Fabric de chunk ({@link ChunkPaint}), sauvegardé avec le chunk et envoyé
 * avec lui. Une modification change l'objet en place et n'est diffusée qu'en fin de tick, regroupée par chunk
 * ({@link WorldPaintDeltaPayload}) : renvoyer l'attachement à chaque bloc renverrait tout le chunk. Un bloc qui change de type perd sa
 * peinture ({@code LevelChunkMixin}). Lectures et écritures non chargeantes, sur le fil du serveur.
 */
public final class WorldPaintStore {
	/** Changements à diffuser, par niveau, chunk et position ({@link BlockPos#asLong}). */
	private static final Map<ServerLevel, Long2ObjectLinkedOpenHashMap<Long2IntLinkedOpenHashMap>> PENDING = new Reference2ObjectLinkedOpenHashMap<>();

	private WorldPaintStore() {
	}

	public static void initialize() {
		ServerTickEvents.END_SERVER_TICK.register(server -> flush());
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> PENDING.clear());
	}

	/** Peinture du bloc, {@link Paint#NONE} s'il n'est pas peint ou si son chunk n'est pas chargé. */
	public static int get(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = chunkNow(level, pos);
		ChunkPaint paint = chunk == null ? null : chunk.getAttached(ModAttachments.CHUNK_PAINT);
		return paint == null ? Paint.NONE : paint.snapshot().get(pos.getX(), pos.getY(), pos.getZ());
	}

	/** Le chunk de ce bloc non peint a-t-il déjà {@link ChunkPaint#MAX_BLOCKS} blocs peints ? Celui-ci ne peut alors pas l'être. */
	public static boolean isFull(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = chunkNow(level, pos);
		ChunkPaint paint = chunk == null ? null : chunk.getAttached(ModAttachments.CHUNK_PAINT);
		return paint != null && paint.snapshot().count() >= ChunkPaint.MAX_BLOCKS;
	}

	/**
	 * Peint le bloc ({@link Paint#NONE} : retire la peinture), valeur ramenée à ce qu'il accepte ({@link Paintable#fit}). Vrai si sa
	 * peinture a changé.
	 */
	public static boolean set(ServerLevel level, BlockPos pos, int paint) {
		return setAll(level, List.of(pos), target -> paint) > 0;
	}

	public static int setAll(ServerLevel level, Collection<BlockPos> positions, ToIntFunction<BlockPos> paint) {
		return setAll(level, positions, Function.identity(), paint);
	}

	/** Peint un lot de blocs, chaque section copiée une seule fois ; renvoie le nombre de blocs dont la peinture a changé. */
	public static <T> int setAll(ServerLevel level, Collection<T> targets, Function<T, BlockPos> position, ToIntFunction<T> paint) {
		Long2ObjectOpenHashMap<ChunkPaint.Editor> editors = new Long2ObjectOpenHashMap<>();
		int changed = 0;
		int refused = 0;
		for (T target : targets) {
			BlockPos pos = position.apply(target);
			LevelChunk chunk = chunkNow(level, pos);
			if (chunk == null) {
				continue;
			}
			ChunkPaint.Editor editor = editors.computeIfAbsent(chunk.getPos().pack(), key -> {
				ChunkPaint current = chunk.getAttached(ModAttachments.CHUNK_PAINT);
				return new ChunkPaint.Editor(current == null ? ChunkPaint.Snapshot.EMPTY : current.snapshot());
			});
			int value = Paintable.fit(chunk.getBlockState(pos), paint.applyAsInt(target));
			if (editor.set(pos.getX(), pos.getY(), pos.getZ(), value)) {
				queue(level, chunk, pos, value);
				changed++;
			} else if (Paint.isPainted(value) && editor.full() && editor.get(pos.getX(), pos.getY(), pos.getZ()) != value) {
				refused++;
			}
		}
		for (Long2ObjectMap.Entry<ChunkPaint.Editor> entry : editors.long2ObjectEntrySet()) {
			ChunkPos pos = ChunkPos.unpack(entry.getLongKey());
			publish(level.getChunkSource().getChunkNow(pos.x(), pos.z()), entry.getValue());
		}
		if (refused > 0) {
			SpaceCraft.LOGGER.warn("Peinture : {} bloc(s) laissé(s) sans peinture, {} blocs peints au plus par chunk", refused, ChunkPaint.MAX_BLOCKS);
		}
		return changed;
	}

	/**
	 * Mixin M11 : le bloc de {@code pos} a changé de type (posé, cassé), sa peinture part avec lui. L'appelant teste
	 * d'abord {@code hasAttached} (chemin très fréquent).
	 */
	public static void purge(ServerLevel level, LevelChunk chunk, BlockPos pos) {
		ChunkPaint current = chunk.getAttached(ModAttachments.CHUNK_PAINT);
		if (current == null || !Paint.isPainted(current.snapshot().get(pos.getX(), pos.getY(), pos.getZ()))) {
			return;
		}
		ChunkPaint.Editor editor = new ChunkPaint.Editor(current.snapshot());
		editor.set(pos.getX(), pos.getY(), pos.getZ(), Paint.NONE);
		publish(chunk, editor);
		queue(level, chunk, pos, Paint.NONE);
	}

	private static void publish(@Nullable LevelChunk chunk, ChunkPaint.Editor editor) {
		if (chunk == null) {
			return;
		}
		ChunkPaint current = chunk.getAttached(ModAttachments.CHUNK_PAINT);
		ChunkPaint.Snapshot next = editor.publish();
		if (next == (current == null ? ChunkPaint.Snapshot.EMPTY : current.snapshot())) {
			return;
		}
		if (next.count() == 0) {
			if (current != null) {
				// L'objet retiré peut encore être lu par le client en solo : il se vide aussi.
				current.publish(next);
				chunk.removeAttached(ModAttachments.CHUNK_PAINT);
			}
		} else if (current == null) {
			chunk.setAttached(ModAttachments.CHUNK_PAINT, new ChunkPaint(next));
		} else {
			current.publish(next);
		}
		chunk.markUnsaved();
	}

	/** Remplace toutes les peintures d'un chunk (conversion d'un ancien monde) ; Fabric les envoie avec le chunk. */
	static void replace(LevelChunk chunk, ChunkPaint.Editor editor) {
		publish(chunk, editor);
	}

	// --- Diffusion -----------------------------------------------------------------------------------------------------------

	private static void queue(ServerLevel level, LevelChunk chunk, BlockPos pos, int paint) {
		PENDING.computeIfAbsent(level, key -> new Long2ObjectLinkedOpenHashMap<>())
			.computeIfAbsent(chunk.getPos().pack(), key -> new Long2IntLinkedOpenHashMap()).put(pos.asLong(), paint);
	}

	private static void flush() {
		if (PENDING.isEmpty()) {
			return;
		}
		PENDING.forEach((level, chunks) -> {
			for (Long2ObjectMap.Entry<Long2IntLinkedOpenHashMap> entry : chunks.long2ObjectEntrySet()) {
				ChunkPos chunk = ChunkPos.unpack(entry.getLongKey());
				Collection<ServerPlayer> players = PlayerLookup.tracking(level, chunk);
				if (players.isEmpty()) {
					continue;
				}
				for (WorldPaintDeltaPayload payload : WorldPaintDeltaPayload.split(chunk, entry.getValue())) {
					for (ServerPlayer player : players) {
						ServerPlayNetworking.send(player, payload);
					}
				}
			}
		});
		PENDING.clear();
	}

	private static @Nullable LevelChunk chunkNow(ServerLevel level, BlockPos pos) {
		return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
	}
}
