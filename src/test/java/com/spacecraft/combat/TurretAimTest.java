package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Visée des tourelles (P9_DESIGN §8.5) : repère de la monture direct pour les six poses ; angles ↔ direction ; rotation
 * bornée par le plus court chemin et tangage limité ; anticipation d'une cible à 4 m/s, et d'une cible depuis un tireur
 * embarqué sur un vaisseau à 50 m/s (compensation du mouvement du tireur : la balle hérite de la vitesse de la bouche).
 */
class TurretAimTest {
	private static final double EPS = 1.0e-9;
	/** Butée basse d'une tourelle d'une case. */
	private static final double MIN_PITCH = Math.toRadians(-10.0);

	@Test
	void mountFrameIsDirect() {
		for (Direction mount : Direction.values()) {
			TurretAim.Frame frame = TurretAim.Frame.of(mount);
			assertEquals(1.0, frame.up().length(), EPS);
			assertEquals(1.0, frame.forward().length(), EPS);
			assertEquals(1.0, frame.right().length(), EPS);
			assertEquals(0.0, frame.up().dot(frame.forward()), EPS, mount + " : up ⟂ forward");
			assertEquals(0.0, frame.up().dot(frame.right()), EPS);
			// Base (right, up, −forward) directe : right × up = −forward.
			Vec3 cross = frame.right().cross(frame.up());
			assertEquals(0.0, cross.add(frame.forward()).length(), EPS, mount + " : base directe");
		}
		TurretAim.Frame floor = TurretAim.Frame.of(Direction.UP);
		assertEquals(0.0, floor.forward().distanceTo(new Vec3(0, 0, -1)), EPS, "monture au sol : lacet nul vers le nord");
		assertEquals(0.0, floor.right().distanceTo(new Vec3(1, 0, 0)), EPS, "lacet positif vers l'est");
	}

	/**
	 * Roulis du socle (FACING_ROLL_DESIGN) : au roulis 0, exactement le repère d'avant (codé en dur) pour les six montures ; chaque
	 * roulis tourne le lacet nul d'un quart de tour autour de la monture, le repère reste direct et la monture inchangée.
	 */
	@Test
	void mountFrameTurnsWithTheRoll() {
		for (Direction mount : Direction.values()) {
			Vec3 legacyForward = mount.getAxis() == Direction.Axis.Y ? new Vec3(0.0, 0.0, -1.0) : new Vec3(0.0, 1.0, 0.0);
			TurretAim.Frame zero = TurretAim.Frame.of(mount, 0);
			assertEquals(TurretAim.Frame.of(mount), zero, "roulis 0 = surcharge sans roulis, " + mount);
			assertEquals(0.0, zero.forward().distanceTo(legacyForward), EPS, "lacet nul d'avant le roulis, " + mount);
			assertEquals(0.0, zero.right().distanceTo(legacyForward.cross(mount.getUnitVec3())), EPS, "droite d'avant le roulis, " + mount);
			com.spacecraft.ship.math.AxisRotation turn = com.spacecraft.ship.math.AxisRotation.quarterTurn(mount);
			for (int roll = 0; roll < 4; roll++) {
				TurretAim.Frame frame = TurretAim.Frame.of(mount, roll);
				TurretAim.Frame next = TurretAim.Frame.of(mount, roll + 1);
				assertEquals(0.0, frame.up().distanceTo(mount.getUnitVec3()), EPS, "monture inchangée");
				assertEquals(0.0, frame.up().dot(frame.forward()), EPS, mount + " roulis " + roll + " : up ⟂ forward");
				assertEquals(0.0, frame.right().cross(frame.up()).add(frame.forward()).length(), EPS, mount + " roulis " + roll + " : base directe");
				Direction forward = Direction.getApproximateNearest(frame.forward().x, frame.forward().y, frame.forward().z);
				assertEquals(turn.apply(forward).getUnitVec3(), next.forward(), "quart de tour par roulis, " + mount + " roulis " + roll);
			}
			assertEquals(-1.0, TurretAim.Frame.of(mount, 2).forward().dot(zero.forward()), EPS, "roulis 2 : lacet nul retourné, " + mount);
		}
	}

	@Test
	void anglesRoundTrip() {
		for (Direction mount : Direction.values()) {
			TurretAim.Frame frame = TurretAim.Frame.of(mount);
			for (double yaw = -3.0; yaw <= 3.0; yaw += 0.37) {
				for (double pitch = -1.02; pitch <= 1.5; pitch += 0.21) {
					TurretAim.Angles angles = new TurretAim.Angles(yaw, pitch);
					Vec3 dir = TurretAim.directionOf(frame, angles);
					assertEquals(1.0, dir.length(), 1.0e-9);
					TurretAim.Angles back = TurretAim.anglesOf(frame, dir);
					assertEquals(yaw, back.yaw(), 1.0e-9, mount + " lacet");
					assertEquals(pitch, back.pitch(), 1.0e-9, mount + " tangage");
				}
			}
		}
	}

