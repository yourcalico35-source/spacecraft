package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalHeader;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client : contenu de la construction pour un menu ouvert (P9_DESIGN §6.8, §12) — terminal de grille, et
 * écrans des blocs logiques (choix des cibles de l'éditeur d'actions, §6.7). Toutes les 10 ticks tant que le menu est
 * ouvert, seulement s'il y a du nouveau : {@code full} remplace tout (en-tête compris), sinon différentiel (entrées
 * nouvelles ou changées, identifiants disparus ; en-tête présent s'il a changé). Enregistré « grand » ({@value #MAX_SIZE}
 * octets, 256 par entrée au réglage le plus haut) ; au plus {@code TerminalSettings#MAX_BLOCKS} entrées. Envoyé au seul titulaire du
 * menu.
 */
public record GridTerminalPayload(int containerId, boolean full, Optional<TerminalHeader> header, List<TerminalEntry> upserts, long[] removed)
		implements CustomPacketPayload {
	public static final int MAX_SIZE = 1024 * 1024;
	public static final int MAX_ENTRIES = 4096;
	public static final Type<GridTerminalPayload> TYPE = new Type<>(SpaceCraft.id("grid_terminal"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GridTerminalPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, GridTerminalPayload::containerId,
		ByteBufCodecs.BOOL, GridTerminalPayload::full,
		ByteBufCodecs.optional(TerminalHeader.STREAM_CODEC), GridTerminalPayload::header,
		TerminalEntry.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_ENTRIES)), GridTerminalPayload::upserts,
		ByteBufCodecs.LONG_ARRAY, GridTerminalPayload::removed,
		GridTerminalPayload::new);

	@Override
	public Type<GridTerminalPayload> type() {
		return TYPE;
	}
}
