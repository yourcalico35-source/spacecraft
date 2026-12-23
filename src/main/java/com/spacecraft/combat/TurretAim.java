package com.spacecraft.combat;

import com.spacecraft.content.block.FacingRoll;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Visée d'une tourelle (P9_DESIGN §8.5), pure.
 * <ul>
 *   <li><b>Repère de la monture</b> ({@link Frame}) : {@code up} = face de pose du socle ; {@code forward} = direction du lacet
 *       nul (au roulis 0 du socle : nord pour une monture verticale, haut pour une monture murale ; tournée avec le roulis,
 *       FACING_ROLL_DESIGN) ; {@code right = forward × up}. Les angles sont pris dans ce repère, en coordonnées de grille : lacet
 *       autour de {@code up} (positif vers {@code right}), tangage au-dessus du plan de la monture.</li>
 *   <li><b>Anticipation</b> ({@link #intercept}, {@link #lead}) : la balle part de la bouche avec la vitesse de celle-ci plus
 *       {@code v} dans la direction visée ; elle rejoint la cible si l'on vise {@code cible + (v_cible − v_tireur)·t}, {@code t}
 *       étant le temps de vol : racine exacte d'une équation du second degré ({@link #intercept}, utilisée par la tourelle), ou
 *       itérations {@code t = |d|/v} ({@link #lead}, repli). Le mouvement propre du tireur (vaisseau en vol) est ainsi
 *       compensé.</li>
 *   <li><b>Rotation bornée</b> ({@link #step}) : lacet par le plus court chemin, tangage borné à [{@link #MIN_PITCH},
 *       {@link #MAX_PITCH}], au plus {@code maxStep} radians par axe et par tick.</li>
 * </ul>
 * Le rendu de la tête (client) utilise le même repère : modèle dont le canon regarde −Z, tourné de {@code R_y(−lacet)·R_x(tangage)}
 * dans la base (right, up, −forward).
 */
public final class TurretAim {
	/** Tangage minimal et maximal au-dessus du plan de la monture (rad) : −10° à +90°. */
	public static final double MIN_PITCH = Math.toRadians(-10.0);
	public static final double MAX_PITCH = Math.toRadians(90.0);

	private TurretAim() {
	}

	/** Repère de la monture en coordonnées de grille (vecteurs unitaires orthogonaux, base directe right, up, −forward). */
	public record Frame(Vec3 up, Vec3 forward, Vec3 right) {
		/** Repère d'un socle de monture {@code mount} au roulis 0 (celui d'avant le roulis). */
		public static Frame of(Direction mount) {
			return of(mount, 0);
		}

		/** Repère d'un socle de monture {@code mount} au roulis {@code roll} : lacet nul d'avant le roulis tourné du roulis. */
		public static Frame of(Direction mount, int roll) {
			Vec3 up = mount.getUnitVec3();
			Vec3 forward = FacingRoll.rolled(mount, roll, legacyForward(mount)).getUnitVec3();
			return new Frame(up, forward, forward.cross(up));
		}

		/** Lacet nul au roulis 0 : nord pour une monture verticale, haut pour une monture murale. */
		public static Direction legacyForward(Direction mount) {
			return mount.getAxis() == Direction.Axis.Y ? Direction.NORTH : Direction.UP;
		}
	}

	/** Lacet et tangage (rad). */
	public record Angles(double yaw, double pitch) {
		public static final Angles ZERO = new Angles(0.0, 0.0);
	}

	/** Angles de la direction {@code dir} (grille, non nulle) dans le repère de la monture. */
	public static Angles anglesOf(Frame frame, Vec3 dir) {
		Vec3 d = dir.normalize();
		double u = d.dot(frame.up());
		double f = d.dot(frame.forward());
		double r = d.dot(frame.right());
		return new Angles(Math.atan2(r, f), Math.asin(Mth.clamp(u, -1.0, 1.0)));
	}

	/** Direction (grille, unitaire) du canon pour ces angles. */
	public static Vec3 directionOf(Frame frame, Angles angles) {
		double cp = Math.cos(angles.pitch());
		return frame.forward().scale(cp * Math.cos(angles.yaw()))
			.add(frame.right().scale(cp * Math.sin(angles.yaw())))
			.add(frame.up().scale(Math.sin(angles.pitch())));
	}

	/** Tangage borné à [{@link #MIN_PITCH}, {@link #MAX_PITCH}], lacet ramené dans ]−π, π]. */
	public static Angles clamp(Angles angles) {
		return new Angles(wrap(angles.yaw()), Mth.clamp(angles.pitch(), MIN_PITCH, MAX_PITCH));
	}

	/** Un pas de rotation vers {@code target} (bornée), au plus {@code maxStep} radians par axe. */
	public static Angles step(Angles current, Angles target, double maxStep) {
		Angles wanted = clamp(target);
		double dYaw = wrap(wanted.yaw() - current.yaw());
		double yaw = current.yaw() + Mth.clamp(dYaw, -maxStep, maxStep);
		double pitch = current.pitch() + Mth.clamp(wanted.pitch() - current.pitch(), -maxStep, maxStep);
		return new Angles(wrap(yaw), Mth.clamp(pitch, MIN_PITCH, MAX_PITCH));
	}

	/** Angle (rad) entre deux directions non nulles. */
	public static double angleBetween(Vec3 a, Vec3 b) {
		double la = a.length();
		double lb = b.length();
		if (la < 1.0e-12 || lb < 1.0e-12) {
			return Math.PI;
		}
		return Math.acos(Mth.clamp(a.dot(b) / (la * lb), -1.0, 1.0));
	}

	/** Angle ramené dans ]−π, π]. */
	public static double wrap(double angle) {
		double a = angle % (Math.PI * 2.0);
		if (a > Math.PI) {
			a -= Math.PI * 2.0;
		} else if (a <= -Math.PI) {
			a += Math.PI * 2.0;
		}
		return a;
	}

	/**
	 * Point à viser (monde) pour toucher une cible en mouvement uniforme, depuis {@code shooter} qui se déplace à
	 * {@code shooterVelocity} (la balle hérite de cette vitesse), balle de vitesse relative {@code speed} (m/s). Vitesses en
	 * m/s ; {@code iterations} ≥ 1 (deux suffisent pour une cible lente devant la balle).
	 */
	public static Vec3 lead(Vec3 shooter, Vec3 shooterVelocity, Vec3 target, Vec3 targetVelocity, double speed, int iterations) {
		Vec3 relative = targetVelocity.subtract(shooterVelocity);
		double t = target.distanceTo(shooter) / speed;
		Vec3 aim = target;
		for (int i = 0; i < Math.max(1, iterations); i++) {
			aim = target.add(relative.scale(t));
			t = aim.distanceTo(shooter) / speed;
		}
		return aim;
	}

	/**
	 * Point à viser exact pour un mouvement rectiligne uniforme : plus petite racine positive de
	 * {@code |d + v_r·t| = v·t} ({@code d} : cible − tireur, {@code v_r} : vitesse relative), soit
	 * {@code (v_r² − v²)·t² + 2(d·v_r)·t + d² = 0}. Sans solution (cible qui fuit plus vite que la balle), repli sur
	 * {@link #lead} itéré.
	 */
	public static Vec3 intercept(Vec3 shooter, Vec3 shooterVelocity, Vec3 target, Vec3 targetVelocity, double speed) {
		Vec3 d = target.subtract(shooter);
		Vec3 relative = targetVelocity.subtract(shooterVelocity);
		double a = relative.lengthSqr() - speed * speed;
		double b = 2.0 * d.dot(relative);
		double c = d.lengthSqr();
		double t;
		if (Math.abs(a) < 1.0e-9) {
			t = Math.abs(b) < 1.0e-12 ? -1.0 : -c / b;
		} else {
			double disc = b * b - 4.0 * a * c;
			if (disc < 0.0) {
				t = -1.0;
			} else {
				double sqrt = Math.sqrt(disc);
				double t1 = (-b - sqrt) / (2.0 * a);
				double t2 = (-b + sqrt) / (2.0 * a);
				double low = Math.min(t1, t2);
				double high = Math.max(t1, t2);
				t = low > 0.0 ? low : high;
			}
		}
		if (!(t > 0.0) || !Double.isFinite(t)) {
			return lead(shooter, shooterVelocity, target, targetVelocity, speed, 4);
		}
		return target.add(relative.scale(t));
	}

	/** Temps de vol (s) jusqu'au point visé. */
	public static double flightTime(Vec3 shooter, Vec3 aim, double speed) {
		return aim.distanceTo(shooter) / speed;
	}
}
