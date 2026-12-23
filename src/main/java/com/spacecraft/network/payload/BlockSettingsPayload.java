package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : report des réglages du bloc ouvert dans l'écran générique (P9_DESIGN §4.4).
 * <ul>
 *   <li>{@link Op#COPY} : garder les réglages du bloc dans le presse-papiers du joueur ;</li>
 *   <li>{@link Op#PASTE} : les coller sur le bloc ouvert ;</li>
 *   <li>{@link Op#APPLY_ALL} : donner les réglages communs du bloc à tous les blocs du même type de sa grille.</li>
 * </ul>
 * Aucune valeur dans le paquet : le serveur lit les réglages chez lui et garde le presse-papiers. Validé par
 * {@code SettingsCopyService} ; réponse : {@link BlockSettingsResultPayload}. Opération inconnue : paquet rejeté à la lecture.
 */
public record BlockSettingsPayload(int containerId, Op op) implements CustomPacketPayload {
	public static final Type<BlockSettingsPayload> TYPE = new Type<>(SpaceCraft.id("block_settings"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BlockSettingsPayload> CODEC = CustomPacketPayload.codec(
		BlockSettingsPayload::write, BlockSettingsPayload::read);

	/** Opérations, dans l'ordre du réseau (octet) : ne pas changer l'ordre, seulement ajouter à la fin. */
	public enum Op {
		COPY, PASTE, APPLY_ALL;

		private static final Op[] VALUES = values();
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(containerId);
		buf.writeByte(op.ordinal());
	}

	private static BlockSettingsPayload read(RegistryFriendlyByteBuf buf) {
		return new BlockSettingsPayload(buf.readVarInt(), readOp(buf));
	}

	/** Opération lue sur un octet (aussi dans {@link BlockSettingsResultPayload}). */
	static Op readOp(RegistryFriendlyByteBuf buf) {
		int ordinal = buf.readUnsignedByte();
		if (ordinal >= Op.VALUES.length) {
			throw new DecoderException("Opération sur les réglages de bloc inconnue : " + ordinal);
		}
		return Op.VALUES[ordinal];
	}

	@Override
	public Type<BlockSettingsPayload> type() {
		return TYPE;
	}
}
