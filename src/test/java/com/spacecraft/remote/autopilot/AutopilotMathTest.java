package com.spacecraft.remote.autopilot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.Direction;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Calculs du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) : vitesse visée, freinage, rotation visée. */
class AutopilotMathTest {
	private static final double EPS = 1.0e-9;

	private static double[] thrust(double east, double west, double up, double down, double south, double north) {
		double[] thrust = new double[6];
		thrust[Direction.EAST.ordinal()] = east;
		thrust[Direction.WEST.ordinal()] = west;
		thrust[Direction.UP.ordinal()] = up;
		thrust[Direction.DOWN.ordinal()] = down;
		thrust[Direction.SOUTH.ordinal()] = south;
		thrust[Direction.NORTH.ordinal()] = north;
		return thrust;
	}

	@Test
	void desiredSpeedBrakesBeforeTheGoal() {
		// Loin : la vitesse maximale.
		assertEquals(20.0, AutopilotMath.desiredSpeed(1000.0, 20.0, 5.0, 2.0, false), EPS);
		// Près : √(2·0,8·a·(d − r/2)).
		assertEquals(Math.sqrt(2.0 * 0.8 * 5.0 * 9.0), AutopilotMath.desiredSpeed(10.0, 20.0, 5.0, 2.0, false), EPS);
		// Au demi-rayon d'arrivée et en deçà : nulle.
		assertEquals(0.0, AutopilotMath.desiredSpeed(1.0, 20.0, 5.0, 2.0, false), EPS);
		assertEquals(0.0, AutopilotMath.desiredSpeed(0.5, 20.0, 5.0, 2.0, false), EPS);
		// Sans freinage disponible : nulle (le drone ne part pas vers un but qu'il ne saurait atteindre sans le dépasser).
		assertEquals(0.0, AutopilotMath.desiredSpeed(100.0, 20.0, 0.0, 2.0, false), EPS);
		// Éperon : la vitesse maximale jusqu'au bout.
		assertEquals(20.0, AutopilotMath.desiredSpeed(0.5, 20.0, 5.0, 2.0, true), EPS);
		assertEquals(0.0, AutopilotMath.desiredSpeed(100.0, 0.0, 5.0, 2.0, false), EPS);
	}

	@Test
	void plannedBrakingIsCapped() {
		// Freinage planifié borné (3 g) : un drone très puissant freine encore sur plusieurs ticks.
		assertEquals(0.8 * 5.0, AutopilotMath.plannedDeceleration(5.0), EPS);
		assertEquals(AutopilotMath.MAX_PLANNED_DECELERATION, AutopilotMath.plannedDeceleration(1000.0), EPS);
		assertEquals(Math.sqrt(2.0 * AutopilotMath.MAX_PLANNED_DECELERATION * 9.0), AutopilotMath.desiredSpeed(10.0, 50.0, 1000.0, 2.0, false),
			EPS);
	}

	@Test
	void desiredVelocityPointsAtTheGoal() {
		Vector3d velocity = AutopilotMath.desiredVelocity(new Vector3d(0, 0, 0), new Vector3d(), new Vector3d(0, 0, -1000), 20.0, 5.0, 2.0,
			false, new Vector3d());
		assertEquals(0.0, velocity.x, EPS);
		assertEquals(0.0, velocity.y, EPS);
		assertEquals(-20.0, velocity.z, EPS);
		assertEquals(0.0, AutopilotMath.desiredVelocity(new Vector3d(3, 4, 5), new Vector3d(), new Vector3d(3, 4, 5), 20.0, 5.0, 2.0, false,
			new Vector3d()).length(), EPS, "au but");
	}

