package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.BlockConfigService.Outcome;
import com.spacecraft.logic.config.CommonConfig;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.remote.autopilot.AutopilotController;
import com.spacecraft.remote.autopilot.AutopilotData;
import com.spacecraft.remote.autopilot.AutopilotMath;
import com.spacecraft.remote.autopilot.AutopilotMode;
import com.spacecraft.remote.autopilot.AutopilotStop;
import com.spacecraft.remote.autopilot.AutopilotTickets;
import com.spacecraft.remote.autopilot.Waypoint;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.RemoteControlGameTests.Drone;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Pilote automatique, revue du lot 5 (REMOTE_CONTROL_DESIGN) : drone sans propulseurs latéraux (I-1), repère de la commande engagée
 * même pilote assis à un autre poste (I-2), reprise après déchargement soumise au plafond (I-3), données copiées sur un autre
 * vaisseau, scission et fusion (I-4), amortisseurs allumés à la coupure (I-5), drone amarré à une station (I-6).
 */
public class AutopilotSafetyGameTests {
	static final String SPACE = AutopilotGameTests.SPACE;
	static final String GRAVITY = AutopilotGameTests.GRAVITY;
	static final String CAP = AutopilotGameTests.CAP;
	static final BlockPos ORIGIN = AutopilotGameTests.ORIGIN;
	/**
	 * Zone de 48 × 24 × 8 ({@code data/spacecraft-test/gametest/structure/empty_48x24x8.snbt}) : toute la trajectoire d'un vol vers
	 * l'est y tient (revue du lot 6, I-3), sans sortir des chunks du test ni passer chez un voisin.
	 */
	static final String EAST_RUN = "spacecraft-test:empty_48x24x8";

	// --- Aides -----------------------------------------------------------------------------------------

	/** Le pilote automatique est coupé pour la raison {@code reason} (nom sauvegardé), le vaisseau ne l'a plus. */
	static void assertStopped(GameTestHelper helper, Drone drone, AutopilotStop reason) {
		AutopilotGameTests.assertStopped(helper, drone, reason);
	}