	@Test
	void stepIsBoundedAndTakesShortestPath() {
		TurretAim.Angles current = new TurretAim.Angles(Math.toRadians(170), 0.0);
		TurretAim.Angles target = new TurretAim.Angles(Math.toRadians(-170), Math.toRadians(120));
		TurretAim.Angles next = TurretAim.step(current, target, 0.1, MIN_PITCH);
		// −170° est à 20° de +170° en passant par ±180° : le lacet augmente.
		assertTrue(TurretAim.wrap(next.yaw() - current.yaw()) > 0.0, "plus court chemin");
		assertEquals(0.1, Math.abs(TurretAim.wrap(next.yaw() - current.yaw())), 1.0e-12, "pas borné");
		assertEquals(0.1, next.pitch(), 1.0e-12);
		TurretAim.Angles angles = current;
		for (int i = 0; i < 40; i++) {
			angles = TurretAim.step(angles, target, 0.1, MIN_PITCH);
		}
		assertEquals(Math.toRadians(-170), angles.yaw(), 1.0e-9, "lacet atteint");
		assertEquals(TurretAim.MAX_PITCH, angles.pitch(), 1.0e-9, "tangage borné à +90°");
		TurretAim.Angles down = new TurretAim.Angles(0, -1.2);
		for (double lowest : new double[] {MIN_PITCH, Math.toRadians(-43.0), Math.toRadians(-58.0)}) {
			assertEquals(lowest, TurretAim.clamp(down, lowest).pitch(), EPS, "tangage borné à la butée basse");
			assertEquals(lowest, TurretAim.step(new TurretAim.Angles(0, lowest + 0.05), down, 0.1, lowest).pitch(), EPS, "la butée arrête la rotation");
		}
	}

	@Test
	void leadHitsTargetAtFourMetresPerSecond() {
		Vec3 shooter = new Vec3(0.5, 2.0, 0.5);
		Vec3 target = new Vec3(30.0, 1.0, 10.0);
		Vec3 targetVelocity = new Vec3(0.0, 0.0, 4.0);
		double speed = 400.0;
		Vec3 aim = TurretAim.lead(shooter, Vec3.ZERO, target, targetVelocity, speed, 2);
		assertTrue(missDistance(shooter, Vec3.ZERO, aim, speed, target, targetVelocity) < 1.0e-3, "cible touchée");
		Vec3 naive = TurretAim.lead(shooter, Vec3.ZERO, target, targetVelocity, speed, 0);
		assertTrue(aim.distanceTo(target) > 0.1, "point visé en avant de la cible");
		assertTrue(naive.distanceTo(aim) < 0.05, "une itération suffit presque");
		Vec3 exact = TurretAim.intercept(shooter, Vec3.ZERO, target, targetVelocity, speed);
		assertTrue(missDistance(shooter, Vec3.ZERO, exact, speed, target, targetVelocity) < 1.0e-6, "interception exacte");
		// Cible qui fuit plus vite que la balle : pas de solution, repli sur l'anticipation itérée (direction finie).
		Vec3 fleeing = TurretAim.intercept(shooter, Vec3.ZERO, target, target.subtract(shooter).normalize().scale(500.0), speed);
		assertTrue(Double.isFinite(fleeing.x) && Double.isFinite(fleeing.y) && Double.isFinite(fleeing.z), "repli fini");
	}

	@Test
	void leadCompensatesShooterMotion() {
		// Tourelle à bord d'un vaisseau à 50 m/s vers l'est, cible immobile au nord-est, puis cible en mouvement.
		Vec3 shooter = new Vec3(0.0, 64.0, 0.0);
		Vec3 shooterVelocity = new Vec3(50.0, 0.0, 0.0);
		Vec3 target = new Vec3(40.0, 70.0, -60.0);
		double speed = 400.0;
		for (Vec3 targetVelocity : new Vec3[] {Vec3.ZERO, new Vec3(0.0, 0.0, 4.0), new Vec3(-30.0, 0.0, 10.0)}) {
			Vec3 aim = TurretAim.lead(shooter, shooterVelocity, target, targetVelocity, speed, 4);
			double miss = missDistance(shooter, shooterVelocity, aim, speed, target, targetVelocity);
			assertTrue(miss < 0.01, "cible touchée malgré le mouvement du tireur, écart " + miss);
			// Solution exacte (celle de la tourelle) : au millimètre près, même à 80 m/s de vitesse relative.
			Vec3 exact = TurretAim.intercept(shooter, shooterVelocity, target, targetVelocity, speed);
			assertTrue(missDistance(shooter, shooterVelocity, exact, speed, target, targetVelocity) < 1.0e-6, "interception exacte");
			// Sans compensation (on vise la cible comme si le tireur était immobile), la balle passe à côté.
			Vec3 uncompensated = TurretAim.lead(shooter, Vec3.ZERO, target, targetVelocity, speed, 4);
			assertTrue(missDistance(shooter, shooterVelocity, uncompensated, speed, target, targetVelocity) > 1.0,
				"sans compensation : manqué");
		}
	}

	/** Distance minimale entre la balle (bouche à {@code shooterVelocity} + direction visée × v) et la cible. */
	private static double missDistance(Vec3 shooter, Vec3 shooterVelocity, Vec3 aim, double speed, Vec3 target, Vec3 targetVelocity) {
		Vec3 bulletVelocity = shooterVelocity.add(aim.subtract(shooter).normalize().scale(speed));
		// Approche minimale exacte : r(t) = r0 + dv·t, minimum en t* = −r0·dv / |dv|² (t ≥ 0).
		Vec3 r0 = shooter.subtract(target);
		Vec3 dv = bulletVelocity.subtract(targetVelocity);
		double t = Math.max(0.0, -r0.dot(dv) / dv.lengthSqr());
		return r0.add(dv.scale(t)).length();
	}
}
