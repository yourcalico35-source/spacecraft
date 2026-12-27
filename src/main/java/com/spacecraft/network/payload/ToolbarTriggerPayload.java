package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : touche 1 à 9 d'un joueur assis, emplacement {@code slot} de la barre d'outils {@code bar} de son siège de
 * commande (P9_DESIGN §6.9, §12) ; la barre affichée n'est connue que du client. {@code vehicleId} : le vaisseau, ou la monture d'un
 * siège de la grille du monde. Validé par {@code ToolbarService} : joueur vivant assis à ce siège de cette monture, barre de 0 à 5,
 * emplacement de 0 à 8, 10 par seconde ; puis {@code ActionService#perform} pour le joueur (ou bascule de l'équipement pour
 * {@code equip}).
 */
public record ToolbarTriggerPayload(int vehicleId, BlockPos seat, int bar, int slot) implements CustomPacketPayload {
	/** Emplacement de la barre 1 (tests). */
	public ToolbarTriggerPayload(int vehicleId, BlockPos seat, int slot) {
		this(vehicleId, seat, 0, slot);
	}

	public static final Type<ToolbarTriggerPayload> TYPE = new Type<>(SpaceCraft.id("toolbar_trigger"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ToolbarTriggerPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, ToolbarTriggerPayload::vehicleId,
		BlockPos.STREAM_CODEC, ToolbarTriggerPayload::seat,
		ByteBufCodecs.BYTE.map(Byte::intValue, Integer::byteValue), ToolbarTriggerPayload::bar,
		ByteBufCodecs.BYTE.map(Byte::intValue, Integer::byteValue), ToolbarTriggerPayload::slot,
		ToolbarTriggerPayload::new);

	@Override
	public Type<ToolbarTriggerPayload> type() {
		return TYPE;
	}
}
