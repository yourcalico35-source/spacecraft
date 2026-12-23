package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur (REMOTE_CONTROL_DESIGN, lots 2 et 3) : demande de commande à distance.
 * <ul>
 *   <li>{@link Op#TAKE_CONTROL} : prendre la main du vaisseau {@code shipId} (identifiant d'entité) depuis sa commande à distance
 *       {@code pos} (position locale du vaisseau) ;</li>
 *   <li>{@link Op#RELEASE} : rendre la main ;</li>
 *   <li>{@link Op#LIST} (lot 3) : liste des drones joignables ({@link RemoteListPayload} en réponse) ;</li>
 *   <li>{@link Op#JOIN} (lot 3) : joindre le drone {@code ship} (UUID), chargé ou non : le serveur le prépare s'il est hors zone,
 *       puis prend la main.</li>
 * </ul>
 * Seuls les champs de l'opération sont écrits ; les autres valent {@code -1}, {@link BlockPos#ZERO} et {@link #NO_SHIP}. Rien n'est
 * cru : {@code RemoteServerHandlers} borne le débit, et {@code RemoteSessions} et {@code RemotePreload} vérifient toutes les
 * conditions.
 */
public record RemoteRequestPayload(Op op, int shipId, BlockPos pos, UUID ship) implements CustomPacketPayload {
	public static final Type<RemoteRequestPayload> TYPE = new Type<>(SpaceCraft.id("remote_request"));
	public static final StreamCodec<RegistryFriendlyByteBuf, RemoteRequestPayload> CODEC = CustomPacketPayload.codec(
		RemoteRequestPayload::write, RemoteRequestPayload::read);
	/** UUID des opérations qui ne désignent pas de vaisseau (non écrit). */
	public static final UUID NO_SHIP = new UUID(0L, 0L);

	/** Opérations, dans l'ordre du réseau (octet) : ne pas changer l'ordre, seulement ajouter à la fin. */
	public enum Op {
		TAKE_CONTROL, RELEASE, LIST, JOIN;

		private static final Op[] VALUES = values();
	}

	public RemoteRequestPayload {
		pos = pos.immutable();
	}

	public static RemoteRequestPayload take(int shipId, BlockPos pos) {
		return new RemoteRequestPayload(Op.TAKE_CONTROL, shipId, pos, NO_SHIP);
	}

	public static RemoteRequestPayload release() {
		return new RemoteRequestPayload(Op.RELEASE, -1, BlockPos.ZERO, NO_SHIP);
	}

	public static RemoteRequestPayload list() {
		return new RemoteRequestPayload(Op.LIST, -1, BlockPos.ZERO, NO_SHIP);
	}

	public static RemoteRequestPayload join(UUID ship) {
		return new RemoteRequestPayload(Op.JOIN, -1, BlockPos.ZERO, ship);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeByte(op.ordinal());
		switch (op) {
			case TAKE_CONTROL -> {
				buf.writeVarInt(shipId);
				buf.writeBlockPos(pos);
			}
			case JOIN -> buf.writeUUID(ship);
			case RELEASE, LIST -> {
			}
		}
	}

	private static RemoteRequestPayload read(RegistryFriendlyByteBuf buf) {
		int ordinal = buf.readUnsignedByte();
		if (ordinal >= Op.VALUES.length) {
			throw new DecoderException("Opération de commande à distance inconnue : " + ordinal);
		}
		return switch (Op.VALUES[ordinal]) {
			case TAKE_CONTROL -> take(buf.readVarInt(), buf.readBlockPos());
			case RELEASE -> release();
			case LIST -> list();
			case JOIN -> join(buf.readUUID());
		};
	}

	@Override
	public Type<RemoteRequestPayload> type() {
		return TYPE;
	}
}
