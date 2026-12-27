package com.spacecraft.pressure.world;

import com.spacecraft.SpaceCraft;
import com.spacecraft.pressure.Airtightness;
import com.spacecraft.pressure.Blowout;
import com.spacecraft.pressure.Decompression;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.RoomSpace;
import com.spacecraft.pressure.RoomStatus;
import it.unimi.dsi.fastutil.longs.Long2DoubleMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Pièces du monde d'un niveau (P7_DESIGN §5, §6.1). En plus du gestionnaire commun : index des pièces par chunk, et
 * persistance de l'O2 dans l'attachement du chunk de la graine de chaque pièce.
 *
 * <ul>
 *   <li><b>Chunk qui devient inaccessible</b> ({@code CHUNK_UNLOAD}, invoqué avant la sauvegarde du chunk, ou statut qui
 *       quitte {@code FULL}) : chaque pièce qui a des cases dans ce chunk écrit sa valeur exacte dans le chunk de sa graine
 *       et quitte l'index ; si sa graine est dans un autre chunk resté chargé, sa valeur devient un dépôt en mémoire (miroir
 *       de l'enregistrement). Les dépôts dont la graine est dans ce chunk sont oubliés : ils sont dans son NBT.</li>
 *   <li><b>Chunk qui devient accessible</b> : ses enregistrements deviennent des dépôts (idempotent), et les pièces et
 *       graines qui l'attendaient sont reprises.</li>
 * </ul>
 * Toutes les cases d'une pièce vivante sont dans des chunks accessibles, celui de sa graine compris : un enregistrement
 * par pièce, jamais compté deux fois.
 */
public final class WorldRoomManager extends RoomManager {
	private final ServerLevel level;
	private final Long2ObjectOpenHashMap<Set<Room>> roomsByChunk = new Long2ObjectOpenHashMap<>();
	private final Reference2ObjectOpenHashMap<Room, long[]> chunksOfRoom = new Reference2ObjectOpenHashMap<>();

	public WorldRoomManager(ServerLevel level) {
		super(new ChunkOxygenStore(level));
		this.level = level;
	}

	public ServerLevel level() {
		return level;
	}

	@Override
	protected RoomSpace openSpace() {
		return new WorldRoomSpace(level);
	}

	@Override
	protected RoomSpace openOldSpace() {
		return new WorldRoomSpace(level, Airtightness::oldProfile);
	}

	@Override
	protected void applyBlowout(Decompression blowout) {
		Blowout.applyWorld(level, blowout);
	}

	@Override
	protected void roomAdded(Room room) {
		LongOpenHashSet chunks = new LongOpenHashSet();
		LongIterator cells = room.cells().iterator();
		while (cells.hasNext()) {
			chunks.add(chunkOf(cells.nextLong()));
		}
		long[] keys = chunks.toLongArray();
		chunksOfRoom.put(room, keys);
		for (long chunk : keys) {
			roomsByChunk.computeIfAbsent(chunk, key -> new ReferenceOpenHashSet<>()).add(room);
		}
	}

	@Override
	protected void roomRemoved(Room room) {
		long[] keys = chunksOfRoom.remove(room);
		if (keys == null) {
			return;
		}
		for (long chunk : keys) {
			Set<Room> set = roomsByChunk.get(chunk);
			if (set != null && set.remove(room) && set.isEmpty()) {
				roomsByChunk.remove(chunk);
			}
		}
	}

	/** Le chunk devient inaccessible (déchargé ou hors de portée) : voir la documentation de la classe. */
	public void onChunkInaccessible(LevelChunk chunk) {
		long key = chunk.getPos().pack();
		Set<Room> affected = roomsByChunk.get(key);
		if (affected != null) {
			for (Room room : List.copyOf(affected)) {
				saveBeforeDetach(chunk, key, room);
				detachRoom(room);
			}
		}
		LongArrayList stale = new LongArrayList();
		for (Long2DoubleMap.Entry entry : deposits().long2DoubleEntrySet()) {
			if (chunkOf(entry.getLongKey()) == key) {
				stale.add(entry.getLongKey());
			}
		}
		for (int i = 0; i < stale.size(); i++) {
			forgetDeposit(stale.getLong(i));
		}
	}

	private void saveBeforeDetach(LevelChunk unloading, long unloadingKey, Room room) {
		if (room.status() == RoomStatus.LEAKING || room.oxygen() <= EPSILON) {
			return;
		}
		long seed = room.seed();
		// Un dépôt pas encore absorbé sous la même graine s'ajoute (il disparaîtrait sinon sous la nouvelle valeur), et la somme
		// reste à partager s'il l'était.
		double litres = room.oxygen() + deposits().getOrDefault(seed, 0.0);
		boolean old = isOldDeposit(seed);
		long seedChunk = chunkOf(seed);
		if (seedChunk == unloadingKey) {
			ChunkOxygenStore.write(unloading, seed, litres, old);
			return;
		}
		LevelChunk holder = level.getChunkSource().getChunkNow(BlockPos.getX(seed) >> 4, BlockPos.getZ(seed) >> 4);
		if (holder == null) {
			SpaceCraft.LOGGER.warn("O2 de la pièce {} non sauvegardé : chunk de sa graine {} inaccessible", room, BlockPos.of(seed).toShortString());
			return;
		}
		ChunkOxygenStore.write(holder, seed, litres, old);
		putDeposit(seed, litres, old);
	}

	/** Le chunk devient accessible : ses enregistrements deviennent des dépôts, les attentes sont reprises. */
	public void onChunkAccessible(LevelChunk chunk) {
		ChunkRoomOxygen records = ChunkOxygenStore.records(chunk);
		if (records != null) {
			for (Long2DoubleMap.Entry entry : records.snapshot().long2DoubleEntrySet()) {
				long seed = entry.getLongKey();
				Room live = roomAt(seed);
				// Jamais deux fois : l'enregistrement d'une pièce vivante n'est pas un dépôt.
				if (live == null || live.seed() != seed) {
					putDeposit(seed, entry.getDoubleValue(), records.isOld(seed));
				}
			}
		}
		onChunkAccessible(chunk.getPos().pack(), level.getGameTime());
	}

	private static long chunkOf(long cell) {
		return ChunkPos.pack(BlockPos.getX(cell) >> 4, BlockPos.getZ(cell) >> 4);
	}
}