	@Test
	void desiredVelocityLeadsTheBrakingByTheDampenerResponse() {
		// En phase de freinage, à la vitesse du profil vers le but : consigne en avance de τ·a (les amortisseurs la suivent avec un
		// retard τ), pour que le vaisseau freine à temps.
		double planned = AutopilotMath.plannedDeceleration(5.0);
		double profile = AutopilotMath.desiredSpeed(10.0, 20.0, 5.0, 2.0, false);
		Vector3d moving = new Vector3d(0, 0, -profile);
		Vector3d lead = AutopilotMath.desiredVelocity(new Vector3d(), moving, new Vector3d(0, 0, -10), 20.0, 5.0, 2.0, false, new Vector3d());
		assertEquals(-(profile - AutopilotMath.RESPONSE_TIME * planned), lead.z, 1.0e-9);
		// À l'arrêt, aucune avance : il part vers le but.
		Vector3d still = AutopilotMath.desiredVelocity(new Vector3d(), new Vector3d(), new Vector3d(0, 0, -10), 20.0, 5.0, 2.0, false,
			new Vector3d());
		assertEquals(-profile, still.z, 1.0e-9);
		// À mi-vitesse du profil, avance à moitié.
		Vector3d half = AutopilotMath.desiredVelocity(new Vector3d(), new Vector3d(0, 0, -profile / 2.0), new Vector3d(0, 0, -10), 20.0, 5.0,
			2.0, false, new Vector3d());
		assertEquals(-(profile - AutopilotMath.RESPONSE_TIME * planned / 2.0), half.z, 1.0e-9);
		// À vitesse maximale (hors freinage) ou avec éperon : aucune avance.
		Vector3d cruise = AutopilotMath.desiredVelocity(new Vector3d(), new Vector3d(0, 0, -20), new Vector3d(0, 0, -1000), 20.0, 5.0, 2.0,
			false, new Vector3d());
		assertEquals(-20.0, cruise.z, 1.0e-9);
		Vector3d ram = AutopilotMath.desiredVelocity(new Vector3d(), moving, new Vector3d(0, 0, -10), 20.0, 5.0, 2.0, true, new Vector3d());
		assertEquals(-20.0, ram.z, 1.0e-9);
	}

	@Test
	void followingTheDesiredVelocityStopsAtTheGoalWithoutOvershoot() {
		// Simulation 1D du régulateur des amortisseurs (τ, poussée bornée), 4 sous-pas par tick, consigne posée une fois par tick.
		for (double thrust : new double[] {2.0, 15.0, 59.0, 1000.0}) {
			for (double maxSpeed : new double[] {5.0, 20.0, 100.0}) {
				double x = 0.0;
				double v = 0.0;
				double overshoot = 0.0;
				int arrivedAt = -1;
				double dt = 0.05 / 4;
				for (int tick = 0; tick < 2000 && arrivedAt < 0; tick++) {
					Vector3d target = AutopilotMath.desiredVelocity(new Vector3d(x, 0, 0), new Vector3d(v, 0, 0), new Vector3d(60, 0, 0), maxSpeed,
						thrust, AutopilotMath.ARRIVAL_RADIUS, false, new Vector3d());
					for (int sub = 0; sub < 4; sub++) {
						double accel = Math.clamp(-(v - target.x) / AutopilotMath.RESPONSE_TIME, -thrust, thrust);
						v += accel * dt;
						x += v * dt;
					}
					overshoot = Math.max(overshoot, x - 60.0);
					if (Math.abs(60.0 - x) <= AutopilotMath.ARRIVAL_RADIUS && Math.abs(v) <= AutopilotMath.ARRIVAL_SPEED) {
						arrivedAt = tick;
					}
				}
				assertTrue(arrivedAt >= 0, "arrivée (poussée " + thrust + " m/s², vmax " + maxSpeed + ")");
				assertTrue(overshoot <= 0.25, "dépassement " + overshoot + " m (poussée " + thrust + " m/s², vmax " + maxSpeed + ")");
			}
		}
	}

