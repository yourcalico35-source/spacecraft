package com.spacecraft.projectile;

import net.minecraft.world.phys.Vec3;

/**
 * Orientation d'une flèche (ou d'un trident) au sens vanilla, pure (docs/PROJECTILES_DESIGN.md §4) : {@code AbstractArrow#tick}
 * pose {@code yRot = atan2(d.x, d.z)} et {@code xRot = atan2(d.y, √(d.x² + d.z²))} (degrés) pour une direction de vol {@code d}.
 * Ce n'est pas la convention du regard ({@code AttachFrames#yawOf} : {@code atan2(−x, z)}, tangage opposé).
 *
 * <p>Une flèche plantée dans un vaisseau garde sa direction locale ; ses angles locaux (même convention) passent dans
 * {@code EntityShipAttachPayload} (drapeau {@code STUCK}) et le client en tire les angles monde à la pose qu'il voit.
 */
public final class StuckOrientation {
	private StuckOrientation() {
	}

	/** Lacet d'une flèche de direction {@code d} (degrés). */
	public static float yaw(Vec3 d) {
		return (float) Math.toDegrees(Math.atan2(d.x, d.z));
	}

	/** Tangage d'une flèche de direction {@code d} (degrés, positif vers le haut). */
	public static float pitch(Vec3 d) {
		return (float) Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
	}

	/** Direction unitaire d'une flèche de lacet {@code yaw} et de tangage {@code pitch} (degrés), réciproque de {@link #yaw}/{@link #pitch}. */
	public static Vec3 direction(float yaw, float pitch) {
		double y = Math.toRadians(yaw);
		double p = Math.toRadians(pitch);
		double horizontal = Math.cos(p);
		return new Vec3(Math.sin(y) * horizontal, Math.sin(p), Math.cos(y) * horizontal);
	}
}
