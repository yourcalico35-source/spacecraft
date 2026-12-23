package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import com.spacecraft.test.WheelVehicles.Lane;
import com.spacecraft.test.WheelVehicles.Plan;
import com.spacecraft.test.WheelVehicles.RoverOptions;
import com.spacecraft.test.WheelVehicles.Vehicle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;

/**
 * Vie des roues d'un véhicule (WHEELS_DESIGN, corrections après la revue de R3), lot {@code wheels} (gravité active), une piste par
 * test ({@link WheelVehicles}) :
 * <ul>
 *   <li>véhicule garé au frein à main, relu de son NBT dans une nouvelle entité : il reste garé (jeu de roues configuré à la
 *       vérification de garage) ;</li>
 *   <li>rover portant un rotor qui tourne (groupe dont une articulation bouge à chaque tick) : jeu de roues gardé (déplacé, pas
 *       refait), propulseurs de sustentation à 0 kW posé sur ses roues, rayon de virage comme rotor arrêté (A11) ;</li>
 *   <li>roue forcée en propulsion, frein à main serré : le véhicule s'arrête et se gare (la roue freinée ne le tient pas éveillé) ;</li>
 *   <li>toutes les roues retirées, « droite » tenue : le braquage global revient au centre (comme le client).</li>
 * </ul>
 */
public class WheelLifecycleGameTests {
	private static final String WHEELS = "spacecraft-test:wheels";

	/** Déroulé d'un test sur sa piste : chunks prêts, sol posé, puis le corps une fois par tick (comme {@code WheelGameTests}). */
	private static final class Script {
		final GameTestHelper helper;
		final Lane lane;
		final List<Runnable> cleanups = new ArrayList<>();
		private final Consumer<Script> body;
		int phase = -1;
		int tick;
		private boolean finished;

		Script(GameTestHelper helper, Lane lane, Consumer<Script> body) {
			this.helper = helper;
			this.lane = lane;
			this.body = body;
			lane.force(true);
			helper.onEachTick(this::step);
		}

		private void step() {
			if (finished) {
				return;
			}
			if (phase < 0) {
				if (!lane.ready()) {
					return;
				}
				lane.floor();
				phase = 0;
				tick = 0;
			}
			try {
				body.accept(this);
			} catch (RuntimeException failure) {
				release();
				finished = true;
				throw failure;
			}
			tick++;
		}

		void next() {
			phase++;
			tick = -1;
		}

		void succeed() {
			release();
			finished = true;
			helper.succeed();
		}

		private void release() {
			cleanups.forEach(Runnable::run);
			cleanups.clear();
			lane.release();
		}

		void check(boolean condition, String message, Object... args) {
			if (!condition) {
				helper.fail(String.format(Locale.ROOT, message, args));
			}
		}
	}

	private static void log(String format, Object... args) {
		SpaceCraft.LOGGER.info("[WheelLifecycle] " + String.format(Locale.ROOT, format, args));
	}

	private static PilotInput input(float right, float forward) {
		return new PilotInput(right, 0.0F, forward, 0.0F, 0.0F, 0.0F);
	}

	// --- Garé au frein à main, relu ----------------------------------------------------------------------------------------

