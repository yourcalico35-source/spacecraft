package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.personal.GpsCoordinates;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : création de points GPS personnels (docs/SOCIAL_DESIGN.md §4), au plus {@value GpsCoordinates#MAX_PASTE}
 * brouillons (un collage de plusieurs points). {@link Mode#HERE} : position actuelle lue par le serveur ; {@link Mode#COORDS} :
 * x, Y (global dans l'espace) et z saisis, dans la dimension courante du joueur. Lecture bornée : nombre vérifié avant
 * allocation, ordinal vérifié (paquet rejeté sinon), textes coupés puis filtrés, brouillon aux coordonnées non finies écarté.
 */
public record GpsPointCreatePayload(List<Draft> drafts) implements CustomPacketPayload {
	public static final Type<GpsPointCreatePayload> TYPE = new Type<>(SpaceCraft.id("gps_point_create"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GpsPointCreatePayload> CODEC = CustomPacketPayload.codec(
		GpsPointCreatePayload::write, GpsPointCreatePayload::read);

	/** Origine de la position. */
	public enum Mode {
		HERE, COORDS;

		private static final Mode[] VALUES = values();
	}

	/** Brouillon d'un point : nom, description, couleur 0xRRGGBB, affiché, origine de la position, coordonnées saisies. */
	public record Draft(String name, String description, int color, boolean showOnHud, Mode mode, double x, double y, double z) {
		public Draft {
			name = GpsCoordinates.cleanName(name);
			description = GpsCoordinates.cleanDescription(description);
			color &= 0xFFFFFF;
		}

		void write(RegistryFriendlyByteBuf buf) {
			buf.writeUtf(name, GpsCoordinates.NAME_MAX * 2);
			buf.writeUtf(description, GpsCoordinates.DESCRIPTION_MAX * 2);
			buf.writeInt(color);
			buf.writeBoolean(showOnHud);
			buf.writeByte(mode.ordinal());
			buf.writeDouble(x);
			buf.writeDouble(y);
			buf.writeDouble(z);
		}

		static Draft read(RegistryFriendlyByteBuf buf) {
			String name = buf.readUtf(GpsCoordinates.NAME_MAX * 2);
			String description = buf.readUtf(GpsCoordinates.DESCRIPTION_MAX * 2);
			int color = buf.readInt();
			boolean show = buf.readBoolean();
			int ordinal = buf.readUnsignedByte();
			if (ordinal >= Mode.VALUES.length) {
				throw new DecoderException("Origine de point GPS inconnue : " + ordinal);
			}
			return new Draft(name, description, color, show, Mode.VALUES[ordinal], buf.readDouble(), buf.readDouble(), buf.readDouble());
		}

		boolean finite() {
			return mode == Mode.HERE || Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
		}
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(drafts.size());
		for (Draft draft : drafts) {
			draft.write(buf);
		}
	}

	private static GpsPointCreatePayload read(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		if (count < 0 || count > GpsCoordinates.MAX_PASTE) {
			throw new DecoderException("Nombre de points GPS à créer invalide : " + count);
		}
		List<Draft> drafts = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			Draft draft = Draft.read(buf);
			if (draft.finite()) {
				drafts.add(draft);
			}
		}
		return new GpsPointCreatePayload(List.copyOf(drafts));
	}

	@Override
	public Type<GpsPointCreatePayload> type() {
		return TYPE;
	}
}
