package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : ouvrir, à la place du menu {@code containerId}, le conteneur relié d'identifiant {@code blockId}
 * ({@link LinkedContainersPayload}). Rien n'est cru sur parole : {@code LinkedContainers#onOpen} revérifie le menu, le débit, puis
 * recherche la cible dans le réseau tel qu'il est maintenant, droits compris.
 */
public record OpenLinkedContainerPayload(int containerId, long blockId) implements CustomPacketPayload {
	public static final Type<OpenLinkedContainerPayload> TYPE = new Type<>(SpaceCraft.id("open_linked_container"));
	public static final StreamCodec<RegistryFriendlyByteBuf, OpenLinkedContainerPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.CONTAINER_ID, OpenLinkedContainerPayload::containerId,
		ByteBufCodecs.LONG, OpenLinkedContainerPayload::blockId,
		OpenLinkedContainerPayload::new);

	@Override
	public Type<OpenLinkedContainerPayload> type() {
		return TYPE;
	}
}
