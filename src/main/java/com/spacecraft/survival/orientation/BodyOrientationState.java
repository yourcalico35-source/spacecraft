package com.spacecraft.survival.orientation;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Orientation du corps d'un joueur en vol libre vue par les autres (P6, point 7) : valeur de l'attachement de joueur
 * {@code spacecraft:body_orientation}, posée par le serveur, synchronisée à tous sauf au joueur lui-même, jamais persistante
 * (le roulis est perdu à la reconnexion). Fabric ne la rediffuse que si elle change ; le serveur ne la change qu'au-delà
 * d'un degré d'écart (≈ 30 octets, 20 par seconde au plus).
 *
 * @param frameShipId repère : −1 pour le monde, sinon l'identifiant du vaisseau auquel le joueur est attaché
 * @param x           quaternion du corps (convention de {@code Camera#setRotation}), normalisé, dans le repère
 * @param headPitch   tangage de la tête par rapport au corps (degrés)
 */
public record BodyOrientationState(int frameShipId, float x, float y, float z, float w, float headPitch) {
	public static final StreamCodec<ByteBuf, BodyOrientationState> STREAM_CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT.map(encoded -> encoded - 1, frame -> frame + 1), BodyOrientationState::frameShipId,
		ByteBufCodecs.FLOAT, BodyOrientationState::x,
		ByteBufCodecs.FLOAT, BodyOrientationState::y,
		ByteBufCodecs.FLOAT, BodyOrientationState::z,
		ByteBufCodecs.FLOAT, BodyOrientationState::w,
		ByteBufCodecs.FLOAT, BodyOrientationState::headPitch,
		BodyOrientationState::new);

	public static BodyOrientationState of(int frameShipId, Quaterniond body, double headPitch) {
		return new BodyOrientationState(frameShipId, (float) body.x, (float) body.y, (float) body.z, (float) body.w, (float) headPitch);
	}

	/** Quaternion validé (fini, norme plausible) et normalisé dans {@code dest}, ou null : valeur reçue à ignorer. */
	public @Nullable Quaterniond rotation(Quaterniond dest) {
		if (!Float.isFinite(headPitch)) {
			return null;
		}
		return BodyOrientation.sanitize(x, y, z, w, dest);
	}
}
