package com.spacecraft.ship.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.ship.physics.MassProperties;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Allocation de poussée, amortisseurs, vol stationnaire, gyroscopes et repère du siège (logique pure). */
class ShipControlTest {
	private static final double DT = ShipPhysics.TICK_SECONDS;
	private static final double MASS = 20_000.0;

	/** Même poussée disponible dans les 6 directions. */
	private static double[] uniformThrust(double newtons) {
		double[] thrust = new double[6];
		Arrays.fill(thrust, newtons);
		return thrust;
	}

	@Test
	void pilotInputUsesTheGroupOfTheRequestedSign() {
		double[] thrust = uniformThrust(0);
		thrust[Direction.NORTH.ordinal()] = 100_000;
		thrust[Direction.SOUTH.ordinal()] = 40_000;
		double[] throttle = new double[6];
		Vector3d force = ThrustAllocator.allocate(new Vector3d(0, 0, -1), thrust, false, MASS, new Vector3d(), new Vector3d(), throttle, new Vector3d());
		assertEquals(-100_000, force.z, 1e-9);
		assertEquals(1.0, throttle[Direction.NORTH.ordinal()], 1e-12);

		ThrustAllocator.allocate(new Vector3d(0, 0, 0.5), thrust, false, MASS, new Vector3d(), new Vector3d(), throttle, force);
		assertEquals(20_000, force.z, 1e-9);
		assertEquals(0.5, throttle[Direction.SOUTH.ordinal()], 1e-12);
		assertEquals(0.0, throttle[Direction.NORTH.ordinal()], 0.0);
	}

	@Test
	void withoutThrustAvailableNothingPushes() {
		double[] throttle = new double[6];
		Vector3d force = ThrustAllocator.allocate(new Vector3d(1, -1, 1), uniformThrust(0), true, MASS,
			new Vector3d(3, 2, 1), new Vector3d(0, -9.81, 0), throttle, new Vector3d());
		assertEquals(0.0, force.length(), 0.0);
		assertEquals(0.0, Arrays.stream(throttle).sum(), 0.0);
	}

	@Test
	void dampenersStopTheShip() {
		RigidBodyState body = new RigidBodyState();
		body.velocity.set(12, -4, 7);
		double[] thrust = uniformThrust(200_000);
		double[] throttle = new double[6];
		Vector3d force = new Vector3d();
		// 14 m/s : d'abord une décélération bornée par la poussée (10 m/s²), puis l'approche exponentielle (τ = 0,3 s).
		for (int tick = 0; tick < 100; tick++) {
			ThrustAllocator.allocate(new Vector3d(), thrust, true, MASS, body.velocity, new Vector3d(), throttle, force);
			ShipPhysics.step(body, 1.0 / MASS, null, force, null, ShipPhysics.Settings.DEFAULT, DT);
		}
		assertTrue(body.velocity.length() < 1.0e-3, "vitesse résiduelle " + body.velocity.length());
		// Arrêt quasi exponentiel, sans dépassement : la vitesse garde son signe sur chaque axe.
		assertTrue(body.velocity.x >= 0 && body.velocity.y <= 0 && body.velocity.z >= 0, "dépassement : " + body.velocity);
	}

	@Test
	void hoverAgainstGravityWithDampeners() {
		RigidBodyState body = new RigidBodyState();
		Vector3d gravity = new Vector3d(0, -GravityField.STANDARD, 0);
		double[] thrust = uniformThrust(0);
		thrust[Direction.UP.ordinal()] = 1.5 * MASS * GravityField.STANDARD;
		double[] throttle = new double[6];
		Vector3d force = new Vector3d();
		for (int tick = 0; tick < 200; tick++) {
			ThrustAllocator.allocate(new Vector3d(), thrust, true, MASS, body.velocity, gravity, throttle, force);
			force.fma(MASS, gravity);
			ShipPhysics.step(body, 1.0 / MASS, null, force, null, ShipPhysics.Settings.DEFAULT, DT);
		}
		assertEquals(0.0, body.position.y, 1.0e-6);
		assertEquals(0.0, body.velocity.length(), 1.0e-9);
		// Le groupe du haut porte exactement le poids : 1/1,5 de sa capacité.
		assertEquals(1.0 / 1.5, throttle[Direction.UP.ordinal()], 1.0e-9);
	}

