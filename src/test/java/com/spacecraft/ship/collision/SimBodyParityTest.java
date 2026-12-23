package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.physics.world.SimBody;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * P8, lot 0 (critère 0.2) : la nouvelle voie de {@link ShipSimulation} (corps {@link SimBody}, adaptateur {@code SimBody}
 * de {@link ContactSolver}) donne des états identiques bit à bit à l'ancienne boucle (recopiée ci-dessous telle qu'elle
 * était avant P8, avec l'ancien adaptateur {@code ShipEntity} du solveur), sur 500 ticks aléatoires avec contacts
 * (sol, marche, mur), gel par chunk indisponible et impulsions extérieures.
 */
class SimBodyParityTest {
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	/** Corps de test : un {@link TestShip}, sa gravité et des forces extérieures imposées à chaque tick. */
	private static final class TestBody implements SimBody {
		final TestShip ship;
		final Vector3d extraForce = new Vector3d();
		final Vector3d extraTorque = new Vector3d();

		TestBody(TestShip ship) {
			this.ship = ship;
		}

		@Override
		public List<ShipEntity> members() {
			return List.of();
		}

		@Override
		public ShipEntity frame() {
			return null;
		}

		@Override
		public RigidBodyState state() {
			return ship.state;
		}

		@Override
		public double inverseMass() {
			return ship.inverseMass;
		}

		@Override
		public Matrix3dc inverseInertiaLocal() {
			return ship.inverseInertia;
		}

		@Override
		public Vector3dc centerOfMassLocal() {
			return ship.centerOfMass;
		}

		@Override
		public double boundingRadius() {
			return ship.body.boundingRadius();
		}

		@Override
		public CollisionBody collision() {
			return ship.body;
		}

		@Override
		public CollisionWorld collisionWorld() {
			return ship.world;
		}

		@Override
		public void accumulateForces(Vector3d force, Vector3d torque, double h) {
			force.add(0.0, -ship.gravity * ship.mass(), 0.0).add(extraForce);
			torque.add(extraTorque);
		}

		@Override
		public boolean keepsAwake() {
			return false;
		}

		@Override
		public double maxLinearAcceleration() {
			return Math.abs(ship.gravity) + extraForce.length() * ship.inverseMass;
		}

		@Override
		public double maxAngularAcceleration() {
			return extraTorque.length() * ship.inverseInertia.getRowColumn(0, 0);
		}

		@Override
		public void writeBack() {
		}
	}

