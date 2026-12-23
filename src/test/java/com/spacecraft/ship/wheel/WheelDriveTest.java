package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Lot R0 (WHEELS_DESIGN §2, « Commandes », « Réglages par roue ») : {@link WheelDrive} pur. Jeu de six roues autour d'un centre
 * de masse en (1,5 ; 0,5 ; 2,5), poste vers −Z : quatre roues aux coins (0 avant gauche, 1 avant droite, 2 arrière gauche,
 * 3 arrière droite), une roue au droit du centre de masse (4) et une roue « en crabe » montée sur la face avant (5). Virage à
 * droite : les roues de droite (1, 3) sont les intérieures (épure de braquage, WHEELS_DESIGN « Adhérence en virage »).
 */
class WheelDriveTest {
	private static final Vector3d CENTER = new Vector3d(1.5, 0.5, 2.5);
	private static final double MAX_STEER = Math.toRadians(WheelSize.SMALL.definition().defaultSteerDeg());
	private static final double EPSILON = 1.0e-12;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static WheelSet wheels(int tuned, UnaryOperator<WheelSet.Spec.Builder> tune) {
		double[][] blocks = {{0, 0, 0, -1, 0}, {2, 0, 0, 1, 0}, {0, 0, 4, -1, 0}, {2, 0, 4, 1, 0}, {2, 0, 2, 1, 0}, {1, 0, -1, 0, -1}};
		List<WheelSet.Spec> specs = new ArrayList<>();
		for (int i = 0; i < blocks.length; i++) {
			double[] b = blocks[i];
			WheelSet.Spec.Builder builder = WheelSet.Spec.builder(WheelSize.SMALL).at(b[0] + 0.5, b[1] + 0.5, b[2] + 0.5).axis(b[3], 0.0, b[4]);
			specs.add((i == tuned ? tune.apply(builder) : builder).build());
		}
		return new WheelSet(specs);
	}

	private static WheelSet wheels() {
		return wheels(-1, b -> b);
	}

	private static WheelDrive.Controls controls(double moveX, double moveZ, double steer, boolean brake, boolean dampeners, boolean handbrake,
			double energy, double speed) {
		return new WheelDrive.Controls(moveX, 0.0, moveZ, steer, brake, dampeners, handbrake, energy, 0.0, 0.0, -1.0, 0.0, 1.0, 0.0, speed);
	}

	private static WheelDrive.Controls drive(double moveX, double moveZ, double steer) {
		return controls(moveX, moveZ, steer, false, true, false, 1.0, 0.0);
	}

	private static WheelSet applied(WheelSet wheels, WheelDrive.Controls controls) {
		WheelDrive.apply(wheels, controls, CENTER);
		return wheels;
	}

	// --- Braquage global ----------------------------------------------------------------------------

	@Test
	void steerIsRateLimited() {
		double dt = 0.05;
		assertEquals(0.125, WheelDrive.steer(0.0, 1.0, true, dt), EPSILON, "2,5/s vers la consigne");
		double s = 0.0;
		for (int tick = 0; tick < 8; tick++) {
			s = WheelDrive.steer(s, 1.0, true, dt);
		}
		assertEquals(1.0, s, EPSILON, "pleine consigne en 0,4 s");
		assertEquals(0.8, WheelDrive.steer(1.0, 0.0, true, dt), EPSILON, "4/s vers le centre");
		assertEquals(0.6, WheelDrive.steer(1.0, 0.6, true, 0.2), EPSILON, "vers une consigne plus petite du même côté : 4/s, sans la dépasser");
		// De 0,5 à −1 en 0,2 s : 0,125 s pour revenir au centre (4/s), puis 0,075 s à 2,5/s de l'autre côté.
		assertEquals(-0.1875, WheelDrive.steer(0.5, -1.0, true, 0.2), EPSILON, "passage du centre");
		assertEquals(0.8, WheelDrive.steer(1.0, 1.0, false, dt), EPSILON, "sans énergie : retour au centre");
		assertEquals(0.0, WheelDrive.steer(0.1, 1.0, false, dt), EPSILON, "sans énergie : arrêt au centre");
	}

