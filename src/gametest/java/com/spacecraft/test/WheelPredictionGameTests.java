package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ShipWheelsPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.control.FlightModel;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.PredictedFlight;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.VehicleGravity;
import com.spacecraft.ship.wheel.WheelDrive;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import com.spacecraft.space.gravity.GravityFieldSpec;
import com.spacecraft.test.WheelVehicles.Lane;
import com.spacecraft.test.WheelVehicles.Plan;
import com.spacecraft.test.WheelVehicles.RoverOptions;
import com.spacecraft.test.WheelVehicles.Vehicle;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Prédiction d'un véhicule à roues de bout en bout (WHEELS_DESIGN, lot R3, critère A12 côté serveur) : vrai rover ({@link WheelVehicles},
 * vrais blocs, {@code WheelService}, {@code ShipEntity}), pilote assis qui envoie des entrées numérotées ({@code ShipServerHandlers}),
 * contre le modèle de vol commun ({@link PredictedFlight}) alimenté seulement par ce que reçoit le client : roues
 * ({@link WheelService#payload}, comme {@code ShipWheelsPayload}), modèle de vol ({@link ShipController#flightModel}), entrées, bascules
 * et braquage global avancé comme le client. Lot {@code wheels} (gravité active), piste loin des structures.
 */
public class WheelPredictionGameTests {
	private static final String WHEELS = "spacecraft-test:wheels";
	/** Couloir de piste de ce lot (ceux de {@code WheelGameTests} vont de 0 à 15). */
	private static final int SLOT = 24;

	private static RigidBodyState copy(ShipEntity ship) {
		RigidBodyState state = new RigidBodyState();
		state.position.set(ship.getTransform().position());
		state.rotation.set(ship.getTransform().rotation());
		state.velocity.set(ship.getVelocity());
		state.angularVelocity.set(ship.getAngularVelocity());
		return state;
	}

	private static double angle(RigidBodyState a, RigidBodyState b) {
		Quaterniond delta = new Quaterniond(a.rotation).mul(new Quaterniond(b.rotation).conjugate());
		return 2.0 * Math.atan2(Math.sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z), Math.abs(delta.w));
	}

	/** Entrée du scénario au tick {@code t} de la conduite : ligne droite, virage à droite puis à gauche, dalles, freinage, recul. */
	private static PilotInput input(int t) {
		if (t < 80) {
			return new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		}
		if (t < 140) {
			return new PilotInput(t < 110 ? 1.0F : -1.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		}
		if (t < 200) {
			return new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		}
		if (t < 240) {
			return new PilotInput(0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F);
		}
		if (t < 270) {
			return PilotInput.ZERO;
		}
		return new PilotInput(t < 285 ? 1.0F : 0.0F, 0.0F, -1.0F, 0.0F, 0.0F, 0.0F);
	}

	/** Bascules : frein à main serré à l'arrêt puis desserré, amortisseurs coupés puis rétablis en reculant. */
	private static int flags(int t) {
		return switch (t) {
			case 245, 262 -> PilotInputPayload.FLAG_TOGGLE_HANDBRAKE;
			case 290, 296 -> PilotInputPayload.FLAG_TOGGLE_DAMPENERS;
			default -> 0;
		};
	}

	/**
	 * A12 (serveur) : 300 ticks de conduite d'un rover réel (ligne droite, virage, rangée de dalles, freinage, frein à main, recul en
	 * braquant) ; la prédiction enchaînée depuis la pose du départ, avec le jeu de roues tiré des roues diffusées, reste sur le serveur
	 * (écart au plus 1e-6 bloc ; mesuré dans le journal), braquage global identique, roues au sol identiques, même rayon englobant.
	 */
	@GameTest(environment = WHEELS, maxTicks = 700)
	public void predictionMatchesServerDriving(GameTestHelper helper) {
		predictionMatchesServerDriving(helper, null);
	}

	/** Comme {@link #predictionMatchesServerDriving(GameTestHelper)} dans une station : la seule gravité est celle d'un générateur, à 0,8 g. */
	@GameTest(environment = "spacecraft-test:station_gravity", maxTicks = 700)
	public void predictionMatchesServerDrivingOnAStation(GameTestHelper helper) {
		predictionMatchesServerDriving(helper, 0.8F);
	}

	private static void predictionMatchesServerDriving(GameTestHelper helper, @Nullable Float station) {
		// Piste large : les virages tenus à 10–12 m/s (borne d'adhérence du braquage) écartent le rover de plus de 10 blocs de l'axe.
		Lane lane = Lane.of(helper, SLOT, 40, 200);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		lane.force(true);
		Vehicle[] rover = new Vehicle[1];
		ServerPlayer[] pilot = new ServerPlayer[1];
		RigidBodyState[] predicted = new RigidBodyState[1];
		PredictedFlight flight = new PredictedFlight();
		CollisionBody body = new CollisionBody();
		ServerLevel level = helper.getLevel();
		ShipPhysics.Settings settings = PredictedFlight.settings();
		int[] phase = {-1};
		int[] tick = {0};
		int[] seq = {0};
		double[] worst = new double[3];
		double[] steer = {0.0};
		boolean[] dampeners = {true};
		boolean[] handbrake = {false};
		int[] touching = {0};
		WheelSet[] lastServerSet = new WheelSet[1];
		int[] rebuilds = {0};
		boolean[] finished = {false};
		BlockPos generator = new BlockPos(lane.x0(), lane.floorY(), lane.worldZ(80));
		Runnable release = () -> {
			if (pilot[0] != null) {
				pilot[0].stopRiding();
				level.getServer().getPlayerList().remove(pilot[0]);
			}
			ArtificialGravityIndex.remove(level, generator);
			lane.release();
		};
		helper.onEachTick(() -> {
			if (finished[0]) {
				return;
			}
			try {
				if (phase[0] < 0) {
					if (!lane.ready()) {
						return;
					}
					lane.floor();
					if (station != null) {
						ArtificialGravityIndex.put(level, generator, new GravityFieldSpec(generator, Direction.DOWN, 60, 40, 140, station, true));
					}
					// Rangée de dalles en travers, à 40 blocs du départ : la roue monte une marche de 0,5.
					lane.fill(-10, 10, 40, 41, 1, Blocks.SMOOTH_STONE_SLAB);
					rover[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance() + 0.1);
					ShipEntity ship = rover[0].ship();
					pilot[0] = helper.makeMockServerPlayerInLevel();
					helper.assertTrue(ship.trySeat(pilot[0], ship.seats().firstCockpit()) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
					predicted[0] = copy(ship);
					phase[0] = 0;
					tick[0] = 0;
				} else {
					ShipEntity ship = rover[0].ship();
					// Physique de ce tick (entrée consommée au pré-tick) : un pas de la prédiction enchaînée, avec ce que voit le client.
					ShipWheelsPayload wheels = WheelService.payload(ship);
					helper.assertTrue(wheels != null && wheels.wheels().size() == 4, "roues diffusées");
					WheelSet serverSet = ship.getCollisionBody().wheels();
					if (serverSet != lastServerSet[0]) {
						// Jeu refait par le serveur (révision des roues : réglage, palier, dégât) : le client refait le sien depuis les roues
						// diffusées, comme ClientShipPrediction quand la version du modèle change. Mêmes spécifications, état des roues repris.
						helper.assertTrue(serverSet != null && serverSet.specs().equals(wheels.specs()), "roues diffusées = jeu du serveur");
						WheelSet previous = body.wheels();
						WheelSet fresh = new WheelSet(wheels.specs());
						if (previous != null) {
							// Comme le serveur : état des mêmes roues repris (ClientShipPrediction fait de même).
							fresh.carryOver(previous, fresh.matchByBlock(previous));
						}
						body.setWheels(fresh, previous != null);
						lastServerSet[0] = serverSet;
						rebuilds[0]++;
					}
					body.setStorage(ship.getStorage());
					PredictedFlight.GravitySource gravity = VehicleGravity.predicted(level, ship, true);
					FlightModel model = ShipController.flightModel(ship);
					helper.assertTrue(model.has(FlightModel.WHEELED) && model.wheelVersion() == wheels.version(), "version des roues du modèle");
					PilotInput applied = ship.control().inputAt(level.getGameTime());
					int appliedFlags = tick[0] > 0 ? flags(tick[0] - 1) : 0;
					if ((appliedFlags & PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0) {
						dampeners[0] = !dampeners[0];
					}
					if ((appliedFlags & PilotInputPayload.FLAG_TOGGLE_HANDBRAKE) != 0) {
						handbrake[0] = !handbrake[0];
					}
					steer[0] = WheelDrive.steer(steer[0], applied.right(), model.wheelPower() > 0.0, ShipPhysics.TICK_SECONDS);
					double radius = radius(ship, body.wheels());
					helper.assertTrue(Math.abs(radius - ship.getBoundingRadius()) < 1.0e-12,
						"rayon englobant client " + radius + " ≠ serveur " + ship.getBoundingRadius());
					if (ship.wasSimulatedLastTick() && !ship.isParked()) {
						helper.assertTrue(flight.step(predicted[0], model, applied, dampeners[0], handbrake[0], steer[0], ship.getCenterOfMass(), radius,
							gravity, new PredictedFlight.Contacts(body, () -> new LevelCollisionWorld(level)), settings, ShipPhysics.TICK_SECONDS),
							"pas gelé");
					} else {
						// Garé ou endormi (rien d'intégré côté serveur) : le client repart de la pose, comme un rebasage.
						predicted[0] = copy(ship);
						flight.setWheelsTouching(model.wheelsTouching());
					}
					RigidBodyState server = copy(ship);
					double error = predicted[0].position.distance(server.position) + angle(predicted[0], server);
					worst[0] = Math.max(worst[0], error);
					worst[1] = Math.max(worst[1], predicted[0].velocity.distance(server.velocity));
					worst[2] = Math.max(worst[2], server.velocity.length());
					helper.assertTrue(Math.abs(steer[0] - ship.control().steer()) == 0.0, "braquage global " + steer[0] + " ≠ " + ship.control().steer());
					helper.assertTrue(handbrake[0] == ship.control().handbrake(), "frein à main");
					helper.assertTrue(flight.wheelsTouching() == ship.getCollisionBody().wheelsTouching() || !ship.wasSimulatedLastTick(),
						"roues au sol (tick " + tick[0] + ")");
					touching[0] += ship.getCollisionBody().wheelsTouching() ? 1 : 0;
					helper.assertTrue(error <= 1.0e-6, String.format(Locale.ROOT, "écart prédiction/serveur %.3e au tick %d", error, tick[0]));
					if (tick[0] >= 300) {
						int[] damaged = {0};
						ship.getStorage().forEachConstructionState((pos, state) -> damaged[0]++);
						SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[WheelPrediction] rover réel, 300 ticks (jusqu'à %.1f m/s, roues au sol %d "
							+ "ticks, jeu de roues refait %d fois, %d bloc(s) abîmé(s)) : écart maximal prédiction enchaînée/serveur %.3e (pose), %.3e m/s",
							worst[2], touching[0], rebuilds[0], damaged[0], worst[0], worst[1]));
						helper.assertTrue(worst[2] > 8.0, "le rover doit avoir roulé : " + worst[2]);
						finished[0] = true;
						release.run();
						helper.succeed();
						return;
					}
					// Entrée du tick suivant (reçue entre deux ticks, comme d'un client).
					seq[0]++;
					ShipServerHandlers.onPilotInput(pilot[0], new PilotInputPayload(ship.getId(), input(tick[0]), flags(tick[0]), seq[0]));
					tick[0]++;
				}
			} catch (RuntimeException failure) {
				finished[0] = true;
				release.run();
				throw failure;
			}
		});
	}

	/** Rayon englobant calculé comme le client ({@code ClientShipPrediction}) : blocs et volumes balayés du jeu de roues reçu. */
	private static double radius(ShipEntity ship, WheelSet wheels) {
		BoundingBox bounds = ship.getStorage().bounds();
		var center = ship.getCenterOfMass();
		double dx = Math.max(Math.abs(Math.min(bounds.minX(), wheels.bound(0)) - center.x()), Math.abs(Math.max(bounds.maxX() + 1, wheels.bound(3)) - center.x()));
		double dy = Math.max(Math.abs(Math.min(bounds.minY(), wheels.bound(1)) - center.y()), Math.abs(Math.max(bounds.maxY() + 1, wheels.bound(4)) - center.y()));
		double dz = Math.max(Math.abs(Math.min(bounds.minZ(), wheels.bound(2)) - center.z()), Math.abs(Math.max(bounds.maxZ() + 1, wheels.bound(5)) - center.z()));
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}
}
