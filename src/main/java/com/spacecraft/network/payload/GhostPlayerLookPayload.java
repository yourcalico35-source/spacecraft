package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.survival.look.SuitLook;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Tenue d'un joueur fantôme de la tranche voisine et son état visible ({@code SuitStatus}). Un fantôme n'est pas une entité du client :
 * il ne reçoit pas les attachements synchronisés. Paquet à part de {@link GhostPlayerPayload}, envoyé seulement au premier envoi et quand
 * la tenue ou l'état change : la pose, elle, part jusqu'à vingt fois par seconde.
 */
public record GhostPlayerLookPayload(UUID playerId, SuitLook look, byte status) implements CustomPacketPayload {
	public static final Type<GhostPlayerLookPayload> TYPE = new Type<>(SpaceCraft.id("ghost_player_look"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GhostPlayerLookPayload> CODEC = CustomPacketPayload.codec(
		GhostPlayerLookPayload::write, GhostPlayerLookPayload::read);
	/** Taille encodée majorée, comptée dans le débit de l'observateur. */
	public static final int MAX_SIZE = 16 + SuitLook.MAX_ENCODED_SIZE + 1;

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeUUID(playerId);
		SuitLook.STREAM_CODEC.encode(buf, look);
		buf.writeByte(status);
	}

	private static GhostPlayerLookPayload read(RegistryFriendlyByteBuf buf) {
		return new GhostPlayerLookPayload(buf.readUUID(), SuitLook.STREAM_CODEC.decode(buf), buf.readByte());
	}

	@Override
	public Type<GhostPlayerLookPayload> type() {
		return TYPE;
	}
}
