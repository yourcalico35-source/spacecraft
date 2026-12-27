package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.terminal.TerminalHeader;
import com.spacecraft.logic.terminal.TerminalUsage;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.jspecify.annotations.Nullable;

/**
 * Serveur vers client : énergie de la construction pour un terminal de grille ouvert ({@link TerminalUsage}, 2026-12-22), à la
 * cadence de {@link GridTerminalPayload} et seulement si une valeur a changé. À part de lui : les écrans des blocs logiques, qui
 * reçoivent la même liste de blocs, n'ont pas besoin de l'énergie. Bilans et types entiers à chaque envoi ; blocs en différentiel
 * ({@code full} : remplace tout ; sinon blocs nouveaux ou changés, et identifiants qui n'ont plus de consommation).
 * Enregistré « grand » ({@value #MAX_SIZE} octets ; environ 200 Kio au pire des bornes, 100 Kio pour 4 000 blocs).
 */
public record TerminalUsagePayload(int containerId, boolean full, boolean partial, List<TerminalUsage.MemberPower> members,
		List<TerminalUsage.TypeUsage> types, List<TerminalUsage.BlockUsage> upserts, List<Long> removed) implements CustomPacketPayload {
	public static final int MAX_SIZE = 256 * 1024;
	public static final int MAX_TYPES = 4096;
	public static final int MAX_BLOCKS = GridTerminalPayload.MAX_ENTRIES;

	public static final Type<TerminalUsagePayload> TYPE = new Type<>(SpaceCraft.id("terminal_usage"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TerminalUsagePayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, TerminalUsagePayload::containerId,
		ByteBufCodecs.BOOL, TerminalUsagePayload::full,
		ByteBufCodecs.BOOL, TerminalUsagePayload::partial,
		TerminalUsage.MemberPower.STREAM_CODEC.apply(ByteBufCodecs.list(TerminalHeader.MAX_MEMBERS)), TerminalUsagePayload::members,
		TerminalUsage.TypeUsage.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_TYPES)), TerminalUsagePayload::types,
		TerminalUsage.BlockUsage.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_BLOCKS)), TerminalUsagePayload::upserts,
		ByteBufCodecs.LONG.apply(ByteBufCodecs.list(MAX_BLOCKS)), TerminalUsagePayload::removed,
		TerminalUsagePayload::new);

	public TerminalUsagePayload {
		members = List.copyOf(members);
		types = List.copyOf(types);
		upserts = List.copyOf(upserts);
		removed = List.copyOf(removed);
	}

	/** Envoi qui mène le client de {@code previous} (dernière énergie envoyée ; null : aucune, envoi entier) à {@code current}. */
	public static TerminalUsagePayload changes(int containerId, @Nullable TerminalUsage previous, TerminalUsage current) {
		Long2ObjectOpenHashMap<TerminalUsage.BlockUsage> before = new Long2ObjectOpenHashMap<>();
		if (previous != null) {
			for (TerminalUsage.BlockUsage block : previous.blocks()) {
				before.put(block.blockId(), block);
			}
		}
		List<TerminalUsage.BlockUsage> upserts = new ArrayList<>();
		for (TerminalUsage.BlockUsage block : current.blocks()) {
			if (!block.equals(before.remove(block.blockId()))) {
				upserts.add(block);
			}
		}
		// Ce qui reste n'est plus dans l'énergie courante.
		return new TerminalUsagePayload(containerId, previous == null, current.partial(), current.members(), current.types(), upserts,
			new LongArrayList(before.keySet()));
	}

	@Override
	public Type<TerminalUsagePayload> type() {
		return TYPE;
	}
}
