package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.ShipImpact;
import java.util.Locale;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Lot R0 (WHEELS_DESIGN, critères A1, A2, A3, A5, A7, A8, A9, A10 au niveau du cœur) : le rover de 12 t sur quatre roues 1×1 en
 * monde synthétique, par le vrai chemin {@code ContactSolver} (roues résolues avec les contacts). Mesures journalisées.
 */
class WheelSolverTest {
	private static final int FLOOR = 64;
	private static final double G = 9.81;
	/** Pente 1:2 : 26,57°. */
	private static final double SLOPE = Math.atan(0.5);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static void log(String format, Object... args) {
		System.out.println("[roues] " + String.format(Locale.ROOT, format, args));
	}

	private static WheelRig settledRover(CollisionWorld world, WheelDrive.Controls controls) {
		WheelRig rig = WheelRig.rover(world).placeOnGround(10.0, FLOOR, 10.0);
		rig.controls = controls;
		rig.ticks(60);
		return rig;
	}

	private static WheelDrive.Controls idle() {
		return WheelRig.controls(0, 0, 0, 0, false, true, false);
	}

	private static WheelDrive.Controls forward() {
		return WheelRig.controls(0, 0, -1, 0, false, true, false);
	}

	private static WheelDrive.Controls brake() {
		return WheelRig.controls(0, 0, 0, 0, true, true, false);
	}

	private static WheelDrive.Controls freeRolling() {
		return WheelRig.controls(0, 0, 0, 0, false, false, false);
	}

	// --- A1 : repos ------------------------------------------------------------------------------------

