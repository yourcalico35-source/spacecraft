package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : gâchette d'un joueur assis à un siège de commande d'une grille du monde, dont la barre a un équipement
 * (P9_DESIGN §6.9, D9). À bord d'un vaisseau, la gâchette passe par l'entrée du pilote ({@code PilotInputPayload#FLAG_FIRE}) ;
 * dans le monde, aucun pilotage : ce paquet la porte, envoyé à chaque tick tant qu'elle est tenue, puis une fois relâchée.
 * {@code vehicleId} : la monture du siège. Validé par {@code EquipService} : joueur vivant assis sur cette monture.
 */
public record SeatFirePayload(int vehicleId, boolean held) implements CustomPacketPayload {
	public static final Type<SeatFirePayload> TYPE = new Type<>(SpaceCraft.id("seat_fire"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SeatFirePayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, SeatFirePayload::vehicleId,
		ByteBufCodecs.BOOL, SeatFirePayload::held,
		SeatFirePayload::new);

	@Override
	public Type<SeatFirePayload> type() {
		return TYPE;
	}
}
