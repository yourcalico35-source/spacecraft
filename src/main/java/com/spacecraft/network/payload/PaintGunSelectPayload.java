package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.paint.PaintGunSettings;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.InteractionHand;

/**
 * Client vers serveur : réglage du pistolet à peinture tenu dans {@code hand} (écran de la touche B). Les valeurs lues sont toujours
 * valides ({@link PaintGunSettings}) ; le serveur vérifie l'objet tenu et le débit ({@code PaintGunItem#select}).
 */
public record PaintGunSelectPayload(InteractionHand hand, PaintGunSettings settings) implements CustomPacketPayload {
	public static final Type<PaintGunSelectPayload> TYPE = new Type<>(SpaceCraft.id("paint_gun_select"));
	public static final StreamCodec<RegistryFriendlyByteBuf, PaintGunSelectPayload> CODEC = CustomPacketPayload.codec(
		PaintGunSelectPayload::write, PaintGunSelectPayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeEnum(hand);
		PaintGunSettings.STREAM_CODEC.encode(buf, settings);
	}

	private static PaintGunSelectPayload read(RegistryFriendlyByteBuf buf) {
		return new PaintGunSelectPayload(buf.readEnum(InteractionHand.class), PaintGunSettings.STREAM_CODEC.decode(buf));
	}

	@Override
	public Type<PaintGunSelectPayload> type() {
		return TYPE;
	}
}
