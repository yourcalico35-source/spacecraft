package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers les clients qui suivent un vaisseau absorbé par une fusion (P8_DESIGN §6.8, §10) : {@code absorbedId}
 * rejoint {@code survivorId}, ses positions locales passent par {@code p_S = M·p_A + offset} ({@code M} : rotation axiale de
 * rang {@code axisRotation}, 0 à 23). Envoyé avant le retrait de l'absorbé ; indice de rendu « hérité » pour le client
 * (maillages de l'absorbé émis par le survivant le temps de reconstruire les siens, au plus 2 s : étape C8, intégrée au
 * lot G). Lecture : rotation hors de [0, 23] refusée.
 */
public record ShipMergePayload(int absorbedId, int survivorId, int axisRotation, BlockPos offset) implements CustomPacketPayload {
	public static final Type<ShipMergePayload> TYPE = new Type<>(SpaceCraft.id("ship_merge"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipMergePayload> CODEC = CustomPacketPayload.codec(
		ShipMergePayload::write, ShipMergePayload::read);

	public ShipMergePayload {
		offset = offset.immutable();
	}

	public ShipMergePayload(int absorbedId, int survivorId, LocalMapping mapping) {
		this(absorbedId, survivorId, mapping.rotation().index(), mapping.offset());
	}

	/** Application des positions locales de l'absorbé vers le survivant. */
	public LocalMapping mapping() {
		return new LocalMapping(AxisRotation.byIndex(axisRotation), offset);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(absorbedId);
		buf.writeVarInt(survivorId);
		buf.writeByte(axisRotation);
		buf.writeInt(offset.getX());
		buf.writeInt(offset.getY());
		buf.writeInt(offset.getZ());
	}

	private static ShipMergePayload read(RegistryFriendlyByteBuf buf) {
		int absorbed = buf.readVarInt();
		int survivor = buf.readVarInt();
		int rotation = buf.readUnsignedByte();
		if (rotation >= AxisRotation.ALL.size()) {
			throw new DecoderException("Rotation de fusion invalide : " + rotation);
		}
		BlockPos offset = new BlockPos(buf.readInt(), buf.readInt(), buf.readInt());
		return new ShipMergePayload(absorbed, survivor, rotation, offset);
	}

	@Override
	public Type<ShipMergePayload> type() {
		return TYPE;
	}
}