	@Test
	void staticCompressionIsWeightOverStiffness() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), idle());
		double k = WheelSize.SMALL.definition().stiffnessRef();
		double expected = rig.mass() * G / (4.0 * k);
		double first = rig.chassisBottom();
		rig.ticks(40);
		double height = rig.chassisBottom();
		log("compression statique : %.5f bloc (attendu m·g/4k = %.5f), écart %.3f %% ; garde au sol %.4f", rig.meanCompression(), expected,
			100.0 * (rig.meanCompression() - expected) / expected, height - FLOOR);
		for (int i = 0; i < 4; i++) {
			assertEquals(expected, rig.wheels.compression(i), 0.02 * expected, "roue " + i);
			assertEquals(rig.mass() * G / 4.0, rig.wheels.load(i), 0.02 * rig.mass() * G / 4.0, "effort roue " + i);
		}
		assertEquals(first, height, 0.005, "hauteur stable à ±0,005 après 3 s");
		assertTrue(rig.body.isSupported(), "les roues portent : appui");
		assertTrue(rig.body.wheelsTouching(), "roues au sol");
		assertEquals(0.0, rig.wheels.totalPower(), "aucune puissance au repos");
	}

	@Test
	void restingSixThousandTicksHasNoImpactAndNoDrift() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), idle());
		rig.ticks(40);
		Vector3d start = new Vector3d(rig.state.position);
		double maxDeviation = 0.0;
		for (int tick = 0; tick < 6000; tick++) {
			rig.tick();
			maxDeviation = Math.max(maxDeviation, rig.state.position.distance(start));
		}
		log("repos 6 000 ticks : écart maximal %.2e bloc, vitesse finale %.2e m/s, %d choc(s)", maxDeviation, rig.state.velocity.length(),
			rig.impacts.size());
		assertTrue(rig.impacts.isEmpty(), "aucun choc au repos : " + rig.impacts);
		assertTrue(maxDeviation < 0.005, "pose stable : " + maxDeviation);
		assertTrue(rig.state.velocity.length() < 0.01, "sous le seuil de sommeil : " + rig.state.velocity.length());
		assertTrue(rig.body.isSupported(), "appui (sommeil possible)");
	}

	@Test
	void offCentreLoadDoesNotCreepWhenFreeRolling() {
		// 3 t de plus à l'avant (60 % de la charge devant) sur des ressorts à 25 % : le véhicule pique du nez de 1,7°. Une normale de
		// support qui suivrait le véhicule pousserait vers l'avant de m·g·sin 1,7° (plus que le roulement C_rr) ; celle de la face
		// du sol reste verticale.
		double k = 0.5 * WheelSize.SMALL.definition().stiffnessRef();
		WheelRig rig = WheelRig.rover(WheelTestWorld.floor(FLOOR), b -> b.stiffness(k), r -> r.block(1, 1, 0, 3000.0)).placeOnGround(10.0, FLOOR,
			10.0);
		rig.controls = idle();
		rig.ticks(100);
		Vector3d forwardAxis = rig.state.rotation.transform(new Vector3d(0.0, 0.0, -1.0));
		double pitch = Math.toDegrees(Math.asin(-forwardAxis.y));
		rig.controls = freeRolling();
		Vector3d start = new Vector3d(rig.state.position);
		rig.ticks(200);
		double creep = rig.state.position.distance(start);
		log("charge décentrée (piqué %.2f°), roue libre à plat : déplacement %.2e bloc en 10 s", pitch, creep);
		assertTrue(pitch > 1.0, "le véhicule pique du nez : " + pitch);
		assertTrue(creep < 0.01, "aucune avance sans commande : " + creep);
	}

	// --- A2 : pas de rebond --------------------------------------------------------------------------------

	private record Drop(double dip, double rebound, double settle, int impacts, double maxImpactSpeed) {
	}

	/** Lâché roues à pleine détente {@code height} au-dessus du sol : creux sous la hauteur finale, rebond au-dessus, stabilisation. */
	private static Drop drop(double height) {
		WheelRig rig = WheelRig.rover(WheelTestWorld.floor(FLOOR)).placeOnGround(10.0, FLOOR + height, 10.0);
		rig.controls = idle();
		int ticks = 120;
		double[] heights = new double[ticks];
		for (int tick = 0; tick < ticks; tick++) {
			rig.tick();
			heights[tick] = rig.chassisBottom();
		}
		double rest = heights[ticks - 1];
		int lowest = 0;
		for (int tick = 0; tick < ticks; tick++) {
			if (heights[tick] < heights[lowest]) {
				lowest = tick;
			}
		}
		double rebound = 0.0;
		for (int tick = lowest; tick < ticks; tick++) {
			rebound = Math.max(rebound, heights[tick] - rest);
		}
		int settled = ticks;
		while (settled > 0 && Math.abs(heights[settled - 1] - rest) <= 0.005) {
			settled--;
		}
		double maxSpeed = 0.0;
		for (ShipImpact impact : rig.impacts) {
			maxSpeed = Math.max(maxSpeed, impact.approachSpeed());
		}
		return new Drop(rest - heights[lowest], rebound, (settled + 1) * WheelRig.DT, rig.impacts.size(), maxSpeed);
	}

	@Test
	void halfBlockDropDoesNotBounce() {
		Drop drop = drop(0.5);
		log("chute de 0,5 bloc : creux %.4f sous la hauteur finale, rebond %.4f au-dessus, stabilisé (±0,005) en %.2f s, %d choc(s)",
			drop.dip(), drop.rebound(), drop.settle(), drop.impacts());
		assertTrue(drop.rebound() <= 0.03, "dépassement (rebond) ≤ 0,03 : " + drop.rebound());
		assertTrue(drop.settle() < 1.5, "stabilisé en moins de 1,5 s : " + drop.settle());
		assertTrue(drop.dip() < 0.1, "compression dynamique bornée : " + drop.dip());
		assertEquals(0, drop.impacts(), "aucun choc");
	}

	@Test
	void twoBlockDropDoesNoDamage() {
		Drop drop = drop(2.0);
		log("chute de 2 blocs : creux %.4f, rebond %.4f, stabilisé en %.2f s, %d choc(s) (max %.2f m/s)", drop.dip(), drop.rebound(),
			drop.settle(), drop.impacts(), drop.maxImpactSpeed());
		assertTrue(drop.maxImpactSpeed() < 5.0, "aucun choc qui abîme (≥ 5 m/s) : " + drop.maxImpactSpeed());
		assertTrue(drop.rebound() <= 0.03, "pas de rebond : " + drop.rebound());
	}

	// --- A8 : pas de traversée ------------------------------------------------------------------------------

	@Test
	void tenBlockDropStopsOnTheRimsNotTheHull() {
		WheelRig rig = WheelRig.rover(WheelTestWorld.floor(FLOOR)).placeOnGround(10.0, FLOOR + 10.0, 10.0);
		rig.controls = idle();
		double lowest = Double.POSITIVE_INFINITY;
		double fastest = 0.0;
		for (int tick = 0; tick < 100; tick++) {
			fastest = Math.max(fastest, rig.state.velocity.length());
			rig.tick();
			lowest = Math.min(lowest, rig.chassisBottom());
		}
		double suspensionImpulse = 0.0;
		double totalImpulse = 0.0;
		for (ShipImpact impact : rig.impacts) {
			totalImpulse += impact.impulse();
			if (isSuspensionBlock(rig, impact)) {
				suspensionImpulse += impact.impulse();
			}
		}
		log("chute de 10 blocs (%.1f m/s) : bas du châssis au plus bas %.4f au-dessus du sol, %d choc(s), %.0f %% de l'impulsion sur les "
			+ "suspensions, repos à %.4f", fastest, lowest - FLOOR, rig.impacts.size(), totalImpulse > 0 ? 100.0 * suspensionImpulse / totalImpulse : 0.0,
			rig.chassisBottom() - FLOOR);
		assertTrue(lowest - FLOOR > -0.05, "aucun point de coque à plus de 0,05 sous la surface : " + (lowest - FLOOR));
		assertTrue(!rig.impacts.isEmpty(), "l'atterrissage brutal est un choc");
		assertTrue(suspensionImpulse >= 0.5 * totalImpulse, "chocs surtout sur les suspensions");
		assertEquals(rig.mass() * G / (4.0 * WheelSize.SMALL.definition().stiffnessRef()), rig.meanCompression(), 0.005, "revenu au repos");
	}

	private static boolean isSuspensionBlock(WheelRig rig, ShipImpact impact) {
		for (WheelSet.Spec spec : rig.specs) {
			if (impact.localPoint().distanceTo(new net.minecraft.world.phys.Vec3(spec.localX(), spec.localY(), spec.localZ())) < 1.0e-9) {
				return true;
			}
		}
		return false;
	}

	@Test
	void wallCrashIsAnImpactOnTheSuspension() {
		// Mur de trois blocs en z = 3 (face nord à z = 4) ; rover à roues 2×2 (elles dépassent de 0,5 bloc devant le châssis : la
		// jante touche la première) lancé à 12 m/s vers lui en roue libre.
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR || (y <= FLOOR + 2 && z == 3) ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		WheelRig rig = WheelRig.rover(world, WheelSize.MEDIUM, b -> b, r -> {
		}).placeOnGround(10.0, FLOOR, 9.0);
		rig.controls = idle();
		rig.ticks(40);
		rig.controls = freeRolling();
		rig.state.velocity.set(0.0, 0.0, -12.0);
		double nearest = Double.POSITIVE_INFINITY;
		for (int tick = 0; tick < 40; tick++) {
			rig.tick();
			nearest = Math.min(nearest, rig.toWorld(1.5, 0.5, 0.0).z);
		}
		rig.controls = idle();
		rig.ticks(60);
		// Avant de la roue (2×2 : 1 bloc devant le centre du bloc de suspension, 0,5 devant le châssis).
		double wheelFront = rig.toWorld(1.5, 0.5, 0.0).z - 0.5;
		double suspension = 0.0;
		double hull = 0.0;
		for (ShipImpact impact : rig.impacts) {
			if (isSuspensionBlock(rig, impact)) {
				suspension = Math.max(suspension, impact.approachSpeed());
			} else {
				hull = Math.max(hull, impact.approachSpeed());
			}
		}
		log("rover à 12 m/s contre un mur : avant du châssis au plus près z = %.3f (mur en z = 4 ; roues 0,5 devant), choc sur une "
			+ "suspension à %.1f m/s, sur la coque à %.1f m/s (%d point(s)) ; avant des roues à z = %.3f 3 s plus tard", nearest, suspension, hull,
			rig.impacts.size(), wheelFront);
		assertTrue(nearest > 4.0 - 0.05, "pas de traversée");
		assertTrue(suspension > 5.0, "le choc est relevé sur la suspension (pas masqué par la jante partie dans le mur) : " + suspension);
	}

	// --- A7 : maintien en pente -------------------------------------------------------------------------------

	/** Rover sur un sol plat sous une gravité inclinée de 1:2 vers +Z (vers l'arrière) : une pente parfaite. */
	private static WheelRig onSlope(WheelDrive.Controls controls) {
		WheelRig rig = WheelRig.rover(WheelTestWorld.floor(FLOOR)).placeOnGround(10.0, FLOOR, 10.0);
		rig.gravity.set(0.0, -G * Math.cos(SLOPE), G * Math.sin(SLOPE));
		rig.controls = controls;
		return rig;
	}

	@Test
	void brakeHoldsOnAOneInTwoSlope() {
		WheelRig rig = onSlope(brake());
		rig.ticks(40);
		Vector3d start = new Vector3d(rig.state.position);
		rig.ticks(600);
		double drift = rig.state.position.distance(start);
		log("frein sur pente 1:2 : glissement %.2e bloc en 30 s, %.0f W", drift, rig.wheels.totalPower());
		assertTrue(drift <= 0.01, "≤ 0,01 bloc en 30 s : " + drift);
		assertEquals(0.0, rig.wheels.totalPower(), "aucune puissance au frein");
	}

	@Test
	void dampenerBrakeStopsAndHoldsOnTheSlope() {
		WheelRig rig = onSlope(idle());
		rig.ticks(40);
		Vector3d start = new Vector3d(rig.state.position);
		rig.ticks(600);
		double drift = rig.state.position.distance(start);
		log("frein des amortisseurs sur pente 1:2 : glissement %.2e bloc en 30 s", drift);
		assertTrue(drift <= 0.01, "≤ 0,01 bloc en 30 s : " + drift);
	}

	@Test
	void freeRollingRollsDownTheSlope() {
		WheelRig rig = onSlope(freeRolling());
		rig.ticks(40);
		double v0 = rig.state.velocity.z;
		rig.ticks(40);
		double acceleration = (rig.state.velocity.z - v0) / (40 * WheelRig.DT);
		double expected = G * (Math.sin(SLOPE) - WheelSolver.ROLLING_RESISTANCE * Math.cos(SLOPE));
		log("roue libre sur pente 1:2 : %.3f m/s² (attendu g·(sin θ − C_rr·cos θ) = %.3f)", acceleration, expected);
		assertEquals(expected, acceleration, 0.03 * expected, "descend en roue libre");
	}

	// --- Roulement, disque de frottement, freinage ------------------------------------------------------------

	@Test
	void freeRollingDeceleratesByRollingResistance() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), freeRolling());
		rig.state.velocity.set(0.0, 0.0, -5.0);
		rig.ticks(20);
		double v0 = -rig.state.velocity.z;
		rig.ticks(200);
		double deceleration = (v0 + rig.state.velocity.z) / (200 * WheelRig.DT);
		double expected = WheelSolver.ROLLING_RESISTANCE * G;
		log("roue libre à plat : décélération %.4f m/s² (attendu C_rr·g = %.4f), %.0f W", deceleration, expected, rig.wheels.totalPower());
		assertEquals(expected, deceleration, 0.05 * expected, "C_rr");
		assertEquals(0.0, rig.wheels.totalPower(), "aucune puissance en roue libre");
		assertTrue(Math.abs(rig.state.velocity.x) < 1.0e-3, "pas de dérive latérale");
	}

	@Test
	void frictionDiskBoundsDiagonalSliding() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), brake());
		// Glissade à 45° entre l'avant et la droite : roulement et latérale saturent ensemble.
		rig.state.velocity.set(4.0, 0.0, -4.0);
		rig.tick();
		double v0 = rig.state.velocity.length();
		rig.ticks(6);
		double deceleration = (v0 - rig.state.velocity.length()) / (6 * WheelRig.DT);
		double mu = WheelSet.Spec.DEFAULT_FRICTION;
		log("glissade diagonale freinée : décélération %.3f m/s² (μ·g = %.3f, sans disque √2·μ·g = %.3f)", deceleration, mu * G,
			Math.sqrt(2.0) * mu * G);
		assertEquals(mu * G, deceleration, 0.08 * mu * G, "l'effort tangent total reste dans le disque μ·λ");
	}

	/** Distance d'arrêt au frein depuis {@code speed} m/s sur le monde {@code world}. */
	private static double brakingDistance(CollisionWorld world, double speed, int maxTicks) {
		WheelRig rig = settledRover(world, idle());
		rig.state.velocity.set(0.0, 0.0, -speed);
		rig.controls = freeRolling();
		rig.ticks(2);
		rig.controls = brake();
		double start = rig.state.position.z;
		for (int tick = 0; tick < maxTicks && rig.state.velocity.length() > 0.01; tick++) {
			rig.tick();
		}
		return start - rig.state.position.z;
	}

	@Test
	void brakingFromFifteenStopsWithinTwentyBlocks() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), idle());
		rig.state.velocity.set(0.0, 0.0, -15.0);
		rig.controls = freeRolling();
		rig.ticks(2);
		rig.controls = brake();
		double startZ = rig.state.position.z;
		double startYaw = rig.yaw();
		double maxYaw = 0.0;
		for (int tick = 0; tick < 200 && rig.state.velocity.length() > 0.01; tick++) {
			rig.tick();
			maxYaw = Math.max(maxYaw, Math.abs(rig.yaw() - startYaw));
		}
		double distance = startZ - rig.state.position.z;
		log("freinage depuis 15 m/s : arrêt en %.2f blocs, lacet %.2f°, %d choc(s)", distance, Math.toDegrees(maxYaw), rig.impacts.size());
		assertTrue(distance <= 20.0, "arrêt ≤ 20 blocs : " + distance);
		assertTrue(Math.toDegrees(maxYaw) <= 5.0, "lacet ≤ 5° : " + Math.toDegrees(maxYaw));
		assertTrue(rig.impacts.isEmpty(), "aucun choc");
	}

	@Test
	void iceBrakesAtLeastFiveTimesLonger() {
		CollisionWorld stone = WheelTestWorld.floor(FLOOR);
		CollisionWorld ice = WheelTestWorld.floor(FLOOR).surfaces((x, y, z) -> CollisionWorld.Surface.of(0.98F, 1.0F));
		double onStone = brakingDistance(stone, 10.0, 400);
		double onIce = brakingDistance(ice, 10.0, 1200);
		log("freinage depuis 10 m/s : %.2f blocs sur la pierre, %.2f sur la glace (×%.1f)", onStone, onIce, onIce / onStone);
		assertTrue(onIce >= 5.0 * onStone, "glace : freinage ≥ 5× plus long");
	}

	// --- A3, A9 : propulsion et énergie -----------------------------------------------------------------------------

	@Test
	void fullThrottleIsCappedAtFourTimesFiftyKilowatts() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), idle());
		rig.state.velocity.set(0.0, 0.0, -3.0);
		rig.controls = forward();
		double min = Double.POSITIVE_INFINITY;
		double max = 0.0;
		int samples = 0;
		for (int tick = 0; tick < 200; tick++) {
			rig.tick();
			double speed = rig.state.velocity.length();
			if (speed > 3.5 && speed < 12.0) {
				min = Math.min(min, rig.wheels.totalPower());
				max = Math.max(max, rig.wheels.totalPower());
				samples++;
			}
		}
		double cap = 4 * WheelSize.SMALL.definition().maxPowerMW() * 1.0e6;
		log("plein gaz de 3,5 à 12 m/s : %.1f à %.1f kW (plafond %.0f kW, %d ticks)", min / 1e3, max / 1e3, cap / 1e3, samples);
		assertTrue(samples > 10, "mesure sur la plage");
		assertEquals(cap, min, 0.1 * cap, "puissance au plafond");
		assertEquals(cap, max, 0.1 * cap, "puissance au plafond");
	}

	@Test
	void straightLineFromRest() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), idle());
		rig.controls = forward();
		double startX = rig.state.position.x;
		double startYaw = rig.yaw();
		double maxLateral = 0.0;
		double maxYaw = 0.0;
		for (int tick = 0; tick < 100; tick++) {
			rig.tick();
			maxLateral = Math.max(maxLateral, Math.abs(rig.state.position.x - startX));
			maxYaw = Math.max(maxYaw, Math.abs(rig.yaw() - startYaw));
		}
		double speed = rig.state.velocity.length();
		// Borne physique : 4 × 50 kW sur 5 s donnent au plus ½·m·v² = 1 MJ, soit 12,9 m/s pour 12 t (voir le bilan R0).
		double energyBound = Math.sqrt(2.0 * 4 * WheelSize.SMALL.definition().maxPowerMW() * 1.0e6 * 5.0 / rig.mass());
		log("ligne droite, W pendant 5 s : %.2f m/s (borne énergétique %.2f), écart latéral %.2e, lacet %.3f°, %.0f kW", speed, energyBound,
			maxLateral, Math.toDegrees(maxYaw), rig.wheels.totalPower() / 1e3);
		assertTrue(speed > 0.9 * energyBound && speed <= energyBound, "accélération au plafond de puissance : " + speed);
		assertTrue(maxLateral <= 0.3, "écart latéral ≤ 0,3 : " + maxLateral);
		assertTrue(Math.toDegrees(maxYaw) <= 2.0, "lacet ≤ 2° : " + Math.toDegrees(maxYaw));
	}

	@Test
	void cruiseAtTopSpeedCostsRollingResistance() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), idle());
		rig.state.velocity.set(0.0, 0.0, -WheelSize.SMALL.definition().defaultMaxSpeed());
		rig.controls = forward();
		rig.ticks(60);
		double speed = rig.state.velocity.length();
		double expected = WheelSolver.ROLLING_RESISTANCE * rig.mass() * G * speed;
		log("croisière à %.2f m/s : %.2f kW (C_rr·m·g·v = %.2f kW)", speed, rig.wheels.totalPower() / 1e3, expected / 1e3);
		assertEquals(WheelSize.SMALL.definition().defaultMaxSpeed(), speed, 0.1, "vitesse max tenue");
		assertEquals(expected, rig.wheels.totalPower(), 0.25 * expected, "croisière ≈ C_rr·m·g·v");
	}

	@Test
	void noEnergyMeansNoPropulsionButBrakesHold() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), idle());
		double rest = rig.meanCompression();
		rig.controls = new WheelDrive.Controls(0, 0, -1, 0, false, true, false, 0.0, 0, 0, -1, 0, 1, 0, 0);
		Vector3d start = new Vector3d(rig.state.position);
		rig.ticks(100);
		log("sans énergie, W : déplacement %.2e, compression %.4f (repos %.4f), %.0f W", rig.state.position.distance(start), rig.meanCompression(), rest,
			rig.wheels.totalPower());
		assertTrue(rig.state.position.distance(start) < 1.0e-3, "aucune propulsion");
		assertEquals(rest, rig.meanCompression(), 0.02, "suspension active");
		assertEquals(0.0, rig.wheels.totalPower(), "rien de consommé");
		assertEquals(WheelDrive.Mode.DAMPENER_BRAKE, rig.wheels.mode(0), "les freins tiennent");
	}

	// --- A4 : virage ------------------------------------------------------------------------------------------------

	@Test
	void steeringRightTurnsRight() {
		WheelRig rig = settledRover(WheelTestWorld.floor(FLOOR), idle());
		rig.state.velocity.set(0.0, 0.0, -8.0);
		rig.controls = WheelRig.controls(0, 0, -1, 1.0, false, true, false);
		double startYaw = rig.yaw();
		rig.ticks(40);
		double turned = rig.yaw() - startYaw;
		double speed = rig.state.velocity.length();
		double rate = rig.state.angularVelocity.y;
		double radius = Math.abs(rate) > 1.0e-6 ? speed / Math.abs(rate) : Double.POSITIVE_INFINITY;
		Vector3d up = rig.state.rotation.transform(new Vector3d(0.0, 1.0, 0.0));
		log("braquage à droite à 8 m/s : lacet %.1f° en 2 s, rayon %.1f blocs, roulis %.2f°", Math.toDegrees(turned), radius,
			Math.toDegrees(Math.acos(Math.min(1.0, up.y))));
		assertTrue(turned < -0.1, "le véhicule tourne à droite (lacet négatif) : " + turned);
		assertTrue(up.y > 0.9, "pas de retournement");
		assertTrue(rig.wheels.steerAngle(0) * rig.wheels.steerAngle(2) < 0.0, "roues arrière braquées à l'opposé des avant");
	}

	// --- Jante -----------------------------------------------------------------------------------------------------

	@Test
	void wheelDrivenIntoAWallIsStoppedByItsRim() {
		// Mur d'un bloc devant (z < 4 de la case z = 3 : face nord à z = 4) : les roues avant le heurtent.
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR || (y == FLOOR && z == 3) ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		WheelRig rig = WheelRig.rover(world).placeOnGround(10.0, FLOOR, 6.0);
		rig.controls = idle();
		rig.ticks(60);
		rig.controls = forward();
		double lowest = Double.POSITIVE_INFINITY;
		for (int tick = 0; tick < 100; tick++) {
			rig.tick();
			lowest = Math.min(lowest, rig.toWorld(0.5, 0.5, 0.0).z);
		}
		log("roues avant contre un mur d'un bloc : avant du châssis au plus près z = %.3f (mur en z = 4), %d choc(s)", lowest, rig.impacts.size());
		assertTrue(lowest > 4.0 - 0.05, "le mur arrête le véhicule");
	}

	@Test
	void symmetricClampNeverThrows() {
		// Comme Math.clamp pour des valeurs finies, bit à bit (zéros signés compris) ; une borne ou une valeur non finie donne 0 au lieu
		// d'une exception en plein tick du serveur.
		double[] values = {-3.5, -0.0, 0.0, 0.25, 7.0, 1.0e300};
		double[] bounds = {0.0, 0.5, 2.0, 1.0e6, Double.POSITIVE_INFINITY};
		for (double value : values) {
			for (double bound : bounds) {
				org.junit.jupiter.api.Assertions.assertEquals(Double.doubleToRawLongBits(Math.clamp(value, -bound, bound)),
					Double.doubleToRawLongBits(WheelSolver.clampSymmetric(value, bound)), value + " dans ±" + bound);
			}
		}
		org.junit.jupiter.api.Assertions.assertEquals(0.0, WheelSolver.clampSymmetric(1.0, Double.NaN));
		org.junit.jupiter.api.Assertions.assertEquals(0.0, WheelSolver.clampSymmetric(Double.NaN, 1.0));
		org.junit.jupiter.api.Assertions.assertEquals(0.0, WheelSolver.clampSymmetric(1.0, -1.0));
	}
}
