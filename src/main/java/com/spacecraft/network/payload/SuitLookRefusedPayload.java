package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client : le dernier changement de tenue est refusé. Le client abandonne sa retouche et montre la tenue en vigueur, celle
 * de l'attachement {@code spacecraft:suit_look}, qui lui est toujours synchronisé : inutile de la renvoyer.
 */
public record SuitLookRefusedPayload() implements CustomPacketPayload {
	public static final Type<SuitLookRefusedPayload> TYPE = new Type<>(SpaceCraft.id("suit_look_refused"));
	public static final SuitLookRefusedPayload INSTANCE = new SuitLookRefusedPayload();
	public static final StreamCodec<RegistryFriendlyByteBuf, SuitLookRefusedPayload> CODEC = StreamCodec.unit(INSTANCE);

	@Override
	public Type<SuitLookRefusedPayload> type() {
		return TYPE;
	}
}
