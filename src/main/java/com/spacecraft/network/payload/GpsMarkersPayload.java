package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.gps.GpsSelection;
import com.spacecraft.gps.TransmitterKind;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Serveur vers un joueur : marqueurs GPS dans sa portée (P6B_DESIGN §7.4), au plus {@value GpsSelection#MAX_MARKERS} signaux
 * d'émetteurs et {@value GpsSelection#MAX_MARKERS} points personnels du joueur (docs/SOCIAL_DESIGN.md §3 : genre
 * {@link MarkerKind#PERSONAL}, dans leur couleur), envoyés quand la liste change ou toutes les 5 s. Un marqueur de vaisseau
 * porte l'UUID du vaisseau et le point local de l'émetteur : le client le suit image par image si le vaisseau est chargé chez
 * lui. À la lecture : nombre borné (paquet rejeté sinon), genre inconnu lu comme une balise, libellé filtré, marqueur aux
 * valeurs non finies ignoré.
 */
public record GpsMarkersPayload(List<Marker> markers) implements CustomPacketPayload {
	public static final Type<GpsMarkersPayload> TYPE = new Type<>(SpaceCraft.id("gps_markers"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GpsMarkersPayload> CODEC = CustomPacketPayload.codec(
		GpsMarkersPayload::write, GpsMarkersPayload::read);

	/** Marqueurs envoyés au plus : signaux et points personnels. */
	public static final int MAX_MARKERS = 2 * GpsSelection.MAX_MARKERS;

	/** Genre de marqueur, dans l'ordre du réseau : signaux d'émetteurs (losange), point personnel (pastille ronde). */
	public enum MarkerKind {
		BEACON, ANTENNA, PERSONAL;

		private static final MarkerKind[] VALUES = values();

		public static MarkerKind of(TransmitterKind kind) {
			return kind == TransmitterKind.ANTENNA ? ANTENNA : BEACON;
		}

		static MarkerKind byOrdinal(int ordinal) {
			return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : BEACON;
		}
	}

	/**
	 * @param key      identifiant stable de l'émetteur ou du point
	 * @param kind     genre (balise, antenne, point personnel)
	 * @param color    couleur 0xRRGGBB d'un point personnel (ignorée pour un signal)
	 * @param label    nom (vide : libellé par défaut, traduit par le client)
	 * @param position position monde connue du serveur, dans le repère de la dimension du joueur
	 * @param ship     vaisseau porteur (absent dans le monde)
	 * @param local    centre local de l'émetteur à bord (ignoré dans le monde)
	 */
	public record Marker(long key, MarkerKind kind, int color, String label, Vec3 position, Optional<UUID> ship, Vec3 local) {
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(markers.size());
		for (Marker marker : markers) {
			buf.writeLong(marker.key());
			buf.writeByte(marker.kind().ordinal());
			buf.writeInt(marker.color() & 0xFFFFFF);
			buf.writeUtf(PayloadText.clip(marker.label(), GpsNames.MAX_LENGTH * 2), GpsNames.MAX_LENGTH * 2);
			buf.writeDouble(marker.position().x);
			buf.writeDouble(marker.position().y);
			buf.writeDouble(marker.position().z);
			buf.writeBoolean(marker.ship().isPresent());
			if (marker.ship().isPresent()) {
				UUIDUtil.STREAM_CODEC.encode(buf, marker.ship().get());
				buf.writeFloat((float) marker.local().x);
				buf.writeFloat((float) marker.local().y);
				buf.writeFloat((float) marker.local().z);
			}
		}
	}

	private static GpsMarkersPayload read(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_MARKERS) {
			throw new DecoderException("Nombre de marqueurs GPS invalide : " + count);
		}
		List<Marker> markers = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			long key = buf.readLong();
			MarkerKind kind = MarkerKind.byOrdinal(buf.readUnsignedByte());
			int color = buf.readInt() & 0xFFFFFF;
			String label = GpsNames.sanitize(buf.readUtf(GpsNames.MAX_LENGTH * 2));
			Vec3 position = new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
			Optional<UUID> ship = Optional.empty();
			Vec3 local = Vec3.ZERO;
			if (buf.readBoolean()) {
				ship = Optional.of(UUIDUtil.STREAM_CODEC.decode(buf));
				local = new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat());
			}
			if (position.isFinite() && local.isFinite()) {
				markers.add(new Marker(key, kind, color, label, position, ship, local));
			}
		}
		return new GpsMarkersPayload(List.copyOf(markers));
	}

	@Override
	public Type<GpsMarkersPayload> type() {
		return TYPE;
	}
}