	@Test
	void brakeAccelerationUsesTheOpposingThrusters() {
		double[] thrust = thrust(100, 200, 300, 400, 500, 600);
		Vector3d none = new Vector3d();
		// Avancer vers −Z (nord) se freine par la poussée vers +Z (sud).
		assertEquals(500.0 / 10.0, AutopilotMath.brakeAcceleration(thrust, 10.0, new Vector3d(0, 0, -1), none), EPS);
		// Vers +X (est) : poussée vers l'ouest.
		assertEquals(200.0 / 10.0, AutopilotMath.brakeAcceleration(thrust, 10.0, new Vector3d(1, 0, 0), none), EPS);
		// En diagonale : l'axe le plus faible, ramené à la direction.
		double c = Math.sqrt(0.5);
		assertEquals(Math.min(200.0 / 10.0 / c, 500.0 / 10.0 / c), AutopilotMath.brakeAcceleration(thrust, 10.0, new Vector3d(c, 0, -c), none),
			1.0e-6);
		// Rien pour freiner sur un axe concerné : zéro.
		assertEquals(0.0, AutopilotMath.brakeAcceleration(thrust(0, 0, 1, 1, 1, 1), 10.0, new Vector3d(1, 0, 0), none), EPS);
		assertEquals(0.0, AutopilotMath.brakeAcceleration(thrust, 0.0, new Vector3d(1, 0, 0), none), EPS, "sans masse");
	}

	/**
	 * Revue du lot 5, I-1 : une composante latérale laissée par la zone morte de la rotation (0,5°, ≈ 0,0087) ne compte pas dans le
	 * freinage d'un drone sans propulseurs latéraux (sous sin 1°) ; au-delà, elle compte.
	 */
	@Test
	void brakeIgnoresComponentsUnderOneDegree() {
		double[] forwardOnly = thrust(400, 400, 0, 0, 0, 0);
		Vector3d none = new Vector3d();
		double angle = Math.toRadians(0.5);
		Vector3d nearlyAhead = new Vector3d(Math.cos(angle), Math.sin(angle), 0.0);
		assertEquals(400.0 / 10.0 / Math.cos(angle), AutopilotMath.brakeAcceleration(forwardOnly, 10.0, nearlyAhead, none), 1.0e-9,
			"composante dans la zone morte : ignorée");
		Vector3d sideways = new Vector3d(Math.cos(Math.toRadians(3.0)), 0.0, Math.sin(Math.toRadians(3.0)));
		assertEquals(0.0, AutopilotMath.brakeAcceleration(forwardOnly, 10.0, sideways, none), EPS, "3° de côté : rien pour freiner");
		assertTrue(AutopilotMath.AXIS_EPSILON > Math.sin(AutopilotMath.TURN_DEADZONE), "seuil au-dessus de la zone morte");
	}

	/**
	 * Revue du lot 5, I-1 : près du but, un décalage latéral sous un mètre ne demande pas de freinage latéral (le drone arrive quand
	 * même dans le rayon d'arrivée) ; loin, seul le seuil de sin 1° vaut ; l'axe principal compte toujours.
	 */
	@Test
	void smallOffsetsNearTheGoalNeedNoLateralBrake() {
		double[] forwardOnly = thrust(400, 400, 0, 0, 0, 0);
		Vector3d none = new Vector3d();
		Vector3d offset = new Vector3d(Math.sqrt(1.0 - 0.3 * 0.3), 0.0, 0.3);
		// À 2,5 m, 0,3 de composante : 0,75 m de côté, ignoré.
		assertEquals(400.0 / 10.0 / offset.x, AutopilotMath.brakeAcceleration(forwardOnly, 10.0, offset, none, AutopilotMath.ignoredComponent(2.5)),
			1.0e-9);
		// À 100 m, 30 m de côté : compté, rien pour freiner.
		assertEquals(0.0, AutopilotMath.brakeAcceleration(forwardOnly, 10.0, offset, none, AutopilotMath.ignoredComponent(100.0)), EPS);
		assertEquals(AutopilotMath.AXIS_EPSILON, AutopilotMath.ignoredComponent(1.0e6), EPS);
		// Tout près, tout est ignoré sauf l'axe principal (ici sans poussée).
		assertEquals(1.0, AutopilotMath.ignoredComponent(0.5), EPS);
		Vector3d mostlyUp = new Vector3d(0.6, 0.8, 0.0);
		assertEquals(0.0, AutopilotMath.brakeAcceleration(forwardOnly, 10.0, mostlyUp, none, 1.0), EPS, "axe principal toujours compté");
	}

