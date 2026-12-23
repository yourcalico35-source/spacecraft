package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Client vers serveur, à chaque tick où le joueur est attaché à un vaisseau, et au tick où il s'en détache
 * ({@code shipId = −1}) : position et vitesse dans le repère local du vaisseau, regard local, drapeaux. Remplace les
 * paquets de position vanilla pendant l'attache (le paquet {@code Rot} suit à part).
 *
 * <p>{@code poseTick} date la pose du vaisseau que voyait le client (tick serveur fractionnaire) : le serveur s'en sert
 * pour valider une revendication d'attache et pour calculer le point et l'élan d'un détachement. Les séquences
 * ({@code clientSeq}, {@code serverSeqSeen}) ordonnent les transitions face aux impositions du serveur. Tout est
 * revalidé côté serveur.
 */
public record ShipLocalMovePayload(int clientSeq, int serverSeqSeen, int shipId, double poseTick, Vec3 feet, Vec3 velocity,
	float yaw, float pitch, int flags) implements CustomPacketPayload {
	public static final Type<ShipLocalMovePayload> TYPE = new Type<>(SpaceCraft.id("ship_local_move"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipLocalMovePayload> CODEC = CustomPacketPayload.codec(
		ShipLocalMovePayload::write, ShipLocalMovePayload::read);

	public static final int ON_GROUND = 1;
	public static final int HORIZONTAL_COLLISION = 2;
	public static final int JUMPED = 4;
	public static final int FLYING = 8;
	public static final int CROUCHING = 16;
	public static final int MINOR_HORIZONTAL_COLLISION = 32;

	public boolean has(int flag) {
		return (flags & flag) != 0;
	}

	public boolean isDetach() {
		return shipId < 0;
	}

	/** Toutes les grandeurs sont finies (sinon le serveur déconnecte, comme vanilla). */
	public boolean isFinite() {
		return Double.isFinite(poseTick) && feet.isFinite() && velocity.isFinite() && Float.isFinite(yaw) && Float.isFinite(pitch);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(clientSeq);
		buf.writeVarInt(serverSeqSeen);
		buf.writeVarInt(shipId);
		buf.writeDouble(poseTick);
		buf.writeDouble(feet.x);
		buf.writeDouble(feet.y);
		buf.writeDouble(feet.z);
		buf.writeFloat((float) velocity.x);
		buf.writeFloat((float) velocity.y);
		buf.writeFloat((float) velocity.z);
		buf.writeFloat(yaw);
		buf.writeFloat(pitch);
		buf.writeByte(flags);
	}

	private static ShipLocalMovePayload read(RegistryFriendlyByteBuf buf) {
		return new ShipLocalMovePayload(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readDouble(),
			new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()), new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat()),
			buf.readFloat(), buf.readFloat(), buf.readUnsignedByte());
	}

	@Override
	public Type<ShipLocalMovePayload> type() {
		return TYPE;
	}
}