	/** Ancienne boucle de {@code ShipSimulation.tick(ShipEntity…)}, avec l'ancien adaptateur du solveur (avant P8). */
	private static boolean legacyTick(TestBody b, ShipPhysics.Settings settings, double dt) {
		TestShip ship = b.ship;
		RigidBodyState state = ship.state;
		CollisionBody body = ship.body;
		// Ancien ContactSolver#beginTick(ShipEntity, RigidBodyState, double).
		body.setStorage(ship.storage);
		body.setBody(state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
		body.setAccelerationBounds(b.maxLinearAcceleration(), b.maxAngularAcceleration());
		if (!ContactSolver.beginTick(body, ship.world, dt)) {
			return false;
		}
		double pointSpeed = state.velocity.length() + state.angularVelocity.length() * b.boundingRadius();
		int substeps = ShipPhysics.substeps(pointSpeed, dt);
		double h = dt / substeps;
		Vector3d force = new Vector3d();
		Vector3d torque = new Vector3d();
		for (int i = 0; i < substeps; i++) {
			force.zero();
			torque.zero();
			b.accumulateForces(force, torque, h);
			ShipPhysics.integrateVelocity(state, ship.inverseMass, ship.inverseInertia, force, torque, settings, h);
			// Ancien ContactSolver#resolve(ShipEntity, RigidBodyState, double, Matrix3dc, double).
			body.setBody(state, ship.inverseMass, ship.inverseInertia, ship.centerOfMass);
			ContactSolver.resolve(body, h);
			// Seul ajout à l'ancienne boucle : la borne d'après contacts (ShipSimulation#boundSpeeds, vitesses emballées de la 0.2.0).
			if (ShipPhysics.clampSpeeds(state, settings)) {
				ContactSolver.speedsBounded(body);
			}
			ShipPhysics.integratePose(state, h);
		}
		// Ancien ContactSolver#endTick(ShipEntity, RigidBodyState) : chocs vidés.
		ContactSolver.endTick(body);
		body.drainImpacts();
		return true;
	}

	private static TestShip ship(SyntheticCollisionWorld world) {
		return new TestShip(world).box(0, 0, 0, 2, 1, 3, stone).block(1, 2, 1, stone)
			.place(10.2, 67.0, 9.7, new Quaterniond().rotationXYZ(0.3, 0.7, -0.2));
	}

	@Test
	void newPathIsBitIdenticalToLegacyLoop() {
		// Sol à y = 64, marche d'un bloc en x ≥ 14, mur en z = 20.
		SyntheticCollisionWorld world = new SyntheticCollisionWorld((x, y, z) ->
			y < 64 || (x >= 14 && y < 65) || (z == 20 && y < 72) ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		TestBody legacy = new TestBody(ship(world));
		TestBody current = new TestBody(ship(world));
		ContactSolver solver = new ContactSolver();
		ShipPhysics.Settings settings = ShipPhysics.Settings.DEFAULT;
		Random random = new Random(0x5EED_0008L);
		int contactTicks = 0;
		int frozenTicks = 0;
		for (int tick = 0; tick < 500; tick++) {
			double mass = legacy.ship.mass();
			Vector3d force = new Vector3d(random.nextGaussian(), random.nextGaussian() * 0.5, random.nextGaussian()).mul(mass * 12.0);
			Vector3d torque = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).mul(mass * 4.0);
			legacy.extraForce.set(force);
			current.extraForce.set(force);
			legacy.extraTorque.set(torque);
			current.extraTorque.set(torque);
			if (tick % 97 == 13) {
				// Impulsion extérieure (commande, choc imposé) appliquée aux deux.
				Vector3d kick = new Vector3d(random.nextGaussian(), Math.abs(random.nextGaussian()), random.nextGaussian()).mul(6.0);
				legacy.ship.state.velocity.add(kick);
				current.ship.state.velocity.add(kick);
			}
			if (tick == 250) {
				world.markUnavailable(((int) Math.floor(legacy.ship.state.position.x)) >> 4, ((int) Math.floor(legacy.ship.state.position.z)) >> 4);
			} else if (tick == 260) {
				world.markAvailable(((int) Math.floor(legacy.ship.state.position.x)) >> 4, ((int) Math.floor(legacy.ship.state.position.z)) >> 4);
			}
			boolean legacySimulated = legacyTick(legacy, settings, TestShip.DT);
			boolean currentSimulated = ShipSimulation.tick(current, solver, settings, TestShip.DT);
			assertEquals(legacySimulated, currentSimulated, "gel au tick " + tick);
			assertSameState(legacy, current, tick);
			if (!legacySimulated) {
				frozenTicks++;
			} else if (legacy.ship.body.lastContactCount() > 0) {
				contactTicks++;
			}
		}
		assertTrue(contactTicks > 100, "trop peu de ticks avec contacts pour être probant : " + contactTicks);
		assertTrue(frozenTicks > 0, "le gel doit avoir été exercé");
	}

	private static void assertSameState(TestBody a, TestBody b, int tick) {
		RigidBodyState sa = a.ship.state;
		RigidBodyState sb = b.ship.state;
		String at = " au tick " + tick;
		assertBits(sa.position, sb.position, "position" + at);
		assertBits(sa.velocity, sb.velocity, "vitesse" + at);
		assertBits(sa.angularVelocity, sb.angularVelocity, "vitesse angulaire" + at);
		assertEquals(Double.doubleToRawLongBits(sa.rotation.x), Double.doubleToRawLongBits(sb.rotation.x), "rotation x" + at);
		assertEquals(Double.doubleToRawLongBits(sa.rotation.y), Double.doubleToRawLongBits(sb.rotation.y), "rotation y" + at);
		assertEquals(Double.doubleToRawLongBits(sa.rotation.z), Double.doubleToRawLongBits(sb.rotation.z), "rotation z" + at);
		assertEquals(Double.doubleToRawLongBits(sa.rotation.w), Double.doubleToRawLongBits(sb.rotation.w), "rotation w" + at);
		assertEquals(a.ship.body.isSupported(), b.ship.body.isSupported(), "appui" + at);
		assertEquals(a.ship.body.lastContactCount(), b.ship.body.lastContactCount(), "contacts" + at);
		assertEquals(a.ship.body.gearsTouching(), b.ship.body.gearsTouching(), "patins" + at);
		assertEquals(a.ship.body.isFrozen(), b.ship.body.isFrozen(), "gel" + at);
	}

	private static void assertBits(Vector3dc expected, Vector3dc actual, String what) {
		assertEquals(Double.doubleToRawLongBits(expected.x()), Double.doubleToRawLongBits(actual.x()), what + " x : " + expected + " / " + actual);
		assertEquals(Double.doubleToRawLongBits(expected.y()), Double.doubleToRawLongBits(actual.y()), what + " y : " + expected + " / " + actual);
		assertEquals(Double.doubleToRawLongBits(expected.z()), Double.doubleToRawLongBits(actual.z()), what + " z : " + expected + " / " + actual);
	}
}
