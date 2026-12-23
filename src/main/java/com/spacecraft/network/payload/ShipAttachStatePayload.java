package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Serveur vers le joueur concerné : décision du serveur sur son attache à un vaisseau. Le client ne l'applique que si
 * {@code ackClientSeq} est sa séquence courante (sinon il réémet son état, voir {@code ServerShipAttachments}).
 *
 * @param shipId vaisseau concerné (−1 pour un détachement)
 * @param feet   pieds locaux (correction, attache imposée), sinon zéro
 */
public record ShipAttachStatePayload(int serverSeq, int ackClientSeq, int shipId, Kind kind, Vec3 feet, float yaw, float pitch)
	implements CustomPacketPayload {
	public static final Type<ShipAttachStatePayload> TYPE = new Type<>(SpaceCraft.id("ship_attach_state"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipAttachStatePayload> CODEC = CustomPacketPayload.codec(
		ShipAttachStatePayload::write, ShipAttachStatePayload::read);

	public enum Kind {
		/** Revendication acceptée. */
		CONFIRM,
		/** Revendication refusée : le client se détache (une téléportation suit). */
		REJECT,
		/** Pas refusé : le client reprend aux pieds acceptés. */
		CORRECTION,
		/** Détachement imposé (téléportation, mort, vaisseau retiré…). */
		FORCED_DETACH,
		/** Attache imposée par le serveur (sortie de poste, reconnexion). */
		SERVER_ATTACH,
		/** Restauration en attente : le client gèle son mouvement. */
		PENDING,
		/** Fin de l'attente sans restauration. */
		RELEASE
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(serverSeq);
		buf.writeVarInt(ackClientSeq);
		buf.writeVarInt(shipId);
		buf.writeEnum(kind);
		buf.writeDouble(feet.x);
		buf.writeDouble(feet.y);
		buf.writeDouble(feet.z);
		buf.writeFloat(yaw);
		buf.writeFloat(pitch);
	}

	private static ShipAttachStatePayload read(RegistryFriendlyByteBuf buf) {
		return new ShipAttachStatePayload(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readEnum(Kind.class),
			new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()), buf.readFloat(), buf.readFloat());
	}

	@Override
	public Type<ShipAttachStatePayload> type() {
		return TYPE;
	}
}
