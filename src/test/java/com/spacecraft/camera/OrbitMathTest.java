package com.spacecraft.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.attach.AttachFrames;
import java.util.Random;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Composition de l'orientation de la caméra orbitale (CAMERA_DESIGN décision 1). */
class OrbitMathTest {
	private static void assertSameRotation(Quaterniondc expected, Quaterniondc actual, String message) {
		double dot = Math.abs(expected.dot(actual));
		assertTrue(1.0 - dot < 1.0e-12, message + " : " + expected + " / " + actual);
	}

	@Test
	void rearFrameIsTheVanillaCamera() {
		for (int yaw = -180; yaw <= 180; yaw += 15) {
			for (int pitch = -89; pitch <= 89; pitch += 17) {
				Quaterniond vanilla = new Quaterniond().rotationYXZ(Math.PI - Math.toRadians(yaw), -Math.toRadians(pitch), 0.0);
				assertSameRotation(vanilla, OrbitMath.compose(OrbitMath.REAR, yaw, pitch, 0.0, 0.0, new Quaterniond()), "lacet " + yaw + ", tangage " + pitch);
				// Décalages d'orbite : additifs au lacet et au tangage.
				Quaterniond shifted = new Quaterniond().rotationYXZ(Math.PI - Math.toRadians(yaw + 30.0), -Math.toRadians(Math.clamp(pitch + 10.0, -89.0, 89.0)), 0.0);
				assertSameRotation(shifted, OrbitMath.compose(OrbitMath.REAR, yaw, pitch, 30.0, 10.0, new Quaterniond()), "décalé");
			}
		}
	}

	@Test
	void mirrorMatchesVanillaFrontView() {
		for (int yaw = -180; yaw <= 180; yaw += 30) {
			for (int pitch = -80; pitch <= 80; pitch += 20) {
				// Vanilla : setRotation(yRot + 180, −xRot).
				Quaterniond vanilla = new Quaterniond().rotationYXZ(Math.PI - Math.toRadians(yaw + 180.0), Math.toRadians(pitch), 0.0);
				assertSameRotation(vanilla, OrbitMath.orbit(OrbitMath.REAR, yaw, pitch, 0.0, 0.0, 1.0, OrbitMath.MAX_PITCH, new Quaterniond()),
					"vue de face, lacet " + yaw + ", tangage " + pitch);
			}
		}
	}

	@Test
	void deckFrameMatchesAttachFrames() {
		Random random = new Random(7);
		for (int i = 0; i < 100; i++) {
			Quaterniond ship = new Quaterniond().rotationYXZ(random.nextDouble() * 6.0, random.nextDouble() * 3.0 - 1.5, random.nextDouble() * 6.0);
			float yaw = random.nextFloat() * 360.0F - 180.0F;
			float pitch = random.nextFloat() * 170.0F - 85.0F;
			Quaterniond frame = new Quaterniond(ship).mul(OrbitMath.REAR);
			assertSameRotation(AttachFrames.cameraRotation(ship, yaw, pitch, new Quaterniond()),
				OrbitMath.compose(frame, yaw, pitch, 0.0, 0.0, new Quaterniond()), "pose ⊗ rotY(π) ≡ AttachFrames.cameraRotation");
		}
	}

	@Test
	void composeAcceptsTheFrameAsDestination() {
		Quaterniond frame = new Quaterniond().rotationYXZ(0.3, -0.2, 0.9);
		Quaterniond expected = OrbitMath.compose(frame, 40.0, 10.0, 5.0, -3.0, new Quaterniond());
		assertSameRotation(expected, OrbitMath.compose(frame, 40.0, 10.0, 5.0, -3.0, frame), "repère = destination");
	}

	@Test
	void yawAndPitchOfForwardInvertTheComposition() {
		for (int yaw = -170; yaw <= 170; yaw += 20) {
			for (int pitch = -85; pitch <= 85; pitch += 17) {
				Quaterniond q = OrbitMath.compose(OrbitMath.REAR, yaw, pitch, 0.0, 0.0, new Quaterniond());
				Vector3d f = q.transform(new Vector3d(0.0, 0.0, -1.0));
				assertEquals(yaw, OrbitMath.yawOf(f.x, f.z), 1.0e-9, "lacet de l'avant");
				assertEquals(pitch, OrbitMath.pitchOf(f.x, f.y, f.z), 1.0e-9, "tangage de l'avant");
			}
		}
	}

	@Test
	void pitchIsBounded() {
		Quaterniond q = OrbitMath.compose(OrbitMath.REAR, 0.0, 80.0, 0.0, 40.0, new Quaterniond());
		Vector3d f = q.transform(new Vector3d(0.0, 0.0, -1.0));
		assertEquals(89.0, OrbitMath.pitchOf(f.x, f.y, f.z), 1.0e-9, "tangage + θ borné à 89°");
		Quaterniond level = OrbitMath.orbit(OrbitMath.REAR, 0.0, -80.0, 0.0, -40.0, 0.0, OrbitMath.LEVEL_TOTAL_PITCH, new Quaterniond());
		f = level.transform(new Vector3d(0.0, 0.0, -1.0));
		assertEquals(-85.0, OrbitMath.pitchOf(f.x, f.y, f.z), 1.0e-9, "horizon de niveau : borné à 85°");
		assertEquals(80.0, OrbitMath.levelPitch(new Vector3d(0.0, -1.0, 0.0)), 1.0e-9, "tangage de niveau borné à 80°");
	}

