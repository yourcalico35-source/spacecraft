package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client : {@code /blueprint folder open}, ouvrir le dossier de la bibliothèque des plans dans l'explorateur de
 * fichiers (bibliothèque globale, 2026-10-29). Envoyé seulement à l'hôte d'une partie solo. Sans contenu : le client n'ouvre
 * jamais un chemin reçu du réseau, il calcule lui-même le dossier ({@code BlueprintLibrary.root()}, même processus que le
 * serveur intégré) et ignore le paquet s'il n'héberge pas la partie.
 */
public record BlueprintFolderPayload() implements CustomPacketPayload {
	public static final BlueprintFolderPayload INSTANCE = new BlueprintFolderPayload();
	public static final Type<BlueprintFolderPayload> TYPE = new Type<>(SpaceCraft.id("blueprint_folder"));
	public static final StreamCodec<ByteBuf, BlueprintFolderPayload> CODEC = StreamCodec.unit(INSTANCE);

	@Override
	public Type<BlueprintFolderPayload> type() {
		return TYPE;
	}
}