	@Test
	void dampenersReachTheTargetVelocity() {
		RigidBodyState body = new RigidBodyState();
		body.velocity.set(0, 0, 3);
		Vector3d target = new Vector3d(4, 0, -10);
		double[] thrust = uniformThrust(200_000);
		double[] throttle = new double[6];
		Vector3d force = new Vector3d();
		// Consigne du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) : la vitesse la rejoint au lieu de s'annuler.
		for (int tick = 0; tick < 100; tick++) {
			ThrustAllocator.allocate(new Vector3d(), thrust, true, MASS, body.velocity, new Vector3d(), target, throttle, force);
			ShipPhysics.step(body, 1.0 / MASS, null, force, null, ShipPhysics.Settings.DEFAULT, DT);
		}
		assertTrue(body.velocity.distance(target) < 1.0e-3, "écart à la consigne " + body.velocity.distance(target));
		// Sans dépassement : la vitesse ne franchit pas la consigne sur l'axe z (de +3 vers −10).
		assertTrue(body.velocity.z >= target.z, "dépassement : " + body.velocity);
	}

	@Test
	void targetVelocityKeepsCompensatingGravity() {
		RigidBodyState body = new RigidBodyState();
		Vector3d gravity = new Vector3d(0, -GravityField.STANDARD, 0);
		Vector3d target = new Vector3d(5, 0, 0);
		double[] thrust = uniformThrust(1.5 * MASS * GravityField.STANDARD);
		double[] throttle = new double[6];
		Vector3d force = new Vector3d();
		for (int tick = 0; tick < 200; tick++) {
			ThrustAllocator.allocate(new Vector3d(), thrust, true, MASS, body.velocity, gravity, target, throttle, force);
			force.fma(MASS, gravity);
			ShipPhysics.step(body, 1.0 / MASS, null, force, null, ShipPhysics.Settings.DEFAULT, DT);
		}
		assertEquals(5.0, body.velocity.x, 1.0e-6);
		assertEquals(0.0, body.velocity.y, 1.0e-9, "vol à plat");
		// Altitude perdue au départ seulement (aucune) : la gravité est compensée dès le premier tick.
		assertEquals(0.0, body.position.y, 1.0e-6);
		assertEquals(1.0 / 1.5, throttle[Direction.UP.ordinal()], 1.0e-9);
	}

	@Test
	void nullTargetVelocityIsTheUsualDampening() {
		double[] thrust = uniformThrust(100_000);
		double[] usual = new double[6];
		double[] withNull = new double[6];
		Vector3d velocity = new Vector3d(5, -2, 1);
		Vector3d gravity = new Vector3d(0, -3, 0);
		Vector3d expected = ThrustAllocator.allocate(new Vector3d(0, 0.5, 0), thrust, true, MASS, velocity, gravity, usual, new Vector3d());
		Vector3d actual = ThrustAllocator.allocate(new Vector3d(0, 0.5, 0), thrust, true, MASS, velocity, gravity, null, withNull,
			new Vector3d());
		assertEquals(expected, actual);
		assertTrue(Arrays.equals(usual, withNull));
	}

	@Test
	void pilotOverridesDampenersOnlyOnItsAxis() {
		double[] thrust = uniformThrust(100_000);
		double[] throttle = new double[6];
		Vector3d force = ThrustAllocator.allocate(new Vector3d(1, 0, 0), thrust, true, MASS,
			new Vector3d(5, 0, 1), new Vector3d(), throttle, new Vector3d());
		assertEquals(100_000, force.x, 1e-9, "l'axe piloté pousse à fond malgré la vitesse");
		assertTrue(force.z < 0, "l'axe sans entrée freine");
	}

