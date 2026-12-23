package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Blocs modifiés d'un vaisseau fantôme (P6c, étape 12) : positions locales empaquetées ({@code BlockPos.asLong}) et nouveaux
 * états, comme {@link ShipBlockDeltaPayload} mais indexés par UUID. Tirés du journal du stockage ({@code
 * ShipBlockStorage#replayChangesSince}, 1 024 modifications au plus) : au-delà, le service renvoie le contenu entier. Les
 * tableaux ne sont jamais modifiés après construction.
 */
public record GhostShipDeltaPayload(UUID shipId, long[] positions, BlockState[] states, int[] paints) implements CustomPacketPayload {
	public static final Type<GhostShipDeltaPayload> TYPE = new Type<>(SpaceCraft.id("ghost_ship_delta"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GhostShipDeltaPayload> CODEC = CustomPacketPayload.codec(
		GhostShipDeltaPayload::write, GhostShipDeltaPayload::read);
	/** Nombre maximal de changements par payload (la taille du journal des modifications d'un stockage). */
	public static final int MAX_ENTRIES = 1024;

	public GhostShipDeltaPayload {
		if (positions.length != states.length || positions.length != paints.length) {
			throw new IllegalArgumentException("positions, states et paints de tailles différentes");
		}
		if (positions.length > MAX_ENTRIES) {
			throw new IllegalArgumentException("trop de changements pour un seul payload : " + positions.length);
		}
	}

	/** Taille encodée majorée (UUID, compte, 8 octets de position, 5 d'état et 4 de peinture au plus par entrée). */
	public int encodedSize() {
		return 16 + 5 + 1 + positions.length * 17;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeUUID(shipId);
		buf.writeVarInt(positions.length);
		for (int i = 0; i < positions.length; i++) {
			buf.writeLong(positions[i]);
			buf.writeVarInt(Block.getId(states[i]));
		}
		PaintDelta.write(buf, paints);
	}

	private static GhostShipDeltaPayload read(RegistryFriendlyByteBuf buf) {
		UUID shipId = buf.readUUID();
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_ENTRIES) {
			throw new DecoderException("Delta de vaisseau fantôme hors bornes : " + count + " changements (max " + MAX_ENTRIES + ")");
		}
		long[] positions = new long[count];
		BlockState[] states = new BlockState[count];
		for (int i = 0; i < count; i++) {
			positions[i] = buf.readLong();
			states[i] = Block.stateById(buf.readVarInt());
		}
		return new GhostShipDeltaPayload(shipId, positions, states, PaintDelta.read(buf, count));
	}

	@Override
	public Type<GhostShipDeltaPayload> type() {
		return TYPE;
	}
}
