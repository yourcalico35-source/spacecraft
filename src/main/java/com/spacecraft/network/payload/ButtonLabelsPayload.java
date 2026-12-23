package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Libellés d'un panneau de boutons, pour l'indication de visée du client ({@code ButtonPanelHud}), dans les deux sens :
 * <ul>
 *   <li>client vers serveur : demande pour le panneau visé (libellés vides) ;</li>
 *   <li>serveur vers client : les libellés du panneau ({@code ButtonLabels}), au seul demandeur.</li>
 * </ul>
 * Clé : position monde ({@code shipId} = {@link #WORLD}) ou bloc local d'un vaisseau. Au plus
 * {@value ButtonPanelBlockEntity#BUTTONS} libellés de {@value ButtonPanelBlockEntity#LABEL_MAX} points de code
 * ({@code 2 ×} en unités UTF-16) ; un paquet hors bornes est rejeté au décodage.
 */
public record ButtonLabelsPayload(int shipId, BlockPos pos, List<String> labels) implements CustomPacketPayload {
	/** {@code shipId} d'un panneau du monde. */
	public static final int WORLD = -1;

	public static final Type<ButtonLabelsPayload> TYPE = new Type<>(SpaceCraft.id("button_labels"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ButtonLabelsPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, ButtonLabelsPayload::shipId,
		BlockPos.STREAM_CODEC, ButtonLabelsPayload::pos,
		ByteBufCodecs.stringUtf8(ButtonPanelBlockEntity.LABEL_MAX * 2).apply(ByteBufCodecs.list(ButtonPanelBlockEntity.BUTTONS)),
		ButtonLabelsPayload::labels,
		ButtonLabelsPayload::new);

	public ButtonLabelsPayload {
		labels = List.copyOf(labels);
	}

	/** Demande du client pour le panneau {@code pos} ({@code shipId} : {@link #WORLD} ou vaisseau). */
	public static ButtonLabelsPayload request(int shipId, BlockPos pos) {
		return new ButtonLabelsPayload(shipId, pos, List.of());
	}

	@Override
	public Type<ButtonLabelsPayload> type() {
		return TYPE;
	}
}
