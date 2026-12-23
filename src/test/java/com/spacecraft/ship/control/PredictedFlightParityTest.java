package com.spacecraft.ship.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipContactSolver;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.physics.world.SimBody;
import java.util.List;
import java.util.Random;
import net.minecraft.core.Direction;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;

/**
 * P8, lot E (critère E2) : le modèle de vol client ({@link PredictedFlight}) donne, sans contact et aux mêmes paramètres, le
 * même état que la voie du serveur, à 1e-9 près (en pratique bit à bit) sur 200 ticks d'entrées aléatoires.
 *
 * <p>La voie du serveur est recopiée ici telle que {@code ShipEntity#simulateRegistered} l'enchaîne pour un vaisseau seul :
 * {@link ShipSimulation#tick(SimBody, ShipContactSolver, ShipPhysics.Settings, double)} sur un corps dont les forces sont celles
 * des deux sources enregistrées, dans l'ordre ({@code GravityForce} : {@code m·g} ; puis {@code ShipController} : consignes
 * préparées une fois par tick ({@code prepare} → {@link FlightForces#commands}), puis poussée et couple par
 * {@link FlightForces#accumulate} à chaque sous-pas, gravité compensée sauf patins au sol), masse et inertie inverses comme
 * {@code ShipEntity#getInverseMass} et {@code #getInverseInertia}. La parité de bout en bout avec un vrai {@code ShipEntity}
 * est vérifiée par le GameTest {@code ShipPredictionGameTests#predictionMatchesServerFlight}.
 */
class PredictedFlightParityTest {
	@org.junit.jupiter.api.BeforeAll
	static void bootstrap() {
		net.minecraft.SharedConstants.tryDetectVersion();
		net.minecraft.server.Bootstrap.bootStrap();
	}

	private static final double DT = ShipPhysics.TICK_SECONDS;

	/** Profil de gravité de l'Overworld (pleine jusqu'à 320, nulle à 1 200), sans niveau Minecraft. */
	private static Vector3d gravity(double y, Vector3d dest) {
		double factor = y <= 320.0 ? 1.0 : y >= 1200.0 ? 0.0 : 1.0 - (y - 320.0) / (1200.0 - 320.0);
		return dest.set(0.0, -9.81 * factor, 0.0);
	}

	static FlightModel model(ShapeOrientation orientation, int flags) {
		double[] thrust = new double[6];
		thrust[Direction.UP.ordinal()] = 600_000.0;
		thrust[Direction.DOWN.ordinal()] = 250_000.0;
		thrust[Direction.NORTH.ordinal()] = 400_000.0;
		thrust[Direction.SOUTH.ordinal()] = 180_000.0;
		thrust[Direction.EAST.ordinal()] = 120_000.0;
		thrust[Direction.WEST.ordinal()] = 140_000.0;
		Matrix3d inertia = new Matrix3d(180_000.0, 4_000.0, -2_500.0, 4_000.0, 260_000.0, 1_200.0, -2_500.0, 1_200.0, 210_000.0);
		return new FlightModel(thrust, 90_000.0, 24_000.0, inertia, new Vector3d(2.4, 1.7, 3.1), orientation, flags);
	}

	/** Corps « serveur » : recopie de SingleShipBody + GravityForce + ShipController pour un vaisseau seul. */
	private static final class ServerBody implements SimBody {
		final RigidBodyState state = new RigidBodyState();
		final FlightModel model;
		final double inverseMass;
		final Matrix3d inverseInertia;
		final FlightForces forces = new FlightForces();
		final Vector3d moveCommand = new Vector3d();
		final Vector3d targetOmega = new Vector3d();
		final double[] throttle = new double[6];
		final Vector3d gravity = new Vector3d();
		final Vector3d controllerGravity = new Vector3d();
		boolean dampeners = true;
		boolean gearsTouching;

		ServerBody(FlightModel model) {
			this.model = model;
			this.inverseMass = model.mass() <= 0.0 ? 0.0 : 1.0 / model.mass();
			this.inverseInertia = ShipPhysics.invertInertia(model.inertia(), new Matrix3d());
		}

