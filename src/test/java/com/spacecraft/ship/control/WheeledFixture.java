package com.spacecraft.ship.control;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.ContactSolver;
import com.spacecraft.ship.physics.MassProperties;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.ShipSimulation;
import com.spacecraft.ship.physics.world.SimBody;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.wheel.WheelDrive;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import com.spacecraft.ship.wheel.WheelSpecs;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Véhicule à roues des tests de prédiction (WHEELS_DESIGN, lot R3) : rover 3 × 5 de 12 t, quatre roues 1×1 aux coins, poste vers le
 * nord, propulseurs faibles et un gyroscope (gravité non compensée et lacet libre exercés), sur un monde synthétique : sol plein
 * sous {@code y = 64}, rangée de dalles en travers (« marche ») entre {@code z = −40} et {@code z = −38}.
 *
 * <p>{@link ServerVehicle} recopie la voie du serveur pour un vaisseau seul, dans l'ordre de {@code ShipEntity} : pré-tick
 * (bascules des amortisseurs et du frein à main à la consommation de l'entrée, braquage global avancé par
 * {@code WheelService#advanceSteer}), puis {@link ShipSimulation#tick} avec le vrai {@link ContactSolver}, sur un corps dont la
 * borne d'accélération prépare les commandes ({@code ShipController#prepare} : roues au sol figées, axe de lacet libre ;
 * {@code WheelService#prepare} : {@link WheelDrive#apply}) et dont les forces sont {@code GravityForce} puis {@code ShipController}.
 * Spécifications des roues par {@link WheelSpecs} comme le serveur et le client.
 */
final class WheeledFixture {
	static final double DT = ShipPhysics.TICK_SECONDS;
	static final int FLOOR_Y = 64;
	static final ShipPhysics.Settings SETTINGS = new ShipPhysics.Settings(100.0, Math.PI, 0.0, 0.0);
	static final PredictedFlight.GravitySource GRAVITY = (x, y, z, dest) -> dest.set(0.0, -9.81, 0.0);
	static final double ARMOR_MASS = (12_000.0 - 4 * 600.0) / 11.0;

	/** Monde : sol plein sous y = 64, dalles (0,5 de haut) en travers entre z = −40 et z = −38. */
	static final CollisionWorld WORLD = new CollisionWorld() {
		private final BlockBoxes slab = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);

		@Override
		public Region scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
			for (int x = minX; x <= maxX; x++) {
				for (int y = minY; y <= maxY; y++) {
					for (int z = minZ; z <= maxZ; z++) {
						if (!boxesAt(x, y, z).isEmpty()) {
							return Region.BLOCKS;
						}
					}
				}
			}
			return Region.EMPTY;
		}

		@Override
		public BlockBoxes boxesAt(int x, int y, int z) {
			if (y < FLOOR_Y) {
				return BlockBoxes.FULL;
			}
			return y == FLOOR_Y && z >= -40 && z <= -38 ? slab : BlockBoxes.EMPTY;
		}
	};

	final ShipBlockStorage storage = new ShipBlockStorage();
	final List<WheelSet.Spec> specs = new ArrayList<>();
	final Vector3d centerOfMass = new Vector3d();
	final Matrix3d inertia = new Matrix3d();
	final double mass;

	WheeledFixture() {
		MassProperties massProperties = new MassProperties();
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 4; z++) {
				boolean corner = (x == 0 || x == 2) && (z == 0 || z == 4);
				storage.setBlockState(x, 0, z, Blocks.STONE.defaultBlockState());
				massProperties.add(x, 0, z, corner ? 600.0 : ARMOR_MASS);
				if (corner) {
					specs.add(WheelSpecs.local(WheelSize.SMALL, WheelParams.defaults(WheelSize.SMALL), x, 0, z, x == 0 ? Direction.WEST : Direction.EAST,
						true));
				}
			}
		}
		massProperties.centerOfMass(centerOfMass);
		massProperties.inertiaAboutCenterOfMass(inertia);
		mass = massProperties.mass();
	}

	/** Modèle de vol : propulseurs faibles, un gyroscope, poste vers le nord, roues (énergie {@code wheelPower}, version 3). */
	FlightModel model(int flags, double wheelPower) {
		double[] thrust = new double[6];
		thrust[Direction.UP.ordinal()] = 30_000.0;
		thrust[Direction.NORTH.ordinal()] = 10_000.0;
		thrust[Direction.SOUTH.ordinal()] = 10_000.0;
		return new FlightModel(thrust, 20_000.0, mass, inertia, centerOfMass, ShapeOrientation.NORTH_UP, flags | FlightModel.WHEELED, wheelPower,
			3);
	}

	/** Corps de collision propre (stockage, jeu de roues neuf aux spécifications du vaisseau). */
	CollisionBody body() {
		CollisionBody body = new CollisionBody();
		body.setStorage(storage);
		body.setWheels(new WheelSet(specs));
		return body;
	}

	/** Pose initiale : bas du châssis {@code clearance} au-dessus du sol, à {@code (x, z)} local 0, sans rotation. */
	void place(RigidBodyState state, double x, double clearance, double z) {
		state.position.set(x, FLOOR_Y + clearance, z).add(centerOfMass);
		state.rotation.identity();
		state.velocity.zero();
		state.angularVelocity.zero();
	}

	/** Rayon englobant de {@code ShipEntity#getBoundingRadius} : blocs et volumes balayés des roues. */
	static double boundingRadius(ShipBlockStorage storage, WheelSet wheels, Vector3dc center) {
		var bounds = storage.bounds();
		double dx = Math.max(Math.abs(Math.min(bounds.minX(), wheels.bound(0)) - center.x()), Math.abs(Math.max(bounds.maxX() + 1, wheels.bound(3)) - center.x()));
		double dy = Math.max(Math.abs(Math.min(bounds.minY(), wheels.bound(1)) - center.y()), Math.abs(Math.max(bounds.maxY() + 1, wheels.bound(4)) - center.y()));
		double dz = Math.max(Math.abs(Math.min(bounds.minZ(), wheels.bound(2)) - center.z()), Math.abs(Math.max(bounds.maxZ() + 1, wheels.bound(5)) - center.z()));
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** Pas de prédiction (client) : {@link PredictedFlight} avec contacts et roues, braquage avancé comme le serveur. */
	final class Predicted implements PilotPredictor.Stepper {
		final PredictedFlight flight = new PredictedFlight();
		final CollisionBody body = body();
		FlightModel model;
		/** Démarrage à chaud gardé avec les entrées (comme le client) ; faux : rejeu depuis le dernier, mesure de l'écart. */
		boolean warmStartKept = true;
		/** Démarrages à chaud du serveur reçus, par tick (vide : le client ne les a pas, repli sur ceux gardés). */
		final java.util.Map<Long, double[][]> serverWarmStarts = new java.util.HashMap<>();

		Predicted(FlightModel model) {
			this.model = model;
		}

		@Override
		public boolean step(RigidBodyState state, PilotInput input, boolean dampeners) {
			return step(state, input, dampeners, false, 0.0);
		}

		@Override
		public boolean step(RigidBodyState state, PilotInput input, boolean dampeners, boolean handbrake, double steer) {
			return flight.step(state, model, input, dampeners, handbrake, steer, centerOfMass, boundingRadius(storage, body.wheels(), centerOfMass),
				GRAVITY, new PredictedFlight.Contacts(body, () -> WORLD), SETTINGS, DT);
		}

		@Override
		public double advanceSteer(double steer, PilotInput input) {
			return WheelDrive.steer(steer, input.right(), model.wheelPower() > 0.0, DT);
		}

		@Override
		public void rebased(PilotPredictor.Reference reference) {
			flight.setGearsTouching(model.gearsTouching());
			flight.setWheelsTouching(model.wheelsTouching());
			// Comme le client : démarrage à chaud des roues du serveur au tick de la pose (ShipWheelWarmStartPayload), s'il est reçu.
			double[][] warm = serverWarmStarts.get(reference.tick());
			if (warm != null) {
				body.wheels().restoreWarmStart(warm[0]);
				body.restorePreviousStep(warm[1][0]);
			}
		}

		/** Comme {@code ClientShipPrediction} : démarrage à chaud des roues et dernier sous-pas gardés avec chaque entrée. */
		@Override
		public Object saveState() {
			return warmStartKept ? new double[][] {body.wheels().warmStart(), {body.previousStep()}} : null;
		}

		@Override
		public void restoreState(Object saved) {
			double[][] warm = (double[][]) saved;
			body.wheels().restoreWarmStart(warm[0]);
			body.restorePreviousStep(warm[1][0]);
		}
	}

	/** Voie du serveur recopiée pour un vaisseau seul à roues (voir la classe). */
	final class ServerVehicle implements SimBody {
		final RigidBodyState state = new RigidBodyState();
		final CollisionBody collision = body();
		final ContactSolver solver = new ContactSolver();
		final FlightModel model;
		final double inverseMass;
		final Matrix3d inverseInertia;
		final FlightForces forces = new FlightForces();
		final Vector3d moveCommand = new Vector3d();
		final Vector3d targetOmega = new Vector3d();
		final double[] throttle = new double[6];
		final Vector3d gravity = new Vector3d();
		boolean dampeners = true;
		boolean handbrake;
		double steer;
		PilotInput input = PilotInput.ZERO;
		boolean wheelsTouching;
		int freeYawAxis = -1;
		boolean asleep;

		ServerVehicle(FlightModel model) {
			this.model = model;
			this.inverseMass = 1.0 / model.mass();
			this.inverseInertia = ShipPhysics.invertInertia(model.inertia(), new Matrix3d());
		}

		/** Pré-tick : entrée consommée (bascules, réveil), braquage global avancé. */
		void consume(PilotInput input, int flags) {
			this.input = input.sanitized();
			boolean toggleDampeners = (flags & PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0;
			boolean toggleHandbrake = (flags & PilotInputPayload.FLAG_TOGGLE_HANDBRAKE) != 0;
			if (toggleDampeners) {
				dampeners = !dampeners;
			}
			if (toggleHandbrake) {
				handbrake = !handbrake;
			}
			if (toggleDampeners || toggleHandbrake || !this.input.isZero()) {
				asleep = false;
			}
			steer = WheelDrive.steer(steer, this.input.right(), model.wheelPower() > 0.0, DT);
		}

		/** Physique du tick (sauf sommeil). */
		void simulate() {
			if (!asleep) {
				ShipSimulation.tick(this, solver, SETTINGS, DT);
			}
		}

		/** {@code ShipController#prepare} puis {@code WheelService#prepare}, appelés par la borne d'accélération du début de tick. */
		private void prepare() {
			FlightForces.commands(input, model.orientation(), model.maxTorque(), model.inertia(), moveCommand, targetOmega);
			wheelsTouching = collision.wheelsTouching();
			freeYawAxis = wheelsTouching && input.yaw() == 0.0F ? ShipController.yawAxis(model.orientation()) : -1;
			Vector3d move = SeatFrame.moveToLocal(input, model.orientation(), new Vector3d());
			Quaterniond seat = SeatFrame.rotation(model.orientation(), new Quaterniond());
			Vector3d forward = seat.transform(new Vector3d(0.0, 0.0, -1.0));
			Vector3d up = seat.transform(new Vector3d(0.0, 1.0, 0.0));
			WheelDrive.apply(collision.wheels(), new WheelDrive.Controls(move.x, move.y, move.z, steer, input.up() > 0.0F, dampeners, handbrake,
				model.wheelPower(), forward.x, forward.y, forward.z, up.x, up.y, up.z, state.velocity.length()), centerOfMass);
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
			return centerOfMass;
		}

		@Override
		public double boundingRadius() {
			return WheeledFixture.boundingRadius(storage, collision.wheels(), centerOfMass);
		}

		@Override
		public CollisionBody collision() {
			return collision;
		}

		@Override
		public CollisionWorld collisionWorld() {
			return WORLD;
		}

		@Override
		public void accumulateForces(Vector3d force, Vector3d torque, double h) {
			// GravityForce
			GRAVITY.at(state.position.x, state.position.y, state.position.z, gravity);
			force.fma(model.mass(), gravity);
			// ShipController (patins ou roues au sol : la gravité n'est plus compensée)
			Vector3d compensated = !collision.gearsTouching() && !wheelsTouching ? gravity : null;
			forces.accumulate(moveCommand, targetOmega, model.maxThrust(), model.maxTorque(), dampeners, model.mass(), model.inertia(), state,
				compensated, freeYawAxis, throttle, force, torque);
		}

		@Override
		public boolean keepsAwake() {
			return true;
		}

		/** GravityForce, ShipController (prépare), WheelService (prépare les roues), dans l'ordre d'enregistrement. */
		@Override
		public double maxLinearAcceleration() {
			prepare();
			double total = 0.0;
			total += 9.81;
			total += model.totalThrust() / model.mass();
			double force = 0.0;
			WheelSet wheels = collision.wheels();
			for (int i = 0; i < wheels.size(); i++) {
				if (wheels.spec(i).propulsion()) {
					force += wheels.spec(i).maxForce();
				}
			}
			total += force * model.wheelPower() / model.mass();
			return total;
		}

		@Override
		public double maxAngularAcceleration() {
			Matrix3d inverse = inverseInertia;
			double norm = Math.max(Math.abs(inverse.m00) + Math.abs(inverse.m10) + Math.abs(inverse.m20),
				Math.max(Math.abs(inverse.m01) + Math.abs(inverse.m11) + Math.abs(inverse.m21),
					Math.abs(inverse.m02) + Math.abs(inverse.m12) + Math.abs(inverse.m22)));
			return Math.sqrt(3.0) * model.maxTorque() * norm;
		}

		@Override
		public void writeBack() {
		}
	}
}