	/**
	 * Drone « en ligne » : commande à distance au centre (avant à l'est), propulseurs avant et arrière seulement (tuyères à l'est et
	 * à l'ouest), avec {@code lift} un propulseur de sustentation (tuyère en bas), gyroscope au-dessus, batterie chargée au nord.
	 * Aucun propulseur latéral : ni au nord, ni au sud, ni (sans {@code lift}) vers le haut ou le bas.
	 */
	static Drone line(GameTestHelper helper, BlockPos origin, Probe owner, boolean lift) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos center = new BlockPos(1, 1, 1);
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, center, ShapeOrientation.EAST_UP);
		AtmoThrusters.put(storage, center.east(), Direction.EAST);
		AtmoThrusters.put(storage, center.west(), Direction.WEST);
		if (lift) {
			AtmoThrusters.put(storage, center.below(), Direction.DOWN);
		}
		storage.setBlockState(center.above(), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(center.north(), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, center.north());
		// Pas d'antenne : le pilote automatique n'en a pas besoin (le champ du relevé désigne la batterie).
		return new Drone(ship, center, center.north());
	}

	/**
	 * Drone « debout » : commande à distance au centre, avant vers le haut ({@link ShapeOrientation#UP_NORTH}), propulseurs en haut et
	 * en bas seulement (tuyères vers le haut et vers le bas), gyroscope à l'est, batterie chargée au nord. Il vole vers le haut, dans la
	 * colonne de chunks du test (revue du lot 6, I-3), et n'a aucun propulseur latéral.
	 */
	static Drone column(GameTestHelper helper, BlockPos origin, Probe owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos center = new BlockPos(1, 1, 1);
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, center, ShapeOrientation.UP_NORTH);
		AtmoThrusters.put(storage, center.above(), Direction.UP);
		AtmoThrusters.put(storage, center.below(), Direction.DOWN);
		storage.setBlockState(center.east(), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(center.north(), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, center.north());
		return new Drone(ship, center, center.north());
	}

	private static Vector3d forward(Drone drone) {
		return AutopilotGameTests.forward(drone);
	}

	private static String reason(AutopilotData data) {
		return data.stop().map(AutopilotStop::getSerializedName).orElse("aucune");
	}

	// --- I-1 : freinage sans propulseurs latéraux ------------------------------------------------------------

	/**
	 * Dans l'espace, drone debout sans propulseur latéral ({@link #column}), but presque droit devant (30 m plus haut, 0,15 m à
	 * l'est : 0,29°, dans la zone morte de la rotation). La petite composante latérale ne compte pas dans le freinage (sous sin 1°) :
	 * le drone part et arrive. Vers le haut : il reste dans la colonne de chunks du test (revue du lot 6, I-3).
	 */
	@GameTest(environment = SPACE, maxTicks = 400)
	public void forwardOnlyDroneFliesInSpace(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "line");
		Drone drone = column(helper, ORIGIN, player);
		Vec3[] goal = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				goal[0] = AutopilotGameTests.reference(drone).add(0.15, 30.0, 0.0);
				AutopilotGameTests.speed(helper, player, drone, 8.0);
				AutopilotGameTests.add(helper, player, drone, goal[0]);
				AutopilotGameTests.engage(helper, player, drone);
			})
			.thenWaitUntil(() -> helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged(), "en route : "
				+ AutopilotGameTests.where(drone, goal[0])))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(reason(AutopilotGameTests.data(helper, drone)), AutopilotStop.ARRIVED.getSerializedName(),
						"arrivé, pas coupé faute de poussée");
					helper.assertTrue(AutopilotGameTests.reference(drone).distanceTo(goal[0]) <= AutopilotMath.ARRIVAL_RADIUS, "arrivé : "
						+ AutopilotGameTests.where(drone, goal[0]));
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * En gravité, drone à propulseurs avant, arrière et de sustentation, but à 20 m à l'est et 0,12 m au sud (0,34°, dans la zone
	 * morte du cap) : il vole à plat et arrive, dans la zone du test ({@link #EAST_RUN}).
	 */
	@GameTest(environment = GRAVITY, structure = EAST_RUN, maxTicks = 400)
	public void forwardAndLiftDroneFliesInGravity(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "lift");
		Drone drone = line(helper, ORIGIN, player, true);
		Vec3[] goal = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				goal[0] = AutopilotGameTests.reference(drone).add(20.0, 0.0, 0.12);
				AutopilotGameTests.speed(helper, player, drone, 6.0);
				AutopilotGameTests.add(helper, player, drone, goal[0]);
				AutopilotGameTests.engage(helper, player, drone);
			})
			.thenWaitUntil(() -> helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged(), "en route : "
				+ AutopilotGameTests.where(drone, goal[0])))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(reason(AutopilotGameTests.data(helper, drone)), AutopilotStop.ARRIVED.getSerializedName(),
						"arrivé, pas coupé faute de poussée");
					helper.assertTrue(AutopilotGameTests.reference(drone).distanceTo(goal[0]) <= AutopilotMath.ARRIVAL_RADIUS, "arrivé : "
						+ AutopilotGameTests.where(drone, goal[0]));
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- I-2 : repère de la commande engagée ----------------------------------------------------------------

	/**
	 * Croix (commande à l'est) et siège de pilotage tourné au nord. Engagé vers un point à 40 m à l'est, puis un pilote s'assoit au
	 * siège sans toucher aux commandes : le pilote automatique vole toujours dans le repère de sa commande, le cap ne change pas. Dans
	 * la zone du test ({@link #EAST_RUN}).
	 */
	@GameTest(environment = SPACE, structure = EAST_RUN, maxTicks = 200)
	public void seatedPilotDoesNotChangeTheHeading(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "frame");
		BlockPos seat = new BlockPos(0, 2, 1);
		ShipBlockStorage storage = RemoteControlGameTests.cross(true);
		storage.setBlockState(seat, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, new BlockPos(1, 2, 2));
		Drone drone = new Drone(ship, new BlockPos(1, 1, 1), new BlockPos(1, 0, 2));
		double[] worst = {0.0};
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				AutopilotGameTests.speed(helper, player, drone, 2.0);
				AutopilotGameTests.add(helper, player, drone, AutopilotGameTests.reference(drone).add(40.0, 0.0, 0.0));
				AutopilotGameTests.engage(helper, player, drone);
			})
			.thenExecuteAfter(5, () -> {
				helper.assertValueEqual(ship.trySeat(player, seat), net.minecraft.world.InteractionResult.SUCCESS, "pilote assis");
				helper.assertTrue(ship.seats().controllerId() == player.getId(), "le pilote assis tient les commandes");
				helper.onEachTick(() -> worst[0] = Math.max(worst[0], Math.toDegrees(forward(drone).angle(new Vector3d(1, 0, 0)))));
			})
			.thenExecuteAfter(40, () -> {
				try {
					helper.assertTrue(AutopilotGameTests.data(helper, drone).engaged(), "toujours engagé");
					helper.assertTrue(worst[0] <= 5.0, String.format(Locale.ROOT, "cap gardé : avant de la commande à %.1f° de l'est", worst[0]));
				} finally {
					player.stopRiding();
					RemoteControlGameTests.cleanup(helper, List.of(player), ship);
				}
			})
			.thenSucceed();
	}

	// --- I-3 : reprise soumise au plafond -------------------------------------------------------------------

	/**
	 * Plafond de {@value SettingEnvironment#AUTOPILOT_CAP} : A engagé puis déchargé (il ne compte plus), B engagé à sa place ; A
	 * relu reprend au-delà du plafond : il se coupe (« plafond »), amortisseurs allumés ; B vole toujours.
	 */
	@GameTest(environment = CAP, maxTicks = 200)
	public void resumeRespectsOwnerCap(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "resume");
		Drone first = AutopilotGameTests.cross(helper, ORIGIN, player);
		Drone second = AutopilotGameTests.cross(helper, ORIGIN.offset(0, 8, 0), player);
		Drone[] reloaded = new Drone[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				AutopilotGameTests.waitPowered(helper, first);
				AutopilotGameTests.waitPowered(helper, second);
			})
			.thenExecute(() -> {
				for (Drone drone : List.of(first, second)) {
					AutopilotGameTests.speed(helper, player, drone, 1.0);
					AutopilotGameTests.add(helper, player, drone, AutopilotGameTests.reference(drone).add(0.0, 100.0, 0.0));
				}
				AutopilotGameTests.engage(helper, player, first);
				CompoundTag saved = DockingGameTests.save(helper, first.ship());
				first.ship().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				AutopilotGameTests.engage(helper, player, second);
				ShipEntity ship = DockingGameTests.reload(helper, saved);
				ship.control().setDampeners(false);
				reloaded[0] = new Drone(ship, first.control(), first.antenna());
			})
			.thenExecuteAfter(3, () -> {
				try {
					AutopilotData data = AutopilotGameTests.data(helper, reloaded[0]);
					helper.assertTrue(!data.engaged(), "reprise au-delà du plafond : coupé");
					helper.assertValueEqual(reason(data), "cap", "raison de la coupure");
					helper.assertTrue(!reloaded[0].ship().control().autopilotEngaged(), "le vaisseau relu n'a pas de pilote automatique");
					helper.assertTrue(reloaded[0].ship().control().dampeners(), "amortisseurs allumés à la coupure");
					helper.assertTrue(AutopilotGameTests.data(helper, second).engaged() && second.ship().control().autopilotEngaged(),
						"le second vole toujours");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), reloaded[0].ship(), second.ship());
				}
			})
			.thenSucceed();
	}

	// --- I-4 : données copiées, scission, fusion ------------------------------------------------------------

	/**
	 * Les données de la commande engagée de A copiées dans la commande de B (pioche avec données, plan) : B ne part pas (« autre
	 * vaisseau »), amortisseurs allumés ; A vole toujours. API stable : A engagé, B non ; {@code disengage} coupe A.
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void copiedControlDataDoesNotEngage(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "copy");
		Drone source = AutopilotGameTests.cross(helper, ORIGIN, player);
		Drone copy = AutopilotGameTests.cross(helper, ORIGIN.offset(0, 8, 0), player);
		helper.startSequence()
			.thenWaitUntil(() -> {
				AutopilotGameTests.waitPowered(helper, source);
				AutopilotGameTests.waitPowered(helper, copy);
			})
			.thenExecute(() -> {
				AutopilotGameTests.speed(helper, player, source, 1.0);
				AutopilotGameTests.add(helper, player, source, AutopilotGameTests.reference(source).add(0.0, 100.0, 0.0));
				AutopilotGameTests.engage(helper, player, source);
				CompoundTag data = source.remote(helper).saveCustomOnly(helper.getLevel().registryAccess());
				copy.ship().control().setDampeners(false);
				try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
					copy.remote(helper).loadCustomOnly(TagValueInput.create(reporter, helper.getLevel().registryAccess(), data));
				}
			})
			.thenExecuteAfter(3, () -> {
				try {
					AutopilotData copied = AutopilotGameTests.data(helper, copy);
					helper.assertTrue(!copied.engaged(), "copie sur un autre vaisseau : pas engagée");
					helper.assertValueEqual(reason(copied), "other_ship", "raison de la coupure");
					helper.assertTrue(!copy.ship().control().autopilotEngaged(), "B n'a pas de pilote automatique");
					helper.assertTrue(copy.ship().control().dampeners(), "amortisseurs de B allumés");
					helper.assertTrue(AutopilotGameTests.data(helper, source).engaged() && source.ship().control().autopilotEngaged(), "A vole toujours");
					helper.assertTrue(AutopilotController.isEngaged(source.ship()), "API : A engagé");
					helper.assertTrue(!AutopilotController.isEngaged(copy.ship()), "API : B non engagé");
					helper.assertTrue(AutopilotController.disengage(source.ship()), "API : A coupé");
					helper.assertTrue(!AutopilotGameTests.data(helper, source).engaged() && !source.ship().control().autopilotEngaged(),
						"A n'a plus de pilote automatique");
					helper.assertTrue(!AutopilotController.disengage(source.ship()), "rien à couper");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), source.ship(), copy.ship());
				}
			})
			.thenSucceed();
	}

	// S (grande partie : dalle, commande, batterie) relié à A (petite partie : dalle, batterie, commande) par un pont ; blocs de fusion
	// face à face (S à l'est, A à l'ouest), comme LogicGameTests#idsAndGroupsSurviveSplitAndMerge.
	private static final BlockPos S_MERGE = new BlockPos(4, 0, 1);
	private static final BlockPos A_MERGE = new BlockPos(6, 0, 1);
	private static final BlockPos BRIDGE = new BlockPos(5, 1, 1);
	private static final BlockPos S_CONTROL = new BlockPos(1, 1, 1);
	private static final BlockPos S_BATTERY = new BlockPos(2, 1, 1);
	private static final BlockPos A_BATTERY = new BlockPos(7, 1, 1);
	private static final BlockPos A_CONTROL = new BlockPos(8, 1, 1);

	private static ShipEntity bridged(GameTestHelper helper, Probe owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		storage.setBlockState(S_MERGE, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		storage.setBlockState(A_MERGE, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		TopologyTests.box(storage, new BlockPos(7, 0, 0), new BlockPos(8, 0, 2), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(3, 1, 1), new BlockPos(6, 1, 1), TopologyTests.armor());
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, S_CONTROL, ShapeOrientation.EAST_UP);
		storage.setBlockState(S_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(A_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, A_CONTROL, ShapeOrientation.EAST_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 3, 2));
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, S_BATTERY);
		RemoteControlGameTests.charge(helper, ship, A_BATTERY);
		return ship;
	}

	/** Engage la commande {@code drone} vers un point à 100 m au-dessus, à 1 m/s. */
	private static void engageUp(GameTestHelper helper, Probe player, Drone drone) {
		AutopilotGameTests.speed(helper, player, drone, 1.0);
		AutopilotGameTests.add(helper, player, drone, AutopilotGameTests.reference(drone).add(0.0, 100.0, 0.0));
		AutopilotGameTests.engage(helper, player, drone);
	}

	/** Scission : la commande engagée reste sur le vaisseau d'origine (même UUID), qui garde son pilote automatique. */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void splitKeepsAutopilotOnTheOriginalShip(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "keep");
		ShipEntity ship = bridged(helper, player);
		Drone kept = new Drone(ship, S_CONTROL, S_BATTERY);
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, kept))
			.thenExecute(() -> {
				engageUp(helper, player, kept);
				TopologyTests.removeAndSplit(ship, BRIDGE);
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity child = TopologyTests.onlyChild(helper, ship);
				try {
					helper.assertTrue(AutopilotGameTests.data(helper, kept).engaged(), "toujours engagé : " + reason(AutopilotGameTests.data(helper, kept)));
					helper.assertValueEqual(ship.control().autopilotPos(), S_CONTROL, "le vaisseau d'origine garde son pilote automatique");
					helper.assertTrue(!child.control().autopilotEngaged(), "le morceau n'en a pas");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship, child);
				}
			})
			.thenSucceed();
	}

	/**
	 * Scission : la commande engagée part avec le morceau (nouveau vaisseau) : elle se coupe (« autre vaisseau »), le morceau ne part
	 * pas, ses amortisseurs sont allumés ; le vaisseau d'origine n'a plus de pilote automatique.
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void splitCutsTheAutopilotThatLeaves(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "leave");
		ShipEntity ship = bridged(helper, player);
		Drone leaving = new Drone(ship, A_CONTROL, A_BATTERY);
		ShipEntity[] child = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, leaving))
			.thenExecute(() -> {
				engageUp(helper, player, leaving);
				TopologyTests.removeAndSplit(ship, BRIDGE);
				child[0] = TopologyTests.onlyChild(helper, ship);
			})
			.thenExecuteAfter(3, () -> {
				try {
					Drone moved = new Drone(child[0], A_CONTROL, A_BATTERY);
					AutopilotData data = AutopilotGameTests.data(helper, moved);
					helper.assertTrue(!data.engaged(), "commande partie avec le morceau : coupée");
					helper.assertValueEqual(reason(data), "other_ship", "raison de la coupure");
					helper.assertTrue(!child[0].control().autopilotEngaged(), "le morceau ne part pas");
					helper.assertTrue(child[0].control().dampeners(), "amortisseurs du morceau allumés");
					helper.assertTrue(!ship.control().autopilotEngaged(), "le vaisseau d'origine n'a plus de pilote automatique");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship, child[0]);
				}
			})
			.thenSucceed();
	}

	/**
	 * Fusion : le morceau A (pilote automatique engagé sur lui) est fusionné dans S ; la commande importée se coupe (« autre
	 * vaisseau ») et S ne part pas.
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void mergedShipLosesItsAutopilot(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "merge");
		ShipEntity ship = bridged(helper, player);
		ShipEntity[] child = new ShipEntity[1];
		LocalMapping mapping = LocalMapping.merge(AxisRotation.IDENTITY, A_MERGE, S_MERGE, Direction.EAST);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				TopologyTests.removeAndSplit(ship, BRIDGE);
				child[0] = TopologyTests.onlyChild(helper, ship);
			})
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, new Drone(child[0], A_CONTROL, A_BATTERY)))
			.thenExecute(() -> {
				Drone absorbed = new Drone(child[0], A_CONTROL, A_BATTERY);
				engageUp(helper, player, absorbed);
				ship.control().setDampeners(false);
				Vec3 center = new Vec3(child[0].getCenterOfMass().x(), child[0].getCenterOfMass().y(), child[0].getCenterOfMass().z());
				Vec3 inS = mapping.apply(center);
				Vector3d world = ship.getTransform().localToWorld(inS.x, inS.y, inS.z, new Vector3d());
				child[0].setPose(world, new Quaterniond(ship.getTransform().rotation()));
				helper.assertValueEqual(MergeService.merge(ship, S_MERGE, child[0], A_MERGE), MergeService.Result.MERGED, "fusion");
			})
			.thenExecuteAfter(3, () -> {
				try {
					Drone merged = new Drone(ship, mapping.apply(A_CONTROL), mapping.apply(A_BATTERY));
					AutopilotData data = AutopilotGameTests.data(helper, merged);
					helper.assertTrue(!data.engaged(), "commande importée : coupée");
					helper.assertValueEqual(reason(data), "other_ship", "raison de la coupure");
					helper.assertTrue(!ship.control().autopilotEngaged(), "le vaisseau fusionné ne part pas");
					helper.assertTrue(ship.control().dampeners(), "amortisseurs allumés");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship);
				}
			})
			.thenSucceed();
	}

	// --- I-5 : amortisseurs allumés à la coupure ------------------------------------------------------------

	/**
	 * Amortisseurs éteints, pilote automatique engagé sur la seconde commande de la croix ; drone lancé à 6 m/s, puis cette commande
	 * cassée : le vaisseau perd son pilote automatique, ses amortisseurs s'allument (première commande : commandes de vol gardées) et
	 * il freine.
	 */
	@GameTest(environment = SPACE, maxTicks = 200)
	public void brokenControlTurnsDampenersOn(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "broken");
		BlockPos second = new BlockPos(1, 0, 0);
		ShipBlockStorage storage = RemoteControlGameTests.cross(true);
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, second, ShapeOrientation.EAST_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, new BlockPos(1, 2, 2));
		Drone drone = new Drone(ship, second, new BlockPos(1, 0, 2));
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				ship.control().setDampeners(false);
				engageUp(helper, player, drone);
			})
			.thenExecuteAfter(3, () -> {
				ship.setVelocity(new Vector3d(0.0, 6.0, 0.0));
				ship.setBlockState(second, Blocks.AIR.defaultBlockState());
				helper.assertTrue(!ship.control().autopilotEngaged(), "commande cassée : plus de pilote automatique");
				helper.assertTrue(ship.control().dampeners(), "amortisseurs allumés à la coupure");
			})
			.thenExecuteAfter(60, () -> {
				try {
					helper.assertTrue(ship.getVelocity().length() < 1.5, "le drone freine : " + ship.getVelocity());
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship);
				}
			})
			.thenSucceed();
	}

	// --- I-6 : drone amarré à une station -----------------------------------------------------------------

	/**
	 * Drone (connecteur à l'ouest, commande, batterie) devant le connecteur d'une station : engagé libre, puis verrouillé au
	 * connecteur (groupe statique, figé) : coupé (« amarré »), sans garder ses chunks ni rester éveillé ; un nouvel engagement est
	 * refusé.
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void dockedToStationIsRefused(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "docked");
		BlockPos stationConnector = new BlockPos(2, 2, 3);
		helper.setBlock(stationConnector, DockingTests.connector(Direction.EAST));
		ShipBlockStorage storage = DockingTests.blocks(DockingTests.CONNECTOR_B, DockingTests.connector(Direction.WEST));
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, new BlockPos(1, 0, 0), ShapeOrientation.EAST_UP);
		storage.setBlockState(new BlockPos(2, 0, 0), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(3, 2, 3));
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, new BlockPos(2, 0, 0));
		Drone drone = new Drone(ship, new BlockPos(1, 0, 0), new BlockPos(2, 0, 0));
		BlockPos stationAbsolute = helper.absolutePos(stationConnector);
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				engageUp(helper, player, drone);
				DockingService docking = DockingTests.docking(helper);
				helper.assertValueEqual(docking.lockForTests(null, stationAbsolute, ship, DockingTests.CONNECTOR_B), DockingService.LockResult.LOCKED,
					"verrouillage");
				helper.assertValueEqual(ship.dock().physicsMode(ship), ShipDockState.PhysicsMode.FROZEN, "drone figé");
			})
			.thenExecuteAfter(2, () -> {
				try {
					AutopilotData data = AutopilotGameTests.data(helper, drone);
					helper.assertTrue(!data.engaged(), "amarré : coupé");
					helper.assertValueEqual(reason(data), AutopilotStop.DOCKED.getSerializedName(), "raison de la coupure");
					helper.assertTrue(!ship.control().autopilotEngaged(), "le vaisseau n'a plus de pilote automatique");
					player.clearMessages();
					helper.assertValueEqual(AutopilotGameTests.set(player, drone.remote(helper), RemoteControlBlockEntity.FIELD_ENGAGED,
						new ConfigValue.Bool(true)), Outcome.UNCHANGED, "engagement refusé");
					RemoteControlGameTests.assertTold(helper, player, "message.spacecraft.autopilot.refused.docked", "refus annoncé");
					helper.assertTrue(!AutopilotTickets.retains(ship, helper.getLevel().getGameTime()),
						"amarré : chunks non gardés");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship);
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 6, M-8 : croix (commande à distance) amarrée par un connecteur à l'ouest à un petit vaisseau sans commande (armure
	 * et connecteur) : groupe dynamique, la croix en est le membre de commande. Engagée vers un point à 10 m plus haut, elle vole, emporte
	 * l'autre vaisseau et arrive ; le groupe tient.
	 */
	@GameTest(environment = SPACE, maxTicks = 400)
	public void dynamicDockedGroupFliesAndArrives(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "towing");
		BlockPos connector = new BlockPos(0, 0, 1);
		ShipBlockStorage storage = RemoteControlGameTests.cross(true);
		storage.setBlockState(connector, DockingTests.connector(Direction.WEST));
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, new BlockPos(1, 2, 2));
		Drone drone = new Drone(ship, new BlockPos(1, 1, 1), new BlockPos(1, 0, 2));
		// Armure (0,0,0) et connecteur à l'est (1,0,0) : connecteur en (-1,0,1) de la croix, face à face avec le sien.
		ShipEntity towed = TopologyTests.spawn(helper, DockingTests.simpleA(), ORIGIN.offset(-2, 0, 1));
		Vec3[] goal = new Vec3[1];
		Vec3[] start = new Vec3[2];
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(ship, connector, towed, DockingTests.CONNECTOR_A),
					DockingService.LockResult.LOCKED, "verrouillage");
				ShipCluster cluster = DockingTests.cluster(ship);
				helper.assertTrue(cluster != null && cluster.isDynamic() && cluster.contains(towed), "groupe dynamique des deux vaisseaux");
			})
			.thenExecuteAfter(2, () -> {
				ShipCluster cluster = DockingTests.cluster(ship);
				helper.assertTrue(cluster != null && cluster.controlMember() == ship, "la croix est le membre de commande");
				helper.assertTrue(ship.dock().physicsMode(ship) != ShipDockState.PhysicsMode.FROZEN && !ship.dock().isPassiveMember(ship),
					"membre de commande : pas amarré pour le pilote automatique");
				start[0] = AutopilotGameTests.reference(drone);
				start[1] = towedCenter(towed);
				goal[0] = start[0].add(0.0, 10.0, 0.0);
				AutopilotGameTests.speed(helper, player, drone, 4.0);
				AutopilotGameTests.add(helper, player, drone, goal[0]);
				AutopilotGameTests.engage(helper, player, drone);
			})
			.thenWaitUntil(() -> helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged(), "en route : "
				+ AutopilotGameTests.where(drone, goal[0])))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(reason(AutopilotGameTests.data(helper, drone)), AutopilotStop.ARRIVED.getSerializedName(),
						"arrivé, pas coupé (amarré)");
					helper.assertTrue(AutopilotGameTests.reference(drone).distanceTo(goal[0]) <= AutopilotMath.ARRIVAL_RADIUS, "arrivé : "
						+ AutopilotGameTests.where(drone, goal[0]));
					ShipCluster cluster = DockingTests.cluster(ship);
					helper.assertTrue(cluster != null && cluster.contains(towed), "le groupe tient");
					// Emporté par la croix : groupe rigide (même écart entre la commande et le vaisseau amarré, à 0,1 m près ; la croix se
					// tourne vers son but dans l'espace, le groupe avec elle), monté d'au moins 10 m moins le rayon d'arrivée.
					Vec3 reference = AutopilotGameTests.reference(drone);
					double gapBefore = start[0].distanceTo(start[1]);
					double gapAfter = reference.distanceTo(towedCenter(towed));
					double climbed = towedCenter(towed).y - start[1].y;
					helper.assertTrue(Math.abs(gapAfter - gapBefore) <= 0.1 && climbed >= 10.0 - AutopilotMath.ARRIVAL_RADIUS - 3.0,
						String.format(Locale.ROOT, "vaisseau emporté : écart %.2f m puis %.2f m, montée %.2f m", gapBefore, gapAfter, climbed));
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship, towed);
				}
			})
			.thenSucceed();
	}

	/** Centre de la case d'armure (0,0,0) du vaisseau amarré, repère monde. */
	private static Vec3 towedCenter(ShipEntity towed) {
		return towed.getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO));
	}

	// --- Points, patrouille, chunks (revue du lot 5, M-1, M-2, M-6) ----------------------------------------

	/**
	 * M-1 : un point GPS personnel au-dessus du plafond du niveau du drone est refusé comme un point tapé ; des données relues dont un
	 * point est hors du niveau le perdent à la reprise, le pilote automatique continue vers le suivant.
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void pointsOutsideTheLevelAreDropped(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "bounds");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				Vec3 at = AutopilotGameTests.reference(drone);
				// Au-dessus du plafond des points (Overworld : l'altitude d'orbite).
				double above = Math.max(helper.getLevel().getMaxY(), ShipSettings.orbitAltitudeY) + 50.0;
				PersonalGps high = new PersonalGps(UUID.randomUUID(), "Haut", "", helper.getLevel().dimension(),
					new Vec3(at.x, above, at.z), 0x75C9F1, true, 0L, Optional.empty(), Optional.empty());
				helper.assertTrue(PersonalGpsData.get(helper.getLevel().getServer()).add(player.getUUID(), high), "point du carnet");
				player.clearMessages();
				helper.assertValueEqual(AutopilotGameTests.set(player, remote, RemoteControlBlockEntity.FIELD_ADD_GPS,
					new ConfigValue.Text(high.id().toString())), Outcome.UNCHANGED, "point hors du niveau refusé");
				RemoteControlGameTests.assertTold(helper, player, "message.spacecraft.autopilot.point.out_of_bounds", "refus annoncé");

				Waypoint bad = new Waypoint("Haut", helper.getLevel().dimension(), new Vec3(at.x, above, at.z));
				Waypoint good = new Waypoint("Bon", helper.getLevel().dimension(), at.add(0.0, 100.0, 0.0));
				AutopilotData data = new AutopilotData(true, AutopilotMode.ONE_WAY, 1.0, List.of(bad, good), 0, 1, Optional.empty(),
					Optional.of(player.getUUID()), Optional.of(drone.ship().getUUID()));
				CompoundTag tag = remote.saveCustomOnly(helper.getLevel().registryAccess());
				tag.store(RemoteControlBlockEntity.AUTOPILOT_KEY, AutopilotData.CODEC, data);
				try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
					remote.loadCustomOnly(TagValueInput.create(reporter, helper.getLevel().registryAccess(), tag));
				}
			})
			.thenExecuteAfter(3, () -> {
				try {
					AutopilotData data = AutopilotGameTests.data(helper, drone);
					helper.assertTrue(data.engaged() && drone.ship().control().autopilotEngaged(), "repris : " + reason(data));
					helper.assertValueEqual(data.points().size(), 1, "point hors du niveau retiré");
					helper.assertValueEqual(data.current().name(), "Bon", "point courant : le suivant");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** M-2 : patrouille d'un seul point, point atteint : le drone y reste engagé, ses données ne sont plus réécrites à chaque tick. */
	@GameTest(environment = SPACE, maxTicks = 300)
	public void onePointPatrolHoldsWithoutRewriting(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "patrol");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		Vec3[] goal = new Vec3[1];
		AutopilotData[] held = new AutopilotData[1];
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				goal[0] = AutopilotGameTests.reference(drone).add(0.0, 3.0, 0.0);
				AutopilotGameTests.mode(helper, player, drone, AutopilotMode.PATROL);
				AutopilotGameTests.speed(helper, player, drone, 2.0);
				AutopilotGameTests.add(helper, player, drone, goal[0]);
				AutopilotGameTests.engage(helper, player, drone);
			})
			.thenWaitUntil(() -> helper.assertTrue(AutopilotGameTests.reference(drone).distanceTo(goal[0]) <= AutopilotMath.ARRIVAL_RADIUS
				&& drone.ship().getVelocity().length() <= AutopilotMath.ARRIVAL_SPEED, "en route : " + AutopilotGameTests.where(drone, goal[0])))
			.thenExecute(() -> held[0] = AutopilotGameTests.data(helper, drone))
			.thenExecuteAfter(20, () -> {
				try {
					helper.assertTrue(AutopilotGameTests.data(helper, drone).engaged(), "toujours engagé");
					helper.assertTrue(AutopilotGameTests.data(helper, drone) == held[0], "données inchangées au point : rien de réécrit");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** M-6 : un membre de l'équipage en spectateur, tout près du drone sous pilote automatique, ne lui fait pas garder ses chunks. */
	@GameTest(environment = AutopilotGameTests.TICKETS, maxTicks = 200)
	public void spectatorKeepsNoChunks(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "spectator");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				AutopilotGameTests.speed(helper, player, drone, 1.0);
				AutopilotGameTests.add(helper, player, drone, AutopilotGameTests.reference(drone).add(0.0, 100.0, 0.0));
				AutopilotGameTests.engage(helper, player, drone);
				helper.assertTrue(AutopilotTickets.retains(drone.ship(), helper.getLevel().getGameTime()), "équipage à portée");
				player.switchMode(GameType.SPECTATOR);
			})
			.thenExecuteAfter(AutopilotTickets.INTERVAL_TICKS + 2, () -> {
				try {
					helper.assertTrue(!AutopilotTickets.retains(drone.ship(), helper.getLevel().getGameTime()), "spectateur : chunks non gardés");
				} finally {
					player.switchMode(GameType.SURVIVAL);
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- Écran générique (revue du lot 5, M-5) ------------------------------------------------------------

	/**
	 * M-5 : l'écran générique de la commande (terminal, session) ne montre ni les points GPS par identifiant ni les opérations sur la
	 * liste ; il propose l'écran propre, qui s'ouvre par {@code CommonConfig#OPEN_SCREEN} (menu de la commande à distance).
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void genericScreenOffersTheOwnScreen(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "screen");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				try {
					player.teleportTo(AutopilotGameTests.reference(drone).x, AutopilotGameTests.reference(drone).y + 2.0,
						AutopilotGameTests.reference(drone).z);
					helper.assertTrue(BlockConfigService.open(player, drone.ship().blockEntityHost().context(), drone.control()), "écran ouvert");
					helper.assertTrue(player.containerMenu instanceof BlockConfigMenu menu && menu.getType() == ModMenus.BLOCK_CONFIG,
						"écran générique");
					CompoundTag state = BlockConfigService.screenState(drone.remote(helper));
					int[] hidden = state.getIntArray(BlockConfigService.HIDDEN_FIELDS).orElse(new int[0]);
					helper.assertTrue(java.util.Arrays.equals(hidden, new int[] {RemoteControlBlockEntity.FIELD_ADD_GPS,
						RemoteControlBlockEntity.FIELD_POINTS}), "champs cachés : " + java.util.Arrays.toString(hidden));
					helper.assertTrue(state.getBooleanOr(BlockConfigService.OWN_SCREEN, false), "écran propre proposé");
					BlockConfigService.resetRate(player);
					BlockConfigService.onConfig(player, new BlockConfigPayload(player.containerMenu.containerId, CommonConfig.OPEN_SCREEN,
						new ConfigValue.Bool(true)));
					helper.assertTrue(player.containerMenu instanceof BlockConfigMenu menu && menu.getType() == ModMenus.REMOTE_CONTROL
						&& menu.configTarget() == drone.remote(helper), "écran propre de la commande ouvert");
					helper.assertTrue(player.containerMenu.stillValid(player), "écran propre valide");
				} finally {
					player.closeContainer();
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}
}
