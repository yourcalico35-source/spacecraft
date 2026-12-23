package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : réponse à un point GPS reçu (docs/SOCIAL_DESIGN.md §3 et §4) : le garder (copie ajoutée à ses points,
 * auteur d'origine conservé) ou le refuser. Seule la boîte du joueur est lue.
 */
public record GpsShareAnswerPayload(UUID shareId, boolean keep) implements CustomPacketPayload {
	public static final Type<GpsShareAnswerPayload> TYPE = new Type<>(SpaceCraft.id("gps_share_answer"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GpsShareAnswerPayload> CODEC = CustomPacketPayload.codec(
		GpsShareAnswerPayload::write, GpsShareAnswerPayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		UUIDUtil.STREAM_CODEC.encode(buf, shareId);
		buf.writeBoolean(keep);
	}

	private static GpsShareAnswerPayload read(RegistryFriendlyByteBuf buf) {
		return new GpsShareAnswerPayload(UUIDUtil.STREAM_CODEC.decode(buf), buf.readBoolean());
	}

	@Override
	public Type<GpsShareAnswerPayload> type() {
		return TYPE;
	}
}
