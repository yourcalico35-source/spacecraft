package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.config.ConfigValue;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : un réglage de bloc depuis un menu de configuration ouvert (P9_DESIGN §4.4, §12), payload unique
 * pour tous les blocs réglables. Validé sur le thread du serveur par {@code BlockConfigService}, dans cet ordre : menu de
 * ce numéro ouvert et valide, débit (10 par seconde et par joueur), droit de configurer, champ connu (commun ou du schéma
 * du bloc), type et bornes.
 */
public record BlockConfigPayload(int containerId, int fieldId, ConfigValue value) implements CustomPacketPayload {
	public static final Type<BlockConfigPayload> TYPE = new Type<>(SpaceCraft.id("block_config"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BlockConfigPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, BlockConfigPayload::containerId,
		ByteBufCodecs.VAR_INT, BlockConfigPayload::fieldId,
		ConfigValue.STREAM_CODEC, BlockConfigPayload::value,
		BlockConfigPayload::new);

	@Override
	public Type<BlockConfigPayload> type() {
		return TYPE;
	}
}
