package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Changements de blocs et de peintures d'un vaisseau regroupés sur un tick (positions locales empaquetées
 * {@code BlockPos.asLong}) : état et peinture ({@code Paint}) actuels de chaque position. Les tableaux ne sont jamais modifiés après construction.
 *
 * <p>Au plus {@link #MAX_ENTRIES} changements par payload (≈ 140 Kio au plus, loin de la limite de 1 Mio d'un payload
 * ordinaire) : l'émetteur découpe un delta plus gros, le récepteur refuse un compte hors bornes.
 */
public record ShipBlockDeltaPayload(int entityId, long[] positions, BlockState[] states, int[] paints) implements CustomPacketPayload {
	public static final Type<ShipBlockDeltaPayload> TYPE = new Type<>(SpaceCraft.id("ship_block_delta"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipBlockDeltaPayload> CODEC = CustomPacketPayload.codec(
		ShipBlockDeltaPayload::write, ShipBlockDeltaPayload::read);
	/** Nombre maximal de changements par payload (8 octets de position + identifiant d'état ≤ 5 octets chacun). */
	public static final int MAX_ENTRIES = 8192;

	public ShipBlockDeltaPayload {
		if (positions.length != states.length || positions.length != paints.length) {
			throw new IllegalArgumentException("positions, states et paints de tailles différentes");
		}
		if (positions.length > MAX_ENTRIES) {
			throw new IllegalArgumentException("trop de changements pour un seul payload : " + positions.length);
		}
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(entityId);
		buf.writeVarInt(positions.length);
		for (int i = 0; i < positions.length; i++) {
			buf.writeLong(positions[i]);
			buf.writeVarInt(Block.getId(states[i]));
		}
		PaintDelta.write(buf, paints);
	}

	private static ShipBlockDeltaPayload read(RegistryFriendlyByteBuf buf) {
		int entityId = buf.readVarInt();
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_ENTRIES) {
			throw new DecoderException("Delta de vaisseau hors bornes : " + count + " changements (max " + MAX_ENTRIES + ")");
		}
		long[] positions = new long[count];
		BlockState[] states = new BlockState[count];
		for (int i = 0; i < count; i++) {
			positions[i] = buf.readLong();
			states[i] = Block.stateById(buf.readVarInt());
		}
		return new ShipBlockDeltaPayload(entityId, positions, states, PaintDelta.read(buf, count));
	}

	@Override
	public Type<ShipBlockDeltaPayload> type() {
		return TYPE;
	}
}