	@Test
	void gyroscopesStopRotation() {
		RigidBodyState body = new RigidBodyState();
		body.angularVelocity.set(0.4, 2.0, -0.7);
		Matrix3d inertia = new Matrix3d().scaling(80_000, 120_000, 60_000);
		Matrix3d inverse = ShipPhysics.invertInertia(inertia, new Matrix3d());
		Vector3d torque = new Vector3d();
		for (int tick = 0; tick < 100; tick++) {
			Vector3d omegaLocal = body.rotation.transformInverse(new Vector3d(body.angularVelocity));
			GyroController.torque(new Vector3d(), omegaLocal, inertia, BlockDefinitions.GYROSCOPE.maxTorqueNm(), torque);
			body.rotation.transform(torque);
			ShipPhysics.step(body, 0.0, inverse, null, torque, ShipPhysics.Settings.DEFAULT, DT);
		}
		assertTrue(body.angularVelocity.length() < 1.0e-4, "rotation résiduelle " + body.angularVelocity.length());
	}

	/** Coque creuse de {@code dx × dy × dz} blocs de {@code blockKg} kg : inertie autour du centre de masse. */
	private static Matrix3d hullInertia(int dx, int dy, int dz, double blockKg) {
		MassProperties mass = new MassProperties();
		for (int x = 0; x < dx; x++) {
			for (int y = 0; y < dy; y++) {
				for (int z = 0; z < dz; z++) {
					if (x == 0 || y == 0 || z == 0 || x == dx - 1 || y == dy - 1 || z == dz - 1) {
						mass.add(x, y, z, blockKg);
					}
				}
			}
		}
		return mass.inertiaAboutCenterOfMass(new Matrix3d());
	}

	/**
	 * Angle de lacet (rad) parcouru en {@code ticks} ticks de commande à fond, depuis l'arrêt, avec la consigne du serveur
	 * ({@link FlightForces#commands} : vitesse visée selon le couple et l'inertie).
	 */
	private static double yawAngle(Matrix3d inertia, int gyroscopes, int ticks) {
		double maxTorque = gyroscopes * BlockDefinitions.GYROSCOPE.maxTorqueNm();
		Vector3d target = new Vector3d();
		FlightForces.commands(new PilotInput(0, 0, 0, 0, 1, 0), ShapeOrientation.NORTH_UP, maxTorque, inertia, new Vector3d(), target);
		RigidBodyState body = new RigidBodyState();
		Matrix3d inverse = ShipPhysics.invertInertia(inertia, new Matrix3d());
		Vector3d torque = new Vector3d();
		double angle = 0.0;
		for (int tick = 0; tick < ticks; tick++) {
			Vector3d omegaLocal = body.rotation.transformInverse(new Vector3d(body.angularVelocity));
			GyroController.torque(target, omegaLocal, inertia, maxTorque, torque);
			body.rotation.transform(torque);
			ShipPhysics.step(body, 0.0, inverse, null, torque, ShipPhysics.Settings.DEFAULT, DT);
			angle += Math.abs(body.angularVelocity.y) * DT;
		}
		return angle;
	}

