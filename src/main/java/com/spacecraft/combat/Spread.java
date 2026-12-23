package com.spacecraft.combat;

import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * Dispersion des tirs (P9_DESIGN §8.2) : direction tirée uniformément dans un cône de demi-angle donné autour de l'axe, avec
 * l'aléatoire du niveau (déterministe à graine égale). Pure.
 */
public final class Spread {
	private Spread() {
	}

	/** Direction unitaire dans le cône de demi-angle {@code halfAngle} (radians) autour de {@code axis} (non nul). */
	public static Vec3 disperse(Vec3 axis, double halfAngle, RandomSource random) {
		Vec3 dir = axis.normalize();
		if (!(halfAngle > 0.0)) {
			return dir;
		}
		// Uniforme sur la calotte : cos θ uniforme entre cos(demi-angle) et 1.
		double cosMax = Math.cos(halfAngle);
		double cos = 1.0 - random.nextDouble() * (1.0 - cosMax);
		double sin = Math.sqrt(Math.max(0.0, 1.0 - cos * cos));
		double phi = random.nextDouble() * Math.PI * 2.0;
		Vec3 a = Math.abs(dir.y) < 0.9 ? new Vec3(0.0, 1.0, 0.0) : new Vec3(1.0, 0.0, 0.0);
		Vec3 u = dir.cross(a).normalize();
		Vec3 v = dir.cross(u);
		return dir.scale(cos).add(u.scale(sin * Math.cos(phi))).add(v.scale(sin * Math.sin(phi))).normalize();
	}
}
