package com.spacecraft.client.ship;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import org.joml.Quaterniond;

/**
 * Regard libre du joueur local assis à un poste sans être aux commandes (passager) : la souris ne pilote rien, elle
 * tourne le regard dans le repère du siège (lacet libre, tangage borné à ±90°), comme la tête d'un joueur. Remis à zéro
 * quand le poste, le vaisseau ou le rôle change (un passager qui devient pilote regarde droit devant). Thread client.
 */
public final class PassengerLook {
	/** Même échelle que {@code Entity#turn} : un déplacement de souris en degrés de rotation de tête. */
	private static final float TURN_SCALE = 0.15F;

	private static int shipId = -1;
	private static long seatKey;
	private static float yaw;
	private static float pitch;

	private PassengerLook() {
	}

	/** Souris (mixin M6, arguments de {@code LocalPlayer#turn}). */
	public static void turn(double xo, double yo) {
		yaw = Mth.wrapDegrees(yaw + (float) xo * TURN_SCALE);
		pitch = Mth.clamp(pitch + (float) yo * TURN_SCALE, -90.0F, 90.0F);
	}

	/** Suit le poste occupé : un autre poste, un autre vaisseau ou le passage aux commandes remettent le regard droit devant. */
	static void track(int ship, BlockPos seat, boolean controlling) {
		long key = seat.asLong();
		if (controlling || ship != shipId || key != seatKey) {
			shipId = controlling ? -1 : ship;
			seatKey = key;
			yaw = 0.0F;
			pitch = 0.0F;
		}
	}

	/**
	 * Rotation du regard dans le repère du siège (avant {@code −Z}) : lacet vers la droite pour un lacet positif, regard
	 * vers le bas pour un tangage positif, comme {@code Camera#setRotation}.
	 */
	static Quaterniond rotation(Quaterniond dest) {
		return dest.rotationYXZ(-Math.toRadians(yaw), -Math.toRadians(pitch), 0.0);
	}

	public static float yaw() {
		return yaw;
	}

	public static float pitch() {
		return pitch;
	}

	/** Oubli (changement de niveau, déconnexion). */
	public static void clear() {
		shipId = -1;
		seatKey = 0L;
		yaw = 0.0F;
		pitch = 0.0F;
	}
}
