package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.collision.CollisionWorld;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Adhérence en virage (WHEELS_DESIGN, « Adhérence en virage (2026-10-29) ») : rover, camion et porteur du banc (mêmes plans et
 * masses que les GameTests, {@code WheelVehicles}), réglages d'usine, sur la pierre, par le vrai chemin {@code ContactSolver}.
 * Scénarios : (a) départ arrêté W + A tenus ; (b) à 8 m/s, W + A ; (c) A sans W (roue libre ; frein des amortisseurs) ; (d) freinage
 * (Espace) en virage, comparé au freinage en ligne droite depuis la même vitesse. Mesures journalisées ({@code [Wheels]}) : dérive de
 * la caisse {@code β = atan(v_lat/v_long)} au centre de masse et au train arrière, glissement latéral de chaque roue au sol (vitesse du
 * point d'appui le long de l'axe de roue), rayon obtenu {@code v/ω} et rayon géométrique (centre visé par les roues braquées).
 */
class WheelGripTest {
	private static final int FLOOR = 64;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static void log(String format, Object... args) {
		System.out.println("[Wheels] " + String.format(Locale.ROOT, format, args));
	}

	// --- Véhicules du banc (plans et masses des GameTests : WheelVehicles) ---------------------------------------------------

	/** V1 : châssis 3 × 5 d'armure légère, roues 1×1 aux coins, poste, batterie et quatre armures au-dessus (≈ 12,1 t). */
	static WheelRig rover(CollisionWorld world) {
		WheelRig rig = new WheelRig(world);
		double wheel = WheelSize.SMALL.definition().massKg();
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 4; z++) {
				boolean corner = (x == 0 || x == 2) && (z == 0 || z == 4);
				rig.block(x, 0, z, corner ? wheel : 500.0);
				if (corner) {
					rig.wheel(x, 0, z, x == 0 ? -1.0 : 1.0, 0.0, 0.0, WheelSize.SMALL, b -> b);
				}
			}
		}
		rig.block(1, 1, 1, 1200.0).block(1, 1, 3, 1000.0);
		for (int[] p : new int[][] {{0, 1}, {2, 1}, {0, 3}, {2, 3}}) {
			rig.block(p[0], 1, p[1], 500.0);
		}
		return rig.build();
	}

	/** V2 : châssis 5 × 9, roues 2×2 en z = 1 et 7, poste, deux batteries, dix armures au-dessus (≈ 35,1 t). */
	static WheelRig truck(CollisionWorld world) {
		WheelRig rig = new WheelRig(world);
		double wheel = WheelSize.MEDIUM.definition().massKg();
		for (int x = 0; x <= 4; x++) {
			for (int z = 0; z <= 8; z++) {
				boolean isWheel = (x == 0 || x == 4) && (z == 1 || z == 7);
				rig.block(x, 0, z, isWheel ? wheel : 500.0);
				if (isWheel) {
					rig.wheel(x, 0, z, x == 0 ? -1.0 : 1.0, 0.0, 0.0, WheelSize.MEDIUM, b -> b);
				}
			}
		}
		rig.block(2, 1, 1, 1200.0).block(1, 1, 4, 1000.0).block(3, 1, 4, 1000.0);
		for (int x = 0; x <= 4; x++) {
			rig.block(x, 1, 6, 500.0);
		}
		for (int[] p : new int[][] {{0, 2}, {4, 2}, {0, 3}, {4, 3}, {2, 5}}) {
			rig.block(p[0], 1, p[1], 500.0);
		}
		return rig.build();
	}

	/** V3 : châssis 7 × 13, roues 3×3 en z = 2, 6 et 10, poste, petit réacteur, treize armures lourdes (≈ 110,7 t). */
	static WheelRig carrier(CollisionWorld world) {
		WheelRig rig = new WheelRig(world);
		double wheel = WheelSize.LARGE.definition().massKg();
		for (int x = 0; x <= 6; x++) {
			for (int z = 0; z <= 12; z++) {
				boolean isWheel = (x == 0 || x == 6) && (z == 2 || z == 6 || z == 10);
				rig.block(x, 0, z, isWheel ? wheel : 500.0);
				if (isWheel) {
					rig.wheel(x, 0, z, x == 0 ? -1.0 : 1.0, 0.0, 0.0, WheelSize.LARGE, b -> b);
				}
			}
		}
		rig.block(3, 1, 1, 1200.0).block(3, 1, 6, 2500.0);
		for (int[] p : new int[][] {{1, 3}, {5, 3}, {1, 5}, {5, 5}, {1, 7}, {5, 7}, {1, 9}, {5, 9}, {3, 3}, {3, 9}, {2, 11}, {4, 11}, {3, 5}}) {
			rig.block(p[0], 1, p[1], 3300.0);
		}
		return rig.build();
	}

	// --- Mesures ------------------------------------------------------------------------------------------------------------

	/** Une mesure en fin de tick. */
	record Sample(double speed, double beta, double betaRear, double radius, double geometricRadius, double maxSlip, double tilt) {
	}

	/** Pilote du banc : W (commande avant dans [0, 1]), consigne de braquage limitée en vitesse comme au serveur, frein, amortisseurs. */
	static final class Driver {
		final WheelRig rig;
		double steer;

		Driver(WheelRig rig) {
			this.rig = rig;
		}

		void tick(double forward, double steerTarget, boolean brake, boolean dampeners) {
			steer = WheelDrive.steer(steer, steerTarget, true, WheelRig.DT);
			rig.controls = WheelRig.controls(0, 0, -forward, steer, brake, dampeners, false);
			rig.tick();
		}
	}

	/** Vitesse d'un point monde dans le repère de la caisse : {@code (avant, droite)}. */
	private static double[] bodyVelocity(WheelRig rig, Vector3d point) {
		Vector3d v = new Vector3d(rig.state.angularVelocity).cross(new Vector3d(point).sub(rig.state.position)).add(rig.state.velocity);
		return new double[] {v.dot(rig.state.rotation.transform(new Vector3d(0.0, 0.0, -1.0))), v.dot(rig.state.rotation.transform(new Vector3d(1.0, 0.0, 0.0)))};
	}

	static Sample sample(WheelRig rig) {
		double speed = Math.hypot(rig.state.velocity.x, rig.state.velocity.z);
		double[] com = bodyVelocity(rig, rig.state.position);
		double beta = Math.toDegrees(Math.atan2(com[1], Math.abs(com[0])));
		// Train arrière : milieu des roues derrière le centre de masse.
		double rearZ = 0.0;
		int rear = 0;
		double centreX = 0.0;
		for (int i = 0; i < rig.wheels.size(); i++) {
			WheelSet.Spec spec = rig.wheels.spec(i);
			centreX += spec.x();
			if (spec.z() > rig.centerOfMass.z + WheelDrive.CENTER_DEADBAND) {
				rearZ += spec.z();
				rear++;
			}
		}
		double[] back = bodyVelocity(rig, rig.toWorld(centreX / rig.wheels.size(), 0.0, rearZ / Math.max(1, rear)));
		double betaRear = Math.toDegrees(Math.atan2(back[1], Math.abs(back[0])));
		double yawRate = rig.state.angularVelocity.y;
		double radius = Math.abs(yawRate) > 1.0e-6 ? speed / Math.abs(yawRate) : Double.POSITIVE_INFINITY;
		double maxSlip = 0.0;
		double geometric = 0.0;
		int steered = 0;
		for (int i = 0; i < rig.wheels.size(); i++) {
			WheelState w = rig.wheels.states[i];
			if (!w.touching) {
				continue;
			}
			// Point d'appui à la pose courante (sol plat : sous le centre de roue, le long du haut de la suspension) et axe de roue braqué.
			WheelSet.Spec spec = rig.wheels.spec(i);
			double drop = Math.clamp(w.gap, 0.0, spec.travel()) + spec.radius();
			Vector3d contact = rig.toWorld(w.topX - w.upX * drop, w.topY - w.upY * drop, w.topZ - w.upZ * drop);
			Vector3d axle = rig.state.rotation.transform(new Vector3d(w.axleX, w.axleY, w.axleZ));
			Vector3d pv = new Vector3d(rig.state.angularVelocity).cross(new Vector3d(contact).sub(rig.state.position)).add(rig.state.velocity);
			maxSlip = Math.max(maxSlip, Math.abs(pv.dot(axle)));
			// Rayon géométrique : où la normale au sens de roulement de la roue coupe la latérale du centre de masse.
			if (Math.abs(w.steer) > 1.0e-6) {
				double along = rig.centerOfMass.z - spec.z();
				double across = spec.x() + Math.signum(spec.axisX()) * WheelGeometry.lateralOffset(spec.size()) - rig.centerOfMass.x;
				geometric += Math.abs(across + along / Math.tan(w.steer));
				steered++;
			}
		}
		Vector3d up = rig.state.rotation.transform(new Vector3d(0.0, 1.0, 0.0));
		return new Sample(speed, beta, betaRear, radius, steered > 0 ? geometric / steered : Double.POSITIVE_INFINITY, maxSlip,
			Math.toDegrees(Math.acos(Math.min(1.0, up.y))));
	}

	/** Moyennes d'une fenêtre de mesure. */
	static final class Window {
		int n;
		double speed, beta, betaRear, radius, geometric, slip, worstBeta, worstSlip, worstTilt;

		void add(Sample s) {
			n++;
			speed += s.speed();
			beta += s.beta();
			betaRear += s.betaRear();
			radius += s.radius();
			geometric += s.geometricRadius();
			slip += s.maxSlip();
			worstBeta = Math.max(worstBeta, Math.abs(s.beta()));
			worstSlip = Math.max(worstSlip, s.maxSlip());
			worstTilt = Math.max(worstTilt, s.tilt());
		}

		double meanBeta() {
			return beta / n;
		}

		double meanRadius() {
			return radius / n;
		}

		double meanGeometric() {
			return geometric / n;
		}

		double meanSlip() {
			return slip / n;
		}

		String describe() {
			return String.format(Locale.ROOT, "v %.2f m/s, β %.2f° (au pire %.2f°, train arrière %.2f°), R %.2f (géométrique %.2f), glissement "
				+ "latéral de la roue qui glisse le plus %.3f m/s (au pire %.3f), inclinaison max %.1f° [%d ticks]", speed / n, meanBeta(), worstBeta,
				betaRear / n, meanRadius(), meanGeometric(), meanSlip(), worstSlip, worstTilt, n);
		}
	}

	private static WheelRig settle(WheelRig rig) {
		rig.placeOnGround(10.0, FLOOR, 10.0);
		rig.controls = WheelRig.controls(0, 0, 0, 0, false, true, false);
		rig.ticks(60);
		return rig;
	}

	/** Lancé en ligne droite, W tenu, jusqu'à {@code speed}. */
	private static Driver launch(WheelRig rig, double speed) {
		Driver d = new Driver(rig);
		for (int tick = 0; rig.state.velocity.length() < speed && tick < 400; tick++) {
			d.tick(1.0, 0.0, false, true);
		}
		return d;
	}

	/** (a) départ arrêté, W et A (droite) tenus : braquage plein (après 0,75 s, tant que v ≤ 6 m/s ; au-delà il est réduit). */
	static Window scenarioA(WheelRig rig) {
		Driver d = new Driver(settle(rig));
		Window w = new Window();
		for (int tick = 1; tick <= 120; tick++) {
			d.tick(1.0, 1.0, false, true);
			Sample s = sample(rig);
			if (tick > 15 && s.speed() <= WheelDrive.STEER_FULL_SPEED) {
				w.add(s);
			}
		}
		return w;
	}

	/** (b) lancé à 8 m/s en ligne droite, puis W et A tenus 3 s ; mesuré de 1 à 3 s. */
	static Window scenarioB(WheelRig rig) {
		Driver d = launch(settle(rig), 8.0);
		Window w = new Window();
		for (int tick = 1; tick <= 60; tick++) {
			d.tick(1.0, 1.0, false, true);
			if (tick > 20) {
				w.add(sample(rig));
			}
		}
		return w;
	}

	/** (c) lancé à 4 m/s, W relâché, A tenu (roue libre, ou frein des amortisseurs) ; mesuré après 0,5 s tant que v > 0,5 m/s. */
	static Window scenarioC(WheelRig rig, boolean dampeners) {
		Driver d = launch(settle(rig), 4.0);
		Window w = new Window();
		for (int tick = 1; tick <= 80; tick++) {
			d.tick(0.0, 1.0, false, dampeners);
			if (tick > 10 && rig.state.velocity.length() > 0.5) {
				w.add(sample(rig));
			}
		}
		return w;
	}

	/** Freinage (d) : vitesse au départ, distance parcourue, dérive au pire (v > 0,5 m/s), lacet. */
	record Braking(double startSpeed, double distance, double worstBeta, double yaw, int ticks) {
		String describe() {
			return String.format(Locale.ROOT, "depuis %.2f m/s : arrêt en %.2f blocs (%d ticks), β au pire %.2f°, lacet %.1f°", startSpeed, distance, ticks,
				worstBeta, yaw);
		}
	}

	/**
	 * (d) Espace : après 1,5 s de virage W + A depuis 8 m/s (A gardé pendant le freinage), ou en ligne droite depuis {@code speed} (la
	 * vitesse du début du freinage en virage).
	 */
	static Braking scenarioD(WheelRig rig, boolean turning, double speed) {
		Driver d = launch(settle(rig), turning ? 8.0 : speed);
		if (turning) {
			for (int tick = 0; tick < 30; tick++) {
				d.tick(1.0, 1.0, false, true);
			}
		}
		double startSpeed = rig.state.velocity.length();
		double startYaw = rig.yaw();
		double path = 0.0;
		double worstBeta = 0.0;
		Vector3d last = new Vector3d(rig.state.position);
		int tick = 0;
		while (rig.state.velocity.length() > 0.05 && tick++ < 400) {
			d.tick(0.0, turning ? 1.0 : 0.0, true, true);
			path += rig.state.position.distance(last);
			last.set(rig.state.position);
			if (rig.state.velocity.length() > 0.5) {
				worstBeta = Math.max(worstBeta, Math.abs(sample(rig).beta()));
			}
		}
		return new Braking(startSpeed, path, worstBeta, Math.toDegrees(rig.yaw() - startYaw), tick);
	}

	/** Les quatre scénarios sur un véhicule, mesures journalisées et critères vérifiés. */
	private static void holdsItsLine(String name, Function<CollisionWorld, WheelRig> vehicle) {
		WheelRig probe = vehicle.apply(WheelTestWorld.floor(FLOOR));
		log("%s : %.1f t, centre de masse (%.2f ; %.2f ; %.2f)", name, probe.mass() / 1e3, probe.centerOfMass.x, probe.centerOfMass.y,
			probe.centerOfMass.z);
		Window a = scenarioA(vehicle.apply(WheelTestWorld.floor(FLOOR)));
		Window c = scenarioC(vehicle.apply(WheelTestWorld.floor(FLOOR)), false);
		Window cDampened = scenarioC(vehicle.apply(WheelTestWorld.floor(FLOOR)), true);
		Window b = scenarioB(vehicle.apply(WheelTestWorld.floor(FLOOR)));
		Braking turn = scenarioD(vehicle.apply(WheelTestWorld.floor(FLOOR)), true, 8.0);
		Braking straight = scenarioD(vehicle.apply(WheelTestWorld.floor(FLOOR)), false, turn.startSpeed());
		double ratioA = a.meanRadius() / c.meanRadius();
		double ratioD = turn.distance() / straight.distance();
		log("%s (a) départ arrêté, W + A, braquage plein : %s ; rayon / rayon de (c) %.2f", name, a.describe(), ratioA);
		log("%s (b) 8 m/s, W + A : %s", name, b.describe());
		log("%s (c) A, roue libre : %s", name, c.describe());
		log("%s (c) A, frein des amortisseurs : %s", name, cDampened.describe());
		log("%s (d) freinage en ligne droite %s", name, straight.describe());
		log("%s (d) freinage en virage %s ; rapport des distances %.2f", name, turn.describe(), ratioD);
		assertTrue(a.n >= 5, name + " (a) : fenêtre de braquage plein trop courte");
		assertTrue(a.meanSlip() <= 0.3, name + " (a) : glissement latéral ≤ 0,3 m/s : " + a.meanSlip());
		assertTrue(Math.abs(a.meanBeta()) <= 3.0, name + " (a) : β ≤ 3° : " + a.meanBeta());
		assertTrue(ratioA <= 1.3, name + " (a) : rayon ≤ 1,3 × celui de (c) : " + ratioA);
		assertTrue(b.worstBeta <= 4.0, name + " (b) : β ≤ 4° : " + b.worstBeta);
		assertTrue(b.worstTilt < 20.0, name + " (b) : pas de tonneau : " + b.worstTilt);
		assertTrue(ratioD <= 1.3, name + " (d) : freinage en virage ≤ 1,3 × la ligne droite : " + ratioD);
		assertTrue(turn.worstBeta() <= 8.0, name + " (d) : trajectoire gardée, pas de tête-à-queue : β " + turn.worstBeta());
	}

	@Test
	void roverHoldsItsLine() {
		holdsItsLine("rover", WheelGripTest::rover);
	}

	@Test
	void truckHoldsItsLine() {
		holdsItsLine("camion", WheelGripTest::truck);
	}

	@Test
	void carrierHoldsItsLine() {
		holdsItsLine("porteur", WheelGripTest::carrier);
	}

	@Test
	void iceStillSlides() {
		// Glace : la borne du braquage ne connaît que l'adhérence réglée (μ = 0,8) ; l'adhérence réelle (≈ 0,04) ne tient pas le virage.
		CollisionWorld ice = WheelTestWorld.floor(FLOOR).surfaces((x, y, z) -> CollisionWorld.Surface.of(0.98F, 1.0F));
		WheelRig rig = rover(ice);
		Driver d = new Driver(settle(rig));
		rig.state.velocity.set(0.0, 0.0, -8.0);
		Window w = new Window();
		for (int tick = 1; tick <= 40; tick++) {
			d.tick(0.0, 1.0, false, false);
			if (tick > 10) {
				w.add(sample(rig));
			}
		}
		log("glace, rover à 8 m/s en roue libre, A tenu : %s", w.describe());
		assertTrue(w.meanRadius() >= 3.0 * w.meanGeometric(), "sur la glace le rover glisse : rayon " + w.meanRadius() + " pour " + w.meanGeometric());
		assertTrue(w.meanSlip() >= 1.0, "glissement latéral sur la glace : " + w.meanSlip());
	}
}
