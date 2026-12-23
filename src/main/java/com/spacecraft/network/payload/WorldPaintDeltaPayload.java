package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.paint.Paint;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.level.ChunkPos;

/**
 * Serveur → client : peintures changées dans un chunk du monde pendant un tick ({@code WorldPaintStore}), valeurs absolues
 * ({@link Paint}, 0 : plus de peinture). {@code positions} : {@link BlockPos#asLong}, toutes dans le chunk.
 */
public record WorldPaintDeltaPayload(ChunkPos chunk, long[] positions, int[] paints) implements CustomPacketPayload {
	/** Changements au plus par payload (≈ 224 Kio, sous la limite de 1 Mio d'un payload). */
	public static final int MAX_ENTRIES = 32_768;
	public static final Type<WorldPaintDeltaPayload> TYPE = new Type<>(SpaceCraft.id("world_paint_delta"));
	public static final StreamCodec<RegistryFriendlyByteBuf, WorldPaintDeltaPayload> CODEC = StreamCodec.of((buf, payload) -> payload.write(buf),
		WorldPaintDeltaPayload::read);

	public WorldPaintDeltaPayload {
		if (positions.length != paints.length) {
			throw new IllegalArgumentException("positions et paints de tailles différentes");
		}
	}

	/** Payloads qui portent tous les changements {@code changes} (position → peinture) du chunk. */
	public static List<WorldPaintDeltaPayload> split(ChunkPos chunk, Long2IntMap changes) {
		List<WorldPaintDeltaPayload> payloads = new ArrayList<>(1);
		long[] positions = changes.keySet().toLongArray();
		for (int start = 0; start < positions.length; start += MAX_ENTRIES) {
			int count = Math.min(MAX_ENTRIES, positions.length - start);
			long[] part = new long[count];
			int[] paints = new int[count];
			for (int i = 0; i < count; i++) {
				part[i] = positions[start + i];
				paints[i] = changes.get(part[i]);
			}
			payloads.add(new WorldPaintDeltaPayload(chunk, part, paints));
		}
		return payloads;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeInt(chunk.x());
		buf.writeInt(chunk.z());
		buf.writeVarInt(positions.length);
		for (int i = 0; i < positions.length; i++) {
			buf.writeByte(BlockPos.getX(positions[i]) & 15 | (BlockPos.getZ(positions[i]) & 15) << 4);
			buf.writeShort(BlockPos.getY(positions[i]));
			buf.writeInt(paints[i]);
		}
	}

	private static WorldPaintDeltaPayload read(RegistryFriendlyByteBuf buf) {
		ChunkPos chunk = new ChunkPos(buf.readInt(), buf.readInt());
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_ENTRIES) {
			throw new DecoderException("Nombre de peintures invalide : " + count);
		}
		long[] positions = new long[count];
		int[] paints = new int[count];
		for (int i = 0; i < count; i++) {
			int xz = buf.readByte();
			positions[i] = BlockPos.asLong((chunk.x() << 4) + (xz & 15), buf.readShort(), (chunk.z() << 4) + (xz >> 4 & 15));
			paints[i] = Paint.sanitize(buf.readInt());
		}
		return new WorldPaintDeltaPayload(chunk, positions, paints);
	}

	@Override
	public Type<WorldPaintDeltaPayload> type() {
		return TYPE;
	}
}
