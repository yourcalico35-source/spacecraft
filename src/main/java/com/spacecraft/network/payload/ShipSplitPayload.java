package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers les clients qui suivent un vaisseau qui se scinde (P8_DESIGN §6.8, §10) : le morceau {@code childId} vient
 * de {@code parentId} et garde son repère local (D8). Envoyé juste avant l'apparition du morceau ; indice de maillage pour
 * le client (réutilisation des sections identiques, étape C8 : intégrée au lot G), mémorisé au plus 100 ticks.
 */
public record ShipSplitPayload(int parentId, int childId) implements CustomPacketPayload {
	public static final Type<ShipSplitPayload> TYPE = new Type<>(SpaceCraft.id("ship_split"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipSplitPayload> CODEC = CustomPacketPayload.codec(
		ShipSplitPayload::write, ShipSplitPayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(parentId);
		buf.writeVarInt(childId);
	}

	private static ShipSplitPayload read(RegistryFriendlyByteBuf buf) {
		return new ShipSplitPayload(buf.readVarInt(), buf.readVarInt());
	}

	@Override
	public Type<ShipSplitPayload> type() {
		return TYPE;
	}
}