	@Test
	void brakeAccelerationCountsGravity() {
		double[] thrust = thrust(0, 0, 300, 300, 0, 0);
		Vector3d gravity = new Vector3d(0, -9.81, 0);
		// En descente, la poussée vers le haut freine, la gravité s'y oppose.
		assertEquals(30.0 - 9.81, AutopilotMath.brakeAcceleration(thrust, 10.0, new Vector3d(0, -1, 0), gravity), EPS);
		// En montée, la gravité freine aussi.
		assertEquals(30.0 + 9.81, AutopilotMath.brakeAcceleration(thrust, 10.0, new Vector3d(0, 1, 0), gravity), EPS);
		// Poussée trop faible contre la gravité : jamais négatif.
		assertEquals(0.0, AutopilotMath.brakeAcceleration(thrust(0, 0, 50, 50, 0, 0), 10.0, new Vector3d(0, -1, 0), gravity), EPS);
	}

	@Test
	void thrustAlongSumsTheAxes() {
		double[] thrust = thrust(100, 200, 300, 400, 500, 600);
		assertEquals(300.0, AutopilotMath.thrustAlong(thrust, new Vector3d(0, 1, 0)), EPS);
		assertEquals(400.0, AutopilotMath.thrustAlong(thrust, new Vector3d(0, -1, 0)), EPS);
		double c = Math.sqrt(0.5);
		assertEquals(c * 300.0 + c * 600.0, AutopilotMath.thrustAlong(thrust, new Vector3d(0, c, -c)), 1.0e-6);
	}

	@Test
	void angularAccelerationBoundsTheLargestInertia() {
		assertEquals(10.0, AutopilotMath.angularAcceleration(100.0, new Matrix3d().scaling(5.0, 10.0, 2.0)), EPS);
		assertEquals(0.0, AutopilotMath.angularAcceleration(0.0, new Matrix3d()), EPS);
		assertEquals(0.0, AutopilotMath.angularAcceleration(100.0, new Matrix3d().zero()), EPS);
	}

	@Test
	void angularCommandTurnsTheShortestWayWithoutRoll() {
		Vector3d forward = new Vector3d(0, 0, -1);
		Vector3d up = new Vector3d(0, 1, 0);
		// But à droite (+X) : lacet vers la droite, axe −Y (rotation de −Z vers +X).
		Vector3d omega = AutopilotMath.angularCommand(forward, up, new Vector3d(1, 0, 0), null, 1.0, 100.0, new Vector3d());
		assertEquals(0.0, omega.x, EPS);
		assertEquals(-1.0, omega.y, EPS, "ωmax");
		assertEquals(0.0, omega.z, EPS, "aucun roulis");
		// Petit angle : k·angle.
		double angle = Math.toRadians(10.0);
		Vector3d wanted = new Vector3d(Math.sin(angle), 0, -Math.cos(angle));
		omega = AutopilotMath.angularCommand(forward, up, wanted, null, 10.0, 100.0, new Vector3d());
		assertEquals(AutopilotMath.TURN_GAIN * angle, omega.length(), 1.0e-9);
		// Freinage angulaire faible : √(αmax·angle).
		omega = AutopilotMath.angularCommand(forward, up, wanted, null, 10.0, 0.01, new Vector3d());
		assertEquals(Math.sqrt(0.01 * angle), omega.length(), 1.0e-9);
		// Zone morte de 0,5°.
		double tiny = Math.toRadians(0.4);
		assertEquals(0.0, AutopilotMath.angularCommand(forward, up, new Vector3d(Math.sin(tiny), 0, -Math.cos(tiny)), null, 1.0, 100.0,
			new Vector3d()).length(), EPS);
		// Demi-tour : un axe perpendiculaire à l'avant.
		omega = AutopilotMath.angularCommand(forward, up, new Vector3d(0, 0, 1), null, 1.0, 100.0, new Vector3d());
		assertEquals(1.0, omega.length(), EPS);
		assertEquals(0.0, omega.dot(forward), EPS);
	}

