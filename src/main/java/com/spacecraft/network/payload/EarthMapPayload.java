package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.space.earth.EarthMapFormat;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (P6C_DESIGN §G) : carte des biomes de la Terre, palette ARGB et octets bruts compressés
 * ({@link EarthMapFormat}), envoyée à la connexion si elle est prête et à la fin de chaque calcul. Grand paquet
 * ({@code registerLarge}, {@value #MAX_SIZE} octets au plus). Le décodage ne vérifie que les bornes (version, résolutions,
 * palette, taille compressée) ; la décompression, bornée elle aussi, est faite par le client à la réception.
 *
 * @param version    {@link EarthMapFormat#VERSION}
 * @param top        résolution du dessus
 * @param side       résolution des autres faces
 * @param palette    couleurs ARGB, au plus {@link EarthMapFormat#MAX_PALETTE}
 * @param compressed octets bruts compressés, au plus {@link EarthMapFormat#MAX_COMPRESSED}
 */
public record EarthMapPayload(int version, int top, int side, int[] palette, byte[] compressed) implements CustomPacketPayload {
	/** Taille maximale du paquet : 2 Mio (P6C_DESIGN §G). */
	public static final int MAX_SIZE = 1 << 21;
	public static final Type<EarthMapPayload> TYPE = new Type<>(SpaceCraft.id("earth_map"));
	public static final StreamCodec<RegistryFriendlyByteBuf, EarthMapPayload> CODEC = CustomPacketPayload.codec(
		EarthMapPayload::write, EarthMapPayload::read);

	/** Carte au format courant. */
	public static EarthMapPayload of(int[] palette, byte[] compressed) {
		return new EarthMapPayload(EarthMapFormat.VERSION, EarthMapFormat.TOP_RESOLUTION, EarthMapFormat.SIDE_RESOLUTION, palette, compressed);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(version);
		buf.writeVarInt(top);
		buf.writeVarInt(side);
		buf.writeVarInt(palette.length);
		for (int color : palette) {
			buf.writeInt(color);
		}
		buf.writeByteArray(compressed);
	}

	private static EarthMapPayload read(RegistryFriendlyByteBuf buf) {
		int version = buf.readVarInt();
		int top = buf.readVarInt();
		int side = buf.readVarInt();
		if (version != EarthMapFormat.VERSION || top != EarthMapFormat.TOP_RESOLUTION || side != EarthMapFormat.SIDE_RESOLUTION) {
			throw new DecoderException("Carte de la Terre d'un format inconnu : version " + version + ", " + top + "/" + side);
		}
		int count = buf.readVarInt();
		if (count <= 0 || count > EarthMapFormat.MAX_PALETTE) {
			throw new DecoderException("Palette de la carte invalide : " + count);
		}
		int[] palette = new int[count];
		for (int k = 0; k < count; k++) {
			palette[k] = buf.readInt();
		}
		byte[] compressed = buf.readByteArray(EarthMapFormat.MAX_COMPRESSED);
		return new EarthMapPayload(version, top, side, palette, compressed);
	}

	@Override
	public Type<EarthMapPayload> type() {
		return TYPE;
	}
}
