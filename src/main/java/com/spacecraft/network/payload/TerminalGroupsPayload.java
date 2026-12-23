package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.CommonFields;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : un groupe ajouté à plusieurs blocs choisis dans le terminal de grille, ou retiré d'eux, en un seul
 * paquet (2026-12-21 ; un seul bloc : {@link TerminalEditPayload}). Au plus {@value #MAX_BLOCKS} identifiants, la borne de la
 * liste du terminal ({@code LogicSettings#terminalMaxEntries}) ; au-delà, le paquet est rejeté à la lecture. Validé par
 * {@code TerminalService#onGroups} : menu de ce numéro ouvert et valide, un jeton de débit pour tout le lot, nom filtré, puis
 * pour chaque bloc : dans la construction, droit de le commander.
 */
public record TerminalGroupsPayload(int containerId, List<Long> blockIds, boolean add, String group) implements CustomPacketPayload {
	public static final int MAX_BLOCKS = 1024;

	public static final Type<TerminalGroupsPayload> TYPE = new Type<>(SpaceCraft.id("terminal_groups"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TerminalGroupsPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, TerminalGroupsPayload::containerId,
		ByteBufCodecs.LONG.apply(ByteBufCodecs.list(MAX_BLOCKS)), TerminalGroupsPayload::blockIds,
		ByteBufCodecs.BOOL, TerminalGroupsPayload::add,
		ByteBufCodecs.stringUtf8(CommonFields.GROUP_NAME_MAX * 4), TerminalGroupsPayload::group,
		TerminalGroupsPayload::new);

	public TerminalGroupsPayload {
		blockIds = List.copyOf(blockIds);
	}

	@Override
	public Type<TerminalGroupsPayload> type() {
		return TYPE;
	}
}
