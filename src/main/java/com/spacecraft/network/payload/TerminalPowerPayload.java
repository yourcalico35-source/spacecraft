package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : limite de puissance des propulseurs choisis dans le terminal de grille, un seul ou plusieurs, en un seul
 * paquet. {@code relative} faux : {@code percent} est la nouvelle limite de tous (0 à 100 %) ; vrai : l'écart ajouté à celle de
 * chacun, dans ses bornes (−100 à 100). Au plus {@link TerminalGroupsPayload#MAX_BLOCKS} identifiants ; au-delà, le paquet est
 * rejeté à la lecture. Validé par {@code TerminalService#onPower}, comme un lot de groupes : menu de ce numéro ouvert et valide, un
 * jeton de débit pour tout le lot, valeur dans ses bornes, puis pour chaque bloc : dans la construction, droit de le commander.
 */
public record TerminalPowerPayload(int containerId, List<Long> blockIds, boolean relative, int percent) implements CustomPacketPayload {
	public static final Type<TerminalPowerPayload> TYPE = new Type<>(SpaceCraft.id("terminal_power"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TerminalPowerPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, TerminalPowerPayload::containerId,
		ByteBufCodecs.LONG.apply(ByteBufCodecs.list(TerminalGroupsPayload.MAX_BLOCKS)), TerminalPowerPayload::blockIds,
		ByteBufCodecs.BOOL, TerminalPowerPayload::relative,
		ByteBufCodecs.INT, TerminalPowerPayload::percent,
		TerminalPowerPayload::new);

	public TerminalPowerPayload {
		blockIds = List.copyOf(blockIds);
	}

	@Override
	public Type<TerminalPowerPayload> type() {
		return TYPE;
	}
}