	@Test
	void steerInputIsTheRightComponentOfTheMoveCommand() {
		assertEquals(1.0, WheelDrive.steerInput(drive(1.0, 0.0, 0.0)), EPSILON, "D : à droite (+X pour un poste vers −Z)");
		assertEquals(-1.0, WheelDrive.steerInput(drive(-1.0, 0.0, 0.0)), EPSILON, "A : à gauche");
		assertEquals(0.0, WheelDrive.steerInput(drive(0.0, -1.0, 0.0)), EPSILON, "W ne braque pas");
	}

	/** Position de la roue {@code i} (centre de la roue) le long de l'avant (−Z) et vers la droite (+X), depuis le centre de masse. */
	private static double[] position(WheelSet set, int i) {
		WheelSet.Spec spec = set.spec(i);
		double lateral = WheelGeometry.lateralOffset(spec.size());
		return new double[] {-(spec.z() - CENTER.z), spec.x() + spec.axisX() * lateral - CENTER.x};
	}

	/**
	 * Point où la perpendiculaire au sens de roulement de la roue {@code i} coupe la latérale située à {@code axle} le long de l'avant
	 * (vers la droite) : le centre de virage que vise la roue.
	 */
	private static double turnCentre(WheelSet set, int i, double axle) {
		double[] p = position(set, i);
		return p[1] + (p[0] - axle) / Math.tan(set.steerAngle(i));
	}

	/** Accélération latérale (m/s²) que demande le braquage de la roue {@code i} à {@code speed} (centre sur la latérale du centre de masse). */
	private static double lateralDemand(WheelSet set, int i, double speed) {
		return speed * speed / Math.abs(turnCentre(set, i, 0.0));
	}

	@Test
	void steeringIsReducedWithSpeed() {
		assertEquals(1.0, WheelDrive.speedReduction(0.0), EPSILON);
		assertEquals(1.0, WheelDrive.speedReduction(6.0), EPSILON);
		assertEquals(0.5, WheelDrive.speedReduction(12.0), EPSILON);
		assertEquals(0.3, WheelDrive.speedReduction(20.0), EPSILON);
		assertEquals(0.3, WheelDrive.speedReduction(100.0), EPSILON);
		// À 3 m/s, braquage plein (la roue intérieure à son angle maximal) : l'adhérence n'est pas en cause.
		WheelSet set = applied(wheels(), controls(0.0, 0.0, 1.0, false, true, false, 1.0, 3.0));
		assertEquals(MAX_STEER, set.steerAngle(1), EPSILON, "à 3 m/s, braquage plein");
		// À 12 m/s, la réduction (15° nominaux) demanderait 15 m/s² : le rayon est borné par l'adhérence.
		double grip = WheelDrive.LATERAL_GRIP_SHARE * WheelSet.Spec.DEFAULT_FRICTION * 9.81;
		set = applied(wheels(), controls(0.0, 0.0, 1.0, false, true, false, 1.0, 12.0));
		for (int i = 0; i < 4; i++) {
			assertEquals(grip, lateralDemand(set, i, 12.0), 1.0e-9, "à 12 m/s, accélération latérale bornée par l'adhérence, roue " + i);
		}
		assertTrue(set.steerAngle(1) < 0.5 * MAX_STEER, "plus réduit que 6/v : " + Math.toDegrees(set.steerAngle(1)));
	}

