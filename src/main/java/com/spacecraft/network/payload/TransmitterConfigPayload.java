package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsNames;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : réglages d'un émetteur GPS depuis son menu ouvert (P6B_DESIGN §8). Validé sur le thread serveur :
 * menu de ce numéro ouvert et valide, débit (4 par seconde par joueur), nom filtré, portée bornée et arrondie.
 */
public record TransmitterConfigPayload(int containerId, String name, int range, boolean enabled) implements CustomPacketPayload {
	public static final Type<TransmitterConfigPayload> TYPE = new Type<>(SpaceCraft.id("transmitter_config"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TransmitterConfigPayload> CODEC = CustomPacketPayload.codec(
		TransmitterConfigPayload::write, TransmitterConfigPayload::read);
	/** Longueur maximale lue (caractères UTF-16) ; le nom est ensuite réduit à {@value GpsNames#MAX_LENGTH} points de code. */
	public static final int MAX_NAME = 64;

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(containerId);
		buf.writeUtf(name, MAX_NAME);
		buf.writeVarInt(range);
		buf.writeBoolean(enabled);
	}

	private static TransmitterConfigPayload read(RegistryFriendlyByteBuf buf) {
		return new TransmitterConfigPayload(buf.readVarInt(), buf.readUtf(MAX_NAME), buf.readVarInt(), buf.readBoolean());
	}

	@Override
	public Type<TransmitterConfigPayload> type() {
		return TYPE;
	}
}