	/**
	 * Maniabilité (2026-10-22) : angle de lacet parcouru en 1 s à pleine commande. Chaque doublement des gyroscopes le fait
	 * croître sur une coque lourde (accélération), sur une petite coque légère (accélération, puis vitesse de rotation relevée) et
	 * sur une coque minuscule jusqu'au plafond de {@code ShipSettings#maxAngularSpeed} ; à gyroscopes égaux, plus lourde, moins
	 * maniable.
	 */
	@Test
	void maneuverabilityFollowsGyroscopesAndMass() {
		int[] gyroscopes = {1, 2, 4, 8, 16};
		Matrix3d[] hulls = {hullInertia(3, 3, 4, 500.0), hullInertia(5, 4, 8, 500.0), hullInertia(5, 4, 8, 3300.0)};
		double[][] degrees = new double[hulls.length][gyroscopes.length];
		for (int hull = 0; hull < hulls.length; hull++) {
			for (int i = 0; i < gyroscopes.length; i++) {
				degrees[hull][i] = Math.toDegrees(yawAngle(hulls[hull], gyroscopes[i], 20));
			}
		}
		double[] tiny = degrees[0];
		double[] light = degrees[1];
		double[] heavy = degrees[2];
		String table = "1/2/4/8/16 gyroscopes, degrés en 1 s : minuscule (17 t) " + Arrays.toString(tiny) + ", petite légère (62 t) "
			+ Arrays.toString(light) + ", petite lourde (409 t) " + Arrays.toString(heavy);
		for (int i = 1; i < gyroscopes.length; i++) {
			assertTrue(light[i] > light[i - 1] + 2.0, "petite coque légère : chaque doublement compte, " + table);
			assertTrue(heavy[i] > heavy[i - 1] + 2.0, "petite coque lourde : chaque doublement compte, " + table);
		}
		assertTrue(tiny[1] > tiny[0] + 10.0 && tiny[2] > tiny[1] + 10.0, "coque minuscule : 2 puis 4 gyroscopes comptent, " + table);
		assertTrue(tiny[4] <= Math.toDegrees(ShipPhysics.Settings.DEFAULT.maxAngularSpeed()) + 1.0e-9, "plafond de rotation, " + table);
		for (int i = 0; i < gyroscopes.length; i++) {
			assertTrue(heavy[i] < light[i], "plus lourde, moins maniable (" + gyroscopes[i] + " gyroscopes) : " + table);
		}
	}

	/** Vitesse visée à pleine commande : la base tant que le couple ne fait que la suivre, puis la racine de l'autorité, plafonnée. */
	@Test
	void turnRateGrowsWithAuthorityBeyondTheBaseRate() {
		double base = ShipController.PILOT_ANGULAR_SPEED;
		double follows = base / GyroController.RESPONSE_TIME;
		assertEquals(base, GyroController.turnRate(0.0, 1.0, base, Math.PI), 0.0, "sans couple");
		assertEquals(base, GyroController.turnRate(0.5 * follows, 1.0, base, Math.PI), 1e-12, "accélération limitante : vitesse de base");
		assertEquals(base, GyroController.turnRate(follows, 1.0, base, Math.PI), 1e-12);
		assertEquals(2.0 * base, GyroController.turnRate(4.0 * follows, 1.0, base, Math.PI), 1e-12, "4 fois plus de couple, 2 fois plus vite");
		assertEquals(Math.PI, GyroController.turnRate(100.0 * follows, 1.0, base, Math.PI), 1e-12, "plafond");
		Vector3d target = GyroController.pilotTarget(new Vector3d(0.5, -1.0, 0.0), new Matrix3d().scaling(1.0, 4.0, 1.0), 4.0 * follows, base,
			Math.PI);
		assertEquals(new Vector3d(1.0, -1.0, 0.0), target, "axe par axe, selon son moment d'inertie");
	}

