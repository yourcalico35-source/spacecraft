package com.spacecraft.ship.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

class ShipTransformTest {
	private static ShipTransform randomTransform(Random random) {
		Vector3d position = new Vector3d(random.nextGaussian() * 1000, random.nextGaussian() * 100, random.nextGaussian() * 1000);
		Quaterniond rotation = new Quaterniond(random.nextGaussian(), random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalize();
		Vector3d center = new Vector3d(random.nextDouble() * 20, random.nextDouble() * 20, random.nextDouble() * 20);
		return new ShipTransform(position, rotation, center);
	}

	@Test
	void localWorldRoundTrip() {
		Random random = new Random(42);
		for (int i = 0; i < 200; i++) {
			ShipTransform transform = randomTransform(random);
			Vector3d local = new Vector3d(random.nextDouble() * 40 - 20, random.nextDouble() * 40 - 20, random.nextDouble() * 40 - 20);
			Vector3d world = transform.localToWorld(local, new Vector3d());
			Vector3d back = transform.worldToLocal(world, new Vector3d());
			assertEquals(0.0, back.distance(local), 1.0e-9);

			Vector3d dir = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian());
			Vector3d worldDir = transform.localDirToWorld(dir, new Vector3d());
			assertEquals(dir.length(), worldDir.length(), 1.0e-9);
			assertEquals(0.0, transform.worldDirToLocal(worldDir, new Vector3d()).distance(dir), 1.0e-9);
		}
	}

	@Test
	void centerOfMassMapsToPosition() {
		ShipTransform transform = randomTransform(new Random(7));
		Vector3d world = transform.localToWorld(transform.centerOfMass(), new Vector3d());
		assertEquals(0.0, world.distance(transform.position()), 1.0e-9);
	}

	@Test
	void identityRotationIsTranslationOnly() {
		// Pose juste après assemblage : origine monde (10, 64, -3), centre de masse local (1.5, 0.5, 2).
		ShipTransform transform = new ShipTransform(new Vector3d(11.5, 64.5, -1), new Quaterniond(), new Vector3d(1.5, 0.5, 2));
		Vector3d world = transform.localToWorld(0, 0, 0, new Vector3d());
		assertEquals(10.0, world.x, 1.0e-12);
		assertEquals(64.0, world.y, 1.0e-12);
		assertEquals(-3.0, world.z, 1.0e-12);
	}

	@Test
	void worldAabbContainsRotatedCornersTightly() {
		Random random = new Random(3);
		for (int i = 0; i < 50; i++) {
			ShipTransform transform = randomTransform(random);
			AABB box = transform.toWorldAabb(0, 0, 0, 5, 3, 7);
			double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE;
			for (int corner = 0; corner < 8; corner++) {
				Vector3d world = transform.localToWorld((corner & 1) * 5, ((corner >> 1) & 1) * 3, ((corner >> 2) & 1) * 7, new Vector3d());
				assertTrue(box.inflate(1.0e-9).contains(world.x, world.y, world.z));
				minX = Math.min(minX, world.x);
				maxX = Math.max(maxX, world.x);
			}
			assertEquals(minX, box.minX, 1.0e-9);
			assertEquals(maxX, box.maxX, 1.0e-9);
		}
	}

	@Test
	void interpolationEndpointsAndMidpoint() {
		Random random = new Random(11);
		ShipTransform a = randomTransform(random);
		ShipTransform b = randomTransform(random);
		assertSame(a, a.interpolate(b, 0.0));
		assertSame(b, a.interpolate(b, 1.0));
		ShipTransform mid = a.interpolate(b, 0.5);
		assertEquals(0.0, mid.position().distance(new Vector3d(a.position()).add(b.position()).mul(0.5)), 1.0e-9);
		assertEquals(1.0, mid.rotation().lengthSquared(), 1.0e-12);
	}

	@Test
	void movingCenterOfMassKeepsBlocksStillWhenInterpolated() {
		// Ajout d'un bloc : c → c', x → x + R·(c' − c). Toute pose interpolée garde le même point monde.
		Quaterniond rotation = new Quaterniond().rotationXYZ(0.3, 1.1, -0.4);
		Vector3d c0 = new Vector3d(2, 1, 3);
		Vector3d c1 = new Vector3d(2.5, 1.25, 2);
		Vector3d x0 = new Vector3d(100, 70, -40);
		Vector3d x1 = new Vector3d(c1).sub(c0);
		rotation.transform(x1).add(x0);
		ShipTransform before = new ShipTransform(x0, rotation, c0);
		ShipTransform after = new ShipTransform(x1, rotation, c1);
		Vector3d reference = before.localToWorld(7, 2, 5, new Vector3d());
		for (double t = 0; t <= 1.0; t += 0.25) {
			Vector3d p = before.interpolate(after, t).localToWorld(7, 2, 5, new Vector3d());
			assertEquals(0.0, p.distance(reference), 1.0e-9);
		}
	}

	@Test
	void localAabbOfWorldAabbContainsOriginalBox() {
		// Aller-retour conservateur : la boîte locale de l'AABB monde d'une boîte locale la contient.
		Random random = new Random(5);
		for (int i = 0; i < 200; i++) {
			ShipTransform transform = randomTransform(random);
			double x = random.nextDouble() * 20 - 10;
			double y = random.nextDouble() * 20 - 10;
			double z = random.nextDouble() * 20 - 10;
			AABB local = new AABB(x, y, z, x + random.nextDouble() * 3, y + random.nextDouble() * 3, z + random.nextDouble() * 3);
			AABB back = transform.toLocalAabb(transform.toWorldAabb(local));
			assertTrue(back.minX <= local.minX + 1.0e-9 && back.minY <= local.minY + 1.0e-9 && back.minZ <= local.minZ + 1.0e-9
				&& back.maxX >= local.maxX - 1.0e-9 && back.maxY >= local.maxY - 1.0e-9 && back.maxZ >= local.maxZ - 1.0e-9,
				"boîte locale " + local + " non contenue dans " + back);
			// Et chaque coin monde de la boîte monde, ramené en local, est dans la boîte locale conservatrice.
			AABB world = transform.toWorldAabb(local);
			AABB worldToLocal = transform.toLocalAabb(world);
			for (int corner = 0; corner < 8; corner++) {
				Vector3d p = transform.worldToLocal((corner & 1) == 0 ? world.minX : world.maxX, (corner & 2) == 0 ? world.minY : world.maxY,
					(corner & 4) == 0 ? world.minZ : world.maxZ, new Vector3d());
				assertTrue(worldToLocal.inflate(1.0e-9).contains(p.x, p.y, p.z), "coin " + p + " hors de " + worldToLocal);
			}
		}
	}

	@Test
	void localAabbIsExactWithoutRotation() {
		ShipTransform transform = new ShipTransform(new Vector3d(10, 64, -3), new Quaterniond(), new Vector3d(1, 2, 3));
		AABB world = new AABB(9.7, 63.2, -4.0, 10.3, 65.0, -3.4);
		AABB local = transform.toLocalAabb(world);
		assertEquals(0.7, local.minX, 1.0e-12);
		assertEquals(1.2, local.minY, 1.0e-12);
		assertEquals(2.0, local.minZ, 1.0e-12);
		assertEquals(1.3, local.maxX, 1.0e-12);
		assertEquals(3.0, local.maxY, 1.0e-12);
		assertEquals(2.6, local.maxZ, 1.0e-12);
	}
}
