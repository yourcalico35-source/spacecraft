package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.remote.camera.CameraRef;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.jspecify.annotations.Nullable;

/**
 * Client vers serveur (REMOTE_CONTROL_DESIGN, lot 6 ; complément D13) : demande de vue de caméra.
 * <ul>
 *   <li>{@link Op#LIST} : caméras visibles, locales et liées par antenne (lot 6B, réponse {@link CameraListPayload}) ;</li>
 *   <li>{@link Op#ENTER} : ouvrir la vue de la caméra {@code camera} ({@link CameraRef}) ;</li>
 *   <li>{@link Op#NEXT}, {@link Op#PREV} : caméra suivante, précédente de la construction du poste ou du drone (la première, la
 *       dernière sans vue ouverte ; après la dernière, avant la première : retour à la vue normale) ;</li>
 *   <li>{@link Op#EXIT} : retour à la vue normale ;</li>
 *   <li>{@link Op#LOCK} : verrouiller ce que vise la caméra ouverte (balayage de toute sa charge) ;</li>
 *   <li>{@link Op#JOIN} (lot 6B) : « Joindre » la station hors zone dont l'antenne est désignée par {@code camera}
 *       ({@link CameraRef.World} : dimension et position monde de l'antenne), pour en lister les caméras une fois chargée.</li>
 * </ul>
 * Seules l'ouverture et la jointure désignent un bloc ({@code camera} null sinon : {@link Op#takesCamera}). Rien n'est cru : {@code CameraViews} vérifie toutes les conditions
 * et {@code RemoteServerHandlers} borne le débit.
 */
public record CameraViewRequestPayload(Op op, @Nullable CameraRef camera) implements CustomPacketPayload {
	public static final Type<CameraViewRequestPayload> TYPE = new Type<>(SpaceCraft.id("camera_view_request"));
	public static final StreamCodec<RegistryFriendlyByteBuf, CameraViewRequestPayload> CODEC = CustomPacketPayload.codec(
		CameraViewRequestPayload::write, CameraViewRequestPayload::read);

	/** Opérations, dans l'ordre du réseau (octet) : ne pas changer l'ordre, seulement ajouter à la fin. */
	public enum Op {
		LIST, ENTER, NEXT, PREV, EXIT, LOCK, JOIN;

		private static final Op[] VALUES = values();

		/** L'opération désigne-t-elle un bloc (caméra à ouvrir, antenne de la station à joindre) ? */
		public boolean takesCamera() {
			return this == ENTER || this == JOIN;
		}
	}

	public CameraViewRequestPayload {
		if (op.takesCamera() && camera == null) {
			throw new IllegalArgumentException(op + " sans désignation");
		}
		if (!op.takesCamera()) {
			camera = null;
		}
	}

	public static CameraViewRequestPayload of(Op op) {
		return new CameraViewRequestPayload(op, null);
	}

	public static CameraViewRequestPayload enter(CameraRef camera) {
		return new CameraViewRequestPayload(Op.ENTER, camera);
	}

	/** JOIN : station hors zone désignée par son antenne. */
	public static CameraViewRequestPayload join(CameraRef antenna) {
		return new CameraViewRequestPayload(Op.JOIN, antenna);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeByte(op.ordinal());
		if (op.takesCamera()) {
			CameraRef.write(buf, camera);
		}
	}

	private static CameraViewRequestPayload read(RegistryFriendlyByteBuf buf) {
		int ordinal = buf.readUnsignedByte();
		if (ordinal >= Op.VALUES.length) {
			throw new DecoderException("Opération de vue de caméra inconnue : " + ordinal);
		}
		Op op = Op.VALUES[ordinal];
		return op.takesCamera() ? new CameraViewRequestPayload(op, CameraRef.read(buf)) : of(op);
	}

	@Override
	public Type<CameraViewRequestPayload> type() {
		return TYPE;
	}
}