	@Test
	void levelYawIsContinuousAtAVerticalNose() {
		// Le nez passe de l'horizontale à la verticale (vers le bas, puis vers le haut), le haut du siège restant au-dessus de
		// l'horizontale : le cap de niveau ne saute pas et n'est jamais NaN.
		for (int sign : new int[] {1, -1}) {
			double previousYaw = 30.0;
			Quaterniond base = new Quaterniond().rotationYXZ(Math.PI - Math.toRadians(30.0), 0.0, 0.0);
			for (int step = 0; step <= 90; step++) {
				Quaterniond view = new Quaterniond(base).rotateAxis(-sign * Math.toRadians(step), 1.0, 0.0, 0.0);
				Vector3d f = view.transform(new Vector3d(0.0, 0.0, -1.0));
				Vector3d u = view.transform(new Vector3d(0.0, 1.0, 0.0));
				double yaw = OrbitMath.levelYaw(f, u, previousYaw);
				assertTrue(Double.isFinite(yaw), "cap NaN à " + step + "°");
				assertTrue(Math.abs(yaw - previousYaw) < 1.0e-6, "saut de cap de " + (yaw - previousYaw) + "° à " + step + "°");
				previousYaw = yaw;
			}
		}
		// Cap tiré du haut quand le nez est vertical vers le bas : la tête pointe vers l'avant.
		Vector3d down = new Vector3d(0.0, -1.0, 0.0);
		Vector3d headNorth = new Vector3d(0.0, 0.0, -1.0);
		assertEquals(180.0, Math.abs(OrbitMath.levelYaw(down, headNorth, 170.0)), 1.0e-9, "nez en bas, tête au nord : cap nord");
	}

	@Test
	void vehicleOrbitIsContinuousThroughLoopsAndRollsInGravity() {
		// Boucle complète (tangage) puis tonneau complet (roulis), en gravité pleine, avec un décalage d'orbite : l'orientation
		// visée ne saute jamais de plus de quelques degrés par pas de 1° (le ressort de rotation ne fait aucun saut direct).
		OrbitMath.VehicleOrbit vehicle = new OrbitMath.VehicleOrbit();
		Quaterniond previous = null;
		Quaterniond base = new Quaterniond().rotationYXZ(Math.toRadians(20.0), 0.0, 0.0);
		for (int axis = 0; axis < 2; axis++) {
			for (int step = 0; step <= 720; step++) {
				double angle = Math.toRadians(step * 0.5);
				Quaterniond frame = new Quaterniond(base).rotateAxis(angle, axis == 0 ? 1.0 : 0.0, 0.0, axis == 0 ? 0.0 : 1.0);
				Quaterniond q = vehicle.compose(frame, 0.0, 0.0, 15.0, 12.0, 0.0, 9.81, new Quaterniond());
				assertTrue(Double.isFinite(q.x) && Double.isFinite(q.w), "orientation NaN");
				if (previous != null) {
					double jump = Math.toDegrees(2.0 * Math.acos(Math.min(1.0, Math.abs(previous.dot(q)))));
					assertTrue(jump < 5.0, "saut de " + jump + "° à " + (step * 0.5) + "° (" + (axis == 0 ? "boucle" : "tonneau") + ")");
				}
				previous = q;
			}
		}
		// À plat en gravité : horizon de niveau complet, θ = 12° vers le bas, lacet du vaisseau.
		Quaterniond flat = vehicle.compose(base, 0.0, 0.0, 0.0, 12.0, 0.0, 9.81, new Quaterniond());
		Vector3d f = flat.transform(new Vector3d(0.0, 0.0, -1.0));
		assertEquals(12.0, OrbitMath.pitchOf(f.x, f.y, f.z), 1.0e-6, "tangage de l'orbite au-dessus du vaisseau");
		assertEquals(1.0, vehicle.weight(), 1.0e-12);
		// Apesanteur : orientation 3 axes complète (roulis du vaisseau gardé).
		Quaterniond rolled = new Quaterniond(base).rotateAxis(Math.toRadians(40.0), 0.0, 0.0, 1.0);
		assertSameRotation(OrbitMath.compose(rolled, 0.0, 0.0, 0.0, 0.0, new Quaterniond()),
			vehicle.compose(rolled, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, new Quaterniond()), "apesanteur : 3 axes");
	}

	@Test
	void horizonWeightAndSlerp() {
		assertEquals(0.0, OrbitMath.horizonWeight(0.0), 0.0);
		assertEquals(1.0, OrbitMath.horizonWeight(9.81), 1.0e-12);
		Quaterniond a = new Quaterniond();
		Quaterniond b = new Quaterniond().rotationYXZ(Math.toRadians(90.0), 0.0, 0.0);
		Quaterniond half = OrbitMath.slerp(a, new Quaterniond(-b.x, -b.y, -b.z, -b.w), 0.5, new Quaterniond());
		assertSameRotation(new Quaterniond().rotationYXZ(Math.toRadians(45.0), 0.0, 0.0), half, "plus court chemin malgré le signe");
		assertSameRotation(a, OrbitMath.slerp(a, b, 0.0, new Quaterniond()), "t = 0");
		assertSameRotation(b, OrbitMath.slerp(a, b, 1.0, new Quaterniond()), "t = 1");
	}

	@Test
	void unwrapStaysWithinHalfATurn() {
		assertEquals(370.0, OrbitMath.unwrap(360.0, 10.0), 1.0e-12);
		assertEquals(-190.0, OrbitMath.unwrap(-170.0, 170.0), 1.0e-12);
		assertEquals(-180.0, OrbitMath.wrapDegrees(180.0), 1.0e-12);
	}
}
