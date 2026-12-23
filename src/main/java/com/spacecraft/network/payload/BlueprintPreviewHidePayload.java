package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (P9_DESIGN §9.9, §12) : retire l'aperçu 3D du conteneur {@code containerId}, s'il est affiché
 * ({@code BlueprintMarketApi#hidePreview}). Entier variable seul.
 */
public record BlueprintPreviewHidePayload(int containerId) implements CustomPacketPayload {
	public static final Type<BlueprintPreviewHidePayload> TYPE = new Type<>(SpaceCraft.id("blueprint_preview_hide"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BlueprintPreviewHidePayload> CODEC = CustomPacketPayload.codec(
		(payload, buf) -> buf.writeVarInt(payload.containerId), buf -> new BlueprintPreviewHidePayload(buf.readVarInt()));

	@Override
	public Type<BlueprintPreviewHidePayload> type() {
		return TYPE;
	}
}