	/**
	 * Roues au sol, sans commande de lacet (WHEELS_DESIGN, « Commandes ») : l'axe du lacet est laissé libre (aucun couple autour de lui),
	 * tangage et roulis restent stabilisés ; sans axe libre, calcul identique bit à bit à la forme d'origine.
	 */
	@Test
	void freeYawAxisLeavesYawAloneAndKeepsTheRest() {
		Matrix3d inertia = new Matrix3d(2.0e6, 1.0e4, 0.0, 1.0e4, 3.0e6, 2.0e4, 0.0, 2.0e4, 1.5e6);
		Vector3d omega = new Vector3d(0.05, 0.4, -0.03);
		Vector3d target = new Vector3d();
		Vector3d free = new Vector3d();
		double usage = GyroController.torque(target, omega, inertia, 7.5e5, 1, free);
		assertEquals(0.0, free.y, 0.0, "aucun couple de lacet");
		assertTrue(free.x != 0.0 && free.z != 0.0, "tangage et roulis stabilisés : " + free);
		assertTrue(usage > 0.0, "sollicitation des autres axes");
		Vector3d original = new Vector3d();
		Vector3d none = new Vector3d();
		double a = GyroController.torque(target, omega, inertia, 7.5e5, original);
		double b = GyroController.torque(target, omega, inertia, 7.5e5, -1, none);
		assertEquals(original, none, "sans axe libre : identique");
		assertEquals(a, b, 0.0);
		assertEquals(1, ShipController.yawAxis(SeatFrame.orientationOf(Direction.NORTH)), "poste droit : lacet autour de Y local");
		assertEquals(1, ShipController.yawAxis(SeatFrame.orientationOf(Direction.EAST)));
		assertEquals(2, ShipController.yawAxis(SeatFrame.orientationOf(Direction.UP)), "poste tourné vers le haut : lacet autour de Z local");
	}

	@Test
	void gyroscopesReachTheTargetRateWithinTheirTorque() {
		Matrix3d inertia = new Matrix3d().scaling(1.0e7);
		Vector3d torque = new Vector3d();
		double usage = GyroController.torque(new Vector3d(0, 1, 0), new Vector3d(), inertia, 2.0e6, torque);
		assertEquals(1.0, usage, 1e-12, "sollicitation maximale loin de la consigne");
		assertEquals(2.0e6, torque.y, 1e-6, "couple borné");
		assertEquals(0.0, GyroController.torque(new Vector3d(0, 1, 0), new Vector3d(), inertia, 0.0, torque), 0.0, "sans énergie, aucun couple");
		assertEquals(0.0, torque.length(), 0.0);
	}

	@Test
	void seatFrameMapsPilotAxesToShipAxes() {
		// Postes à FACING (orientation de leur direction) : nord, est, vers le bas, vers le haut.
		ShapeOrientation north = SeatFrame.orientationOf(Direction.NORTH);
		ShapeOrientation east = SeatFrame.orientationOf(Direction.EAST);
		ShapeOrientation down = SeatFrame.orientationOf(Direction.DOWN);
		ShapeOrientation up = SeatFrame.orientationOf(Direction.UP);
		PilotInput forward = new PilotInput(0, 0, 1, 0, 0, 0);
		PilotInput right = new PilotInput(1, 0, 0, 0, 0, 0);
		assertEquals(new Vector3d(0, 0, -1), SeatFrame.moveToLocal(forward, north, new Vector3d()));
		assertEquals(new Vector3d(1, 0, 0), SeatFrame.moveToLocal(right, north, new Vector3d()));
		assertEquals(new Vector3d(1, 0, 0), SeatFrame.moveToLocal(forward, east, new Vector3d()));
		assertEquals(new Vector3d(0, 0, 1), SeatFrame.moveToLocal(right, east, new Vector3d()));
		assertEquals(new Vector3d(0, -1, 0), SeatFrame.moveToLocal(forward, down, new Vector3d()));
		assertEquals(new Vector3d(0, 0, -1), SeatFrame.moveToLocal(new PilotInput(0, 1, 0, 0, 0, 0), down, new Vector3d()));

		// Nez vers le haut regardant au nord : rotation autour de +X ; lacet à droite : autour de −Y ; roulis à droite : autour de −Z.
		assertEquals(new Vector3d(1, 0, 0), SeatFrame.rotationToLocal(new PilotInput(0, 0, 0, 1, 0, 0), north, new Vector3d()));
		assertEquals(new Vector3d(0, -1, 0), SeatFrame.rotationToLocal(new PilotInput(0, 0, 0, 0, 1, 0), north, new Vector3d()));
		assertEquals(new Vector3d(0, 0, -1), SeatFrame.rotationToLocal(new PilotInput(0, 0, 0, 0, 0, 1), north, new Vector3d()));
		// Regard vers l'est : le roulis à droite se fait autour de l'axe avant (+X), haut du poste vers le sud.
		assertEquals(new Vector3d(1, 0, 0), SeatFrame.rotationToLocal(new PilotInput(0, 0, 0, 0, 0, 1), east, new Vector3d()));
		// Poste tourné vers le haut : regard +Y, haut vers le sud (+Z), comme le modèle tourné de 90° autour de X.
		assertEquals(new Vector3d(0, 1, 0), SeatFrame.moveToLocal(forward, up, new Vector3d()));
		assertEquals(new Vector3d(0, 0, 1), SeatFrame.moveToLocal(new PilotInput(0, 1, 0, 0, 0, 0), up, new Vector3d()));

		Vector3d eye = SeatFrame.eyeLocal(new BlockPos(2, 0, 5), north, SeatFrame.COCKPIT_EYE_UP, SeatFrame.COCKPIT_EYE_BACK, new Vector3d());
		assertEquals(2.5, eye.x, 1e-12);
		assertTrue(eye.y > 1.0 && eye.y < 2.0, "œil dans la verrière, la case au-dessus du siège (COCKPIT_L_DESIGN §4.4)");
		assertTrue(eye.z > 5.5, "œil en arrière du centre (regard vers −Z)");
	}

