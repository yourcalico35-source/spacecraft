package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Serveur vers les observateurs d'un joueur (lui excepté) : son attache à un vaisseau, datée par le tick serveur. Chaque
 * client place ce joueur avec sa propre pose interpolée du vaisseau, lue à la même tête de lecture : il reste immobile
 * sur le pont même si le vaisseau tourne. {@code shipId = −1} : détaché (retour au placement vanilla).
 *
 * <p>Drapeaux : {@link #ON_GROUND} ; {@link #STUCK} (flèche ou trident planté, docs/PROJECTILES_DESIGN.md) : {@code feet} est le
 * point local de la flèche, {@code yaw}/{@code pitch} sa direction locale au sens des flèches ({@code StuckOrientation}), non un
 * regard.
 */
public record EntityShipAttachPayload(int entityId, int shipId, long tick, Vec3 feet, float yaw, float pitch, float headYaw, int flags)
	implements CustomPacketPayload {
	public static final Type<EntityShipAttachPayload> TYPE = new Type<>(SpaceCraft.id("entity_ship_attach"));
	public static final StreamCodec<RegistryFriendlyByteBuf, EntityShipAttachPayload> CODEC = CustomPacketPayload.codec(
		EntityShipAttachPayload::write, EntityShipAttachPayload::read);

	public static final int ON_GROUND = 1;
	/** Flèche ou trident planté dans le vaisseau : point local, direction locale au sens des flèches. */
	public static final int STUCK = 2;

	public static EntityShipAttachPayload detached(int entityId, long tick) {
		return new EntityShipAttachPayload(entityId, -1, tick, Vec3.ZERO, 0.0F, 0.0F, 0.0F, 0);
	}

	/** Flèche plantée au point local {@code local}, de direction locale {@code yaw}/{@code pitch} (sens des flèches, degrés). */
	public static EntityShipAttachPayload stuck(int entityId, int shipId, long tick, Vec3 local, float yaw, float pitch) {
		return new EntityShipAttachPayload(entityId, shipId, tick, local, yaw, pitch, 0.0F, STUCK);
	}

	public boolean isDetached() {
		return shipId < 0;
	}

	public boolean isStuck() {
		return (flags & STUCK) != 0;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(entityId);
		buf.writeVarInt(shipId);
		buf.writeVarLong(tick);
		buf.writeFloat((float) feet.x);
		buf.writeFloat((float) feet.y);
		buf.writeFloat((float) feet.z);
		buf.writeFloat(yaw);
		buf.writeFloat(pitch);
		buf.writeFloat(headYaw);
		buf.writeByte(flags);
	}

	private static EntityShipAttachPayload read(RegistryFriendlyByteBuf buf) {
		return new EntityShipAttachPayload(buf.readVarInt(), buf.readVarInt(), buf.readVarLong(),
			new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat()), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readUnsignedByte());
	}

	@Override
	public Type<EntityShipAttachPayload> type() {
		return TYPE;
	}
}
