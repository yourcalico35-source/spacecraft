package com.spacecraft.space.gravity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalMotion;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Chute dans le champ d'un vaisseau : le pas vanilla quand la gravité est droite, le pas à bord quand le vaisseau est penché. */
class FieldFallMotionTest {
	private static final Vec3 DOWN = new Vec3(0.0, -0.08, 0.0);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static Vec3 rotate(Quaterniond rotation, Vec3 v) {
		Vector3d out = rotation.transform(new Vector3d(v.x, v.y, v.z));
		return new Vec3(out.x, out.y, out.z);
	}

	/** {@code LivingEntity#travelInAir} : poussée horizontale entière, puis (y − g) × 0,98 et x, z × 0,91. */
	@Test
	void straightDownIsTheVanillaStep() {
		Vec3 velocity = new Vec3(0.21, -0.35, -0.12);
		Vec3 input = ShipLocalMotion.inputVector(0.0F, 0.98F, 0.02F, 35.0F);
		Vec3 steered = FieldFallMotion.steer(velocity, input, DOWN);
		assertEquals(0.0, steered.distanceTo(velocity.add(input)), 1.0e-15, "poussée des touches");
		Vec3 after = FieldFallMotion.fall(steered, DOWN, Vec3.ZERO);
		assertEquals(0.0, after.distanceTo(new Vec3(steered.x * 0.91F, (steered.y - 0.08) * 0.98F, steered.z * 0.91F)), 1.0e-15);
	}

	/**
	 * Même trajectoire que la physique à bord, dans le repère d'un vaisseau penché qui file à 20 m/s : rien ne change à l'attache. Générateur
	 * droit, penché de 45°, couché et retourné.
	 */
	@Test
	void tiltedMovingShipGivesTheStepAboard() {
		double half = 0.08 * Math.sqrt(0.5);
		for (Vec3 local : new Vec3[] {DOWN, new Vec3(0.0, -half, half), new Vec3(0.08, 0.0, 0.0), DOWN.scale(-1.0)}) {
			sameStepAboard(local);
		}
	}

