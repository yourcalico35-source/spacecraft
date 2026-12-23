package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.definition.BlockDefinitions;
import java.util.Locale;
import java.util.function.DoubleFunction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Anticipation et guidage des missiles de la tourelle lance-missiles (P9_DESIGN §8.13), purs :
 * <ul>
 *   <li>profil de vitesse : {@link MissileGuidance#distance} rend exactement la distance de l'intégration tick par tick de
 *       {@code MissileEntity#tick} (65, 80… 200 m/s : 66,25 m en 10 ticks ; 2 000 m en 10,17 s) ;</li>
 *   <li>interception : le missile qui part vers le point visé ({@link MissileGuidance#aimPoint}) est au point d'interception au
 *       temps prévu, pour une cible fixe, en travers, qui s'approche, très proche (pendant l'accélération), et depuis un tireur
 *       en mouvement ; une cible plus rapide qui fuit n'a pas de solution ;</li>
 *   <li>guidage borné : {@link MissileGuidance#steer} tourne d'au plus l'angle donné et garde la norme ;</li>
 *   <li>précision simulée (mêmes pas que {@code MissileEntity#tick}, dispersion de 0,2°, cible de 3 × 3 × 3 m) : non guidé, le
 *       taux de coups au but s'effondre avec la distance (dispersion) et contre une cible qui manœuvre ; guidé à 6°/s, tous
 *       touchent à 500, 1 000 et 2 000 m, cible fixe, en travers à 10 et 20 m/s, qui accélère de 3 m/s² ou qui zigzague.</li>
 * </ul>
 */
class MissileGuidanceTest {
	private static final BlockDefinitions.WeaponDefinition DEF = BlockDefinitions.MISSILE_TURRET;
	private static final double TICK = MissileGuidance.TICK;

	/** Distance parcourue par l'intégration de {@code MissileEntity#tick} (accélérer, puis avancer) en {@code ticks} ticks. */
	private static double simulated(int ticks, double speed) {
		double cap = Math.max(DEF.maxSpeed(), speed);
		double s = speed;
		double d = 0.0;
		for (int i = 0; i < ticks; i++) {
			s = Math.min(cap, s + DEF.accel() * TICK);
			d += s * TICK;
		}
		return d;
	}

	@Test
	void distanceMatchesTickIntegration() {
		for (double speed : new double[] {50.0, 120.0, 199.0, 200.0, 260.0}) {
			for (int ticks = 0; ticks <= 240; ticks++) {
				assertEquals(simulated(ticks, speed), MissileGuidance.distance(ticks * TICK, speed, DEF.accel(), DEF.maxSpeed()), 1.0e-9,
					"départ à " + speed + " m/s, " + ticks + " ticks");
			}
		}
		assertEquals(66.25, MissileGuidance.distance(0.5, 50.0, DEF.accel(), DEF.maxSpeed()), 1.0e-9, "10 premiers ticks");
		double t = MissileGuidance.interceptTime(new Vec3(2000.0, 0.0, 0.0), Vec3.ZERO, 50.0, DEF.accel(), DEF.maxSpeed(), 60.0);
		assertEquals(10.16875, t, 1.0e-9, "2 000 m");
		// Entre deux ticks : linéaire.
		double a = MissileGuidance.distance(0.20, 50.0, DEF.accel(), DEF.maxSpeed());
		double b = MissileGuidance.distance(0.25, 50.0, DEF.accel(), DEF.maxSpeed());
		assertEquals((a + b) / 2.0, MissileGuidance.distance(0.225, 50.0, DEF.accel(), DEF.maxSpeed()), 1.0e-9);
	}

	/** Le missile tiré vers le point visé y est au temps d'interception, comme la cible. */
	private static void assertIntercepts(Vec3 from, Vec3 fromVelocity, Vec3 target, Vec3 targetVelocity, String label) {
		Vec3 aim = MissileGuidance.aimPoint(from, fromVelocity, target, targetVelocity, DEF.muzzleSpeed(), DEF.accel(), DEF.maxSpeed(), 60.0);
		Vec3 relativeVelocity = targetVelocity.subtract(fromVelocity);
		double t = MissileGuidance.interceptTime(target.subtract(from), relativeVelocity, DEF.muzzleSpeed(), DEF.accel(), DEF.maxSpeed(), 60.0);
		assertTrue(t > 0.0, label + " : solution");
		// Dans le repère du tireur, le missile file en ligne droite vers le point visé selon son profil.
		Vec3 missile = from.add(aim.subtract(from).normalize().scale(MissileGuidance.distance(t, DEF.muzzleSpeed(), DEF.accel(), DEF.maxSpeed())));
		Vec3 where = target.add(relativeVelocity.scale(t));
		assertEquals(0.0, missile.distanceTo(where), 1.0e-6, label + " : rendez-vous");
		assertEquals(0.0, aim.distanceTo(where), 1.0e-6, label + " : point visé");
	}

	@Test
	void aimPointIsAnExactInterception() {
		Vec3 origin = new Vec3(10.0, 64.0, -5.0);
		assertIntercepts(origin, Vec3.ZERO, origin.add(2000.0, 0.0, 0.0), Vec3.ZERO, "fixe à 2 000 m");
		assertIntercepts(origin, Vec3.ZERO, origin.add(2000.0, 0.0, 0.0), new Vec3(0.0, 0.0, 20.0), "en travers à 20 m/s, 2 000 m");
		assertIntercepts(origin, Vec3.ZERO, origin.add(500.0, 30.0, 0.0), new Vec3(-60.0, 0.0, 15.0), "qui s'approche à 60 m/s");
		assertIntercepts(origin, Vec3.ZERO, origin.add(30.0, 0.0, 10.0), new Vec3(0.0, 5.0, 0.0), "à 32 m (pendant l'accélération)");
		assertIntercepts(origin, new Vec3(40.0, 0.0, 0.0), origin.add(1000.0, 0.0, 0.0), new Vec3(0.0, 0.0, 10.0), "tireur à 40 m/s");
		// En travers à 20 m/s, 10,17 s de vol : 203 m d'avance.
		Vec3 aim = MissileGuidance.aimPoint(Vec3.ZERO, Vec3.ZERO, new Vec3(2000.0, 0.0, 0.0), new Vec3(0.0, 0.0, 20.0), DEF.muzzleSpeed(),
			DEF.accel(), DEF.maxSpeed(), 60.0);
		assertTrue(aim.z > 200.0 && aim.z < 210.0, "avance : " + aim.z);
		// Cible plus rapide que le missile qui le fuit : pas de solution (repli sur l'anticipation à vitesse de croisière).
		double none = MissileGuidance.interceptTime(new Vec3(500.0, 0.0, 0.0), new Vec3(250.0, 0.0, 0.0), 50.0, DEF.accel(), DEF.maxSpeed(), 60.0);
		assertTrue(Double.isNaN(none), "fuite plus rapide : " + none);
		assertEquals(0.0, MissileGuidance.interceptTime(Vec3.ZERO, Vec3.ZERO, 50.0, DEF.accel(), DEF.maxSpeed(), 60.0));
	}

	@Test
	void steerTurnsAtMostTheGivenAngle() {
		Vec3 velocity = new Vec3(10.0, 0.0, 0.0);
		double max = Math.toRadians(0.3);
		Vec3 turned = MissileGuidance.steer(velocity, new Vec3(0.0, 1.0, 1.0), max);
		assertEquals(10.0, turned.length(), 1.0e-9, "norme gardée");
		assertEquals(max, TurretAim.angleBetween(velocity, turned), 1.0e-7, "angle borné");
		Vec3 close = new Vec3(1.0, 0.001, 0.0);
		assertEquals(0.0, TurretAim.angleBetween(MissileGuidance.steer(velocity, close, max), close), 1.0e-6, "écart plus petit : rejoint");
		assertEquals(velocity, MissileGuidance.steer(velocity, Vec3.ZERO, max), "sans direction : inchangée");
	}

	// --- Précision simulée ---------------------------------------------------------------------------------------------

	/** Trajectoire d'une cible : position au temps t (s). */
	private record Motion(String name, DoubleFunction<Vec3> position) {
		Vec3 velocity(double t) {
			return position.apply(t).subtract(position.apply(t - TICK)).scale(1.0 / TICK);
		}
	}

	/**
	 * Un tir simulé comme {@code MissileEntity#tick} (guidage, accélération, pas ; balayage relatif simplifié contre une boîte de
	 * 3 m) depuis l'origine, visée {@link MissileGuidance#aimPoint} avec la vitesse de la cible au tir, dispersion de la
	 * définition ; vrai s'il touche avant la portée {@code range}.
	 */
	private static boolean shot(Motion target, double turnRate, double range, RandomSource random) {
		Vec3 start = target.position().apply(0.0);
		Vec3 aim = MissileGuidance.aimPoint(Vec3.ZERO, Vec3.ZERO, start, target.velocity(0.0), DEF.muzzleSpeed(), DEF.accel(), DEF.maxSpeed(), 30.0);
		Vec3 dir = Spread.disperse(aim, Math.toRadians(DEF.spreadDeg()), random);
		Vec3 velocity = dir.scale(DEF.muzzleSpeed() * TICK);
		double cap = Math.max(DEF.maxSpeed(), DEF.muzzleSpeed());
		Vec3 missile = Vec3.ZERO;
		double traveled = 0.0;
		boolean locked = turnRate > 0.0;
		for (int tick = 1; tick < 2000 && traveled < range; tick++) {
			double now = (tick - 1) * TICK;
			double speed = velocity.length() / TICK;
			if (locked) {
				Vec3 relative = target.position().apply(now).subtract(missile);
				Vec3 targetVelocity = target.velocity(now);
				double t = MissileGuidance.interceptTime(relative, targetVelocity, speed, DEF.accel(), cap, 60.0);
				Vec3 desired = Double.isNaN(t) ? relative : relative.add(targetVelocity.scale(t));
				if (TurretAim.angleBetween(velocity, desired) > BlockDefinitions.MISSILE_SEEKER_HALF_ANGLE) {
					locked = false;
				} else {
					velocity = MissileGuidance.steer(velocity, desired, turnRate * TICK);
				}
			}
			if (speed < cap) {
				velocity = velocity.scale(Math.min(cap, speed + DEF.accel() * TICK) / speed);
			}
			Vec3 next = missile.add(velocity);
			// Balayage relatif : segment vu de la cible (pose d'avant et d'après le pas).
			Vec3 from = missile.subtract(target.position().apply(now));
			Vec3 to = next.subtract(target.position().apply(now + TICK));
			if (new AABB(-1.5, -1.5, -1.5, 1.5, 1.5, 1.5).contains(to) || new AABB(-1.5, -1.5, -1.5, 1.5, 1.5, 1.5).clip(from, to).isPresent()) {
				return true;
			}
			traveled += velocity.length();
			missile = next;
		}
		return false;
	}

	private static double hitRate(Motion target, double turnRate, double range, int shots, RandomSource random) {
		int hits = 0;
		for (int i = 0; i < shots; i++) {
			if (shot(target, turnRate, range, random)) {
				hits++;
			}
		}
		return (double) hits / shots;
	}

	@Test
	void guidanceMakesLongRangeShotsUseful() {
		RandomSource random = RandomSource.create(11L);
		int shots = 200;
		StringBuilder table = new StringBuilder();
		for (double d : new double[] {500.0, 1000.0, 2000.0}) {
			Motion[] motions = {
				new Motion("fixe", t -> new Vec3(d, 0.0, 0.0)),
				new Motion("en travers à 10 m/s", t -> new Vec3(d, 10.0 * t - 50.0, 0.0)),
				new Motion("en travers à 20 m/s", t -> new Vec3(d, 20.0 * t - 100.0, 0.0)),
				new Motion("accélère de 3 m/s²", t -> new Vec3(d, 1.5 * t * t, 0.0)),
				new Motion("zigzag ±15 m, 8 s", t -> new Vec3(d, 15.0 * Math.sin(2.0 * Math.PI * t / 8.0), 0.0))};
			for (Motion motion : motions) {
				double unguided = hitRate(motion, 0.0, d + 50.0, shots, random);
				double guided = hitRate(motion, BlockDefinitions.MISSILE_GUIDANCE_TURN_RATE, d + 50.0, shots, random);
				table.append(String.format(Locale.ROOT, "%n  %4.0f m, %-22s non guidé %5.1f %%, guidé %5.1f %%", d, motion.name(), unguided * 100.0,
					guided * 100.0));
				assertEquals(1.0, guided, 1.0e-9, "guidé, " + d + " m, " + motion.name());
				if (d >= 1000.0 && !motion.name().equals("fixe") && !motion.name().startsWith("en travers")) {
					assertTrue(unguided < 0.1, "non guidé contre une cible qui manœuvre à " + d + " m : " + unguided);
				}
			}
		}
		System.out.println("[MissileGuidance] Coups au but simulés (" + shots + " tirs par cas, cible de 3 m, dispersion 0,2°) :" + table);
	}
}
