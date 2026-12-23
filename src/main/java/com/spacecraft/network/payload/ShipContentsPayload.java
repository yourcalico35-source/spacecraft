package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Contenu complet d'un vaisseau (blocs uniquement), envoyé quand un joueur commence à le suivre.
 *
 * <p>Les blocs sont sérialisés dès la construction (thread serveur) : en solo, Fabric transmet l'objet
 * payload tel quel au client sans l'encoder, il ne doit donc référencer aucun état mutable du serveur.
 *
 * <p>P8, lot G : {@code seedOrigin} (position monde du bloc local (0, 0, 0) à l'assemblage, {@code ShipEntity#getSeedOrigin})
 * suit les blocs : le client tire les variantes aléatoires de modèle (rotations de la pierre, de l'herbe…) des mêmes positions
 * que le monde avant l'assemblage. Champ ajouté en fin.
 */
public record ShipContentsPayload(int entityId, byte[] blocks, BlockPos seedOrigin) implements CustomPacketPayload {
	public static final Type<ShipContentsPayload> TYPE = new Type<>(SpaceCraft.id("ship_contents"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipContentsPayload> CODEC = CustomPacketPayload.codec(
		(payload, buf) -> {
			buf.writeVarInt(payload.entityId);
			buf.writeByteArray(payload.blocks);
			buf.writeBlockPos(payload.seedOrigin);
		},
		buf -> new ShipContentsPayload(buf.readVarInt(), buf.readByteArray(), buf.readBlockPos()));

	public ShipContentsPayload {
		seedOrigin = seedOrigin.immutable();
	}
	/**
	 * Taille maximale acceptée (256 Mio), constante : indépendante des réglages de taille des vaisseaux
	 * ({@code ShipSettings#MAX_ASSEMBLY_BLOCKS}, {@code ShipSettings#MAX_BLOCKS}, réglables à chaud, jusqu'à « pas de limite »),
	 * figée à l'enregistrement des payloads (le payload est découpé par Fabric au-delà de ~1 Mio). Pire cas : quelques blocs dans
	 * chaque section de 16³ traversée (environ 2 Kio par section), soit environ 33 Mio pour 16 384 blocs ainsi éparpillés, et 256 Mio
	 * vers 600 000 blocs pour un vaisseau épars d'un seul tenant ; un pavé plein de 5 000 blocs en fait 8 Kio, un cube plein de
	 * 32 768 blocs 16 Kio ({@code ShipPerfGameTests}). Un contenu plus gros que cette taille n'est ni encodé ni envoyé, et c'est
	 * journalisé une fois par vaisseau ({@code ShipContentsSync}).
	 */
	public static final int MAX_SIZE = 256 << 20;

	/** Taille encodée (identifiant + longueur + blocs + origine des graines) : à comparer à {@link #MAX_SIZE} avant l'envoi. */
	public int encodedSize() {
		return encodedSize(blocks.length);
	}

	/** Taille encodée d'un contenu de {@code blockBytes} octets de blocs. */
	public static int encodedSize(int blockBytes) {
		return 2 * 5 + blockBytes + 8;
	}

	/** Taille encodée du contenu de {@code storage}, calculée sans l'encoder ({@link ShipBlockStorage#networkSize}). */
	public static long encodedSize(ShipBlockStorage storage) {
		return 2L * 5 + storage.networkSize() + 8;
	}

	public static ShipContentsPayload of(int entityId, ShipBlockStorage storage, BlockPos seedOrigin) {
		return new ShipContentsPayload(entityId, encodeBlocks(storage), seedOrigin);
	}

	/**
	 * Blocs du stockage au format réseau ({@link ShipBlockStorage#writeBlocks}). Le tableau n'est jamais modifié ensuite : plusieurs
	 * payloads peuvent le partager (encodage par version, {@code ShipContentsSync}, audit du 2026-12-05, 5.C1).
	 */
	public static byte[] encodeBlocks(ShipBlockStorage storage) {
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		try {
			storage.writeBlocks(buf);
			byte[] bytes = new byte[buf.readableBytes()];
			buf.readBytes(bytes);
			return bytes;
		} finally {
			buf.release();
		}
	}

	/** Reconstruit un stockage neuf (thread client). */
	public ShipBlockStorage decode() {
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(blocks));
		try {
			return ShipBlockStorage.readBlocks(buf);
		} finally {
			buf.release();
		}
	}

	@Override
	public Type<ShipContentsPayload> type() {
		return TYPE;
	}
}
