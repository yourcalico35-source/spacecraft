package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.ActionSlot;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : une action sans argument sur plusieurs blocs choisis dans le terminal de grille, en un seul paquet : « Tout
 * allumer » ({@code on}), « Tout éteindre » ({@code off}), ou une action que tous déclarent (un seul bloc : {@link TerminalEditPayload}).
 * Au plus {@link TerminalGroupsPayload#MAX_BLOCKS} identifiants ; au-delà, le paquet est rejeté à la lecture. Validé par
 * {@code TerminalService#onAction}, comme un lot de groupes : menu de ce numéro ouvert et valide, un jeton de débit pour tout le lot, puis
 * pour chaque bloc : dans la construction, droit de le commander, action déclarée ; exécuté dans les plafonds d'une action de groupe.
 */
public record TerminalActionPayload(int containerId, List<Long> blockIds, String action) implements CustomPacketPayload {
	public static final Type<TerminalActionPayload> TYPE = new Type<>(SpaceCraft.id("terminal_action"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TerminalActionPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, TerminalActionPayload::containerId,
		ByteBufCodecs.LONG.apply(ByteBufCodecs.list(TerminalGroupsPayload.MAX_BLOCKS)), TerminalActionPayload::blockIds,
		ActionSlot.ID_STREAM_CODEC, TerminalActionPayload::action,
		TerminalActionPayload::new);

	public TerminalActionPayload {
		blockIds = List.copyOf(blockIds);
	}

	@Override
	public Type<TerminalActionPayload> type() {
		return TYPE;
	}
}
