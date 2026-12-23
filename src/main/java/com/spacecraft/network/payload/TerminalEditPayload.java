package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : modification d'un bloc depuis le terminal de grille (P9_DESIGN §6.8, §12) : renommer, ajouter ou
 * retirer un groupe, marche/arrêt, action sans argument, ouvrir l'écran du bloc. Validé par {@code TerminalService} : menu
 * de ce numéro ouvert et valide, bloc dans la construction, droit de configurer, chaîne filtrée, 10 par seconde.
 */
public record TerminalEditPayload(int containerId, long blockId, int op, String arg) implements CustomPacketPayload {
	public static final int RENAME = 0;
	public static final int GROUP_ADD = 1;
	public static final int GROUP_REMOVE = 2;
	public static final int TOGGLE = 3;
	public static final int ACTION = 4;
	public static final int OPEN_SCREEN = 5;
	public static final int MAX_ARG = 64;

	public static final Type<TerminalEditPayload> TYPE = new Type<>(SpaceCraft.id("terminal_edit"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TerminalEditPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, TerminalEditPayload::containerId,
		ByteBufCodecs.LONG, TerminalEditPayload::blockId,
		ByteBufCodecs.VAR_INT, TerminalEditPayload::op,
		ByteBufCodecs.stringUtf8(MAX_ARG * 4), TerminalEditPayload::arg,
		TerminalEditPayload::new);

	@Override
	public Type<TerminalEditPayload> type() {
		return TYPE;
	}
}