	@Test
	void brakingKeepsTheLateralDemandWithinTheGripLeft() {
		double grip = WheelDrive.LATERAL_GRIP_SHARE * WheelSet.Spec.DEFAULT_FRICTION * 9.81;
		double left = WheelDrive.BRAKING_GRIP_SHARE;
		WheelSet set = applied(wheels(), controls(0.0, 0.0, 1.0, true, true, false, 1.0, 10.0));
		assertEquals(grip * left, lateralDemand(set, 1, 10.0), 1.0e-9, "frein serré : le frein prend le disque, la trajectoire s'ouvre");
		set = applied(wheels(), controls(0.0, 0.0, 1.0, false, true, true, 1.0, 10.0));
		assertEquals(grip * left, lateralDemand(set, 1, 10.0), 1.0e-9, "frein à main : idem");
	}

	@Test
	void rearWheelsSteerOppositeToFrontWheels() {
		WheelSet set = applied(wheels(), drive(0.0, 0.0, 1.0));
		assertEquals(MAX_STEER, set.steerAngle(1), EPSILON, "avant droite (intérieure) : braquage maximal");
		assertEquals(-MAX_STEER, set.steerAngle(3), EPSILON, "arrière droite (intérieure) : à l'opposé");
		assertTrue(set.steerAngle(0) > 0.0 && set.steerAngle(0) < MAX_STEER, "avant gauche (extérieure) : moins braquée");
		assertEquals(-set.steerAngle(0), set.steerAngle(2), EPSILON, "arrière gauche : à l'opposé");
		assertEquals(0.0, set.steerAngle(4), EPSILON, "roue au droit du centre de masse : pas de braquage");
		assertEquals(0.0, set.steerAngle(5), EPSILON, "roue en crabe : A/D la propulsent, ne la braquent pas");
		double[] f = new double[3];
		set.rollingDirection(1, f);
		assertTrue(f[0] > 0.4 && f[2] < -0.8, "roue avant braquée vers la droite (+X) : " + f[0] + ", " + f[2]);
		set.rollingDirection(3, f);
		assertTrue(f[0] < -0.4, "roue arrière braquée vers la gauche : " + f[0]);
	}

	@Test
	void steeredWheelsAimAtOneTurnCentre() {
		// Épure d'Ackermann : les quatre roues visent le même centre, sur la latérale du centre de masse (roue au centre : sur la ligne).
		WheelSet set = applied(wheels(), drive(0.0, 0.0, 1.0));
		double centre = turnCentre(set, 1, 0.0);
		for (int i = 0; i < 4; i++) {
			assertEquals(centre, turnCentre(set, i, 0.0), 1.0e-9, "roue " + i + " : même centre de virage");
		}
		double expected = position(set, 1)[1] + position(set, 1)[0] / Math.tan(MAX_STEER);
		assertEquals(expected, centre, 1.0e-9, "centre fixé par la roue intérieure à son angle maximal");
		// Virage à gauche : symétrique.
		applied(set, drive(0.0, 0.0, -1.0));
		assertEquals(-MAX_STEER, set.steerAngle(0), EPSILON, "à gauche, l'avant gauche est l'intérieure");
		assertEquals(-centre, turnCentre(set, 2, 0.0), 1.0e-9, "centre symétrique");
	}

	/** Les quatre roues des coins seulement ; {@code rear} retouche les deux roues arrière. */
	private static WheelSet fourWheels(UnaryOperator<WheelSet.Spec.Builder> rear) {
		double[][] blocks = {{0, 0, 0, -1}, {2, 0, 0, 1}, {0, 0, 4, -1}, {2, 0, 4, 1}};
		List<WheelSet.Spec> specs = new ArrayList<>();
		for (int i = 0; i < blocks.length; i++) {
			double[] b = blocks[i];
			WheelSet.Spec.Builder builder = WheelSet.Spec.builder(WheelSize.SMALL).at(b[0] + 0.5, b[1] + 0.5, b[2] + 0.5).axis(b[3], 0.0, 0.0);
			specs.add((i >= 2 ? rear.apply(builder) : builder).build());
		}
		return new WheelSet(specs);
	}

