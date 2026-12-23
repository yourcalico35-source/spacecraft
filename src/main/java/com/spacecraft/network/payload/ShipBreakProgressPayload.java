package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers les observateurs d'un vaisseau : étape de fissure d'un bloc local en cours de casse par un joueur
 * ({@code stage} de 0 à 9, −1 = terminé ou abandonné), comme {@code ClientboundBlockDestructionPacket} pour le monde.
 */
public record ShipBreakProgressPayload(int shipId, int breakerId, BlockPos localPos, int stage) implements CustomPacketPayload {
	public static final Type<ShipBreakProgressPayload> TYPE = new Type<>(SpaceCraft.id("ship_break_progress"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipBreakProgressPayload> CODEC = CustomPacketPayload.codec(
		ShipBreakProgressPayload::write, ShipBreakProgressPayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeVarInt(breakerId);
		buf.writeBlockPos(localPos);
		buf.writeByte(stage);
	}

	private static ShipBreakProgressPayload read(RegistryFriendlyByteBuf buf) {
		return new ShipBreakProgressPayload(buf.readVarInt(), buf.readVarInt(), buf.readBlockPos(), buf.readByte());
	}

	@Override
	public Type<ShipBreakProgressPayload> type() {
		return TYPE;
	}
}
