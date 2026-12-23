package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * P8, lot A (critère A1) : un corps à deux parties ({@link CollisionBody.Part}) se comporte comme le stockage fusionné
 * équivalent : mêmes contacts (à 1e-9) sous une translation entière et sous une rotation axiale, même tick à l'ordre de
 * Gauss-Seidel près (l'ordre des échantillons, mélangé par clé, diffère) ; une partie tournée de 30° place ses échantillons
 * exactement par {@code R·p + t}.
 */
class CollisionBodyPartsTest {
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	/** Rotation axiale exacte de +90° autour de y : (x, y, z) → (z, y, −x). */
	private static Matrix3d quarterTurnY() {
		Matrix3d r = new Matrix3d();
		r.m00 = 0;
		r.m01 = 0;
		r.m02 = -1;
		r.m10 = 0;
		r.m11 = 1;
		r.m12 = 0;
		r.m20 = 1;
		r.m21 = 0;
		r.m22 = 0;
		return r;
	}

	private static ShipBlockStorage slab(int sizeX, int sizeZ) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, sizeX - 1, 0, sizeZ - 1)) {
			storage.setBlockState(pos, stone);
		}
		return storage;
	}

	/** Vaisseau fusionné : partie 0, plus la partie 1 placée par la rotation axiale {@code r} (entière) et {@code t}. */
	private static TestShip merged(SyntheticCollisionWorld world, ShipBlockStorage first, ShipBlockStorage second, Matrix3d r, Vector3d t) {
		TestShip ship = new TestShip(world);
		first.forEachBlock((x, y, z, state) -> ship.block(x, y, z, state));
		second.forEachBlock((x, y, z, state) -> {
			// Bloc [p, p + 1] → boîte image R·[p, p + 1] + t, dont on prend le coin minimal.
			Vector3d a = r.transform(new Vector3d(x, y, z)).add(t);
			Vector3d b = r.transform(new Vector3d(x + 1, y + 1, z + 1)).add(t);
			ship.block((int) Math.round(Math.min(a.x, b.x)), (int) Math.round(Math.min(a.y, b.y)), (int) Math.round(Math.min(a.z, b.z)), state);
		});
		return ship;
	}

	/** Même masse que {@code reference}, mais coque en deux parties. */
	private static TestShip parts(TestShip reference, ShipBlockStorage first, ShipBlockStorage second, Matrix3d r, Vector3d t) {
		TestShip ship = new TestShip(reference.world);
		reference.storage.forEachBlock((x, y, z, state) -> ship.massProperties.add(x, y, z, TestShip.BLOCK_MASS));
		ship.body.setParts(List.of(new CollisionBody.Part(new ShipHull(first), null, new Matrix3d(), new Vector3d()),
			new CollisionBody.Part(new ShipHull(second), null, r, t)));
		return ship;
	}

	@Test
	void translatedPartGivesSameContactsAndTicks() {
		SyntheticCollisionWorld floor = SyntheticCollisionWorld.floor(0);
		ShipBlockStorage first = slab(4, 4);
		ShipBlockStorage second = slab(4, 4);
		Vector3d t = new Vector3d(8, 0, 0);
		Matrix3d identity = new Matrix3d();
		Quaterniond tilt = new Quaterniond().rotationXYZ(0.2, 0.3, -0.15);
		TestShip reference = merged(floor, first, second, identity, t).place(2.0, 3.0, 1.0, tilt);
		TestShip split = parts(reference, first, second, identity, t).place(2.0, 3.0, 1.0, tilt);
		reference.state.angularVelocity.set(0.4, 0.8, -0.3);
		int compared = 0;
		double worstVelocity = 0.0;
		double worstPosition = 0.0;
		for (int tick = 0; tick < 120; tick++) {
			copy(reference.state, split.state);
			List<double[]> expected = firstSubstepContacts(reference, true);
			List<double[]> actual = firstSubstepContacts(split, false);
			assertEquals(expected.size(), actual.size(), "nombre de contacts au tick " + tick);
			for (int i = 0; i < expected.size(); i++) {
				for (int k = 0; k < 7; k++) {
					assertEquals(expected.get(i)[k], actual.get(i)[k], 1.0e-9, "contact " + i + ", composante " + k + " au tick " + tick);
				}
			}
			compared += expected.size();
			// Un tick de chacun depuis le même état : seul l'ordre de Gauss-Seidel diffère.
			copy(reference.state, split.state);
			step(reference, true);
			step(split, false);
			worstVelocity = Math.max(worstVelocity, reference.state.velocity.distance(split.state.velocity));
			worstPosition = Math.max(worstPosition, reference.state.position.distance(split.state.position));
		}
		assertTrue(compared > 100, "contacts comparés : " + compared);
		System.out.printf(java.util.Locale.ROOT, "[collisions] parties translatées : %d contacts comparés, écarts maximaux en un tick %.2e m/s, %.2e bloc%n",
			compared, worstVelocity, worstPosition);
		assertTrue(worstVelocity < 0.5 && worstPosition < 0.02, "écarts après un tick : " + worstVelocity + " m/s, " + worstPosition + " bloc");
	}

	@Test
	void quarterTurnPartGivesSameContacts() {
		SyntheticCollisionWorld floor = SyntheticCollisionWorld.floor(0);
		ShipBlockStorage first = slab(5, 3);
		ShipBlockStorage second = slab(2, 6);
		Matrix3d r = quarterTurnY();
		// Partie 1 tournée : x' = z + 7, z' = −x + 4 → blocs x ∈ [7, 13), z ∈ [3, 5).
		Vector3d t = new Vector3d(7, 0, 5);
		Quaterniond tilt = new Quaterniond().rotationXYZ(0.25, -0.4, 0.1);
		TestShip reference = merged(floor, first, second, r, t).place(1.0, 0.9, 1.0, tilt);
		TestShip split = parts(reference, first, second, r, t).place(1.0, 0.9, 1.0, tilt);
		assertEquals(reference.massProperties.mass(), split.massProperties.mass(), 0.0);
		int compared = 0;
		for (int tick = 0; tick < 60; tick++) {
			copy(reference.state, split.state);
			List<double[]> expected = firstSubstepContacts(reference, true);
			List<double[]> actual = firstSubstepContacts(split, false);
			assertEquals(expected.size(), actual.size(), "nombre de contacts au tick " + tick);
			for (int i = 0; i < expected.size(); i++) {
				for (int k = 0; k < 7; k++) {
					assertEquals(expected.get(i)[k], actual.get(i)[k], 1.0e-9, "contact " + i + ", composante " + k + " au tick " + tick);
				}
			}
			compared += expected.size();
			// Un tick complet de la référence : la scène avance (chute, pose, rebonds).
			step(reference, true);
		}
		assertTrue(compared > 100, "contacts comparés : " + compared);
	}

	@Test
	void partRotatedThirtyDegreesPlacesSamplesExactly() {
		ShipBlockStorage first = slab(3, 3);
		ShipBlockStorage second = slab(3, 2);
		Matrix3d r = new Matrix3d().rotationY(Math.toRadians(30.0));
		Vector3d t = new Vector3d(6.25, 0.0, -1.5);
		TestShip ship = new TestShip(SyntheticCollisionWorld.floor(0));
		first.forEachBlock((x, y, z, state) -> ship.massProperties.add(x, y, z, TestShip.BLOCK_MASS));
		second.forEachBlock((x, y, z, state) -> {
			Vector3d c = r.transform(new Vector3d(x + 0.5, y + 0.5, z + 0.5)).add(t);
			// Masse approchée au bloc entier le plus proche : seule la position des échantillons est vérifiée ici.
			ship.massProperties.add((int) Math.floor(c.x), (int) Math.floor(c.y), (int) Math.floor(c.z), TestShip.BLOCK_MASS);
		});
		ship.body.setParts(List.of(new CollisionBody.Part(new ShipHull(first), null, new Matrix3d(), new Vector3d()),
			new CollisionBody.Part(new ShipHull(second), null, r, t)));
		// Posé presque à plat juste sous la surface : les deux parties touchent le sol.
		ship.place(0.0, -0.005, 0.0, new Quaterniond().rotationX(0.002));
		CollisionBody body = ship.body;
		body.setBody(ship.state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
		body.setAccelerationBounds(9.81, 0.0);
		assertTrue(ContactSolver.beginTick(body, ship.world, TestShip.DT));
		ContactSolver.generateContacts(body, TestShip.DT);
		int[] perPart = new int[2];
		Matrix3d bodyRotation = ship.state.rotation.get(new Matrix3d());
		for (int i = 0; i < body.contactCount; i++) {
			Contact c = body.contact(i);
			perPart[c.part]++;
			Vector3d local = new Vector3d(c.localX, c.localY, c.localZ);
			if (c.part == 1) {
				r.transform(local).add(t);
			}
			Vector3d world = bodyRotation.transform(local.sub(ship.centerOfMass)).add(ship.state.position);
			if (c.key >= 0) {
				assertEquals(world.x, c.px, 1.0e-9, "échantillon transformé (x)");
				assertEquals(world.y, c.py, 1.0e-9, "échantillon transformé (y)");
				assertEquals(world.z, c.pz, 1.0e-9, "échantillon transformé (z)");
			}
		}
		assertTrue(perPart[0] > 0 && perPart[1] > 0, "contacts des deux parties : " + Arrays.toString(perPart));
		double[] bounds = new double[6];
		assertTrue(body.localBounds(bounds));
		assertTrue(bounds[3] > 8.0, "boîte du corps : la partie tournée y est comprise (" + bounds[3] + ")");
	}

	// --- Outils ---------------------------------------------------------------------------------

	/** Un tick comme {@link TestShip#tick()}, sans réassocier le stockage (le corps à parties garde ses parties). */
	private static void step(TestShip ship, boolean single) {
		CollisionBody body = ship.body;
		if (single) {
			body.setStorage(ship.storage);
		}
		body.setBody(ship.state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
		body.setAccelerationBounds(Math.abs(ship.gravity), 0.0);
		if (!ContactSolver.beginTick(body, ship.world, TestShip.DT)) {
			return;
		}
		double pointSpeed = ship.state.velocity.length() + ship.state.angularVelocity.length() * body.boundingRadius();
		int substeps = ShipPhysics.substeps(pointSpeed, TestShip.DT);
		double h = TestShip.DT / substeps;
		Vector3d force = new Vector3d();
		for (int i = 0; i < substeps; i++) {
			force.set(0.0, -ship.gravity * ship.mass(), 0.0);
			ShipPhysics.integrateVelocity(ship.state, ship.inverseMass, ship.inverseInertia, force, null, ShipPhysics.Settings.DEFAULT, h);
			ContactSolver.resolve(body, h);
			ShipPhysics.integratePose(ship.state, h);
		}
		ContactSolver.endTick(body);
	}

	/** Contacts du premier sous-pas du tick à l'état courant (sans rien modifier), triés : point, normale, séparation. */
	private static List<double[]> firstSubstepContacts(TestShip ship, boolean single) {
		CollisionBody body = ship.body;
		if (single) {
			body.setStorage(ship.storage);
		}
		RigidBodyState state = new RigidBodyState();
		copy(ship.state, state);
		body.setBody(state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
		body.setAccelerationBounds(Math.abs(ship.gravity), 0.0);
		List<double[]> contacts = new ArrayList<>();
		if (!ContactSolver.beginTick(body, ship.world, TestShip.DT)) {
			return contacts;
		}
		double pointSpeed = state.velocity.length() + state.angularVelocity.length() * body.boundingRadius();
		double h = TestShip.DT / ShipPhysics.substeps(pointSpeed, TestShip.DT);
		ShipPhysics.integrateVelocity(state, ship.inverseMass, ship.inverseInertia, new Vector3d(0.0, -ship.gravity * ship.mass(), 0.0), null,
			ShipPhysics.Settings.DEFAULT, h);
		ContactSolver.generateContacts(body, h);
		for (int i = 0; i < body.contactCount; i++) {
			Contact c = body.contact(i);
			contacts.add(new double[] {c.px, c.py, c.pz, c.nx, c.ny, c.nz, c.separation});
		}
		body.contactCount = 0;
		ContactSolver.endTick(body);
		contacts.sort(Comparator.<double[]>comparingDouble(c -> round(c[0])).thenComparingDouble(c -> round(c[1]))
			.thenComparingDouble(c -> round(c[2])).thenComparingDouble(c -> round(c[3])).thenComparingDouble(c -> round(c[4]))
			.thenComparingDouble(c -> round(c[5])));
		return contacts;
	}

	private static double round(double value) {
		return Math.round(value * 1.0e6) / 1.0e6;
	}

	private static void copy(RigidBodyState from, RigidBodyState to) {
		to.position.set(from.position);
		to.rotation.set(from.rotation);
		to.velocity.set(from.velocity);
		to.angularVelocity.set(from.angularVelocity);
	}
}
