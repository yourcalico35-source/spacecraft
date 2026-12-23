package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Source d'un bloc programmable (P9_DESIGN §10.3, §12), dans les deux sens :
 * <ul>
 *   <li>client vers serveur : « Enregistrer » depuis l'éditeur. Validé par {@code ProgramService} : menu de ce numéro ouvert
 *       et valide, débit ({@code ProgramSettings#savesPerSecond}), droit de configurer, taille et lignes, puis recompilation
 *       côté serveur (le résultat du client n'est jamais cru) ;</li>
 *   <li>serveur vers client : la source enregistrée, à l'ouverture de l'éditeur et après chaque enregistrement (par
 *       n'importe quel joueur), au seul titulaire du menu.</li>
 * </ul>
 * Au plus {@value #MAX_CHARS} caractères (≤ 24 Kio encodés, sous la limite de 32 767 octets d'un paquet client).
 */
public record ProgramSourcePayload(int containerId, String source) implements CustomPacketPayload {
	public static final int MAX_CHARS = 8_000;

	public static final Type<ProgramSourcePayload> TYPE = new Type<>(SpaceCraft.id("program_source"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ProgramSourcePayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, ProgramSourcePayload::containerId,
		ByteBufCodecs.stringUtf8(MAX_CHARS), ProgramSourcePayload::source,
		ProgramSourcePayload::new);

	@Override
	public Type<ProgramSourcePayload> type() {
		return TYPE;
	}
}
