package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.ShipSync;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.ship.physics.VehicleGravity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.ship.wheel.WheelSize;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import com.spacecraft.space.gravity.GravityFieldSpec;
import com.spacecraft.space.gravity.GravityPull;
import com.spacecraft.test.WheelGameTests.Script;
import com.spacecraft.test.WheelVehicles.Lane;
import com.spacecraft.test.WheelVehicles.Plan;
import com.spacecraft.test.WheelVehicles.RoverOptions;
import com.spacecraft.test.WheelVehicles.Vehicle;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Les générateurs de gravité attirent les véhicules à roues, et eux seuls (P6B_DESIGN §21), sans aucune gravité naturelle
 * ({@code station_gravity}) : dans l'espace, sur des pistes loin des structures ({@link WheelVehicles}).
 */
public class VehicleGravityGameTests {
	private static final String STATION = "spacecraft-test:station_gravity";
	private static final double G = GravityField.STANDARD;

	/** Champ d'un générateur du monde au milieu de la piste, tiré vers {@code down} ; retiré à la fin du test. */
	private static void worldField(Script s, Direction down, float strength) {
		BlockPos center = new BlockPos(s.lane.x0(), s.lane.floorY() + 5, s.lane.worldZ(4));
		ArtificialGravityIndex.put(s.lane.level(), center, new GravityFieldSpec(center, down, 20, 20, 20, strength, true));
		s.cleanups.add(() -> ArtificialGravityIndex.remove(s.lane.level(), center));
	}

	private static Vector3d position(ShipEntity ship) {
		return new Vector3d(ship.getTransform().position());
	}

	/** Vaisseau libre dont le coin bas est en {@code (x, y, z)}, sans rotation. */
	private static ShipEntity ship(Lane lane, ShipBlockStorage storage, double x, double y, double z) {
		ShipEntity ship = ShipEntity.create(lane.level(), storage, BlockPos.containing(x, y, z));
		ship.setPose(new Vector3d(x, y, z).add(ship.getCenterOfMass()), new Quaterniond());
		if (!lane.level().addFreshEntity(ship)) {
			throw new IllegalStateException("ajout du vaisseau refusé");
		}
		return ship;
	}

