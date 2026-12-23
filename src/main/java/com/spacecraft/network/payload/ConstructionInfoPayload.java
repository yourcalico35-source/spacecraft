package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client : détail de construction du bloc visé avec un outil (P4_DESIGN §3.7), au seul joueur qui le vise.
 * Clé : position monde ({@code shipId} = {@link #WORLD}) ou bloc local d'un vaisseau. Le client recalcule le reste
 * (composants montés, seuil, palier) avec les définitions communes et l'état de bloc qu'il connaît.
 */
public record ConstructionInfoPayload(int shipId, BlockPos pos, int mounted, float integrity) implements CustomPacketPayload {
	/** {@code shipId} d'un bloc du monde. */
	public static final int WORLD = -1;

	public static final Type<ConstructionInfoPayload> TYPE = new Type<>(SpaceCraft.id("construction_info"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ConstructionInfoPayload> CODEC = CustomPacketPayload.codec(
		ConstructionInfoPayload::write, ConstructionInfoPayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeBlockPos(pos);
		buf.writeVarInt(mounted);
		buf.writeFloat(integrity);
	}

	private static ConstructionInfoPayload read(RegistryFriendlyByteBuf buf) {
		return new ConstructionInfoPayload(buf.readVarInt(), buf.readBlockPos(), buf.readVarInt(), buf.readFloat());
	}

	@Override
	public Type<ConstructionInfoPayload> type() {
		return TYPE;
	}
}
