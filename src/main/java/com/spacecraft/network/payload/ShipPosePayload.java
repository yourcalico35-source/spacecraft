package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Instantané de pose d'un vaisseau, daté par le tick serveur ({@code level.getGameTime()}).
 * Position et centre de masse en double, orientation et vitesses en float.
 * Toutes les composantes sont immuables ({@link ShipTransform}, {@link Vec3}).
 *
 * <p>Version 2 (P8, lot 0 ; champs ajoutés en fin, client et serveur livrés ensemble) :
 * <ul>
 *   <li>{@code ackSeq} : numéro de l'entrée du pilote appliquée à ce tick (prédiction, lot E), {@link #NO_ACK} sinon ;
 *       transmis comme {@code varint ackSeq + 1} ;</li>
 *   <li>{@code flags} : état de mouvement ({@link #SUPPORTED}, {@link #FROZEN}, {@link #PARKED}, {@link #ASLEEP},
 *       {@link #BELOW_WORLD}) et, aux lots A et B, {@link #SHIP_CONTACT} et {@link #DOCKED} ; au lot E, {@link #DAMPENERS}
 *       (amortisseurs en vigueur à ce tick, point de départ du rejeu de la prédiction).</li>
 * </ul>
 *
 * <p>Version 3 (WHEELS_DESIGN, lot R3 ; ajoutée en fin) : octet {@code wheelFlags} ({@link #HANDBRAKE} : frein à main serré ;
 * {@link #HAS_STEER} : le vaisseau a des roues, le braquage suit) puis, avec {@link #HAS_STEER}, le braquage global
 * {@code s ∈ [−1, 1]} en {@code short} ({@code s × 32 767}) : départ du rejeu de la prédiction (confirmé à 1e-4 près, la
 * quantification est sous la tolérance et {@code s} rejoint exactement sa consigne) et rendu des roues des autres joueurs.
 *
 * <p>Version 4 (THRUSTER_EFFECTS_DESIGN §3.2 ; ajoutée en fin) : avec {@link #HAS_THRUST} dans {@code wheelFlags}, la poussée du tick
 * ({@link ShipThrust} : masque des directions de poussée non nulles, un octet par direction du masque, trois facteurs par famille),
 * 4 à 10 octets ; sans elle (contrôleur inactif ce tick, aucun propulseur), rien de plus. Effets de poussée des clients, datés comme
 * la pose.
 *
 * <p>Version 5 (REMOTE_CONTROL_DESIGN, lot 5) : bit {@link #AUTOPILOT} de {@code wheelFlags}, même octet, rien de plus sur le fil :
 * le pilote automatique du vaisseau est engagé ; le client qui commande le drone suspend sa prédiction (les commandes ne sont plus
 * les siennes).
 */
public record ShipPosePayload(int entityId, long tick, ShipTransform pose, Vec3 velocity, Vec3 angularVelocity, int ackSeq, int flags,
		int wheelFlags, double steer, @Nullable ShipThrust thrust) implements CustomPacketPayload {
	public static final Type<ShipPosePayload> TYPE = new Type<>(SpaceCraft.id("ship_pose"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipPosePayload> CODEC = CustomPacketPayload.codec(
		ShipPosePayload::write, ShipPosePayload::read);

	/** Aucune entrée de pilote accusée. */
	public static final int NO_ACK = -1;
	/** En appui sur le monde (contact porteur au dernier sous-pas), garé ou ancré. */
	public static final int SUPPORTED = 1;
	/** En contact avec un autre vaisseau (lot A). */
	public static final int SHIP_CONTACT = 1 << 1;
	/** Membre d'un groupe amarré (lot B). */
	public static final int DOCKED = 1 << 2;
	/** Gelé : zone non chargée sur sa trajectoire. */
	public static final int FROZEN = 1 << 3;
	public static final int PARKED = 1 << 4;
	public static final int ASLEEP = 1 << 5;
	public static final int BELOW_WORLD = 1 << 6;
	/** Amortisseurs inertiels actifs à ce tick (lot E). */
	public static final int DAMPENERS = 1 << 7;
	/** {@code wheelFlags} (v3) : frein à main des roues serré à ce tick. */
	public static final int HANDBRAKE = 1;
	/** {@code wheelFlags} (v3) : le vaisseau a des roues, le braquage global {@code s} suit sur le fil. */
	public static final int HAS_STEER = 1 << 1;
	/** {@code wheelFlags} (v4) : la poussée du tick ({@link ShipThrust}) suit sur le fil. */
	public static final int HAS_THRUST = 1 << 2;
	/** {@code wheelFlags} (v5) : le pilote automatique du vaisseau est engagé (prédiction du pilote suspendue). */
	public static final int AUTOPILOT = 1 << 3;
	/** Échelle du braquage sur le fil ({@code short}). */
	private static final double STEER_SCALE = 32767.0;

	/** Pose sans accusé ni drapeau. */
	public ShipPosePayload(int entityId, long tick, ShipTransform pose, Vec3 velocity, Vec3 angularVelocity) {
		this(entityId, tick, pose, velocity, angularVelocity, NO_ACK, 0);
	}

	/** Pose sans roues (v2). */
	public ShipPosePayload(int entityId, long tick, ShipTransform pose, Vec3 velocity, Vec3 angularVelocity, int ackSeq, int flags) {
		this(entityId, tick, pose, velocity, angularVelocity, ackSeq, flags, 0, 0.0);
	}

	/** Pose sans poussée (v3). */
	public ShipPosePayload(int entityId, long tick, ShipTransform pose, Vec3 velocity, Vec3 angularVelocity, int ackSeq, int flags,
			int wheelFlags, double steer) {
		this(entityId, tick, pose, velocity, angularVelocity, ackSeq, flags, wheelFlags, steer, null);
	}

	public ShipPosePayload {
		if (ackSeq < NO_ACK) {
			ackSeq = NO_ACK;
		}
		flags &= 0xFF;
		// HAS_THRUST suit la présence de la poussée, quel que soit le drapeau reçu.
		wheelFlags = wheelFlags & (HANDBRAKE | HAS_STEER | AUTOPILOT) | (thrust != null ? HAS_THRUST : 0);
		steer = (wheelFlags & HAS_STEER) != 0 && Double.isFinite(steer) ? Math.clamp(steer, -1.0, 1.0) : 0.0;
	}

	/** Frein à main serré à ce tick (v3). */
	public boolean handbrake() {
		return (wheelFlags & HANDBRAKE) != 0;
	}

	/** Pilote automatique engagé à ce tick (v5). */
	public boolean autopilot() {
		return (wheelFlags & AUTOPILOT) != 0;
	}

	public boolean hasFlag(int flag) {
		return (flags & flag) != 0;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(entityId);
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
		buf.writeDouble(c.x());
		buf.writeDouble(c.y());
		buf.writeDouble(c.z());
		buf.writeFloat((float) velocity.x);
		buf.writeFloat((float) velocity.y);
		buf.writeFloat((float) velocity.z);
		buf.writeFloat((float) angularVelocity.x);
		buf.writeFloat((float) angularVelocity.y);
		buf.writeFloat((float) angularVelocity.z);
		// v2 (P8)
		buf.writeVarInt(ackSeq + 1);
		buf.writeByte(flags);
		// v3 (roues, lot R3)
		buf.writeByte(wheelFlags);
		if ((wheelFlags & HAS_STEER) != 0) {
			buf.writeShort((short) Math.round(steer * STEER_SCALE));
		}
		// v4 (effets de poussée)
		if (thrust != null) {
			thrust.write(buf);
		}
	}

	private static ShipPosePayload read(RegistryFriendlyByteBuf buf) {
		int entityId = buf.readVarInt();
		long tick = buf.readVarLong();
		Vector3d position = new Vector3d(buf.readDouble(), buf.readDouble(), buf.readDouble());
		Quaterniond rotation = new Quaterniond(buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat());
		Vector3d centerOfMass = new Vector3d(buf.readDouble(), buf.readDouble(), buf.readDouble());
		Vec3 velocity = new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat());
		Vec3 angularVelocity = new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat());
		int ackSeq = buf.readVarInt() - 1;
		int flags = buf.readUnsignedByte();
		int wheelFlags = buf.readUnsignedByte();
		double steer = (wheelFlags & HAS_STEER) != 0 ? buf.readShort() / STEER_SCALE : 0.0;
		ShipThrust thrust = (wheelFlags & HAS_THRUST) != 0 ? ShipThrust.read(buf) : null;
		return new ShipPosePayload(entityId, tick, new ShipTransform(position, rotation, centerOfMass), velocity, angularVelocity, ackSeq,
			flags, wheelFlags, steer, thrust);
	}

	@Override
	public Type<ShipPosePayload> type() {
		return TYPE;
	}
}
