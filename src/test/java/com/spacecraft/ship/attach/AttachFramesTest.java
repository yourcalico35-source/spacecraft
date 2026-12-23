package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.spacecraft.ship.math.ShipTransform;
import java.util.Random;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Repères du joueur attaché : la caméra composée (pose ⊗ regard local) regarde exactement le long du regard monde dérivé
 * (visée vanilla), les angles se retrouvent, et l'ancrage à l'œil est exact.
 */
class AttachFramesTest {
	private static Quaterniond randomRotation(Random random) {
		return new Quaterniond(random.nextGaussian(), random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalize();
	}

	@Test
	void cameraForwardMatchesDerivedWorldView() {
		Random random = new Random(3);
		for (int i = 0; i < 500; i++) {
			Quaterniond ship = randomRotation(random);
			float yaw = random.nextFloat() * 360.0F - 180.0F;
			float pitch = random.nextFloat() * 178.0F - 89.0F;
			Quaterniond camera = AttachFrames.cameraRotation(ship, yaw, pitch, new Quaterniond());
			Vector3d forward = camera.transform(new Vector3d(0, 0, -1));
			// Le regard vanilla passe par les sinus tabulés en flottants de Mth : pas exactement unitaire (|v| à 2e-5 près).
			Vec3 view = AttachFrames.worldView(ship, yaw, pitch).normalize();
			double dot = forward.x * view.x + forward.y * view.y + forward.z * view.z;
			assertEquals(1.0, dot, 1.0e-6, "caméra et regard monde divergent pour lacet " + yaw + ", tangage " + pitch);
			// Le regard monde dérivé (lacet, tangage monde) redonne la même direction.
			Vec3 again = AttachFrames.viewVector(AttachFrames.yawOf(view), AttachFrames.pitchOf(view));
			assertEquals(0.0, again.normalize().distanceTo(view), 1.0e-3);
		}
	}

	@Test
	void localAnglesRoundTrip() {
		Random random = new Random(9);
		for (int i = 0; i < 200; i++) {
			Quaterniond ship = randomRotation(random);
			float yaw = random.nextFloat() * 360.0F - 180.0F;
			float pitch = random.nextFloat() * 170.0F - 85.0F;
			Vec3 local = AttachFrames.localView(ship, AttachFrames.worldView(ship, yaw, pitch));
			// Précision des sinus tabulés de Mth (pas de 0,0055°).
			assertEquals(0.0, Math.abs(Mth.wrapDegrees(AttachFrames.yawOf(local) - yaw)), 1.0e-2);
			assertEquals(pitch, AttachFrames.pitchOf(local), 1.0e-2);
		}
	}

	@Test
	void eyeAnchoringKeepsTheEyeExact() {
		Random random = new Random(5);
		for (int i = 0; i < 100; i++) {
			ShipTransform pose = new ShipTransform(new Vector3d(random.nextGaussian() * 100, 64, random.nextGaussian() * 100), randomRotation(random),
				new Vector3d(2, 1, 2));
			Vec3 feet = new Vec3(random.nextDouble() * 6, 1.0, random.nextDouble() * 6);
			double eyeHeight = 1.62;
			Vec3 world = AttachFrames.worldPosition(pose, feet, eyeHeight);
			Vec3 eye = AttachFrames.eyeWorld(pose, feet, eyeHeight);
			assertEquals(0.0, world.add(0, eyeHeight, 0).distanceTo(eye), 1.0e-12);
			assertEquals(0.0, AttachFrames.feetFromEye(pose, eye, eyeHeight).distanceTo(feet), 1.0e-9);
		}
	}
}
