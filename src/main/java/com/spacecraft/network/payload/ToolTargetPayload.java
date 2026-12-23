package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.item.ToolTarget;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : bloc visé par l'outil de construction tenu (soudeuse, meuleuse, foreuse, outil de construction),
 * envoyé quand il change puis toutes les 5 ticks tant qu'un outil est tenu ({@link ToolTarget#NONE} une fois rangé).
 * Remplace le {@code ShipToolPayload} prévu par ARCHITECTURE §5 : un seul payload pour le monde et les vaisseaux. Le
 * serveur borne les valeurs, n'en traite qu'un par tick et par joueur, et revalide la cible à chaque action.
 */
public record ToolTargetPayload(ToolTarget target) implements CustomPacketPayload {
	public static final Type<ToolTargetPayload> TYPE = new Type<>(SpaceCraft.id("tool_target"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ToolTargetPayload> CODEC = ToolTarget.STREAM_CODEC.map(ToolTargetPayload::new,
		ToolTargetPayload::target);

	@Override
	public Type<ToolTargetPayload> type() {
		return TYPE;
	}
}