	/**
	 * Revue de R3, point 1 : un vaisseau relu a un état de collision neuf ; à sa première vérification de garage, ses roues doivent
	 * être configurées (sinon contact « libre » au lieu d'« au sol » ou « inconnu », et il se dégare à chaque chargement du monde).
	 */
	@GameTest(environment = WHEELS, maxTicks = 300)
	public void parkedRoverStaysParkedAfterReload(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 25, 6, 24);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		ShipEntity[] ship = new ShipEntity[1];
		new Script(helper, lane, s -> {
			switch (s.phase) {
				case 0 -> {
					ship[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance()).ship();
					s.next();
				}
				case 1 -> {
					if (s.tick == 30) {
						WheelService.toggleHandbrake(ship[0]);
					}
					if (s.tick > 30 && ship[0].isParked()) {
						s.next();
					}
					s.check(s.tick < 120, "le rover doit se garer au frein à main");
				}
				case 2 -> {
					CompoundTag saved = TopologyTests.save(helper, ship[0]);
					ship[0].remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
					ShipEntity reloaded = TopologyTests.read(helper, saved);
					s.check(helper.getLevel().addFreshEntity(reloaded), "vaisseau relu ajouté");
					s.check(reloaded.isParked() && reloaded.control().handbrake(), "relu garé, frein à main serré");
					ship[0] = reloaded;
					s.next();
				}
				default -> {
					s.check(ship[0].isParked(), "le rover relu reste garé (tick %d après la relecture)", s.tick);
					if (s.tick == 40) {
						log("rover garé au frein à main relu de son NBT : toujours garé après 40 ticks, jeu de roues %s",
							ship[0].getCollisionBody().wheels() == null ? "absent" : ship[0].getCollisionBody().wheels().size() + " roues");
						s.succeed();
					}
				}
			}
		});
	}

	// --- Rotor qui tourne sur un rover ------------------------------------------------------------------------------------

	/** Rover à gyroscope et propulseurs de sustentation, rotor vers le haut en (1, 1, 4), petit cargo à plaques en (2, 1, 4). */
	private static Plan roverWithRotor() {
		Plan plan = WheelVehicles.rover(new RoverOptions(true, true, true));
		plan.storage().setBlockState(ROTOR, ModBlocks.ROTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		plan.storage().setBlockState(CARGO, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		return plan;
	}

	private static final BlockPos ROTOR = new BlockPos(1, 1, 4);
	private static final BlockPos CARGO = new BlockPos(2, 1, 4);

	private static double thrusterDemand(ShipEntity ship) {
		double demand = 0.0;
		for (SEBlockEntity blockEntity : ship.blockEntityHost().blockEntities()) {
			if (blockEntity instanceof ThrusterBlockEntity thruster) {
				demand += thruster.demand();
			}
		}
		return demand;
	}

	/** Lacet (rad) : angle de l'avant (−Z local) autour de +Y monde. */
	private static double yaw(ShipEntity ship) {
		Vector3d forward = ship.getTransform().rotation().transform(new Vector3d(0.0, 0.0, -1.0), new Vector3d());
		return Math.atan2(-forward.x, -forward.z);
	}

	/**
	 * Revue de R3, point 2 (A11 avec une articulation qui bouge) : deux rovers identiques portant un rotor, l'un qui tourne à 1 rad/s,
	 * l'autre arrêté. Posé, le rover au rotor tournant garde le même jeu de roues d'un tick à l'autre (déplacé, pas refait : roues au
	 * sol et démarrage à chaud gardés), et ses propulseurs de sustentation restent à 0 kW (les amortisseurs ne compensent pas la
	 * gravité sur roues). Puis même virage (W + D) : rayons à ±20 % (les gyroscopes laissent le lacet libre dans les deux cas).
	 */
	@GameTest(environment = WHEELS, maxTicks = 700)
	public void spinningRotorKeepsTheWheelSet(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 26, 44, 90);
		Vehicle[] rovers = new Vehicle[2];
		JointBaseBlockEntity[] bases = new JointBaseBlockEntity[2];
		WheelSet[] lastSet = new WheelSet[1];
		int[] kept = {0};
		double[][] yaws = new double[2][2];
		double[] speeds = new double[2];
		new Script(helper, lane, s -> {
			switch (s.phase) {
				case 0 -> {
					rovers[0] = lane.spawn(roverWithRotor(), -24.0, 4.0, WheelVehicles.rover(RoverOptions.PLAIN).restClearance());
					rovers[1] = lane.spawn(roverWithRotor(), 16.0, 4.0, WheelVehicles.rover(RoverOptions.PLAIN).restClearance());
					for (int i = 0; i < 2; i++) {
						TopologyTests.hosted(helper, rovers[i].ship(), CARGO, CargoContainerBlockEntity.class)
							.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 4));
						bases[i] = TopologyTests.hosted(helper, rovers[i].ship(), ROTOR, JointBaseBlockEntity.class);
					}
					s.next();
				}
				case 1 -> {
					// Têtes apparues et groupes formés : le premier rotor tourne, le second reste arrêté.
					boolean ready = JointTests.head(helper, bases[0]) != null && JointTests.clusterJoint(JointTests.head(helper, bases[0])) != null
						&& JointTests.head(helper, bases[1]) != null && JointTests.clusterJoint(JointTests.head(helper, bases[1])) != null;
					s.check(s.tick < 200, "têtes de rotor et groupes formés");
					if (ready && s.tick >= 30) {
						s.cleanups.add(() -> {
							JointTests.discardHead(helper, bases[0]);
							JointTests.discardHead(helper, bases[1]);
						});
						bases[0].setVelocity(1.0);
						s.next();
					}
				}
				case 2 -> {
					// Posé, rotor qui tourne : jeu de roues du corps du groupe gardé d'un tick à l'autre.
					ShipEntity frame = rovers[0].ship().dock().frame(rovers[0].ship());
					WheelSet set = frame.getCollisionBody().wheels();
					if (s.tick >= 20) {
						s.check(set != null && set == lastSet[0], "jeu de roues gardé malgré l'articulation qui bouge (tick %d)", s.tick);
						kept[0]++;
					}
					lastSet[0] = set;
					if (s.tick == 60) {
						double demand = thrusterDemand(rovers[0].ship());
						s.check(Math.abs(bases[0].value()) > 1.0, "le rotor tourne : %.3f rad", bases[0].value());
						s.check(frame.getCollisionBody().wheelsTouching(), "roues au sol");
						s.check(demand < 1.0e-3, "propulseurs de sustentation à 0 kW posé sur roues, rotor tournant : %.3e MW", demand);
						log("rotor tournant (θ = %.2f rad) sur un rover posé : jeu de roues gardé %d ticks, propulseurs %.3e MW", bases[0].value(),
							kept[0], demand);
						s.next();
					}
				}
				case 3 -> {
					// Même virage pour les deux : 40 ticks de W, puis W + D ; lacet mesuré sur les 20 derniers ticks.
					PilotInput command = s.tick < 40 ? input(0.0F, 1.0F) : input(1.0F, 1.0F);
					for (int i = 0; i < 2; i++) {
						rovers[i].ship().applyPilotInput(command, false);
						if (s.tick == 80) {
							yaws[i][0] = yaw(rovers[i].ship());
						} else if (s.tick == 100) {
							yaws[i][1] = yaw(rovers[i].ship());
							speeds[i] = rovers[i].horizontalSpeed();
						}
					}
					if (s.tick == 100) {
						double[] radius = new double[2];
						for (int i = 0; i < 2; i++) {
							double turn = Math.abs(Math.atan2(Math.sin(yaws[i][1] - yaws[i][0]), Math.cos(yaws[i][1] - yaws[i][0])));
							radius[i] = turn > 1.0e-6 ? speeds[i] * 1.0 / turn : Double.POSITIVE_INFINITY;
						}
						double ratio = radius[0] / radius[1];
						s.check(Double.isFinite(radius[0]) && Math.abs(ratio - 1.0) <= 0.2,
							"rayon de virage rotor tournant à ±20 %% du rayon rotor arrêté : %.2f contre %.2f", radius[0], radius[1]);
						log("virage W + D : rayon %.2f rotor tournant, %.2f rotor arrêté (rapport %.3f), %.1f m/s", radius[0], radius[1], ratio, speeds[0]);
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- Roue forcée et frein à main -------------------------------------------------------------------------------------

	/**
	 * Revue de R3, point 4 : une roue forcée en propulsion mais freinée (frein à main serré, qu'elle accepte) ne tient plus le
	 * véhicule éveillé : il s'arrête et se gare.
	 */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void brakedOverrideWheelLetsTheRoverPark(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 27, 6, 60);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		new Script(helper, lane, s -> {
			switch (s.phase) {
				case 0 -> {
					rover[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance());
					s.next();
				}
				case 1 -> {
					if (s.tick == 20) {
						rover[0].wheel(0).update(params -> params.withPropulsionOverridePct(60, WheelSize.SMALL));
					}
					if (s.tick == 50) {
						s.check(rover[0].horizontalSpeed() > 0.5, "la roue forcée fait rouler le rover : %.2f m/s", rover[0].horizontalSpeed());
						WheelService.toggleHandbrake(rover[0].ship());
						s.next();
					}
				}
				default -> {
					if (rover[0].ship().isParked()) {
						log("roue forcée à 60 %%, frein à main serré : garé %d ticks après le serrage", s.tick);
						s.succeed();
						return;
					}
					s.check(s.tick < 120, "la roue forcée mais freinée ne doit pas empêcher le garage (%.3f m/s)", rover[0].horizontalSpeed());
				}
			}
		});
	}

	// --- Braquage sans roue ------------------------------------------------------------------------------------------------

	/**
	 * Revue de R3, point 5 : toutes les roues retirées, « droite » tenue : le braquage global revient au centre côté serveur, comme
	 * côté client (dont le modèle de vol n'a plus de roue) ; sinon la prédiction se rebasait à chaque pose.
	 */
	@GameTest(environment = WHEELS, maxTicks = 300)
	public void steerReturnsToCenterWithoutWheels(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 28, 6, 24);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		new Script(helper, lane, s -> {
			switch (s.phase) {
				case 0 -> {
					rover[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance());
					s.next();
				}
				case 1 -> {
					rover[0].ship().applyPilotInput(input(1.0F, 0.0F), false);
					if (s.tick == 30) {
						s.check(rover[0].ship().control().steer() == 1.0, "braquage à droite : %.3f", rover[0].ship().control().steer());
						for (BlockPos wheel : plan.wheels()) {
							rover[0].ship().setBlockState(wheel, Blocks.AIR.defaultBlockState());
						}
						s.next();
					}
				}
				default -> {
					rover[0].ship().applyPilotInput(input(1.0F, 0.0F), false);
					if (s.tick == 20) {
						double steer = rover[0].ship().control().steer();
						s.check(steer == 0.0, "sans roue, le braquage revient au centre malgré « droite » tenue : %.3f", steer);
						log("roues retirées, « droite » tenue : braquage %.3f après 20 ticks", steer);
						s.succeed();
					}
				}
			}
		});
	}
}
