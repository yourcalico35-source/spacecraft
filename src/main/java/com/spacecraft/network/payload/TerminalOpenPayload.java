package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.item.ToolTarget;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : touche K, ouverture du terminal de grille (P9_DESIGN §6.8, §12) sur le bloc visé (codec de
 * {@link ToolTarget} réutilisé : monde ou vaisseau) ou, avec {@link ToolTarget#NONE}, sur le vaisseau du poste occupé.
 * Validé par {@code TerminalService} : résolution de la cible, portée ou siège, droit de configurer, 2 par seconde.
 */
public record TerminalOpenPayload(ToolTarget target) implements CustomPacketPayload {
	public static final Type<TerminalOpenPayload> TYPE = new Type<>(SpaceCraft.id("terminal_open"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TerminalOpenPayload> CODEC = ToolTarget.STREAM_CODEC.map(
		TerminalOpenPayload::new, TerminalOpenPayload::target);

	@Override
	public Type<TerminalOpenPayload> type() {
		return TYPE;
	}
}
