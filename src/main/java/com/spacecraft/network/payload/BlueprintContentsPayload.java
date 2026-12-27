package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (P9_DESIGN §9.4, §12) : contenu d'un plan (métadonnées et blocs, sans NBT de block entity), envoyé
 * une fois par joueur et par plan avant la première projection qui l'utilise ; le serveur tient une copie conforme des
 * plans connus du client ({@code PlanCache}). Grand paquet ({@code registerLarge}, {@value #MAX_SIZE} octets au plus, 8 Mio : au
 * moins deux fois le pire plan à l'enveloppe {@code BlueprintSettings.Limits#CEILING}, 2,72 Mio mesurés le 2026-12-09) ; un plan
 * plus grand que {@code BlueprintData#HARD_MAX_BLOCKS} est refusé au décodage. Un plan relu du NBT d'un projecteur peut aller
 * au-delà de l'enveloppe (jusqu'aux plafonds absolus) : le serveur ne l'envoie pas s'il ne tient pas dans cette taille
 * ({@code ProjectionSync}).
 *
 * <p>Encodage partagé (audit de sécurité du 2026-12-05, 5.M1) : les octets d'un plan sont calculés une fois
 * ({@link BlueprintData#networkBytes}) et recopiés pour chaque joueur et chaque renvoi ; format inchangé.
 */
public record BlueprintContentsPayload(BlueprintData data) implements CustomPacketPayload {
	public static final int MAX_SIZE = 8 << 20;
	/** Canal renommé quand les octets d'un plan changent (ancre en entiers variables, 2026-12-05 ; parties mobiles, 2026-12-26). */
	public static final Type<BlueprintContentsPayload> TYPE = new Type<>(SpaceCraft.id("blueprint_contents_v3"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BlueprintContentsPayload> CODEC = CustomPacketPayload.codec(
		(payload, buf) -> buf.writeBytes(payload.data.networkBytes()), buf -> new BlueprintContentsPayload(BlueprintData.read(buf)));

	/** Le contenu de ce plan tient-il dans le paquet ({@link #MAX_SIZE}, moins une marge pour l'en-tête) ? */
	public static boolean fits(BlueprintData data) {
		return data.networkBytes().length + 1024L <= MAX_SIZE;
	}

	@Override
	public Type<BlueprintContentsPayload> type() {
		return TYPE;
	}
}
