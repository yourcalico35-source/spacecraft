package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.joint.JointKind;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Serveur vers les clients qui suivent un membre d'un groupe amarré (P8_DESIGN §5.10, §10 ; v2 P9_DESIGN §5.10, §12) :
 * identifiant du membre-repère et, pour chaque autre membre, sa transformation {@code T_i} (repère local du membre → repère
 * local du repère : quaternion et translation) au moment de l'envoi. Le client en dérive la pose de rendu du membre
 * ({@code pose_i = pose_repère ∘ T_i}) : les faces des connecteurs ne bougent pas entre elles. Liste vide : groupe dissous.
 *
 * <p><b>v2 (articulations, P9 lot 1)</b> : pour chaque membre, son parent dans l'arbre couvrant et l'arête qui l'y relie,
 * rigide (transformation membre → parent) ou articulée ({@link Joint} : géométrie, transformation zéro, sens, valeur au
 * tick {@link #tick}) ; et, pour une tête-repère dont la base est dans le monde, son articulation ({@link #frameJoint}). Le
 * client recompose {@code T_i} le long de l'arbre avec les valeurs reçues ({@code ShipJointValuesPayload}), échantillonnées
 * comme les poses : la tête reste exactement articulée à toute fraction d'image.
 *
 * <p>Envoyé à chaque changement et au début du suivi d'un membre. Lecture : au plus {@value #MAX_MEMBERS} membres,
 * quaternions normalisés, valeurs finies (sinon refusé).
 */
public record ShipClusterPayload(int frameId, List<Member> members, long tick, @Nullable Joint frameJoint) implements CustomPacketPayload {
	public static final Type<ShipClusterPayload> TYPE = new Type<>(SpaceCraft.id("ship_cluster"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipClusterPayload> CODEC = CustomPacketPayload.codec(
		ShipClusterPayload::write, ShipClusterPayload::read);
	/** Membres au plus (hors repère). */
	public static final int MAX_MEMBERS = 64;

	/**
	 * Articulation d'une arête (ou de la tête-repère d'une base du monde).
	 *
	 * @param origin       point de l'axe, repère de la base (monde pour une base du monde)
	 * @param axis         direction unitaire de l'axe, repère de la base
	 * @param zeroRotation transformation zéro tête → base : rotation
	 * @param childIsHead  l'enfant de l'arête est la tête (sinon la base) ; vrai pour une articulation du monde
	 * @param value        valeur au tick du payload
	 */
	public record Joint(int id, JointKind kind, Vector3dc origin, Vector3dc axis, Quaterniondc zeroRotation, Vector3dc zeroTranslation,
			boolean childIsHead, double value, float rate) {
	}

	/**
	 * Membre : identifiant d'entité, transformation vers le repère à l'envoi, parent dans l'arbre (identifiant d'entité) et
	 * arête membre → parent : {@code joint} non null (articulée), sinon {@code edgeRotation}/{@code edgeTranslation}.
	 */
	public record Member(int shipId, Quaterniondc rotation, Vector3dc translation, int parentId, Quaterniondc edgeRotation,
			Vector3dc edgeTranslation, @Nullable Joint joint) {
		/** Membre relié directement au repère par une arête rigide égale à {@code T_i} (format P8). */
		public Member(int shipId, Quaterniondc rotation, Vector3dc translation) {
			this(shipId, rotation, translation, -1, rotation, translation, null);
		}
	}

	public ShipClusterPayload(int frameId, List<Member> members) {
		this(frameId, members, 0L, null);
	}

	public ShipClusterPayload {
		members = List.copyOf(members);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(frameId);
		buf.writeVarLong(tick);
		buf.writeBoolean(frameJoint != null);
		if (frameJoint != null) {
			writeJoint(buf, frameJoint);
		}
		buf.writeVarInt(members.size());
		for (Member member : members) {
			buf.writeVarInt(member.shipId());
			writeQuaternion(buf, member.rotation());
			writeVector(buf, member.translation());
			buf.writeVarInt(member.parentId() + 1);
			buf.writeBoolean(member.joint() != null);
			if (member.joint() != null) {
				writeJoint(buf, member.joint());
			} else {
				writeQuaternion(buf, member.edgeRotation());
				writeVector(buf, member.edgeTranslation());
			}
		}
	}

	private static ShipClusterPayload read(RegistryFriendlyByteBuf buf) {
		int frameId = buf.readVarInt();
		long tick = buf.readVarLong();
		Joint frameJoint = buf.readBoolean() ? readJoint(buf) : null;
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_MEMBERS) {
			throw new DecoderException("Nombre de membres de groupe invalide : " + count);
		}
		List<Member> members = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int shipId = buf.readVarInt();
			Quaterniond rotation = readQuaternion(buf);
			Vector3d translation = readVector(buf);
			int parentId = buf.readVarInt() - 1;
			if (buf.readBoolean()) {
				members.add(new Member(shipId, rotation, translation, parentId, rotation, translation, readJoint(buf)));
			} else {
				Quaterniond edgeRotation = readQuaternion(buf);
				Vector3d edgeTranslation = readVector(buf);
				members.add(new Member(shipId, rotation, translation, parentId, edgeRotation, edgeTranslation, null));
			}
		}
		return new ShipClusterPayload(frameId, members, tick, frameJoint);
	}

	private static void writeJoint(RegistryFriendlyByteBuf buf, Joint joint) {
		buf.writeVarInt(joint.id());
		buf.writeByte(joint.kind().ordinal());
		writeVector(buf, joint.origin());
		writeVector(buf, joint.axis());
		writeQuaternion(buf, joint.zeroRotation());
		writeVector(buf, joint.zeroTranslation());
		buf.writeBoolean(joint.childIsHead());
		buf.writeDouble(joint.value());
		buf.writeFloat(joint.rate());
	}

	private static Joint readJoint(RegistryFriendlyByteBuf buf) {
		int id = buf.readVarInt();
		int kind = buf.readByte();
		if (kind < 0 || kind >= JointKind.values().length) {
			throw new DecoderException("Nature d'articulation invalide : " + kind);
		}
		Vector3d origin = readVector(buf);
		Vector3d axis = readVector(buf);
		if (axis.lengthSquared() < 1.0e-12) {
			throw new DecoderException("Axe d'articulation nul");
		}
		Quaterniond zeroRotation = readQuaternion(buf);
		Vector3d zeroTranslation = readVector(buf);
		boolean childIsHead = buf.readBoolean();
		double value = buf.readDouble();
		float rate = buf.readFloat();
		if (!Double.isFinite(value) || !Float.isFinite(rate)) {
			throw new DecoderException("Valeur d'articulation invalide");
		}
		return new Joint(id, JointKind.values()[kind], origin, axis.normalize(), zeroRotation, zeroTranslation, childIsHead, value, rate);
	}

	private static void writeQuaternion(RegistryFriendlyByteBuf buf, Quaterniondc q) {
		buf.writeDouble(q.x());
		buf.writeDouble(q.y());
		buf.writeDouble(q.z());
		buf.writeDouble(q.w());
	}

	private static Quaterniond readQuaternion(RegistryFriendlyByteBuf buf) {
		Quaterniond q = new Quaterniond(buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble());
		double length = q.lengthSquared();
		if (!Double.isFinite(length) || length < 1.0e-6) {
			throw new DecoderException("Quaternion invalide : " + q);
		}
		return q.normalize();
	}

	private static void writeVector(RegistryFriendlyByteBuf buf, Vector3dc v) {
		buf.writeDouble(v.x());
		buf.writeDouble(v.y());
		buf.writeDouble(v.z());
	}

	private static Vector3d readVector(RegistryFriendlyByteBuf buf) {
		Vector3d v = new Vector3d(buf.readDouble(), buf.readDouble(), buf.readDouble());
		if (!v.isFinite()) {
			throw new DecoderException("Vecteur invalide : " + v);
		}
		return v;
	}

	@Override
	public Type<ShipClusterPayload> type() {
		return TYPE;
	}
}
