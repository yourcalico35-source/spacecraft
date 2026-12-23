package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.ActionSlot;
import java.util.Optional;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : un emplacement d'une liste d'actions (P9_DESIGN §6.7, §12) — minuterie, capteur, contrôleur,
 * bouton, barre d'outils du poste (onglet du terminal ouvert assis). Vide : emplacement effacé. Validé par
 * {@code ActionListService} : menu valide, débit, droit de configurer, liste et emplacement existants, cible dans la
 * construction, action déclarée par la cible, argument borné.
 */
public record ActionListEditPayload(int containerId, int list, int slot, Optional<ActionSlot> value) implements CustomPacketPayload {
	public static final Type<ActionListEditPayload> TYPE = new Type<>(SpaceCraft.id("action_list_edit"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ActionListEditPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, ActionListEditPayload::containerId,
		ByteBufCodecs.VAR_INT, ActionListEditPayload::list,
		ByteBufCodecs.VAR_INT, ActionListEditPayload::slot,
		ByteBufCodecs.optional(ActionSlot.STREAM_CODEC), ActionListEditPayload::value,
		ActionListEditPayload::new);

	@Override
	public Type<ActionListEditPayload> type() {
		return TYPE;
	}
}
