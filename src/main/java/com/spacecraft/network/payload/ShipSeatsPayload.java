package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers clients qui suivent le vaisseau : table d'occupation des postes (identifiant d'entité du passager →
 * position locale du poste, {@code BlockPos.asLong}), dans l'ordre d'arrivée. Sert au placement des passagers
 * ({@code positionRider}) et à la caméra du pilote.
 */
public record ShipSeatsPayload(int shipId, int[] passengerIds, long[] seats) implements CustomPacketPayload {
	public static final Type<ShipSeatsPayload> TYPE = new Type<>(SpaceCraft.id("ship_seats"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipSeatsPayload> CODEC = CustomPacketPayload.codec(
		ShipSeatsPayload::write, ShipSeatsPayload::read);
	/** Bien au-delà du nombre de postes d'un vaisseau ; borne la taille allouée à la lecture. */
	private static final int MAX_SEATS = 1024;

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeVarInt(passengerIds.length);
		for (int i = 0; i < passengerIds.length; i++) {
			buf.writeVarInt(passengerIds[i]);
			buf.writeLong(seats[i]);
		}
	}

	private static ShipSeatsPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt();
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_SEATS) {
			throw new DecoderException("Nombre de postes occupés invalide : " + count);
		}
		int[] ids = new int[count];
		long[] seats = new long[count];
		for (int i = 0; i < count; i++) {
			ids[i] = buf.readVarInt();
			seats[i] = buf.readLong();
		}
		return new ShipSeatsPayload(shipId, ids, seats);
	}

	@Override
	public Type<ShipSeatsPayload> type() {
		return TYPE;
	}
}
