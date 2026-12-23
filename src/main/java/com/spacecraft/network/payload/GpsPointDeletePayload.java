package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.personal.PersonalGpsData;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : suppression de points GPS personnels (docs/SOCIAL_DESIGN.md §4), au plus
 * {@value PersonalGpsData#MAX_POINTS} identifiants (nombre vérifié avant allocation, paquet rejeté sinon). Seuls les points
 * du joueur sont retirés.
 */
public record GpsPointDeletePayload(List<UUID> ids) implements CustomPacketPayload {
	public static final Type<GpsPointDeletePayload> TYPE = new Type<>(SpaceCraft.id("gps_point_delete"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GpsPointDeletePayload> CODEC = CustomPacketPayload.codec(
		GpsPointDeletePayload::write, GpsPointDeletePayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(ids.size());
		for (UUID id : ids) {
			UUIDUtil.STREAM_CODEC.encode(buf, id);
		}
	}

	private static GpsPointDeletePayload read(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		if (count < 0 || count > PersonalGpsData.MAX_POINTS) {
			throw new DecoderException("Nombre de points GPS à supprimer invalide : " + count);
		}
		List<UUID> ids = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			ids.add(UUIDUtil.STREAM_CODEC.decode(buf));
		}
		return new GpsPointDeletePayload(List.copyOf(ids));
	}

	@Override
	public Type<GpsPointDeletePayload> type() {
		return TYPE;
	}
}
