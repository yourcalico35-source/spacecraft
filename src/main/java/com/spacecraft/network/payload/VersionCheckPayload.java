package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.VersionCheck;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Contrôle de version (phase de configuration, dans les deux sens) : empreinte de compatibilité et identité du build. Le serveur
 * l'envoie au début de la configuration, le client répond avec les siennes ({@code ServerVersionCheck}, {@code ClientVersionCheck}).
 *
 * <p><b>Format figé</b> (deux chaînes, {@value VersionCheck#FINGERPRINT_LENGTH} et {@value VersionCheck#MAX_BUILD_LENGTH}
 * caractères au plus) : un jeu d'une autre version doit toujours pouvoir le lire. Une chaîne plus longue est refusée au décodage ;
 * le contenu n'est jamais interprété (validé par {@link VersionCheck.Announcement#parse}, affiché par
 * {@link VersionCheck#displayBuild}).
 */
public record VersionCheckPayload(String fingerprint, String build) implements CustomPacketPayload {
	public static final Type<VersionCheckPayload> TYPE = new Type<>(SpaceCraft.id("version_check"));
	public static final StreamCodec<ByteBuf, VersionCheckPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.stringUtf8(VersionCheck.FINGERPRINT_LENGTH), VersionCheckPayload::fingerprint,
		ByteBufCodecs.stringUtf8(VersionCheck.MAX_BUILD_LENGTH), VersionCheckPayload::build,
		VersionCheckPayload::new);

	@Override
	public Type<VersionCheckPayload> type() {
		return TYPE;
	}
}