	@Test
	void fixedRearAxleCarriesTheTurnCentre() {
		// Braquage coupé à l'arrière : voiture à deux roues directrices, le centre de virage est sur l'essieu arrière.
		WheelSet set = applied(fourWheels(b -> b.steering(false)), drive(0.0, 0.0, 1.0));
		double rearAxle = position(set, 2)[0];
		assertEquals(0.0, set.steerAngle(2), EPSILON);
		assertEquals(0.0, set.steerAngle(3), EPSILON);
		assertEquals(MAX_STEER, set.steerAngle(1), EPSILON, "avant intérieure : braquage maximal");
		assertEquals(turnCentre(set, 1, rearAxle), turnCentre(set, 0, rearAxle), 1.0e-9, "les deux roues avant visent un point de l'essieu arrière");
	}

	@Test
	void wheelWithoutSteeringAngleDoesNotCancelTheOthers() {
		WheelSet set = applied(wheels(2, b -> b.maxSteer(0.0)), drive(0.0, 0.0, 1.0));
		assertEquals(0.0, set.steerAngle(2), EPSILON, "braquage max réglé à 0 : roue fixe");
		assertTrue(set.steerAngle(0) > 0.0 && set.steerAngle(1) > 0.0 && set.steerAngle(3) < 0.0, "les autres braquent");
		double most = 0.0;
		for (int i = 0; i < 4; i++) {
			most = Math.max(most, Math.abs(set.steerAngle(i)));
		}
		assertEquals(MAX_STEER, most, 1.0e-9, "la plus braquée garde son angle maximal");
	}

	// --- Propulsion et modes ----------------------------------------------------------------------------

	@Test
	void forwardDrivesOrdinaryWheelsTowardTheCockpitFront() {
		WheelSet set = applied(wheels(), drive(0.0, -1.0, 0.0));
		double[] f0 = new double[3];
		for (int i = 0; i < 5; i++) {
			assertEquals(WheelDrive.Mode.MOTOR, set.mode(i), "roue " + i);
			assertEquals(1.0, set.drive(i), EPSILON, "roue " + i + " : pleine propulsion vers l'avant");
			set.orientedRolling(i, f0);
			assertEquals(-1.0, f0[2], EPSILON, "roue " + i + " : f0 orienté vers l'avant (−Z), quel que soit son côté");
		}
		assertEquals(WheelDrive.Mode.FREE, set.mode(5), "roue en crabe : roue libre pendant que les autres propulsent");
		applied(set, drive(0.0, 1.0, 0.0));
		assertEquals(-1.0, set.drive(1), EPSILON, "S : marche arrière");
	}

	@Test
	void strafeDrivesCrabWheels() {
		WheelSet set = applied(wheels(), drive(1.0, 0.0, 0.0));
		double[] f0 = new double[3];
		set.orientedRolling(5, f0);
		assertEquals(1.0, f0[0], EPSILON, "roue en crabe orientée vers la droite");
		assertEquals(WheelDrive.Mode.MOTOR, set.mode(5));
		assertEquals(1.0, set.drive(5), EPSILON);
		for (int i = 0; i < 5; i++) {
			assertEquals(WheelDrive.Mode.FREE, set.mode(i), "roue " + i + " : D ne la propulse pas");
		}
	}

	@Test
	void idleWheelsBrakeWithDampenersAndRollFreelyWithout() {
		WheelSet set = applied(wheels(), controls(0.0, 0.0, 0.0, false, true, false, 1.0, 0.0));
		for (int i = 0; i < set.size(); i++) {
			assertEquals(WheelDrive.Mode.DAMPENER_BRAKE, set.mode(i), "amortisseurs : frein des amortisseurs, roue " + i);
		}
		applied(set, controls(0.0, 0.0, 0.0, false, false, false, 1.0, 0.0));
		for (int i = 0; i < set.size(); i++) {
			assertEquals(WheelDrive.Mode.FREE, set.mode(i), "amortisseurs coupés : roue libre, roue " + i);
		}
	}

