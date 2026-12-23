package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Serveur vers le seul propriétaire : instantané complet de ses points GPS personnels (au plus
 * {@value PersonalGpsData#MAX_POINTS}) et de sa boîte de réception (au plus {@value PersonalGpsData#MAX_INBOX}),
 * docs/SOCIAL_DESIGN.md §3 et §4. Envoyé à la connexion, à la demande et après chaque changement ; jamais à un autre joueur.
 * L'avis de la dernière action va à part ({@link SocialNoticePayload}). Écriture coupée aux bornes ({@link PayloadText#clip},
 * listes comprises) ; lecture bornée : comptes vérifiés avant allocation (paquet rejeté sinon), textes filtrés, point aux
 * coordonnées non finies écarté.
 */
public record PersonalGpsStatePayload(List<PersonalGps> points, List<Share> inbox) implements CustomPacketPayload {
	public static final Type<PersonalGpsStatePayload> TYPE = new Type<>(SpaceCraft.id("personal_gps_state"));
	public static final StreamCodec<RegistryFriendlyByteBuf, PersonalGpsStatePayload> CODEC = CustomPacketPayload.codec(
		PersonalGpsStatePayload::write, PersonalGpsStatePayload::read);

	/** Partage en attente : identifiant, expéditeur, copie du point, minutes restantes. */
	public record Share(UUID id, String senderName, PersonalGps point, int minutesLeft) {
	}

	private static void writePoint(RegistryFriendlyByteBuf buf, PersonalGps point) {
		UUIDUtil.STREAM_CODEC.encode(buf, point.id());
		buf.writeUtf(PayloadText.clip(point.name(), GpsCoordinates.NAME_MAX * 2), GpsCoordinates.NAME_MAX * 2);
		buf.writeUtf(PayloadText.clip(point.description(), GpsCoordinates.DESCRIPTION_MAX * 2), GpsCoordinates.DESCRIPTION_MAX * 2);
		buf.writeResourceKey(point.dimension());
		buf.writeDouble(point.position().x);
		buf.writeDouble(point.position().y);
		buf.writeDouble(point.position().z);
		buf.writeInt(point.color());
		buf.writeBoolean(point.showOnHud());
		buf.writeLong(point.created());
		buf.writeBoolean(point.authorName().isPresent());
		point.authorName().ifPresent(name -> buf.writeUtf(PayloadText.clip(name, GpsNames.MAX_LENGTH * 2), GpsNames.MAX_LENGTH * 2));
	}

	private static PersonalGps readPoint(RegistryFriendlyByteBuf buf) {
		UUID id = UUIDUtil.STREAM_CODEC.decode(buf);
		String name = GpsCoordinates.cleanName(buf.readUtf(GpsCoordinates.NAME_MAX * 2));
		String description = GpsCoordinates.cleanDescription(buf.readUtf(GpsCoordinates.DESCRIPTION_MAX * 2));
		var dimension = buf.readResourceKey(Registries.DIMENSION);
		Vec3 position = new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
		int color = buf.readInt();
		boolean show = buf.readBoolean();
		long created = buf.readLong();
		Optional<String> author = buf.readBoolean() ? Optional.of(GpsNames.sanitize(buf.readUtf(GpsNames.MAX_LENGTH * 2))) : Optional.empty();
		return new PersonalGps(id, name, description, dimension, position, color, show, created, Optional.empty(), author);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		List<PersonalGps> shownPoints = points.size() <= PersonalGpsData.MAX_POINTS ? points : points.subList(0, PersonalGpsData.MAX_POINTS);
		buf.writeVarInt(shownPoints.size());
		for (PersonalGps point : shownPoints) {
			writePoint(buf, point);
		}
		List<Share> shownInbox = inbox.size() <= PersonalGpsData.MAX_INBOX ? inbox : inbox.subList(0, PersonalGpsData.MAX_INBOX);
		buf.writeVarInt(shownInbox.size());
		for (Share share : shownInbox) {
			UUIDUtil.STREAM_CODEC.encode(buf, share.id());
			buf.writeUtf(PayloadText.clip(share.senderName(), GpsNames.MAX_LENGTH * 2), GpsNames.MAX_LENGTH * 2);
			writePoint(buf, share.point());
			buf.writeVarInt(Math.max(0, share.minutesLeft()));
		}
	}

	private static int count(RegistryFriendlyByteBuf buf, int max, String what) {
		int count = buf.readVarInt();
		if (count < 0 || count > max) {
			throw new DecoderException("Nombre de " + what + " invalide : " + count);
		}
		return count;
	}

	private static PersonalGpsStatePayload read(RegistryFriendlyByteBuf buf) {
		int pointCount = count(buf, PersonalGpsData.MAX_POINTS, "points GPS");
		List<PersonalGps> points = new ArrayList<>(pointCount);
		for (int i = 0; i < pointCount; i++) {
			PersonalGps point = readPoint(buf);
			if (point.position().isFinite()) {
				points.add(point);
			}
		}
		int shareCount = count(buf, PersonalGpsData.MAX_INBOX, "partages GPS");
		List<Share> inbox = new ArrayList<>(shareCount);
		for (int i = 0; i < shareCount; i++) {
			UUID id = UUIDUtil.STREAM_CODEC.decode(buf);
			String sender = GpsNames.sanitize(buf.readUtf(GpsNames.MAX_LENGTH * 2));
			PersonalGps point = readPoint(buf);
			int minutes = buf.readVarInt();
			if (point.position().isFinite()) {
				inbox.add(new Share(id, sender, point, minutes));
			}
		}
		return new PersonalGpsStatePayload(List.copyOf(points), List.copyOf(inbox));
	}

	@Override
	public Type<PersonalGpsStatePayload> type() {
		return TYPE;
	}
}
