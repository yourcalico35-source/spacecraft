package com.spacecraft.combat;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Anticipation et guidage des missiles de la tourelle lance-missiles (P9_DESIGN §8.13), purs.
 * <ul>
 *   <li><b>Profil de vitesse</b> ({@link #distance}) : celui de {@link MissileEntity#tick} en ligne droite, au tick près — à chaque
 *       tick, la vitesse croît de {@code accel · dt} jusqu'au plafond (la vitesse de départ si elle est plus grande), puis le
 *       missile avance de sa nouvelle vitesse pendant {@code dt} ; entre deux ticks, interpolation linéaire. Un missile lancé à
 *       50 m/s parcourt 66,25 m pendant ses 10 premiers ticks (65, 80… 200 m/s), puis 200 m/s : 2 000 m en 10,17 s.</li>
 *   <li><b>Interception</b> ({@link #interceptTime}) : plus petit {@code t > 0} tel que {@code |P + V·t| = D(t)}, {@code P} et
 *       {@code V} étant la position et la vitesse de la cible relatives au missile. En croisière, {@code D(t) = c·t + k} : racine
 *       d'une équation du second degré ; si la cible est atteinte pendant l'accélération (9 ticks, moins de 57 m pour le missile
 *       de la tourelle), dichotomie. Une cible plus rapide que le missile qui le fuit n'a pas de solution.</li>
 *   <li><b>Visée de la tourelle</b> ({@link #aimPoint}) : point d'interception depuis la bouche, vitesse du tireur retranchée
 *       (le missile en hérite), comme {@link TurretAim#intercept} pour les balles mais avec le profil du missile.</li>
 *   <li><b>Guidage</b> ({@link #steer}) : la vitesse tourne vers le point d'interception d'au plus un angle par tick, sa norme
 *       est gardée.</li>
 * </ul>
 */
public final class MissileGuidance {
	/** Durée d'un tick (s). */
	public static final double TICK = 0.05;
	private static final int BISECTIONS = 32;

	private MissileGuidance() {
	}

	/** Ticks d'accélération avant le plafond (0 : déjà au plafond, ou sans accélération). */
	private static int accelerationTicks(double speed, double accel, double top) {
		if (!(accel > 0.0) || speed >= top) {
			return 0;
		}
		return (int) Math.min(1_000_000.0, Math.ceil((top - speed) / (accel * TICK) - 1.0e-9));
	}

	/** Distance parcourue en {@code n} ticks entiers pendant l'accélération ({@code n < accelerationTicks}). */
	private static double acceleratedDistance(int n, double speed, double accel) {
		return TICK * (n * speed + accel * TICK * n * (n + 1) / 2.0);
	}

	/**
	 * Distance (m) parcourue en ligne droite en {@code t} s par un missile qui va maintenant à {@code speed} m/s et accélère de
	 * {@code accel} m/s² jusqu'à {@code max(cap, speed)} m/s : intégration de {@link MissileEntity#tick} (exacte aux ticks entiers,
	 * linéaire entre deux).
	 */
	public static double distance(double t, double speed, double accel, double cap) {
		if (!(t > 0.0)) {
			return 0.0;
		}
		double top = Math.max(cap, speed);
		int m = accelerationTicks(speed, accel, top);
		double ticks = t / TICK;
		if (m <= 1 || ticks >= m - 1) {
			// Croisière : les m − 1 premiers ticks accélèrent, tous les suivants vont au plafond.
			int before = Math.max(0, m - 1);
			return acceleratedDistance(before, speed, accel) + top * (t - before * TICK);
		}
		int n = (int) Math.floor(ticks);
		double next = speed + accel * TICK * (n + 1);
		return acceleratedDistance(n, speed, accel) + (ticks - n) * TICK * next;
	}

	/** Écart {@code D(t) − |P + V·t|} : négatif tant que le missile n'a pas rejoint le point où sera la cible. */
	private static double gap(double t, Vec3 relative, Vec3 velocity, double speed, double accel, double cap) {
		double x = relative.x + velocity.x * t;
		double y = relative.y + velocity.y * t;
		double z = relative.z + velocity.z * t;
		return distance(t, speed, accel, cap) - Math.sqrt(x * x + y * y + z * z);
	}

	/**
	 * Temps d'interception (s) d'une cible en mouvement uniforme, à {@code relative} du missile et à {@code relativeVelocity}
	 * (m/s) par rapport à son départ, par un missile qui va à {@code speed} m/s et accélère de {@code accel} jusqu'à
	 * {@code max(cap, speed)} ; NaN sans solution avant {@code maxTime} s.
	 */
	public static double interceptTime(Vec3 relative, Vec3 relativeVelocity, double speed, double accel, double cap, double maxTime) {
		double p2 = relative.lengthSqr();
		if (p2 < 1.0e-12) {
			return 0.0;
		}
		double top = Math.max(cap, speed);
		if (!(top > 0.0) || !(maxTime > 0.0)) {
			return Double.NaN;
		}
		// Croisière : D(t) = top·t + k dès que t ≥ cruise (les m − 1 premiers ticks accélèrent).
		double cruise = Math.max(0, accelerationTicks(speed, accel, top) - 1) * TICK;
		if (cruise > 0.0 && gap(Math.min(cruise, maxTime), relative, relativeVelocity, speed, accel, cap) >= 0.0) {
			// Rejointe pendant l'accélération : D(0) − |P| < 0 ≤ D(cruise) − |P + V·cruise|.
			double lo = 0.0;
			double hi = Math.min(cruise, maxTime);
			for (int i = 0; i < BISECTIONS; i++) {
				double mid = 0.5 * (lo + hi);
				if (gap(mid, relative, relativeVelocity, speed, accel, cap) >= 0.0) {
					hi = mid;
				} else {
					lo = mid;
				}
			}
			return hi;
		}
		if (cruise >= maxTime) {
			return Double.NaN;
		}
		double k = distance(cruise, speed, accel, cap) - top * cruise;
		// |P + V·t|² = (top·t + k)² : (V² − top²)·t² + 2(P·V − top·k)·t + (P² − k²) = 0, plus petite racine t ≥ cruise.
		double a = relativeVelocity.lengthSqr() - top * top;
		double b = 2.0 * (relative.dot(relativeVelocity) - top * k);
		double c = p2 - k * k;
		double best = Double.NaN;
		if (Math.abs(a) < 1.0e-9) {
			if (Math.abs(b) > 1.0e-12) {
				best = accept(-c / b, cruise, top, k, maxTime);
			}
		} else {
			double disc = b * b - 4.0 * a * c;
			if (disc >= 0.0) {
				double sqrt = Math.sqrt(disc);
				double r1 = (-b - sqrt) / (2.0 * a);
				double r2 = (-b + sqrt) / (2.0 * a);
				double low = accept(Math.min(r1, r2), cruise, top, k, maxTime);
				best = Double.isNaN(low) ? accept(Math.max(r1, r2), cruise, top, k, maxTime) : low;
			}
		}
		return best;
	}

	/** Racine retenue si elle tombe dans la croisière, avant {@code maxTime}, à une distance positive ; NaN sinon. */
	private static double accept(double t, double cruise, double top, double k, double maxTime) {
		return Double.isFinite(t) && t >= cruise - 1.0e-9 && t <= maxTime && top * t + k >= -1.0e-9 ? Math.max(t, cruise) : Double.NaN;
	}

	/**
	 * Point à viser (monde) pour qu'un missile tiré de {@code from} rejoigne une cible en mouvement uniforme : le tireur va à
	 * {@code fromVelocity} (le missile en hérite), la cible est en {@code target} à {@code targetVelocity} (m/s), le missile part à
	 * {@code speed} relatifs et accélère de {@code accel} jusqu'à {@code cap}. Sans solution avant {@code maxTime} s (cible qui
	 * fuit plus vite que le missile) : anticipation à la vitesse de croisière ({@link TurretAim#lead}).
	 */
	public static Vec3 aimPoint(Vec3 from, Vec3 fromVelocity, Vec3 target, Vec3 targetVelocity, double speed, double accel, double cap,
		double maxTime) {
		Vec3 relativeVelocity = targetVelocity.subtract(fromVelocity);
		return target.add(relativeVelocity.scale(aimTime(from, relativeVelocity, target, speed, accel, cap, maxTime)));
	}

	/** Temps de vol (s) de {@link #aimPoint}, la cible allant à {@code relativeVelocity} par rapport au tireur. */
	static double aimTime(Vec3 from, Vec3 relativeVelocity, Vec3 target, double speed, double accel, double cap, double maxTime) {
		double t = interceptTime(target.subtract(from), relativeVelocity, speed, accel, cap, maxTime);
		return Double.isNaN(t) ? TurretAim.leadTime(from, relativeVelocity, target, Math.max(cap, speed), 4) : t;
	}

	/**
	 * Vitesse {@code velocity} tournée vers la direction {@code desired} d'au plus {@code maxAngle} rad, norme gardée ; rendue
	 * telle quelle si l'une des deux est nulle ou si elles sont opposées.
	 */
	public static Vec3 steer(Vec3 velocity, Vec3 desired, double maxAngle) {
		double speed = velocity.length();
		double length = desired.length();
		if (speed < 1.0e-12 || length < 1.0e-12) {
			return velocity;
		}
		Vec3 u = velocity.scale(1.0 / speed);
		Vec3 d = desired.scale(1.0 / length);
		double cos = Mth.clamp(u.dot(d), -1.0, 1.0);
		if (Math.acos(cos) <= maxAngle) {
			return d.scale(speed);
		}
		Vec3 w = d.subtract(u.scale(cos));
		double wl = w.length();
		if (wl < 1.0e-12) {
			return velocity;
		}
		return u.scale(Math.cos(maxAngle)).add(w.scale(Math.sin(maxAngle) / wl)).scale(speed);
	}
}