	private static void sameStepAboard(Vec3 local) {
		Quaterniond ship = new Quaterniond().rotationXYZ(1.1, -0.6, 2.7);
		Vec3 frame = new Vec3(0.3, -0.2, 0.93);
		ShipAttachment aboard = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 40.0, 0.5), 0.0F, 0.0F);
		aboard.velocity = new Vec3(0.3, 0.3, -0.35);
		ShipLocalMotion.Params params = new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, local, 0.1F, 0.02F, 0.05F, 0.42F, 0.0F, false, false, false, 0.0F, -1,
			false, null).withField(1.0);
		Vec3 start = aboard.feet;
		Vec3 position = Vec3.ZERO;
		Vec3 velocity = frame.add(rotate(ship, aboard.velocity));
		Vec3 gravity = rotate(ship, local);
		for (int tick = 1; tick <= 30; tick++) {
			ShipLocalMotion.step(new ShipBlockStorage(), aboard, params, ShipLocalMotion.Input.NONE);
			position = position.add(velocity);
			velocity = FieldFallMotion.fall(velocity, gravity, frame);
			Vec3 expected = frame.scale(tick).add(rotate(ship, aboard.feet.subtract(start)));
			assertEquals(0.0, position.distanceTo(expected), 1.0e-9, "gravité locale " + local + ", position au tick " + tick);
		}
		assertTrue(aboard.feet.subtract(start).dot(local) > 10.0 * local.length(), "chute trop courte pour juger : " + aboard.feet);
	}

	/**
	 * Un vaisseau à 100 m/s passe sur un joueur immobile, le temps que sa boîte (21 ou 65 blocs) le traverse : il tombe vers le bas du
	 * vaisseau, sans rien prendre de sa vitesse.
	 */
	@Test
	void aFastShipPassingByDoesNotCarryThePlayer() {
		Vec3 ship = new Vec3(5.0, 0.0, 0.0);
		for (Vec3 gravity : new Vec3[] {DOWN, new Vec3(0.0, 0.08, 0.0), new Vec3(0.0, 0.0, 0.08)}) {
			for (int box : new int[] {21, 65}) {
				Vec3 velocity = Vec3.ZERO;
				for (int tick = 0; tick < box / 5; tick++) {
					velocity = FieldFallMotion.fall(velocity, gravity, ship);
				}
				assertEquals(0.0, velocity.x, 1.0e-12, "vitesse prise au vaisseau, boîte de " + box + " blocs, gravité " + gravity);
				assertTrue(velocity.dot(gravity) > 0.0, "aucune chute : " + velocity);
			}
		}
	}

	/** La traînée en travers freine toujours un joueur plus rapide que le vaisseau, sans jamais le faire repartir plus vite dans l'autre sens. */
	@Test
	void aFastPlayerIsStillSlowedNearASlowShip() {
		Vec3 ship = new Vec3(0.2, 0.0, 0.0);
		Vec3 after = FieldFallMotion.fall(new Vec3(3.0, 0.0, 0.0), DOWN, ship);
		assertEquals(0.2 + 2.8 * 0.91F, after.x, 1.0e-12, "même sens");
		Vec3 velocity = new Vec3(-3.0, 0.0, 0.0);
		Vec3 crossing = new Vec3(2.0, 0.0, 0.0);
		for (int tick = 0; tick < 60; tick++) {
			velocity = FieldFallMotion.fall(velocity, DOWN, crossing);
			assertTrue(velocity.x <= 0.0, "emporté par le vaisseau au tick " + tick + " : " + velocity);
		}
		assertTrue(velocity.x > -2.0 - 1.0e-9, "pas freiné : " + velocity);
	}

	/** À moins de 10 m/s du vaisseau (saut à bord d'un vaisseau lancé), le joueur prend toujours sa vitesse. */
	@Test
	void aPlayerAlreadyCloseToTheShipSpeedIsCarried() {
		Vec3 ship = new Vec3(0.0, 0.0, 1.0);
		Vec3 velocity = new Vec3(0.0, 0.42, 0.6);
		for (int tick = 0; tick < 60; tick++) {
			velocity = FieldFallMotion.fall(velocity, DOWN, ship);
		}
		assertEquals(1.0, velocity.z, 2.0e-3);
	}

	/** Les touches ne retiennent ni n'accélèrent la chute, quelle que soit sa direction ; le reste de leur poussée est gardé. */
	@Test
	void keysNeverPushAlongGravity() {
		Vec3 sideways = new Vec3(0.08, 0.0, 0.0);
		assertEquals(0.0, FieldFallMotion.steer(Vec3.ZERO, new Vec3(-0.02, 0.0, 0.0), sideways).length(), 1.0e-15, "contre la gravité");
		assertEquals(0.0, FieldFallMotion.steer(Vec3.ZERO, new Vec3(-0.02, 0.0, 0.01), sideways).distanceTo(new Vec3(0.0, 0.0, 0.01)), 1.0e-15);
		Vec3 tilted = new Vec3(0.05, -0.06, 0.02);
		assertEquals(0.0, FieldFallMotion.steer(Vec3.ZERO, new Vec3(0.01, 0.0, -0.02), tilted).dot(tilted), 1.0e-15);
	}

	@Test
	void slowFallingLimitsTheFallOnly() {
		Vec3 up = new Vec3(0.0, 0.08, 0.0);
		assertEquals(0.0, FieldFallMotion.slowed(up, new Vec3(0.3, 0.5, 0.0)).distanceTo(new Vec3(0.0, 0.01, 0.0)), 1.0e-15, "en chute vers le haut");
		assertEquals(up, FieldFallMotion.slowed(up, new Vec3(0.0, -0.5, 0.0)), "en montée : gravité entière");
		Vec3 weak = new Vec3(0.0, -0.005, 0.0);
		assertEquals(weak, FieldFallMotion.slowed(weak, new Vec3(0.0, -0.5, 0.0)), "déjà sous la limite");
		assertEquals(Vec3.ZERO, FieldFallMotion.slowed(Vec3.ZERO, new Vec3(0.0, -0.5, 0.0)), "sans gravité");
	}
}
