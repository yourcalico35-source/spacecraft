package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintFiles;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (bibliothèque côté client, 2026-12-05) : un plan à enregistrer dans le dossier {@code blueprints/} du PC du
 * joueur, au format du fichier (NBT compressé, {@code BlueprintFiles#encodeTransfer}). Envoyé après une capture sur un serveur
 * distant ({@link Reason#CAPTURE}) ou sur {@code /spacecraft blueprint download} ({@link Reason#DOWNLOAD}) : chaque fois, une
 * action du joueur. Octets bornés à {@link BlueprintFiles#TRANSFER_MAX_BYTES} au décodage ; le client les décode hors du fil de
 * rendu avec les bornes du disque, réencode le plan et ne l'écrit jamais par-dessus un fichier existant.
 */
public record BlueprintSavePayload(Reason reason, byte[] bytes) implements CustomPacketPayload {
	/** Pourquoi le serveur envoie ce plan. */
	public enum Reason {
		/** Capture d'un vaisseau par le joueur (objet vierge). */
		CAPTURE,
		/** {@code /spacecraft blueprint download} : plan de l'ancienne bibliothèque du serveur. */
		DOWNLOAD
	}

	/** Taille maximale du paquet : les octets du plan, leur longueur et la raison. */
	public static final int MAX_SIZE = BlueprintFiles.TRANSFER_MAX_BYTES + 16;
	public static final Type<BlueprintSavePayload> TYPE = new Type<>(SpaceCraft.id("blueprint_save"));
	private static final StreamCodec<ByteBuf, byte[]> BYTES = ByteBufCodecs.byteArray(BlueprintFiles.TRANSFER_MAX_BYTES);
	public static final StreamCodec<RegistryFriendlyByteBuf, BlueprintSavePayload> CODEC = CustomPacketPayload.codec(BlueprintSavePayload::write,
		BlueprintSavePayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeByte(reason.ordinal());
		BYTES.encode(buf, bytes);
	}

	private static BlueprintSavePayload read(RegistryFriendlyByteBuf buf) {
		int reason = buf.readByte();
		if (reason < 0 || reason >= Reason.values().length) {
			throw new DecoderException("Raison d'envoi de plan inconnue : " + reason);
		}
		return new BlueprintSavePayload(Reason.values()[reason], BYTES.decode(buf));
	}

	@Override
	public Type<BlueprintSavePayload> type() {
		return TYPE;
	}
}
