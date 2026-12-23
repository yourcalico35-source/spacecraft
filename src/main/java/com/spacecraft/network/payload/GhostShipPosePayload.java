package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.math.ShipTransform;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Pose d'un vaisseau fantôme (P6c, étape 12), datée du tick serveur (le même dans tous les niveaux) : position en double dans
 * le repère de la tranche {@code sourceSlice} (le client convertit vers sa tranche voisine, boucle verticale comprise :
 * {@code ClientSlices#offset}, {@code SpaceSlices.Range#toNeighbourY}), orientation et vitesses en
 * float, centre de masse local en float (petites coordonnées de grille). Envoyée à chaque tick si le vaisseau a bougé, sinon
 * une fois par seconde. Indépendante de l'observateur : le même objet sert à tous ceux qui voient ce fantôme.
 */
public record GhostShipPosePayload(UUID shipId, int sourceSlice, long tick, ShipTransform pose, Vec3 velocity, Vec3 angularVelocity)
	implements CustomPacketPayload {
	public static final Type<GhostShipPosePayload> TYPE = new Type<>(SpaceCraft.id("ghost_ship_pose"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GhostShipPosePayload> CODEC = CustomPacketPayload.codec(
		GhostShipPosePayload::write, GhostShipPosePayload::read);
	/** Taille encodée majorée : UUID 16, tranche 5, tick 10, position 24, rotation 16, centre de masse 12, vitesses 24. */
	public static final int ENCODED_SIZE = 16 + 5 + 10 + 24 + 16 + 12 + 24;

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeUUID(shipId);
		GhostWire.writeSlice(buf, sourceSlice);
		buf.writeVarLong(tick);
		Vector3dc p = pose.position();
		buf.writeDouble(p.x());
		buf.writeDouble(p.y());
		buf.writeDouble(p.z());
		Quaterniondc q = pose.rotation();
		buf.writeFloat((float) q.x());
		buf.writeFloat((float) q.y());
		buf.writeFloat((float) q.z());
		buf.writeFloat((float) q.w());
		Vector3dc c = pose.centerOfMass();
		buf.writeFloat((float) c.x());
		buf.writeFloat((float) c.y());
		buf.writeFloat((float) c.z());
		buf.writeFloat((float) velocity.x);
		buf.writeFloat((float) velocity.y);
		buf.writeFloat((float) velocity.z);
		buf.writeFloat((float) angularVelocity.x);
		buf.writeFloat((float) angularVelocity.y);
		buf.writeFloat((float) angularVelocity.z);
	}

	private static GhostShipPosePayload read(RegistryFriendlyByteBuf buf) {
		UUID shipId = buf.readUUID();
		int slice = GhostWire.readSlice(buf);
		long tick = buf.readVarLong();
		Vector3d position = new Vector3d(buf.readDouble(), buf.readDouble(), buf.readDouble());
		Quaterniond rotation = new Quaterniond(buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat());
		Vector3d centerOfMass = new Vector3d(buf.readFloat(), buf.readFloat(), buf.readFloat());
		Vec3 velocity = new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat());
		Vec3 angularVelocity = new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat());
		return new GhostShipPosePayload(shipId, slice, tick, new ShipTransform(position, rotation, centerOfMass), velocity, angularVelocity);
	}

	@Override
	public Type<GhostShipPosePayload> type() {
		return TYPE;
	}
}