	private static ShipBlockStorage box(BlockPos size, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, size.offset(-1, -1, -1), block.defaultBlockState());
		return storage;
	}

	/** Remorque dont les roues sont remplacées par des blocs d'armure : un vaisseau sans roue, avec son connecteur. */
	private static Plan wheellessTrailer() {
		Plan plan = WheelVehicles.trailer();
		for (BlockPos wheel : plan.wheels()) {
			plan.storage().setBlockState(wheel, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		return new Plan(plan.storage(), plan.size(), List.of(), null, List.of(), null, plan.width());
	}

	// --- Station ----------------------------------------------------------------------------------------------------------------

	/**
	 * Un vrai générateur posé au sol d'une station : à l'arrêt, le rover flotte ; en marche, il tombe sur ses quatre roues, s'endort et
	 * roule comme sur Terre ; coupé, il se réveille et décolle, poussé par ses suspensions.
	 */
	@GameTest(environment = STATION, maxTicks = 700)
	public void roverDrivesOnAStation(GameTestHelper helper) {
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		GravityGeneratorBlockEntity[] generator = new GravityGeneratorBlockEntity[1];
		Vector3d[] start = new Vector3d[1];
		double[] along = new double[1];
		new Script(helper, Lane.of(helper, 30, 8, 40), s -> {
			switch (s.phase) {
				case 0 -> {
					BlockPos pos = new BlockPos(s.lane.x0() + 5, s.lane.floorY(), s.lane.worldZ(10));
					ServerLevel level = s.lane.level();
					level.setBlock(pos, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP), Block.UPDATE_ALL);
					level.setBlock(pos.above(), ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
					BatteryBlockEntity battery = (BatteryBlockEntity) level.getBlockEntity(pos.above());
					battery.setStored(battery.capacity());
					generator[0] = (GravityGeneratorBlockEntity) level.getBlockEntity(pos);
					generator[0].configure(8, 10, 32, 1.0F, false);
					rover[0] = s.lane.spawn(plan, 0.0, 4.0, plan.restClearance() + 1.0);
					start[0] = position(rover[0].ship());
					s.next();
				}
				case 1 -> {
					if (s.tick == 20) {
						s.check(position(rover[0].ship()).equals(start[0]), "générateur à l'arrêt : le rover flotte");
						generator[0].configure(8, 10, 32, 1.0F, true);
						s.next();
					}
				}
				case 2 -> {
					ShipEntity ship = rover[0].ship();
					if (s.tick > 20 && ship.isAsleep()) {
						s.check(rover[0].wheels() != null && rover[0].wheels().touchingCount() == 4, "les quatre roues portent");
						s.check(rover[0].tilt() < 0.01, "à plat : %.4f", rover[0].tilt());
						double shown = ShipSync.pilotStatus(ship, 0).gravity();
						s.check(Math.abs(shown - G) < 1.0e-3, "gravité affichée au pilote : %.3f", shown);
						along[0] = WheelGameTests.along(s.lane, rover[0]);
						s.next();
					}
					s.check(s.tick < 160, "endormi sur ses roues (hauteur %.3f, %s)", rover[0].chassisBottom() - s.lane.floorY(), ship.getMotionState());
				}
				case 3 -> {
					WheelGameTests.hold(rover[0], WheelGameTests.input(0.0F, s.tick < 60 ? 0.0F : 1.0F, s.tick < 60 ? 1.0F : 0.0F));
					if (s.tick == 60) {
						double distance = WheelGameTests.along(s.lane, rover[0]) - along[0];
						s.check(distance > 8.0 && rover[0].horizontalSpeed() > 6.0, "il roule : %.2f blocs en 3 s, %.2f m/s", distance,
							rover[0].horizontalSpeed());
					}
					if (s.tick == 160) {
						s.next();
					}
				}
				case 4 -> {
					if (rover[0].ship().isAsleep()) {
						generator[0].configure(8, 10, 32, 1.0F, false);
						start[0] = position(rover[0].ship());
						s.next();
					}
					s.check(s.tick < 100, "freiné puis endormi : %.3f m/s", rover[0].horizontalSpeed());
				}
				case 5 -> {
					if (s.tick == 40) {
						double rise = position(rover[0].ship()).y - start[0].y;
						s.check(rise > 0.05, "générateur coupé : réveillé, il quitte le sol (%.4f)", rise);
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	/** Dans le même champ, un vaisseau sans roue ne bouge pas ; un générateur couché n'attire pas le rover non plus. */
	@GameTest(environment = STATION, maxTicks = 200)
	public void onlyWheeledShipsArePulled(GameTestHelper helper) {
		ShipEntity[] plain = new ShipEntity[1];
		Vehicle[] rover = new Vehicle[1];
		Vector3d[] start = new Vector3d[2];
		new Script(helper, Lane.of(helper, 31, 8, 24), s -> {
			switch (s.phase) {
				case 0 -> {
					rover[0] = s.lane.spawn(WheelVehicles.rover(RoverOptions.PLAIN), 4.0, 4.0, 5.0);
					plain[0] = ship(s.lane, box(new BlockPos(3, 1, 5), ModBlocks.LIGHT_ARMOR_BLOCK), s.lane.x0() - 6, s.lane.floorY() + 5, s.lane.worldZ(4));
					start[0] = position(plain[0]);
					start[1] = position(rover[0].ship());
					worldField(s, Direction.EAST, 1.0F);
					s.next();
				}
				case 1 -> {
					if (s.tick == 20) {
						s.check(position(rover[0].ship()).equals(start[1]), "générateur couché du monde : sans effet sur le rover");
						worldField(s, Direction.DOWN, 0.5F);
						s.next();
					}
				}
				case 2 -> {
					if (s.tick == 10) {
						double speed = -rover[0].ship().getVelocity().y();
						s.check(Math.abs(speed - 0.5 * G * 0.5) < 0.3, "le rover tombe à 0,5 g : %.3f m/s", speed);
						s.check(position(plain[0]).equals(start[0]) && plain[0].isAsleep(), "vaisseau sans roue immobile");
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	/** Atténuation par la gravité naturelle, comme pour les entités : pleine sans elle, moitié à 0,25 g, nulle dès 0,5 g. */
	@GameTest(environment = STATION, maxTicks = 200)
	public void naturalGravityCancelsThePull(GameTestHelper helper) {
		new Script(helper, Lane.of(helper, 32, 8, 24), s -> {
			Vehicle rover = s.lane.spawn(WheelVehicles.rover(RoverOptions.PLAIN), 0.0, 4.0, 5.0);
			worldField(s, Direction.DOWN, 1.0F);
			ShipEntity ship = rover.ship();
			double[][] expected = {{0.0, 1.0}, {0.25, 0.75}, {0.5, 0.5}, {1.0, 1.0}};
			try {
				for (double[] pair : expected) {
					TestHooks.setShipNaturalGravity(pair[0]);
					Vector3d total = VehicleGravity.predicted(s.lane.level(), ship, true)
						.at(ship.getX(), ship.getY(), ship.getZ(), new Vector3d());
					s.check(total.distance(0.0, -pair[1] * G, 0.0) < 1.0e-9, "naturelle %.2f g : %.3f g au lieu de %.2f", pair[0], -total.y / G, pair[1]);
				}
			} finally {
				TestHooks.setShipNaturalGravity(0.0);
			}
			s.succeed();
		});
	}

	/** Au frein à main, le rover garé sur une station le reste quand le générateur s'arrête ; desserré, il décolle. */
	@GameTest(environment = STATION, maxTicks = 400)
	public void parkedRoverStaysWhenTheGeneratorStops(GameTestHelper helper) {
		Vehicle[] rover = new Vehicle[1];
		Vector3d[] start = new Vector3d[1];
		new Script(helper, Lane.of(helper, 38, 8, 24), s -> {
			switch (s.phase) {
				case 0 -> {
					Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
					rover[0] = s.lane.spawn(plan, 0.0, 4.0, plan.restClearance());
					worldField(s, Direction.DOWN, 1.0F);
					s.next();
				}
				case 1 -> {
					if (s.tick > 20 && rover[0].ship().isAsleep()) {
						WheelService.toggleHandbrake(rover[0].ship());
						s.next();
					}
					s.check(s.tick < 160, "endormi sur ses roues attendu");
				}
				case 2 -> {
					if (rover[0].ship().isParked()) {
						start[0] = position(rover[0].ship());
						worldField(s, Direction.DOWN, 0.0F);
						s.next();
					}
					s.check(s.tick < 40, "garé au frein à main attendu");
				}
				case 3 -> {
					s.check(rover[0].ship().isParked() && position(rover[0].ship()).distance(start[0]) < 1.0e-6, "générateur arrêté : toujours garé (tick %d)", s.tick);
					if (s.tick == 40) {
						WheelService.toggleHandbrake(rover[0].ship());
						s.next();
					}
				}
				case 4 -> {
					if (s.tick == 40) {
						double rise = position(rover[0].ship()).y - start[0].y;
						s.check(rise > 0.05, "desserré, il quitte le sol : %.4f", rise);
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	/** Un rover à propulseurs, piloté, tient en l'air dans le champ d'une station : ses amortisseurs compensent l'attraction. */
	@GameTest(environment = STATION, maxTicks = 300)
	public void dampenersHoldAgainstThePull(GameTestHelper helper) {
		Vehicle[] rover = new Vehicle[1];
		Vector3d[] start = new Vector3d[1];
		new Script(helper, Lane.of(helper, 39, 8, 24), s -> {
			switch (s.phase) {
				case 0 -> {
					rover[0] = s.lane.spawn(WheelVehicles.rover(new RoverOptions(true, false, true)), 0.0, 4.0, 5.0);
					start[0] = position(rover[0].ship());
					s.next();
				}
				case 1 -> {
					WheelGameTests.hold(rover[0], WheelGameTests.input(0.0F, 0.0F, 0.0F));
					if (s.tick == 5) {
						worldField(s, Direction.DOWN, 1.0F);
					}
					if (s.tick == 80) {
						s.check(-rover[0].ship().vehicleGravity().field().y() > 0.99 * G, "attiré : %s", rover[0].ship().vehicleGravity().field());
						s.check(position(rover[0].ship()).distance(start[0]) < 0.3 && rover[0].ship().getVelocity().length() < 0.02,
							"il tient en l'air : %.3f bloc, %s", position(rover[0].ship()).distance(start[0]), rover[0].ship().getVelocity());
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- Champ d'un vaisseau -----------------------------------------------------------------------------------------------------

	/**
	 * Rover posé décentré sur le pont d'un vaisseau libre dont le générateur l'attire : il y tient. Son arrivée donne un élan au vaisseau, une
	 * seule fois ; ensuite il ne le pousse plus, ni en glissant ni en tournant (sans le recul, son poids l'accélérerait sans fin). Une fois
	 * le vaisseau arrêté, les deux s'endorment.
	 */
	@GameTest(environment = STATION, maxTicks = 700)
	public void roverOnADeckDoesNotPushTheShip(GameTestHelper helper) {
		ShipEntity[] carrier = new ShipEntity[1];
		Vehicle[] rover = new Vehicle[1];
		Vector3d[] landed = new Vector3d[2];
		new Script(helper, Lane.of(helper, 33, 12, 24), s -> {
			switch (s.phase) {
				case 0 -> {
					double y = s.lane.floorY() + 15.0;
					carrier[0] = ship(s.lane, box(new BlockPos(13, 1, 13), ModBlocks.HEAVY_ARMOR_BLOCK), s.lane.x0() - 6, y, s.lane.worldZ(10));
					GravityGeneratorGameTests.field(carrier[0], new BlockPos(6, 1, 6), 8, 8, 8);
					Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
					rover[0] = WheelVehicles.place(s.lane.level(), plan, BlockPos.containing(s.lane.x0(), y + 2, s.lane.worldZ(9)), s.lane.x0() + 2.0, y + 1.3,
						s.lane.worldZ(9));
					carrier[0].wakeUp();
					s.next();
				}
				case 1 -> {
					if (s.tick == 40) {
						landed[0] = new Vector3d(carrier[0].getVelocity());
						landed[1] = new Vector3d(carrier[0].getAngularVelocity());
						s.check(landed[0].length() < 0.1, "élan de l'arrivée d'un rover de 12 t sur 558 t : %.4f m/s", landed[0].length());
					}
					if (s.tick == 200) {
						Vector3dc speed = carrier[0].getVelocity();
						s.check(landed[0].distance(speed) < 0.005, "posé, le rover ne pousse pas le vaisseau : de %s à %s", landed[0], speed);
						s.check(landed[1].distance(carrier[0].getAngularVelocity()) < 0.001, "ni ne le tourne : de %s à %s", landed[1],
							carrier[0].getAngularVelocity());
						Vector3d local = new Vector3d(position(rover[0].ship())).sub(position(carrier[0]));
						carrier[0].getTransform().rotation().transformInverse(local);
						s.check(local.y > 0.5 && local.y < 2.5 && Math.abs(local.x) < 6.0 && Math.abs(local.z) < 6.0, "le rover tient sur le pont : %s", local);
						s.check(rover[0].ship().vehicleGravity().field().length() > 0.99 * G, "le rover est attiré : %s", rover[0].ship().vehicleGravity().field());
						for (ShipEntity ship : new ShipEntity[] {carrier[0], rover[0].ship()}) {
							ship.setVelocity(new Vector3d());
							ship.setAngularVelocity(new Vector3d());
						}
						s.next();
					}
				}
				case 2 -> {
					if (carrier[0].isAsleep() && rover[0].ship().isAsleep()) {
						s.succeed();
					}
					s.check(s.tick < 400, "les deux s'endorment : vaisseau %s à %.4f m/s, rover %s à %.4f m/s", carrier[0].getMotionState(),
						carrier[0].getVelocity().length(), rover[0].ship().getMotionState(), rover[0].ship().getVelocity().length());
				}
				default -> {
				}
			}
		});
	}

	/**
	 * Sol plat, champ d'un vaisseau incliné de 20° vers le nord : le rover y ressent une pente. Arrêté, il tient et s'endort ; au frein à main,
	 * il est garé et ne bouge plus ; tout relâché, il descend vers le nord. Le client prédit la même attraction. Incliné de même, un
	 * générateur de station ne donne que sa part vers le bas.
	 */
	@GameTest(environment = STATION, maxTicks = 700)
	public void aTiltedFieldIsASlope(GameTestHelper helper) {
		Vehicle[] rover = new Vehicle[1];
		Vector3d[] mark = new Vector3d[1];
		Vector3d expected = new Vector3d(0.0, -G * Math.cos(Math.toRadians(20.0)), -G * Math.sin(Math.toRadians(20.0)));
		new Script(helper, Lane.of(helper, 44, 8, 40), s -> {
			switch (s.phase) {
				case 0 -> {
					Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
					rover[0] = s.lane.spawn(plan, 0.0, 6.0, plan.restClearance());
					GravityPull pull = GravityPull.of(Direction.DOWN, Direction.NORTH, 20, 0);
					ShipEntity ship = rover[0].ship();
					BlockPos station = new BlockPos(s.lane.x0(), s.lane.floorY() + 5, s.lane.worldZ(8));
					ArtificialGravityIndex.put(s.lane.level(), station, new GravityFieldSpec(station, pull, 10, 10, 10, 1.0F, true));
					Vector3d felt = VehicleGravity.predicted(s.lane.level(), ship, true).at(ship.getX(), ship.getY(), ship.getZ(), new Vector3d());
					ArtificialGravityIndex.remove(s.lane.level(), station);
					s.check(felt.distance(0.0, expected.y, 0.0) < 1.0e-9, "générateur de station incliné : vers le bas seulement, %s", felt);
					ShipEntity source = ship(s.lane, box(new BlockPos(1, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK), s.lane.x0(), s.lane.floorY() + 14, s.lane.worldZ(20));
					source.gravityFields().put(BlockPos.ZERO, new GravityFieldSpec(BlockPos.ZERO, pull, 10, 20, 30, 1.0F, true));
					s.next();
				}
				case 1 -> {
					ShipEntity ship = rover[0].ship();
					if (s.tick == 5) {
						s.check(ship.vehicleGravity().field().distance(expected) < 1.0e-9, "attiré de biais : %s", ship.vehicleGravity().field());
						Vector3d predicted = VehicleGravity.predicted(s.lane.level(), ship, true).at(ship.getX(), ship.getY(), ship.getZ(), new Vector3d());
						s.check(predicted.distance(expected) < 1.0e-9, "prédiction du client : %s", predicted);
					}
					if (s.tick > 20 && ship.isAsleep()) {
						WheelService.toggleHandbrake(ship);
						mark[0] = position(ship);
						s.next();
					}
					s.check(s.tick < 200, "arrêté et endormi sur la pente ressentie : %.3f m/s", rover[0].horizontalSpeed());
				}
				case 2 -> {
					s.check(position(rover[0].ship()).distance(mark[0]) < 0.01, "le frein à main tient (tick %d) : %.4f bloc", s.tick,
						position(rover[0].ship()).distance(mark[0]));
					s.check(s.tick < 20 || rover[0].ship().isParked(), "garé au frein à main");
					if (s.tick == 100) {
						WheelService.toggleHandbrake(rover[0].ship());
						rover[0].ship().control().setDampeners(false);
						rover[0].ship().wakeUp();
						mark[0] = position(rover[0].ship());
						s.next();
					}
				}
				case 3 -> {
					if (s.tick == 60) {
						Vector3d moved = position(rover[0].ship()).sub(mark[0]);
						s.check(moved.z < -0.5 && Math.abs(moved.x) < 0.2 && Math.abs(moved.y) < 0.2, "freins relâchés, il descend vers le nord : %s", moved);
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	/**
	 * Un véhicule que le générateur d'un vaisseau attire sans reposer dessus ne déplace pas ce vaisseau : ni un rover qui roule au sol d'une
	 * station à moins d'un bloc de lui, ni un gros véhicule qui tombe vers un petit.
	 */
	@GameTest(environment = STATION, maxTicks = 300)
	public void vehicleNotOnTheShipDoesNotMoveIt(GameTestHelper helper) {
		ShipEntity[] ships = new ShipEntity[2];
		Vehicle[] vehicles = new Vehicle[2];
		Vector3d[] start = new Vector3d[2];
		new Script(helper, Lane.of(helper, 34, 16, 48), s -> {
			switch (s.phase) {
				case 0 -> {
					Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
					vehicles[0] = s.lane.spawn(plan, 0.0, 4.0, plan.restClearance());
					// À 0,7 bloc à droite du passage du rover, à sa hauteur.
					ships[0] = ship(s.lane, box(new BlockPos(5, 3, 5), ModBlocks.LIGHT_ARMOR_BLOCK), s.lane.x0() + 3.0, s.lane.floorY() + 0.5,
						s.lane.worldZ(12));
					GravityGeneratorGameTests.field(ships[0], new BlockPos(2, 1, 2), 8, 8, 12);
					vehicles[1] = s.lane.spawn(WheelVehicles.carrier(), 0.0, 36.0, 12.0);
					ships[1] = ship(s.lane, box(new BlockPos(1, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK), s.lane.x0(), s.lane.floorY() + 20, s.lane.worldZ(32));
					GravityGeneratorGameTests.field(ships[1], BlockPos.ZERO, 9, 12, 9);
					start[0] = position(ships[0]);
					start[1] = position(ships[1]);
					s.next();
				}
				case 1 -> {
					for (int i = 0; i < 2; i++) {
						ships[i].wakeUp();
						s.check(position(ships[i]).distance(start[i]) < 1.0e-6 && ships[i].getAngularVelocity().length() < 1.0e-6,
							"vaisseau %d immobile (tick %d) : %s, %s", i, s.tick, ships[i].getVelocity(), ships[i].getAngularVelocity());
					}
					WheelGameTests.hold(vehicles[0], WheelGameTests.input(0.0F, 0.0F, s.tick < 40 ? 1.0F : 0.0F));
					if (s.tick == 10) {
						s.check(-vehicles[1].ship().getVelocity().y() > 0.4 * G, "le gros véhicule est attiré : %s", vehicles[1].ship().getVelocity());
						vehicles[1].ship().discard();
					}
					if (s.tick == 80) {
						s.check(vehicles[0].ship().vehicleGravity().field().length() > 0.9 * G, "rover attiré par le vaisseau voisin");
						s.check(WheelGameTests.along(s.lane, vehicles[0]) > 8.0, "le rover est passé à côté : %.2f", WheelGameTests.along(s.lane, vehicles[0]));
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	/** Un petit vaisseau qui porte un véhicule bien plus lourd n'est ni éjecté par le recul, ni emporté sans fin par le poids du véhicule. */
	@GameTest(environment = STATION, maxTicks = 300)
	public void lightCarrierIsNotThrown(GameTestHelper helper) {
		ShipEntity[] light = new ShipEntity[1];
		Vehicle[] heavy = new Vehicle[1];
		new Script(helper, Lane.of(helper, 37, 16, 32), s -> {
			switch (s.phase) {
				case 0 -> {
					heavy[0] = s.lane.spawn(WheelVehicles.carrier(), 0.0, 4.0, 14.0);
					Vector3d center = position(heavy[0].ship());
					light[0] = ship(s.lane, box(new BlockPos(1, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK), center.x - 0.5, s.lane.floorY() + 12.8, center.z - 0.5);
					GravityGeneratorGameTests.field(light[0], BlockPos.ZERO, 12, 12, 12);
					s.check(heavy[0].ship().getMass() > 10.0 * light[0].getMass(), "véhicule bien plus lourd");
					s.next();
				}
				case 1 -> {
					light[0].wakeUp();
					double apart = new Vector3d(light[0].getVelocity()).distance(heavy[0].ship().getVelocity());
					s.check(apart < 3.0, "le petit vaisseau n'est pas éjecté : %.2f m/s d'écart au tick %d", apart, s.tick);
					if (s.tick == 30) {
						// En chute libre à 1 g : 15 m/s à ce tick.
						double speed = heavy[0].ship().getVelocity().length();
						s.check(apart < 0.1 && speed < 6.0, "les deux se tiennent sans accélérer ensemble : %.2f m/s", speed);
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	/** Un rover n'est jamais attiré par son propre générateur, ni par celui d'un vaisseau auquel il est amarré. */
	@GameTest(environment = STATION, maxTicks = 300)
	public void ownGroupNeverPullsAVehicle(GameTestHelper helper) {
		Vehicle[] alone = new Vehicle[1];
		Vehicle[] train = new Vehicle[2];
		Vector3d[] start = new Vector3d[2];
		new Script(helper, Lane.of(helper, 35, 16, 32), s -> {
			switch (s.phase) {
				case 0 -> {
					double height = 5.0;
					alone[0] = s.lane.spawn(WheelVehicles.rover(RoverOptions.PLAIN), 10.0, 12.0, height);
					train[0] = s.lane.spawn(WheelVehicles.tractor(), -8.0, 12.0, height);
					train[1] = s.lane.spawn(wheellessTrailer(), -8.0, 7.0, height);
					s.next();
				}
				case 1 -> {
					if (s.tick == 3) {
						s.check(DockingTests.docking(helper).lockForTests(train[0].ship(), WheelVehicles.HITCH_ROVER, train[1].ship(),
							WheelVehicles.HITCH_TRAILER) == DockingService.LockResult.LOCKED, "attelage verrouillé");
					}
					if (s.tick > 3 && train[0].ship().dock().cluster() != null) {
						// Champs de 5 blocs de demi-côté : chacun ne couvre que son groupe.
						GravityGeneratorGameTests.field(alone[0].ship(), new BlockPos(1, 0, 2), 5, 5, 5);
						GravityGeneratorGameTests.field(train[1].ship(), new BlockPos(1, 0, 2), 5, 5, 9);
						for (ShipEntity ship : new ShipEntity[] {alone[0].ship(), train[0].ship()}) {
							ship.wakeUp();
						}
						start[0] = position(alone[0].ship());
						start[1] = position(train[0].ship());
						s.next();
					}
					s.check(s.tick < 100, "groupe attendu après le verrouillage");
				}
				case 2 -> {
					if (s.tick == 40) {
						s.check(position(alone[0].ship()).distance(start[0]) < 1.0e-6, "rover dans son propre champ : immobile");
						s.check(position(train[0].ship()).distance(start[1]) < 1.0e-6, "rover amarré au vaisseau qui a le générateur : immobile");
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- Qui est un véhicule --------------------------------------------------------------------------------------------------------

	/**
	 * Un vaisseau sans roue auquel un rover est amarré n'est pas attiré : le groupe ne subit que le poids du rover, au centre de masse du
	 * groupe comme la gravité naturelle. Appliqué au rover, il ferait tourner sans fin un vaisseau en vol, gyroscopes compris.
	 */
	@GameTest(environment = STATION, maxTicks = 300)
	public void dockedShipOnlyCarriesTheRoverWeight(GameTestHelper helper) {
		Vehicle[] train = new Vehicle[2];
		new Script(helper, Lane.of(helper, 36, 8, 24), s -> {
			switch (s.phase) {
				case 0 -> {
					train[0] = s.lane.spawn(WheelVehicles.tractor(), 0.0, 12.0, 5.0);
					train[1] = s.lane.spawn(wheellessTrailer(), 0.0, 7.0, 5.0);
					s.next();
				}
				case 1 -> {
					if (s.tick == 3) {
						s.check(DockingTests.docking(helper).lockForTests(train[0].ship(), WheelVehicles.HITCH_ROVER, train[1].ship(),
							WheelVehicles.HITCH_TRAILER) == DockingService.LockResult.LOCKED, "attelage verrouillé");
					}
					ShipCluster cluster = train[0].ship().dock().cluster();
					if (s.tick > 3 && cluster != null) {
						s.check(cluster.isVehicle(train[0].ship()) && !cluster.isVehicle(train[1].ship()), "seul le rover est un véhicule");
						worldField(s, Direction.DOWN, 1.0F);
						s.next();
					}
					s.check(s.tick < 100, "groupe attendu après le verrouillage");
				}
				case 2 -> {
					// Première lecture après la pose du champ : le tick suivant.
					if (s.tick == 1) {
						ShipEntity frame = train[0].ship().dock().frame(train[0].ship());
						double share = train[0].ship().getMass() / (train[0].ship().getMass() + train[1].ship().getMass());
						double pull = -frame.vehicleGravity().pull().y();
						s.check(Math.abs(pull - share * G) < 1.0e-6, "poids du rover seul : %.4f m/s² au lieu de %.4f", pull, share * G);
					}
					if (s.tick == 10) {
						ShipEntity rover = train[0].ship();
						s.check(-rover.getVelocity().y() > 0.5, "le groupe tombe, réveillé par le champ : %s", rover.getVelocity());
						s.check(rover.getAngularVelocity().length() < 1.0e-6, "le groupe ne tourne pas : %s", rover.getAngularVelocity());
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	/** La tête d'un rotor monté sur un vaisseau à roues fait partie du véhicule : elle est attirée comme lui. */
	@GameTest(environment = STATION, maxTicks = 300)
	public void rotorHeadBelongsToTheVehicle(GameTestHelper helper) {
		BlockState wheel = ModBlocks.wheelSuspension(WheelSize.SMALL).defaultBlockState()
			.setValue(WheelSuspensionBlock.MOUNT, Direction.WEST);
		ShipEntity vehicle = JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.ROTOR, Direction.UP, 1,
			storage -> storage.setBlockState(BlockPos.ZERO, wheel));
		JointBaseBlockEntity base = JointTests.shipBase(helper, vehicle);
		BlockPos[] center = new BlockPos[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null && vehicle.dock().cluster() != null, "tête pas encore apparue"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				ShipCluster cluster = vehicle.dock().cluster();
				helper.assertTrue(cluster.contains(head) && cluster.isVehicle(vehicle) && cluster.isVehicle(head), "le rotor et sa tête : un seul véhicule");
				center[0] = head.blockPosition();
				ArtificialGravityIndex.put(helper.getLevel(), center[0], new GravityFieldSpec(center[0], Direction.DOWN, 6, 6, 6, 0.5F, true));
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				ArtificialGravityIndex.remove(helper.getLevel(), center[0]);
				for (ShipEntity member : List.of(vehicle, head)) {
					double felt = -member.vehicleGravity().field().y();
					helper.assertTrue(Math.abs(felt - 0.5 * G) < 1.0e-6, "attirés tous les deux à 0,5 g : " + felt);
				}
				JointTests.discardHead(helper, base);
				vehicle.discard();
			})
			.thenSucceed();
	}
}
