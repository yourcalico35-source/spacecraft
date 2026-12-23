package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.remote.RemoteEnd;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (REMOTE_CONTROL_DESIGN, lots 2 et 4) : début, état et fin de la session distante du joueur.
 * <ul>
 *   <li>{@link Kind#START} : le drone ({@code shipId}, identifiant d'entité), sa commande à distance ({@code remotePos}, position
 *       locale), la portée de l'antenne qui couvre le corps ({@code range}, m) et la distance du corps à cette antenne
 *       ({@code distance}, m : distance et barre de signal du HUD, mesure du serveur ; revue du lot 4) ;</li>
 *   <li>{@link Kind#UPDATE} (lot 4) : la portée ou la distance a changé au contrôle périodique (antenne réglée, autre antenne de la
 *       construction, drone ou corps déplacé d'au moins {@value #DISTANCE_STEP} m) ; la caméra active et la cible verrouillée s'y
 *       ajouteront (lot 6) ;</li>
 *   <li>{@link Kind#END} : la raison de la fin ({@link RemoteEnd}).</li>
 * </ul>
 * Envoyé seulement si le client sait le recevoir.
 */
public record RemoteViewPayload(Kind kind, int shipId, BlockPos remotePos, int range, float distance, RemoteEnd reason)
	implements CustomPacketPayload {
	/** Écart de distance (m) qui fait partir un {@link Kind#UPDATE} au contrôle périodique. */
	public static final double DISTANCE_STEP = 1.0;

	public static final Type<RemoteViewPayload> TYPE = new Type<>(SpaceCraft.id("remote_view"));
	public static final StreamCodec<RegistryFriendlyByteBuf, RemoteViewPayload> CODEC = CustomPacketPayload.codec(
		RemoteViewPayload::write, RemoteViewPayload::read);

	/** Genres, dans l'ordre du réseau (octet) : ne pas changer l'ordre, seulement ajouter à la fin. */
	public enum Kind {
		START, END, UPDATE;

		private static final Kind[] VALUES = values();
	}

	public RemoteViewPayload {
		remotePos = remotePos.immutable();
		range = Math.max(0, range);
		distance = Float.isFinite(distance) ? Math.max(0.0F, distance) : 0.0F;
	}

	public static RemoteViewPayload start(int shipId, BlockPos remotePos, int range, float distance) {
		return new RemoteViewPayload(Kind.START, shipId, remotePos, range, distance, RemoteEnd.RELEASED);
	}

	public static RemoteViewPayload update(int shipId, BlockPos remotePos, int range, float distance) {
		return new RemoteViewPayload(Kind.UPDATE, shipId, remotePos, range, distance, RemoteEnd.RELEASED);
	}

	public static RemoteViewPayload end(int shipId, BlockPos remotePos, RemoteEnd reason) {
		return new RemoteViewPayload(Kind.END, shipId, remotePos, 0, 0.0F, reason);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeByte(kind.ordinal());
		buf.writeVarInt(shipId);
		buf.writeBlockPos(remotePos);
		if (kind == Kind.END) {
			buf.writeByte(reason.ordinal());
		} else {
			buf.writeVarInt(range);
			buf.writeFloat(distance);
		}
	}

	private static RemoteViewPayload read(RegistryFriendlyByteBuf buf) {
		int ordinal = buf.readUnsignedByte();
		if (ordinal >= Kind.VALUES.length) {
			throw new DecoderException("Genre de vue déportée inconnu : " + ordinal);
		}
		Kind kind = Kind.VALUES[ordinal];
		int shipId = buf.readVarInt();
		BlockPos remotePos = buf.readBlockPos();
		return switch (kind) {
			case START -> start(shipId, remotePos, buf.readVarInt(), buf.readFloat());
			case UPDATE -> update(shipId, remotePos, buf.readVarInt(), buf.readFloat());
			case END -> end(shipId, remotePos, RemoteEnd.byOrdinal(buf.readUnsignedByte()));
		};
	}

	@Override
	public Type<RemoteViewPayload> type() {
		return TYPE;
	}
}
