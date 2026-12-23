package com.spacecraft.client.paint;

import com.spacecraft.network.payload.WorldPaintDeltaPayload;
import com.spacecraft.paint.ChunkPaint;
import com.spacecraft.paint.Paint;
import com.spacecraft.registry.ModAttachments;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Peintures du monde vues par le client, lues par les fils de maillage ({@code ConnectedModel}). Une table immuable par chunk, remplacée à
 * chaque changement : une lecture coûte un champ volatile et, seulement s'il y a de la peinture, deux recherches. Remplie par
 * l'attachement que Fabric envoie avec le chunk, puis par les changements du serveur. L'objet reçu n'est jamais modifié : en solo, c'est
 * celui du serveur.
 *
 * <p>Une casse prédite ne retire rien d'ici : le serveur annonce la peinture perdue, un bloc refusé garde donc la sienne.
 */
public final class ClientWorldPaint {
	private static final Long2ObjectOpenHashMap<ChunkPaint.Snapshot> NONE = new Long2ObjectOpenHashMap<>();
	/** Peintures par chunk ({@link ChunkPos#pack}) ; jamais modifiée une fois publiée. */
	private static volatile Long2ObjectOpenHashMap<ChunkPaint.Snapshot> table = NONE;
	/** Chunks dont l'attachement est déjà écouté (fil du client) : le client réutilise l'objet d'un chunk renvoyé. */
	private static final Long2ObjectOpenHashMap<LevelChunk> LISTENED = new Long2ObjectOpenHashMap<>();

	private ClientWorldPaint() {
	}

	public static void initialize() {
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
		// Retour au menu : aucun nouveau niveau, l'ancien ne doit pas rester en mémoire.
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientWorldPaint::clear));
		ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
			long key = chunk.getPos().pack();
			// Le chunk reçu arrive sans peinture ; son attachement, s'il en a un, suit.
			put(key, null);
			if (LISTENED.put(key, chunk) != chunk) {
				chunk.onAttachedSet(ModAttachments.CHUNK_PAINT).register((previous, paint) -> {
					if (LISTENED.get(key) == chunk) {
						replace(level, chunk.getPos(), paint == null ? null : paint.snapshot());
					}
				});
			}
		});
		ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
			long key = chunk.getPos().pack();
			if (LISTENED.remove(key, chunk)) {
				put(key, null);
			}
		});
		ClientPlayNetworking.registerGlobalReceiver(WorldPaintDeltaPayload.TYPE, (payload, context) -> apply(context.client(), payload));
	}

	private static void clear() {
		table = NONE;
		LISTENED.clear();
	}

	/** Un bloc du monde est-il peint autour du joueur ? Faux : aucune lecture de peinture n'est utile. */
	public static boolean any() {
		return table != NONE;
	}

	/** Peinture du bloc du monde ({@link Paint}). */
	public static int get(BlockPos pos) {
		Long2ObjectOpenHashMap<ChunkPaint.Snapshot> current = table;
		if (current == NONE) {
			return Paint.NONE;
		}
		ChunkPaint.Snapshot chunk = current.get(ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4));
		return chunk == null ? Paint.NONE : chunk.get(pos.getX(), pos.getY(), pos.getZ());
	}

	private static void put(long key, ChunkPaint.@Nullable Snapshot snapshot) {
		Long2ObjectOpenHashMap<ChunkPaint.Snapshot> current = table;
		boolean empty = snapshot == null || snapshot.count() == 0;
		if (empty && !current.containsKey(key)) {
			return;
		}
		Long2ObjectOpenHashMap<ChunkPaint.Snapshot> next = current.clone();
		if (empty) {
			next.remove(key);
		} else {
			next.put(key, snapshot);
		}
		table = next.isEmpty() ? NONE : next;
	}

	/** Contenu complet d'un chunk : ses sections peintes, avant et après, sont redessinées. */
	private static void replace(ClientLevel level, ChunkPos pos, ChunkPaint.@Nullable Snapshot snapshot) {
		ChunkPaint.Snapshot previous = table.get(pos.pack());
		put(pos.pack(), snapshot);
		IntOpenHashSet sections = new IntOpenHashSet();
		if (previous != null) {
			sections.addAll(previous.sections().keySet());
		}
		if (snapshot != null) {
			sections.addAll(snapshot.sections().keySet());
		}
		sections.forEach(y -> level.setSectionDirtyWithNeighbors(pos.x(), y, pos.z()));
	}

	private static void apply(Minecraft client, WorldPaintDeltaPayload payload) {
		ClientLevel level = client.level;
		long key = payload.chunk().pack();
		if (level == null || !LISTENED.containsKey(key)) {
			return;
		}
		ChunkPaint.Snapshot current = table.get(key);
		ChunkPaint.Editor editor = new ChunkPaint.Editor(current == null ? ChunkPaint.Snapshot.EMPTY : current);
		LongOpenHashSet sections = new LongOpenHashSet();
		for (int i = 0; i < payload.positions().length; i++) {
			long position = payload.positions()[i];
			int x = BlockPos.getX(position);
			int y = BlockPos.getY(position);
			int z = BlockPos.getZ(position);
			editor.set(x, y, z, payload.paints()[i]);
			// Le bloc et ceux qui le touchent, dont les raccords changent. Marqué même sans changement ici : en solo, l'objet partagé a
			// pu être lu par un maillage déjà à jour ou non.
			for (int corner = 0; corner < 8; corner++) {
				sections.add(SectionPos.asLong(x + ((corner & 1) == 0 ? -1 : 1) >> 4, y + ((corner & 2) == 0 ? -1 : 1) >> 4,
					z + ((corner & 4) == 0 ? -1 : 1) >> 4));
			}
		}
		put(key, editor.publish());
		sections.forEach(section -> level.setSectionRangeDirty(SectionPos.x(section), SectionPos.y(section), SectionPos.z(section),
			SectionPos.x(section), SectionPos.y(section), SectionPos.z(section)));
	}
}