		/** {@code ShipController#prepare} : consignes du pilote ramenées au repère du vaisseau, une fois par tick. */
		void prepare(PilotInput input) {
			SeatFrame.moveToLocal(input.sanitized(), model.orientation(), moveCommand);
			GyroController.pilotTarget(SeatFrame.rotationToLocal(input.sanitized(), model.orientation(), targetOmega), model.inertia(), model.maxTorque(),
				ShipController.PILOT_ANGULAR_SPEED, ShipSettings.maxAngularSpeed);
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
			return state;
		}

		@Override
		public double inverseMass() {
			return inverseMass;
		}

		@Override
		public Matrix3dc inverseInertiaLocal() {
			return inverseInertia;
		}

		@Override
		public Vector3dc centerOfMassLocal() {
			return model.centerOfMass();
		}

		@Override
		public double boundingRadius() {
			return 6.5;
		}

		@Override
		public CollisionBody collision() {
			throw new UnsupportedOperationException();
		}

		@Override
		public CollisionWorld collisionWorld() {
			throw new UnsupportedOperationException();
		}

		@Override
		public void accumulateForces(Vector3d force, Vector3d torque, double h) {
			// GravityForce
			gravity(state.position.y, gravity);
			force.fma(model.mass(), gravity);
			// ShipController
			Vector3d compensated = null;
			if (!gearsTouching) {
				compensated = gravity(state.position.y, controllerGravity);
			}
			forces.accumulate(moveCommand, targetOmega, model.maxThrust(), model.maxTorque(), dampeners, model.mass(), model.inertia(), state,
				compensated, throttle, force, torque);
		}

		@Override
		public boolean keepsAwake() {
			return true;
		}

		@Override
		public double maxLinearAcceleration() {
			return 0.0;
		}

		@Override
		public double maxAngularAcceleration() {
			return 0.0;
		}

		@Override
		public void writeBack() {
		}
	}

	private static PilotInput randomInput(Random random) {
		// Touches (−1, 0, 1) pour la translation et le roulis, souris continue pour le tangage et le lacet, comme le client.
		return new PilotInput(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1, (float) (random.nextGaussian() * 0.6),
			(float) (random.nextGaussian() * 0.6), random.nextInt(3) - 1);
	}