	@Test
	void brakeOverridesThrottle() {
		WheelSet set = applied(wheels(), controls(0.0, -1.0, 0.0, true, true, false, 1.0, 0.0));
		for (int i = 0; i < set.size(); i++) {
			assertEquals(WheelDrive.Mode.BRAKE, set.mode(i), "roue " + i);
			assertEquals(0.0, set.drive(i), EPSILON);
		}
	}

	@Test
	void handbrakeBrakesAllowedWheelsAndCutsTheMotor() {
		WheelSet set = applied(wheels(1, b -> b.handbrakeAllowed(false)), controls(0.0, -1.0, 0.0, false, true, true, 1.0, 0.0));
		assertEquals(WheelDrive.Mode.BRAKE, set.mode(0), "frein à main autorisé");
		assertEquals(WheelDrive.Mode.FREE, set.mode(1), "frein à main non autorisé : roue libre, moteur coupé");
		for (int i = 0; i < set.size(); i++) {
			assertTrue(set.mode(i) != WheelDrive.Mode.MOTOR, "aucune propulsion au frein à main, roue " + i);
		}
	}

	@Test
	void permanentBrakeHoldsItsWheelOnly() {
		WheelSet set = applied(wheels(2, b -> b.permanentBrake(true)), drive(0.0, -1.0, 0.0));
		assertEquals(WheelDrive.Mode.BRAKE, set.mode(2));
		assertEquals(WheelDrive.Mode.MOTOR, set.mode(0));
	}

	@Test
	void disabledPropulsionOrSteeringIsIgnored() {
		WheelSet set = applied(wheels(0, b -> b.propulsion(false)), drive(0.0, -1.0, 0.0));
		assertEquals(WheelDrive.Mode.FREE, set.mode(0), "propulsion coupée : roue libre");
		assertEquals(WheelDrive.Mode.MOTOR, set.mode(1));
		set = applied(wheels(1, b -> b.steering(false)), drive(0.0, 0.0, 1.0));
		assertEquals(0.0, set.steerAngle(1), EPSILON, "braquage coupé");
		assertTrue(set.steerAngle(0) > 0.0 && set.steerAngle(0) <= MAX_STEER + EPSILON, "les autres braquent : " + set.steerAngle(0));
		assertTrue(set.steerAngle(2) < 0.0 && set.steerAngle(3) < 0.0, "arrière à l'opposé");
	}

	@Test
	void inversionsFlipPropulsionAndSteering() {
		WheelSet set = applied(wheels(0, b -> b.invertPropulsion(true)), drive(0.0, -1.0, 1.0));
		assertEquals(-1.0, set.drive(0), EPSILON, "propulsion inversée");
		assertEquals(1.0, set.drive(1), EPSILON);
		set = applied(wheels(1, b -> b.invertSteering(true)), drive(0.0, 0.0, 1.0));
		assertEquals(-MAX_STEER, set.steerAngle(1), EPSILON, "braquage inversé : miroir de son angle d'épure (roue intérieure)");
		WheelSet plain = applied(wheels(), drive(0.0, 0.0, 1.0));
		for (int i : new int[] {0, 2, 3}) {
			assertEquals(plain.steerAngle(i), set.steerAngle(i), EPSILON, "les autres roues n'en sont pas changées, roue " + i);
		}
	}

