package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.slice.ghost.GhostSettings;
import io.netty.buffer.Unpooled;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Contenu d'un vaisseau fantôme de la tranche voisine (P6C_DESIGN §J, étape 12), envoyé à son apparition chez un observateur,
 * ou de nouveau si son stockage a été remplacé ou si ses modifications ne tiennent plus dans le journal. Même encodage des
 * blocs que {@link ShipContentsPayload} (blocs seulement, jamais le NBT des block entities, règle R4), mais indexé par UUID :
 * un fantôme n'est pas une entité du niveau du client. {@code sourceSlice} est la tranche du vaisseau ; les positions des
 * autres payloads de ce fantôme sont dans son repère (le client les convertit vers sa tranche voisine, boucle verticale
 * comprise : {@code ClientSlices#offset}, {@code SpaceSlices.Range#toNeighbourY}).
 *
 * <p>Sérialisé dès la construction (thread serveur) : en solo, l'objet est remis tel quel au client. Taille bornée par
 * {@link GhostSettings#MAX_CONTENTS_BYTES} (le service n'envoie pas un vaisseau plus grand ; le décodage refuse au-delà).
 */
public record GhostShipContentsPayload(UUID shipId, int sourceSlice, byte[] blocks, BlockPos seedOrigin) implements CustomPacketPayload {
	public static final Type<GhostShipContentsPayload> TYPE = new Type<>(SpaceCraft.id("ghost_ship_contents"));
	/** Taille maximale d'un payload (enregistrement {@code registerLarge}). */
	public static final int MAX_SIZE = GhostSettings.MAX_CONTENTS_BYTES + 64;
	public static final StreamCodec<RegistryFriendlyByteBuf, GhostShipContentsPayload> CODEC = CustomPacketPayload.codec(
		(payload, buf) -> {
			buf.writeUUID(payload.shipId);
			GhostWire.writeSlice(buf, payload.sourceSlice);
			buf.writeByteArray(payload.blocks);
			buf.writeBlockPos(payload.seedOrigin);
		},
		buf -> new GhostShipContentsPayload(buf.readUUID(), GhostWire.readSlice(buf), buf.readByteArray(GhostSettings.MAX_CONTENTS_BYTES),
			buf.readBlockPos()));

	public GhostShipContentsPayload {
		seedOrigin = seedOrigin.immutable();
	}

	public static GhostShipContentsPayload of(UUID shipId, int sourceSlice, ShipBlockStorage storage, BlockPos seedOrigin) {
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		try {
			storage.writeBlocks(buf);
			byte[] bytes = new byte[buf.readableBytes()];
			buf.readBytes(bytes);
			return new GhostShipContentsPayload(shipId, sourceSlice, bytes, seedOrigin);
		} finally {
			buf.release();
		}
	}

	/** Taille encodée majorée (UUID, tranche, longueur, blocs, origine des graines). */
	public int encodedSize() {
		return 16 + 5 + 5 + blocks.length + 8;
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
	public Type<GhostShipContentsPayload> type() {
		return TYPE;
	}
}