	private static void runParity(ShapeOrientation orientation, long seed, double startY, double expectedMaxError) {
		FlightModel model = model(orientation, FlightModel.ACTIVE | FlightModel.DAMPENERS);
		ServerBody server = new ServerBody(model);
		RigidBodyState client = new RigidBodyState();
		Vector3d start = new Vector3d(1_234_567.25, startY, -2_345_678.5);
		Quaterniond rotation = new Quaterniond().rotationXYZ(0.3, -1.1, 0.2);
		server.state.position.set(start);
		server.state.rotation.set(rotation);
		server.state.velocity.set(4.0, -1.5, 7.0);
		server.state.angularVelocity.set(0.1, -0.2, 0.05);
		client.position.set(server.state.position);
		client.rotation.set(server.state.rotation);
		client.velocity.set(server.state.velocity);
		client.angularVelocity.set(server.state.angularVelocity);

		PredictedFlight flight = new PredictedFlight();
		PredictedFlight.GravitySource source = (x, y, z, dest) -> gravity(y, dest);
		ShipPhysics.Settings settings = new ShipPhysics.Settings(100.0, Math.PI, 0.0, 0.0);
		Random random = new Random(seed);
		boolean dampeners = true;
		double worst = 0.0;
		double worstVelocity = 0.0;
		double[] predictedThrottle = new double[6];
		int throttled = 0;
		for (int tick = 0; tick < 200; tick++) {
			PilotInput input = randomInput(random);
			if (random.nextInt(25) == 0) {
				dampeners = !dampeners;
			}
			boolean gears = tick >= 150 && tick < 160;
			server.dampeners = dampeners;
			server.gearsTouching = gears;
			server.prepare(input);
			ShipSimulation.tick(server, ShipContactSolver.NONE, settings, DT);

			flight.setGearsTouching(gears);
			assertTrue(flight.step(client, model, input, dampeners, model.centerOfMass(), server.boundingRadius(), source, null, settings, DT));
			// Effets de poussée (THRUSTER_EFFECTS_DESIGN, étape 4) : commandes prédites = commandes du serveur, au bit près.
			flight.throttle(predictedThrottle);
			for (int d = 0; d < 6; d++) {
				assertEquals(Double.doubleToLongBits(server.throttle[d]), Double.doubleToLongBits(predictedThrottle[d]),
					"commande prédite ≠ serveur, tick " + tick + ", direction " + d + " : " + predictedThrottle[d] + " / " + server.throttle[d]);
				if (predictedThrottle[d] > 0.0) {
					throttled++;
				}
			}
			worst = Math.max(worst, client.position.distance(server.state.position));
			worst = Math.max(worst, PilotPredictor.angle(client.rotation, server.state.rotation));
			worstVelocity = Math.max(worstVelocity, client.velocity.distance(server.state.velocity));
			worstVelocity = Math.max(worstVelocity, client.angularVelocity.distance(server.state.angularVelocity));
		}
		assertTrue(worst <= expectedMaxError, "écart de pose prédiction/serveur : " + worst);
		assertTrue(worstVelocity <= expectedMaxError, "écart de vitesses prédiction/serveur : " + worstVelocity);
		assertTrue(server.state.position.distance(start) > 10.0, "le vaisseau doit avoir volé : " + server.state.position.distance(start));
		assertTrue(throttled > 200, "des commandes non nulles ont été comparées : " + throttled);
		System.out.printf("[PredictedFlightParity] %s, y0 = %.0f : écart maximal pose %.3e, vitesses %.3e sur 200 ticks%n", orientation, startY,
			worst, worstVelocity);
	}

	@Test
	void sameStateAsTheServerPathNorthSeat() {
		runParity(ShapeOrientation.NORTH_UP, 17L, 80.0, 1.0e-9);
	}

	@Test
	void sameStateAsTheServerPathTiltedSeatInThinGravity() {
		// Poste regardant vers le bas, à une altitude où la gravité décroît : la compensation des amortisseurs suit le profil.
		runParity(SeatFrame.orientationOf(Direction.DOWN), 91L, 700.0, 1.0e-9);
		runParity(SeatFrame.orientationOf(Direction.EAST), 5L, 400.0, 1.0e-9);
	}

	/** Entrée du scénario à roues au tick {@code tick} : ligne droite, virage, marche (dalles), roue libre, freinage, recul. */
	static PilotInput drivingInput(int tick) {
		if (tick < 70) {
			return new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		}
		if (tick < 110) {
			return new PilotInput(tick < 90 ? 1.0F : -1.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		}
		if (tick < 200) {
			return new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, tick >= 150 && tick < 155 ? 0.4F : 0.0F, 0.0F);
		}
		if (tick < 230) {
			return PilotInput.ZERO;
		}
		if (tick < 260) {
			return new PilotInput(0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F);
		}
		return new PilotInput(tick < 280 ? -1.0F : 0.0F, 0.0F, -1.0F, 0.0F, 0.0F, 0.0F);
	}

	/** Bascules du scénario à roues : amortisseurs coupés puis rétablis (roue libre), frein à main serré puis desserré. */
	static int drivingFlags(int tick) {
		return switch (tick) {
			case 200, 215 -> com.spacecraft.network.payload.PilotInputPayload.FLAG_TOGGLE_DAMPENERS;
			case 262, 270 -> com.spacecraft.network.payload.PilotInputPayload.FLAG_TOGGLE_HANDBRAKE;
			default -> 0;
		};
	}

