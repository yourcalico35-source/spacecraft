package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraViewEnd;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Serveur vers client (REMOTE_CONTROL_DESIGN, lot 6) : début, état et fin de la vue de caméra du joueur.
 * <ul>
 *   <li>{@link Kind#START} : la caméra ({@link CameraRef}), son vaisseau ({@code shipId}, identifiant d'entité ; {@code -1} pour une
 *       caméra du monde), son nom, sa charge de balayage et son plafond (m), le genre de vue et son origine (octets de
 *       {@code CameraViews.Type} et {@code CameraViews.Origin}), et la cible verrouillée affichée ({@link Target}) ;</li>
 *   <li>{@link Kind#UPDATE} : les mêmes champs, au contrôle périodique quand ils ont changé et après un verrouillage ;</li>
 *   <li>lot 6B : pour une vue liée par antenne, sa liaison ({@link Link} : construction, distance du corps à l'antenne, portée) ;
 *       {@link Link#NONE} pour une vue locale ;</li>
 *   <li>{@link Kind#END} : la caméra et la raison ({@link CameraViewEnd}).</li>
 * </ul>
 * Une nouvelle caméra (suivante, précédente) part en {@link Kind#START} sans {@link Kind#END} entre les deux. Envoyé seulement si le
 * client sait le recevoir.
 */
public record CameraViewPayload(Kind kind, CameraRef camera, int shipId, String name, int charge, int max, int viewType, int origin,
	Target target, CameraViewEnd reason, Link link) implements CustomPacketPayload {
	/** Longueur maximale du nom de la caméra et de celui de la cible. */
	public static final int MAX_NAME = 64;

	public static final Type<CameraViewPayload> TYPE = new Type<>(SpaceCraft.id("camera_view"));
	public static final StreamCodec<RegistryFriendlyByteBuf, CameraViewPayload> CODEC = CustomPacketPayload.codec(
		CameraViewPayload::write, CameraViewPayload::read);

	/** Genres, dans l'ordre du réseau (octet) : ne pas changer l'ordre, seulement ajouter à la fin. */
	public enum Kind {
		START, UPDATE, END;

		private static final Kind[] VALUES = values();
	}

	/**
	 * Cible verrouillée affichée : genre ({@link #NONE}, {@link #SHIP}, {@link #POINT}), vaisseau suivi ({@code shipId}, identifiant
	 * d'entité, {@code -1} sinon), dernière position connue, ticks restants et nom du vaisseau (vide pour un point).
	 */
	public record Target(int kind, int shipId, Vec3 point, int ticksLeft, String name) {
		public static final int NONE = 0;
		public static final int SHIP = 1;
		public static final int POINT = 2;
		public static final Target EMPTY = new Target(NONE, -1, Vec3.ZERO, 0, "");

		public Target {
			if (kind < NONE || kind > POINT) {
				kind = NONE;
			}
			if (kind != SHIP) {
				shipId = -1;
			}
			point = finite(point);
			ticksLeft = Math.max(0, ticksLeft);
			name = clip(name);
		}

		public boolean present() {
			return kind != NONE;
		}
	}

	/**
	 * Liaison d'une vue liée (lot 6B) : nom de la construction de la caméra (vaisseau nommé, sinon libellé de l'antenne de la station ;
	 * vide : nom par défaut traduit par le client), distance du corps à l'antenne qui relie (m) et sa portée (m).
	 */
	public record Link(String construction, float distance, int range) {
		public static final Link NONE = new Link("", 0.0F, 0);

		public Link {
			construction = clip(construction);
			distance = Float.isFinite(distance) ? Math.max(0.0F, distance) : 0.0F;
			range = Math.max(0, range);
		}

		public boolean present() {
			return !equals(NONE);
		}
	}

	public CameraViewPayload {
		link = link == null ? Link.NONE : link;
		name = clip(name);
		charge = Math.max(0, charge);
		max = Math.max(0, max);
		viewType = Math.clamp(viewType, 0, 255);
		origin = Math.clamp(origin, 0, 255);
	}

	public static CameraViewPayload start(CameraRef camera, int shipId, String name, int charge, int max, int viewType, int origin, Target target) {
		return start(camera, shipId, name, charge, max, viewType, origin, target, Link.NONE);
	}

	public static CameraViewPayload start(CameraRef camera, int shipId, String name, int charge, int max, int viewType, int origin, Target target,
		Link link) {
		return new CameraViewPayload(Kind.START, camera, shipId, name, charge, max, viewType, origin, target, CameraViewEnd.EXITED, link);
	}

	public static CameraViewPayload update(CameraRef camera, int shipId, String name, int charge, int max, int viewType, int origin, Target target) {
		return update(camera, shipId, name, charge, max, viewType, origin, target, Link.NONE);
	}

	public static CameraViewPayload update(CameraRef camera, int shipId, String name, int charge, int max, int viewType, int origin, Target target,
		Link link) {
		return new CameraViewPayload(Kind.UPDATE, camera, shipId, name, charge, max, viewType, origin, target, CameraViewEnd.EXITED, link);
	}

	public static CameraViewPayload end(CameraRef camera, CameraViewEnd reason) {
		return new CameraViewPayload(Kind.END, camera, -1, "", 0, 0, 0, 0, Target.EMPTY, reason, Link.NONE);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeByte(kind.ordinal());
		CameraRef.write(buf, camera);
		if (kind == Kind.END) {
			buf.writeByte(reason.ordinal());
			return;
		}
		buf.writeVarInt(shipId);
		buf.writeUtf(name, MAX_NAME * 4);
		buf.writeVarInt(charge);
		buf.writeVarInt(max);
		buf.writeByte(viewType);
		buf.writeByte(origin);
		buf.writeByte(target.kind());
		if (target.present()) {
			buf.writeVarInt(target.shipId());
			buf.writeDouble(target.point().x);
			buf.writeDouble(target.point().y);
			buf.writeDouble(target.point().z);
			buf.writeVarInt(target.ticksLeft());
			buf.writeUtf(target.name(), MAX_NAME * 4);
		}
		buf.writeBoolean(link.present());
		if (link.present()) {
			buf.writeUtf(link.construction(), MAX_NAME * 4);
			buf.writeFloat(link.distance());
			buf.writeVarInt(link.range());
		}
	}

	private static CameraViewPayload read(RegistryFriendlyByteBuf buf) {
		int ordinal = buf.readUnsignedByte();
		if (ordinal >= Kind.VALUES.length) {
			throw new DecoderException("Genre de vue de caméra inconnu : " + ordinal);
		}
		Kind kind = Kind.VALUES[ordinal];
		CameraRef camera = CameraRef.read(buf);
		if (kind == Kind.END) {
			return end(camera, CameraViewEnd.byOrdinal(buf.readUnsignedByte()));
		}
		int shipId = buf.readVarInt();
		String name = buf.readUtf(MAX_NAME * 4);
		int charge = buf.readVarInt();
		int max = buf.readVarInt();
		int viewType = buf.readUnsignedByte();
		int origin = buf.readUnsignedByte();
		int targetKind = buf.readUnsignedByte();
		Target target = Target.EMPTY;
		if (targetKind != Target.NONE) {
			if (targetKind > Target.POINT) {
				throw new DecoderException("Genre de cible inconnu : " + targetKind);
			}
			int targetShip = buf.readVarInt();
			Vec3 point = new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
			target = new Target(targetKind, targetShip, point, buf.readVarInt(), buf.readUtf(MAX_NAME * 4));
		}
		Link link = buf.readBoolean() ? new Link(buf.readUtf(MAX_NAME * 4), buf.readFloat(), buf.readVarInt()) : Link.NONE;
		return kind == Kind.START ? start(camera, shipId, name, charge, max, viewType, origin, target, link)
			: update(camera, shipId, name, charge, max, viewType, origin, target, link);
	}

	private static String clip(String text) {
		return text.length() <= MAX_NAME ? text : text.substring(0, MAX_NAME);
	}

	private static Vec3 finite(Vec3 point) {
		return Double.isFinite(point.x) && Double.isFinite(point.y) && Double.isFinite(point.z) ? point : Vec3.ZERO;
	}

	@Override
	public Type<CameraViewPayload> type() {
		return TYPE;
	}
}
