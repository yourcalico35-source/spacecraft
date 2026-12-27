package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.config.SettingsCopyService;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client : résultat d'un {@link BlockSettingsPayload} (P9_DESIGN §4.4), au seul joueur qui l'a demandé ; l'écran
 * générique le montre quelques secondes dans un bandeau.
 *
 * @param copied type du bloc ({@code BlockSuccessors#typeId}) dont les réglages sont dans le presse-papiers du joueur après l'opération, vide sans
 *               copie : le client sait ainsi si « Coller » a un sens sur le bloc ouvert, sans connaître les valeurs copiées. Au
 *               plus {@value #MAX_ID} caractères (coupé à l'écriture, borné à la lecture)
 */
public record BlockSettingsResultPayload(int containerId, SettingsCopyService.Result result, String copied) implements CustomPacketPayload {
	public static final Type<BlockSettingsResultPayload> TYPE = new Type<>(SpaceCraft.id("block_settings_result"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BlockSettingsResultPayload> CODEC = CustomPacketPayload.codec(
		BlockSettingsResultPayload::write, BlockSettingsResultPayload::read);
	public static final int MAX_ID = 128;

	private static final SettingsCopyService.Outcome[] OUTCOMES = SettingsCopyService.Outcome.values();

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(containerId);
		buf.writeByte(result.op().ordinal());
		buf.writeByte(result.outcome().ordinal());
		buf.writeVarInt(result.changed());
		buf.writeVarInt(result.unchanged());
		buf.writeVarInt(result.denied());
		buf.writeVarInt(result.refused());
		buf.writeVarInt(result.skipped());
		buf.writeUtf(PayloadText.clip(copied, MAX_ID), MAX_ID);
	}

	private static BlockSettingsResultPayload read(RegistryFriendlyByteBuf buf) {
		int containerId = buf.readVarInt();
		BlockSettingsPayload.Op op = BlockSettingsPayload.readOp(buf);
		int ordinal = buf.readUnsignedByte();
		if (ordinal >= OUTCOMES.length) {
			throw new DecoderException("Résultat de réglages de bloc inconnu : " + ordinal);
		}
		int changed = buf.readVarInt();
		int unchanged = buf.readVarInt();
		int denied = buf.readVarInt();
		int refused = buf.readVarInt();
		int skipped = buf.readVarInt();
		return new BlockSettingsResultPayload(containerId,
			new SettingsCopyService.Result(op, OUTCOMES[ordinal], changed, unchanged, denied, refused, skipped), buf.readUtf(MAX_ID));
	}

	@Override
	public Type<BlockSettingsResultPayload> type() {
		return TYPE;
	}
}
