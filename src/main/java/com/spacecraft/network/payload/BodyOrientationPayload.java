package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur, au plus une fois par tick : orientation du corps du joueur en vol libre (P6, point 7), purement
 * cosmétique (le serveur n'en tire aucune physique). Envoyée quand elle a changé de plus d'un demi-degré, quand le repère
 * change, ou au moins tous les 10 ticks ; un dernier envoi sans {@link #ACTIVE} annonce le retour au regard vanilla.
 *
 * <p>Le serveur ({@code ServerBodyOrientation}) valide tout : composantes finies, {@code |q|²} dans [0,81 ; 1,21] puis
 * normalisation, tangage de tête dans ±90°, au plus deux par tick, repère égal à celui de son attache, joueur vivant, ni
 * assis, ni endormi, ni spectateur, jetpack utilisable et apesanteur (avec une tolérance de 30 ticks) ; il diffuse ensuite
 * l'orientation aux autres joueurs par un attachement synchronisé.
 *
 * @param frameShipId repère de l'orientation : −1 pour le monde, sinon le vaisseau auquel le joueur est attaché
 *                    (transmis +1 en varint : 0 = monde)
 * @param x           quaternion du corps (convention de {@code Camera#setRotation}), dans le repère
 * @param headPitch   tangage de la tête par rapport au corps (degrés)
 * @param flags       {@link #ACTIVE} : orientation libre en cours ; 0 : retour au regard vanilla
 */
public record BodyOrientationPayload(int frameShipId, float x, float y, float z, float w, float headPitch, byte flags)
	implements CustomPacketPayload {
	public static final Type<BodyOrientationPayload> TYPE = new Type<>(SpaceCraft.id("body_orientation"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BodyOrientationPayload> CODEC = CustomPacketPayload.codec(
		BodyOrientationPayload::write, BodyOrientationPayload::read);

	public static final byte ACTIVE = 1;

	/** Retour au regard vanilla (aucune orientation). */
	public static BodyOrientationPayload inactive() {
		return new BodyOrientationPayload(-1, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F, (byte) 0);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(frameShipId + 1);
		buf.writeFloat(x);
		buf.writeFloat(y);
		buf.writeFloat(z);
		buf.writeFloat(w);
		buf.writeFloat(headPitch);
		buf.writeByte(flags);
	}

	private static BodyOrientationPayload read(RegistryFriendlyByteBuf buf) {
		return new BodyOrientationPayload(buf.readVarInt() - 1, buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(),
			buf.readFloat(), buf.readByte());
	}

	public boolean active() {
		return (flags & ACTIVE) != 0;
	}

	@Override
	public Type<BodyOrientationPayload> type() {
		return TYPE;
	}
}