	@Test
	void overridesReplacePilotCommandsEvenWithoutPilot() {
		WheelSet set = applied(wheels(3, b -> b.propulsionOverride(0.5)), WheelDrive.Controls.IDLE);
		assertEquals(WheelDrive.Mode.MOTOR, set.mode(3), "forçage de propulsion sans pilote");
		assertEquals(0.5, set.drive(3), EPSILON);
		assertEquals(WheelDrive.Mode.FREE, set.mode(0), "les autres roulent libres pendant qu'une roue propulse");
		set = applied(wheels(3, b -> b.propulsionOverride(0.5)), drive(0.0, -1.0, 0.0));
		assertEquals(0.5, set.drive(3), EPSILON, "le forçage remplace la commande du pilote");

		set = applied(wheels(0, b -> b.steeringOverride(-0.5)), controls(0.0, 0.0, 1.0, false, true, false, 1.0, 20.0));
		assertEquals(-0.5 * MAX_STEER, set.steerAngle(0), EPSILON, "braquage forcé : instantané, sans réduction avec la vitesse");
		assertEquals(WheelDrive.LATERAL_GRIP_SHARE * WheelSet.Spec.DEFAULT_FRICTION * 9.81, lateralDemand(set, 1, 20.0), 1.0e-9,
			"les autres suivent le pilote, réduits à 20 m/s (borne d'adhérence)");
		set = applied(wheels(4, b -> b.steeringOverride(1.0)), WheelDrive.Controls.IDLE);
		assertEquals(MAX_STEER, set.steerAngle(4), EPSILON, "forçage d'une roue au centre : côté +1");
		set = applied(wheels(2, b -> b.steeringOverride(1.0).invertSteering(true)), WheelDrive.Controls.IDLE);
		assertEquals(MAX_STEER, set.steerAngle(2), EPSILON, "forçage d'une roue arrière inversée : côté −1, inversé");
	}

	@Test
	void noEnergyMeansNeitherPropulsionNorSteering() {
		WheelSet set = applied(wheels(0, b -> b.steeringOverride(1.0)), controls(0.0, -1.0, 1.0, false, true, false, 0.0, 0.0));
		for (int i = 0; i < set.size(); i++) {
			assertEquals(WheelDrive.Mode.DAMPENER_BRAKE, set.mode(i), "sans énergie : les freins restent, roue " + i);
			assertEquals(0.0, set.steerAngle(i), EPSILON, "sans énergie : aucun braquage (forçage compris), roue " + i);
		}
		assertEquals(0.0, set.energy(), EPSILON);
		applied(set, controls(0.0, -1.0, 0.0, false, true, false, 0.25, 0.0));
		assertEquals(0.25, set.energy(), EPSILON, "facteur d'énergie transmis au solveur");
		assertEquals(WheelDrive.Mode.MOTOR, set.mode(1));
	}

	@Test
	void specClampsAndNormalizes() {
		WheelSet.Spec spec = WheelSet.Spec.builder(WheelSize.MEDIUM).axis(2.0, 0.0, 0.0).up(0.5, 3.0, 0.0).maxSteer(2.0).propulsionOverride(-4.0)
			.travel(-1.0).build();
		assertEquals(1.0, spec.axisX(), EPSILON, "axe normalisé");
		assertEquals(0.0, spec.upX(), EPSILON, "haut rendu orthogonal à l'axe");
		assertEquals(1.0, spec.upY(), EPSILON);
		assertEquals(WheelSet.Spec.MAX_STEER, spec.maxSteer(), EPSILON, "braquage borné à 45°");
		assertEquals(-1.0, spec.propulsionOverride(), EPSILON, "forçage borné");
		assertEquals(0.0, spec.travel(), EPSILON, "course positive");
		WheelSet.Spec defaults = WheelSet.Spec.builder(WheelSize.LARGE).build();
		assertEquals(WheelSize.LARGE.definition().stiffnessRef(), defaults.stiffness(), EPSILON, "force 50 % : k = k_ref");
		assertEquals(0.8, defaults.dampingRatio(), EPSILON, "amortissement 40 % : ζ = 0,8");
		assertEquals(450_000.0, defaults.maxPower(), 1.0e-6, "450 kW");
		assertEquals(defaults, defaults.toBuilder().build(), "copie modifiable fidèle");
	}
}
