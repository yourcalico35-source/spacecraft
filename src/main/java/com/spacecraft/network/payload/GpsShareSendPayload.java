package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : partage d'un point GPS personnel (docs/SOCIAL_DESIGN.md §3 et §4) avec tout son groupe
 * ({@code recipient} vide) ou avec un membre précis. Le client n'envoie que l'identifiant du point : la copie est faite par le
 * serveur depuis ses propres données. Hors groupe, aucun partage par le réseau (« Copier » puis le chat).
 */
public record GpsShareSendPayload(UUID gpsId, Optional<UUID> recipient) implements CustomPacketPayload {
	public static final Type<GpsShareSendPayload> TYPE = new Type<>(SpaceCraft.id("gps_share_send"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GpsShareSendPayload> CODEC = CustomPacketPayload.codec(
		GpsShareSendPayload::write, GpsShareSendPayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		UUIDUtil.STREAM_CODEC.encode(buf, gpsId);
		buf.writeBoolean(recipient.isPresent());
		recipient.ifPresent(id -> UUIDUtil.STREAM_CODEC.encode(buf, id));
	}

	private static GpsShareSendPayload read(RegistryFriendlyByteBuf buf) {
		UUID gpsId = UUIDUtil.STREAM_CODEC.decode(buf);
		Optional<UUID> recipient = buf.readBoolean() ? Optional.of(UUIDUtil.STREAM_CODEC.decode(buf)) : Optional.empty();
		return new GpsShareSendPayload(gpsId, recipient);
	}

	@Override
	public Type<GpsShareSendPayload> type() {
		return TYPE;
	}
}