	@Test
	void wheeledVehicleSameStateAsTheServerPath() {
		// WHEELS_DESIGN, lot R3 : véhicule à roues (contacts, suspension, propulsion, braquage global, frein à main, gravité portée,
		// lacet libre) sur 300 ticks, dalles franchies : la prédiction donne l'état du serveur bit à bit, jeux de roues neufs des deux
		// côtés (même histoire de démarrage à chaud).
		WheeledFixture fixture = new WheeledFixture();
		FlightModel model = fixture.model(FlightModel.ACTIVE | FlightModel.DAMPENERS, 1.0);
		WheeledFixture.ServerVehicle server = fixture.new ServerVehicle(model);
		WheeledFixture.Predicted client = fixture.new Predicted(model);
		fixture.place(server.state, 0.0, 0.6, 0.0);
		RigidBodyState predicted = new RigidBodyState();
		predicted.position.set(server.state.position);
		predicted.rotation.set(server.state.rotation);
		boolean dampeners = true;
		boolean handbrake = false;
		double steer = 0.0;
		double worst = 0.0;
		double maxSpeed = 0.0;
		double maxSteer = 0.0;
		int touchingTicks = 0;
		for (int tick = 0; tick < 300; tick++) {
			PilotInput input = drivingInput(tick);
			int flags = drivingFlags(tick);
			server.consume(input, flags);
			server.simulate();

			if ((flags & com.spacecraft.network.payload.PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0) {
				dampeners = !dampeners;
			}
			if ((flags & com.spacecraft.network.payload.PilotInputPayload.FLAG_TOGGLE_HANDBRAKE) != 0) {
				handbrake = !handbrake;
			}
			steer = client.advanceSteer(steer, input.sanitized());
			assertTrue(client.step(predicted, input, dampeners, handbrake, steer), "pas gelé");
			assertEquals(server.steer, steer, 0.0, "braquage global");
			worst = Math.max(worst, predicted.position.distance(server.state.position));
			worst = Math.max(worst, PilotPredictor.angle(predicted.rotation, server.state.rotation));
			worst = Math.max(worst, predicted.velocity.distance(server.state.velocity));
			worst = Math.max(worst, predicted.angularVelocity.distance(server.state.angularVelocity));
			assertEquals(server.collision.wheelsTouching(), client.flight.wheelsTouching(), "roues au sol, tick " + tick);
			maxSpeed = Math.max(maxSpeed, server.state.velocity.length());
			maxSteer = Math.max(maxSteer, Math.abs(steer));
			touchingTicks += server.collision.wheelsTouching() ? 1 : 0;
		}
		System.out.printf("[PredictedFlightParity] véhicule à roues : écart maximal %.3e sur 300 ticks (%.1f m/s au plus, |s| ≤ %.2f, roues au sol "
			+ "%d ticks)%n", worst, maxSpeed, maxSteer, touchingTicks);
		assertTrue(worst <= 1.0e-9, "écart prédiction/serveur d'un véhicule à roues : " + worst);
		assertTrue(maxSpeed > 8.0, "le véhicule doit avoir roulé : " + maxSpeed);
		assertTrue(maxSteer > 0.9, "les roues doivent avoir braqué : " + maxSteer);
		assertTrue(touchingTicks > 250, "roues au sol : " + touchingTicks);
	}

	@Test
	void inactiveModelOnlyFalls() {
		FlightModel inactive = model(ShapeOrientation.NORTH_UP, FlightModel.DAMPENERS);
		RigidBodyState state = new RigidBodyState();
		state.position.set(0, 100, 0);
		new PredictedFlight().step(state, inactive, new PilotInput(1, 1, 1, 1, 1, 1), true, inactive.centerOfMass(), 5.0,
			(x, y, z, dest) -> dest.set(0, -9.81, 0), null, new ShipPhysics.Settings(100.0, Math.PI, 0.0, 0.0), DT);
		assertEquals(-9.81 * DT, state.velocity.y, 1e-12, "sans commandes actives, seule la gravité agit");
		assertEquals(0.0, state.velocity.x, 0.0);
		assertEquals(0.0, state.angularVelocity.length(), 0.0);
	}
}
