package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client : état structuré d'un écran de bloc (P9_DESIGN §4.4, §12) — champs communs, schéma et valeurs,
 * état propre au bloc —, envoyé à l'ouverture et après chaque changement au seul joueur dont le menu de ce numéro est
 * ouvert. Au plus {@value #MAX_BYTES} octets (vérifié à l'envoi) ; lecture bornée par le comptage du NBT.
 */
public record BlockScreenStatePayload(int containerId, CompoundTag state) implements CustomPacketPayload {
	public static final int MAX_BYTES = 64 * 1024;
	public static final Type<BlockScreenStatePayload> TYPE = new Type<>(SpaceCraft.id("block_screen_state"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BlockScreenStatePayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, BlockScreenStatePayload::containerId,
		ByteBufCodecs.compoundTagCodec(() -> NbtAccounter.create(MAX_BYTES * 4L)), BlockScreenStatePayload::state,
		BlockScreenStatePayload::new);

	@Override
	public Type<BlockScreenStatePayload> type() {
		return TYPE;
	}
}