	@Test
	void angularCommandLevelsTheShip() {
		Vector3d forward = new Vector3d(0, 0, -1);
		// Vaisseau penché de 30° en roulis autour de son avant.
		Quaterniond roll = new Quaterniond().rotationAxis(Math.toRadians(30.0), 0, 0, -1);
		Vector3d up = roll.transform(new Vector3d(0, 1, 0));
		Vector3d omega = AutopilotMath.angularCommand(forward, up, forward, new Vector3d(0, 1, 0), 10.0, 100.0, new Vector3d());
		// Rotation de redressement : autour de l'avant, de l'angle du roulis, dans le sens qui le défait.
		assertEquals(AutopilotMath.TURN_GAIN * Math.toRadians(30.0), omega.length(), 1.0e-9);
		assertEquals(0.0, omega.x, 1.0e-9);
		assertEquals(0.0, omega.y, 1.0e-9);
		assertTrue(omega.z > 0.0, "roulis défait (axe +Z, l'inverse de l'axe −Z du roulis)");
		// Déjà à plat et dans l'axe : rien.
		assertEquals(0.0, AutopilotMath.angularCommand(forward, new Vector3d(0, 1, 0), forward, new Vector3d(0, 1, 0), 10.0, 100.0,
			new Vector3d()).length(), EPS);
		// Lacet et roulis mêlés : l'axe de l'erreur, appliqué au repère actuel, le mène au repère voulu.
		Quaterniond current = new Quaterniond().rotationYXZ(0.3, 0.1, -0.2);
		Vector3d f = current.transform(new Vector3d(0, 0, -1));
		Vector3d u = current.transform(new Vector3d(0, 1, 0));
		Vector3d wantedF = new Vector3d(1, 0, -1).normalize();
		Vector3d wantedU = new Vector3d(0, 1, 0);
		Vector3d axis = AutopilotMath.angularCommand(f, u, wantedF, wantedU, 1.0e9, 1.0e9, new Vector3d());
		double turn = axis.length() / AutopilotMath.TURN_GAIN;
		Quaterniond step = new Quaterniond().rotationAxis(turn, axis.x / axis.length(), axis.y / axis.length(), axis.z / axis.length());
		Vector3d reachedF = step.transform(new Vector3d(f));
		Vector3d reachedU = step.transform(new Vector3d(u));
		assertEquals(1.0, reachedF.dot(wantedF), 1.0e-9);
		assertEquals(1.0, reachedU.dot(wantedU), 1.0e-9);
	}

	/**
	 * Lot 7 : point d'interception du mode cible. Cible immobile : la cible elle-même. Cible en travers à 20 m/s, drone à l'arrêt qui
	 * accélère de 50 m/s² jusqu'à 100 m/s : le point visé est sur la trajectoire de la cible, devant elle, et le drone y arrive en même
	 * temps qu'elle (profil des missiles, au tick près). Cible qui fuit plus vite que le plafond : anticipation finie, devant la cible.
	 */
	@Test
	void interceptAimLeadsAMovingTarget() {
		Vector3d drone = new Vector3d(0, 0, 0);
		Vector3d target = new Vector3d(40, 0, 0);
		assertEquals(0.0, AutopilotMath.interceptAim(drone, target, new Vector3d(), 0.0, 50.0, 100.0, new Vector3d()).distance(target), EPS);

		Vector3d crossing = new Vector3d(0, 20, 0);
		Vector3d aim = AutopilotMath.interceptAim(drone, target, crossing, 0.0, 50.0, 100.0, new Vector3d());
		assertEquals(40.0, aim.x, 1.0e-6, "sur la trajectoire de la cible");
		assertTrue(aim.y > 0.0, "devant la cible : " + aim);
		double t = aim.y / 20.0;
		double flown = com.spacecraft.combat.MissileGuidance.distance(t, 0.0, 50.0, 100.0);
		assertEquals(aim.length(), flown, 1.0e-3, "le drone arrive au point visé en même temps que la cible (t = " + t + " s)");

		Vector3d fleeing = new Vector3d(150, 0, 0);
		Vector3d lead = AutopilotMath.interceptAim(drone, target, fleeing, 0.0, 50.0, 100.0, new Vector3d());
		assertTrue(Double.isFinite(lead.x) && lead.x > target.x, "anticipation devant une cible qui fuit : " + lead);
	}
}
