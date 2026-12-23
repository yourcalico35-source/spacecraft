package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.survival.look.SuitLook;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : tenue voulue, depuis l'écran de personnalisation d'une salle médicale. Les valeurs sont bornées à la lecture
 * ({@link SuitLook}) ; le droit de changer est vérifié par {@code SuitLookService}.
 */
public record SetSuitLookPayload(SuitLook look) implements CustomPacketPayload {
	public static final Type<SetSuitLookPayload> TYPE = new Type<>(SpaceCraft.id("set_suit_look"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SetSuitLookPayload> CODEC = CustomPacketPayload.codec(
		(payload, buf) -> SuitLook.STREAM_CODEC.encode(buf, payload.look), buf -> new SetSuitLookPayload(SuitLook.STREAM_CODEC.decode(buf)));

	@Override
	public Type<SetSuitLookPayload> type() {
		return TYPE;
	}
}
