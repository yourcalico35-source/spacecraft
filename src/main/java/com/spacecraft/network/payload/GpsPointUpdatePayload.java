package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.personal.GpsCoordinates;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : modification d'un point GPS personnel (docs/SOCIAL_DESIGN.md §4) : nom, description, couleur,
 * affichage au HUD ; {@code setCoords} : nouvelles coordonnées (Y global dans l'espace), dans la famille de dimensions du
 * point. Lecture bornée (textes coupés puis filtrés) ; propriété, bornes et débit revus sur le fil du serveur.
 */
public record GpsPointUpdatePayload(UUID id, String name, String description, int color, boolean showOnHud, boolean setCoords, double x, double y,
	double z) implements CustomPacketPayload {
	public static final Type<GpsPointUpdatePayload> TYPE = new Type<>(SpaceCraft.id("gps_point_update"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GpsPointUpdatePayload> CODEC = CustomPacketPayload.codec(
		GpsPointUpdatePayload::write, GpsPointUpdatePayload::read);

	public GpsPointUpdatePayload {
		name = GpsCoordinates.cleanName(name);
		description = GpsCoordinates.cleanDescription(description);
		color &= 0xFFFFFF;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		UUIDUtil.STREAM_CODEC.encode(buf, id);
		buf.writeUtf(name, GpsCoordinates.NAME_MAX * 2);
		buf.writeUtf(description, GpsCoordinates.DESCRIPTION_MAX * 2);
		buf.writeInt(color);
		buf.writeBoolean(showOnHud);
		buf.writeBoolean(setCoords);
		buf.writeDouble(x);
		buf.writeDouble(y);
		buf.writeDouble(z);
	}

	private static GpsPointUpdatePayload read(RegistryFriendlyByteBuf buf) {
		return new GpsPointUpdatePayload(UUIDUtil.STREAM_CODEC.decode(buf), buf.readUtf(GpsCoordinates.NAME_MAX * 2),
			buf.readUtf(GpsCoordinates.DESCRIPTION_MAX * 2), buf.readInt(), buf.readBoolean(), buf.readBoolean(), buf.readDouble(), buf.readDouble(),
			buf.readDouble());
	}

	@Override
	public Type<GpsPointUpdatePayload> type() {
		return TYPE;
	}
}
