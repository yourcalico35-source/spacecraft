package com.spacecraft.space.solar;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Direction du soleil (repère monde, unitaire) : {@code (−sin a, cos a, 0)}, où {@code a} est l'attribut
 * d'environnement {@code visual/sun_angle} (degrés, 0 à midi, 90 au coucher, le soleil se lève côté +X). Dans l'espace,
 * l'angle est fixe (320° : 50° au-dessus de l'horizon est), dans l'overworld il suit l'horloge du monde.
 */
public final class SunDirection {
	private SunDirection() {
	}

	public static Vec3 at(Level level, BlockPos pos) {
		return ofAngle(level.environmentAttributes().getValue(EnvironmentAttributes.SUN_ANGLE, pos));
	}

	/** Direction pour un angle {@code visual/sun_angle} en degrés. */
	public static Vec3 ofAngle(float degrees) {
		float angle = degrees * Mth.DEG_TO_RAD;
		return new Vec3(-Mth.sin(angle), Mth.cos(angle), 0.0);
	}
}
