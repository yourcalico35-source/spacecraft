package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.InteractionHand;

/**
 * Serveur vers client (bibliothèque côté client, 2026-12-05) : sur un serveur distant, un plan vierge cliqué dans le vide ouvre
 * l'écran « Bibliothèque » des plans du PC ; le plan choisi part vers le plan vierge de cette main. Petit paquet, sans chemin ni
 * nom : le client liste son propre dossier.
 */
public record BlueprintOpenLibraryPayload(InteractionHand hand) implements CustomPacketPayload {
	public static final Type<BlueprintOpenLibraryPayload> TYPE = new Type<>(SpaceCraft.id("blueprint_open_library"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BlueprintOpenLibraryPayload> CODEC = CustomPacketPayload.codec(
		(payload, buf) -> buf.writeByte(payload.hand.ordinal()), BlueprintOpenLibraryPayload::read);

	private static BlueprintOpenLibraryPayload read(RegistryFriendlyByteBuf buf) {
		int hand = buf.readByte();
		if (hand < 0 || hand >= InteractionHand.values().length) {
			throw new DecoderException("Main inconnue : " + hand);
		}
		return new BlueprintOpenLibraryPayload(InteractionHand.values()[hand]);
	}

	@Override
	public Type<BlueprintOpenLibraryPayload> type() {
		return TYPE;
	}
}
