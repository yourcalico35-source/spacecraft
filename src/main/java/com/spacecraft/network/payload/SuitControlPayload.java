package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.util.Mth;

/**
 * Client vers serveur, au plus une fois par tick : intentions de bascule de la combinaison (casque, jetpack,
 * amortisseurs) et poussée du jetpack calculée par le client pendant son déplacement.
 *
 * <p>Le serveur applique {@code flipMask} une seule fois par séquence nouvelle ({@code seq} supérieur à la dernière
 * appliquée : une réémission est sans effet) et renvoie la séquence acquittée dans l'instantané de la combinaison. Il
 * borne la poussée et n'en tient compte que si le jetpack est utilisable de son point de vue ; il lui impose en plus
 * un plancher physique (maintien contre la gravité en l'air).
 *
 * @param seq      séquence des bascules (inchangée si {@code flipMask} est nul)
 * @param flipMask bascules demandées (bits de {@code SuitState} : casque, jetpack, amortisseurs)
 * @param throttle poussée sur un octet, 0..255 pour 0..3 (somme des axes rapportée à la poussée par axe)
 * @param flags    {@link #ENGAGED} : le jetpack porte le joueur ce tick
 */
public record SuitControlPayload(int seq, byte flipMask, byte throttle, byte flags) implements CustomPacketPayload {
	public static final Type<SuitControlPayload> TYPE = new Type<>(SpaceCraft.id("suit_control"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SuitControlPayload> CODEC = CustomPacketPayload.codec(
		SuitControlPayload::write, SuitControlPayload::read);

	public static final byte ENGAGED = 1;
	private static final float THROTTLE_SCALE = 255.0F / 3.0F;

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(seq);
		buf.writeByte(flipMask);
		buf.writeByte(throttle);
		buf.writeByte(flags);
	}

	private static SuitControlPayload read(RegistryFriendlyByteBuf buf) {
		return new SuitControlPayload(buf.readVarInt(), buf.readByte(), buf.readByte(), buf.readByte());
	}

	public static byte encodeThrottle(float throttle) {
		return (byte) Mth.clamp(Math.round(throttle * THROTTLE_SCALE), 0, 255);
	}

	/** Poussée décodée, dans [0, 3]. */
	public float decodedThrottle() {
		return (throttle & 0xFF) / THROTTLE_SCALE;
	}

	public boolean engaged() {
		return (flags & ENGAGED) != 0;
	}

	@Override
	public Type<SuitControlPayload> type() {
		return TYPE;
	}
}