	@Test
	void pilotInputIsSanitized() {
		PilotInput dirty = new PilotInput(Float.NaN, 3, -7, Float.POSITIVE_INFINITY, 0.25F, -1);
		assertEquals(new PilotInput(0, 1, -1, 0, 0.25F, -1), dirty.sanitized());
	}

	/** Calibrage documenté dans BlockDefinitions : 4 propulseurs atmosphériques font décoller le vaisseau de référence à ~1,5 g. */
	@Test
	void referenceShipLiftsOffAtAboutOnePointFiveG() {
		double thrustToWeight = 4 * BlockDefinitions.ATMOSPHERIC_THRUSTER.maxThrustN()
			/ (BlockDefinitions.REFERENCE_SHIP_MASS_KG * GravityField.STANDARD);
		assertEquals(1.5, thrustToWeight, 0.02);
		assertEquals(1.0, ThrusterType.ATMOSPHERIC.efficiency(1.0), 0.0);
		assertEquals(0.0, ThrusterType.ATMOSPHERIC.efficiency(0.0), 0.0);
		assertEquals(0.3, ThrusterType.ION.efficiency(1.0), 1e-12);
		assertEquals(1.0, ThrusterType.ION.efficiency(0.0), 0.0);
	}

	@Test
	void powerFactorFollowsThePropulsionPriority() {
		double[] demand = new double[PowerPriority.count()];
		double[] satisfaction = new double[PowerPriority.count()];
		Arrays.fill(satisfaction, 1.0);
		// Aucune source : rien ne pousse, même au repos.
		assertEquals(0.0, ShipController.powerFactor(report(0, demand, satisfaction)), 0.0);
		// Une batterie disponible et la propulsion au repos : pleine poussée possible.
		assertEquals(1.0, ShipController.powerFactor(report(0.5, demand, satisfaction)), 0.0);
		// Propulsion rationnée à 40 %.
		demand[PowerPriority.THRUSTERS.ordinal()] = 1.0;
		satisfaction[PowerPriority.THRUSTERS.ordinal()] = 0.4;
		assertEquals(0.4, ShipController.powerFactor(report(0.4, demand, satisfaction)), 1e-12);
	}

	private static PowerReport report(double batteryOutput, double[] demand, double[] satisfaction) {
		return new PowerReport(0, 0, batteryOutput, 0, 0, 0, 0, 1, 1, demand, satisfaction, 0, 1, 1);
	}
}
