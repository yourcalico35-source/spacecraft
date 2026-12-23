package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.menu.MedicalRoomMenu;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.joint.WorldJointLink;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.respawn.RespawnPoint;
import com.spacecraft.survival.respawn.RespawnService;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Station de réapparition (salle médicale, kit de survie) alimentée par une autre grille de sa construction (2026-12-22) : la
 * tête d'une articulation est un vaisseau à part qui partage l'énergie de sa base. Station sur la tête et batterie sur la base,
 * puis l'inverse, base dans le monde puis à bord ; vaisseau amarré par connecteur, tant qu'il est verrouillé ; partie reliée pas
 * chargée : le lien de réapparition reste. Batteries vides, à l'arrêt ou en recharge seule : la station reste refusée.
 */
public class StationPowerGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final BlockState ROOM = ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH);

	/** Kit debout, façade au nord. */
	private static BlockState kit() {
		return SurvivalKitGameTests.block().mainState(ShapeOrientation.NORTH_UP);
	}

	private static void fill(BatteryBlockEntity battery, boolean full) {
		battery.setStored(full ? BlockDefinitions.BATTERY.capacityMWh() : 0.0);
	}

	/**
	 * La station accepte-t-elle une réapparition ({@code available}) ? Vu par {@link RespawnPoint#respawnAvailable}, puis par le
	 * traitement de la mort d'un joueur lié ({@link RespawnService#prepareRespawn}) : lien et configuration gardés, ou effacés.
	 * L'écran de la salle médicale dit « alimentée » si {@code powered}. Mort et réapparition réelles : test client
	 * {@code SurvivalRespawnClientGameTest}.
	 */
	private static void check(GameTestHelper helper, SEBlockEntity station, boolean available, boolean powered, String label) {
		String name = station.getBlockState().getBlock().getName().getString() + ", " + label;
		helper.assertValueEqual(((RespawnPoint) station).respawnAvailable(station.gridContext()), available, name + " : réapparition possible");
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			if (station instanceof MedicalRoomBlockEntity room) {
				MedicalRoomMenu menu = (MedicalRoomMenu) room.createMenu(1, player.getInventory(), player);
				helper.assertValueEqual(menu.has(MedicalRoomMenu.FLAG_POWERED), powered, name + " : « alimentée » à l'écran");
			}
			RespawnService.link(player, station);
			helper.assertTrue(player.hasAttached(ModAttachments.RESPAWN_LINK), name + " : lien pris");
			RespawnService.prepareRespawn(player);
			helper.assertValueEqual(player.hasAttached(ModAttachments.RESPAWN_LINK), available, name + " : lien gardé à la mort");
			helper.assertValueEqual(player.getRespawnConfig() != null, available, name + " : configuration gardée à la mort");
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
	}

	private static void check(GameTestHelper helper, SEBlockEntity station, boolean powered, String label) {
		check(helper, station, powered, powered, label);
	}

	/** Tête prête : groupe formé (énergie partagée). */
	private static ShipEntity formed(GameTestHelper helper, JointBaseBlockEntity base) {
		ShipEntity head = JointTests.head(helper, base);
		helper.assertTrue(head != null && JointTests.clusterJoint(head) != null, "groupe formé");
		return head;
	}

	/** Sur la tête : salle médicale au-dessus d'elle, kit à côté sur un bloc d'armure ; façades au nord, rien devant. */
	private static void stationsOnHead(ShipEntity head) {
		head.setBlockState(new BlockPos(0, 1, 0), ROOM);
		head.setBlockState(new BlockPos(1, 0, 0), TopologyTests.armor());
		head.setBlockState(new BlockPos(1, 1, 0), kit());
	}

	private static void checkHead(GameTestHelper helper, ShipEntity head, boolean powered, String label) {
		check(helper, TopologyTests.hosted(helper, head, new BlockPos(0, 1, 0), MedicalRoomBlockEntity.class), powered, label);
		check(helper, TopologyTests.hosted(helper, head, new BlockPos(1, 1, 0), MachineBlockEntity.class), powered, label);
	}

	// --- Base dans le monde -------------------------------------------------------------------------------------

	/** Stations sur la tête d'un rotor du monde, batterie sur sa base ; batterie vidée : plus d'énergie nulle part. */
	@GameTest(maxTicks = 200)
	public void headStationsPoweredByTheWorldBase(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 3), ModBlocks.ROTOR, Direction.UP, 1);
		BatteryBlockEntity battery = helper.getBlockEntity(new BlockPos(4, 1, 3), BatteryBlockEntity.class);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> head[0] = formed(helper, base))
			.thenExecute(() -> stationsOnHead(head[0]))
			.thenExecuteAfter(3, () -> {
				checkHead(helper, head[0], true, "sur la tête, batterie sur la base du monde");
				fill(battery, false);
				checkHead(helper, head[0], false, "sur la tête, batterie de la base vide");
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/** Stations contre la base d'un piston du monde, dont la batterie est vide ; batterie chargée sur la tête. */
	@GameTest(maxTicks = 200)
	public void worldStationsPoweredByTheHead(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 3), ModBlocks.PISTON, Direction.UP, 1);
		BlockPos room = new BlockPos(3, 1, 2);
		BlockPos kit = new BlockPos(4, 1, 2);
		helper.setBlock(room, ROOM);
		helper.setBlock(kit, kit());
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> head[0] = formed(helper, base))
			.thenExecute(() -> {
				fill(helper.getBlockEntity(new BlockPos(4, 1, 3), BatteryBlockEntity.class), false);
				head[0].setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
			})
			.thenExecuteAfter(3, () -> {
				BatteryBlockEntity battery = TopologyTests.hosted(helper, head[0], new BlockPos(0, 1, 0), BatteryBlockEntity.class);
				for (boolean charged : new boolean[] {false, true}) {
					fill(battery, charged);
					String label = "contre la base du monde, batterie de la tête " + (charged ? "chargée" : "vide");
					check(helper, helper.getBlockEntity(room, MedicalRoomBlockEntity.class), charged, label);
					check(helper, helper.getBlockEntity(kit, MachineBlockEntity.class), charged, label);
				}
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	// --- Base à bord d'un vaisseau -------------------------------------------------------------------------------

	/** Stations sur la tête d'une charnière de vaisseau, batterie sur le vaisseau de la base. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void headStationsPoweredByTheShipBase(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 2, 2), ModBlocks.HINGE, Direction.UP, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> head[0] = formed(helper, base))
			.thenExecute(() -> stationsOnHead(head[0]))
			.thenExecuteAfter(3, () -> {
				checkHead(helper, head[0], true, "sur la tête, batterie sur le vaisseau de la base");
				fill(TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class), false);
				checkHead(helper, head[0], false, "sur la tête, batterie du vaisseau vide");
				JointTests.discardHead(helper, base);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Stations sur le pont d'un vaisseau à piston dont la batterie est vide ; batterie chargée sur la tête. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void shipStationsPoweredByTheHead(GameTestHelper helper) {
		BlockPos room = new BlockPos(1, 1, 0);
		BlockPos kit = new BlockPos(2, 1, 0);
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 2, 2), ModBlocks.PISTON, Direction.UP, 1, storage -> {
			storage.setBlockState(room, ROOM);
			storage.setBlockState(kit, kit());
		});
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> head[0] = formed(helper, base))
			.thenExecute(() -> {
				fill(TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class), false);
				head[0].setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
			})
			.thenExecuteAfter(3, () -> {
				BatteryBlockEntity battery = TopologyTests.hosted(helper, head[0], new BlockPos(0, 1, 0), BatteryBlockEntity.class);
				for (boolean charged : new boolean[] {false, true}) {
					fill(battery, charged);
					String label = "sur le vaisseau, batterie de la tête " + (charged ? "chargée" : "vide");
					check(helper, TopologyTests.hosted(helper, ship, room, MedicalRoomBlockEntity.class), charged, label);
					check(helper, TopologyTests.hosted(helper, ship, kit, MachineBlockEntity.class), charged, label);
				}
				JointTests.discardHead(helper, base);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Connecteur ----------------------------------------------------------------------------------------------

	/** Vaisseau A avec une batterie, vaisseau B avec une salle médicale au-dessus de son armure. */
	private static DockingTests.Pair dockable(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		storageA.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		ShipBlockStorage storageB = DockingTests.simpleB();
		storageB.setBlockState(new BlockPos(1, 1, 0), ROOM);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 2, 3), storageA, storageB, new Vector3d(0.15, 0.0, 0.0), 0.0);
		fill(TopologyTests.hosted(helper, pair.a(), new BlockPos(0, 1, 0), BatteryBlockEntity.class), true);
		return pair;
	}

	private static MedicalRoomBlockEntity dockedRoom(GameTestHelper helper, DockingTests.Pair pair) {
		return TopologyTests.hosted(helper, pair.b(), new BlockPos(1, 1, 0), MedicalRoomBlockEntity.class);
	}

	private static void lock(GameTestHelper helper, DockingTests.Pair pair) {
		helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), DockingTests.CONNECTOR_A, pair.b(), DockingTests.CONNECTOR_B),
			DockingService.LockResult.LOCKED, "verrouillage");
	}

	/** Même règle que l'énergie : le vaisseau amarré alimente la station tant que les connecteurs sont verrouillés, pas face à face. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void dockedShipPowersTheStationWhileLocked(GameTestHelper helper) {
		DockingTests.Pair pair = dockable(helper);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				check(helper, dockedRoom(helper, pair), false, "connecteurs face à face, pas verrouillés");
				lock(helper, pair);
			})
			.thenExecuteAfter(3, () -> {
				check(helper, dockedRoom(helper, pair), true, "connecteurs verrouillés");
				// Une batterie chargée qui ne débite pas n'alimente rien, comme dans la résolution de l'énergie.
				BatteryBlockEntity battery = TopologyTests.hosted(helper, pair.a(), new BlockPos(0, 1, 0), BatteryBlockEntity.class);
				battery.setChargeMode(BatteryBlockEntity.ChargeMode.RECHARGE);
				check(helper, dockedRoom(helper, pair), false, "batterie en recharge seule");
				battery.setChargeMode(BatteryBlockEntity.ChargeMode.AUTO);
				battery.setEnabled(false);
				check(helper, dockedRoom(helper, pair), false, "batterie à l'arrêt");
				battery.setEnabled(true);
				check(helper, dockedRoom(helper, pair), true, "batterie remise en marche");
				pair.a().dock().removeLinks(link -> link.kind() == DockLink.Kind.CONNECTOR);
				pair.b().dock().removeLinks(link -> link.kind() == DockLink.Kind.CONNECTOR);
				DockingTests.docking(helper).refreshNow();
				check(helper, dockedRoom(helper, pair), false, "connecteurs déverrouillés");
				pair.a().discard();
				pair.b().discard();
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau tout juste relu, pas encore tické : sa batterie, à une unité d'être finie mais au-dessus de son seuil critique, compte
	 * déjà (son drapeau de fonctionnalité n'est relu qu'à son premier tick).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void unfinishedBatteryOfAShipJustLoadedCounts(GameTestHelper helper) {
		ConstructionDefinition definition = ConstructionDefinitions.get(ModBlocks.BATTERY);
		int mounted = definition.unitCount() - 1;
		helper.assertTrue(mounted >= definition.criticalUnit(), "seuil critique avant la dernière unité");
		BlockPos battery = new BlockPos(1, 1, 0);
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.armor(), new BlockPos(1, 0, 0), DockingTests.armor(),
			new BlockPos(0, 1, 0), ROOM, battery, ModBlocks.BATTERY.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		storage.setConstructionState(battery, new ConstructionState(mounted, definition.cumulative(mounted)));
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(3, 2, 3));
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				fill(TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class), true);
				CompoundTag saved = DockingGameTests.save(helper, ship);
				ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				ShipEntity loaded = DockingGameTests.reload(helper, saved);
				check(helper, TopologyTests.hosted(helper, loaded, new BlockPos(0, 1, 0), MedicalRoomBlockEntity.class), true, "vaisseau pas encore tické");
				loaded.discard();
			})
			.thenSucceed();
	}

	// --- Partie pas chargée --------------------------------------------------------------------------------------

	/** Étape qui rend tout ({@code cleanup}) si elle échoue. */
	private static Runnable guarded(Runnable step, Runnable cleanup) {
		return () -> {
			try {
				step.run();
			} catch (RuntimeException | Error e) {
				cleanup.run();
				throw e;
			}
		};
	}

	/** Décharge le vaisseau : le registre le place dans un chunk non chargé (il reste attendu, pas perdu). Rend sa sauvegarde. */
	private static CompoundTag unload(GameTestHelper helper, ShipEntity ship) {
		CompoundTag saved = DockingGameTests.save(helper, ship);
		ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		register(helper, helper.getLevel(), saved);
		return saved;
	}

	/** Inscrit le vaisseau sauvegardé dans {@code level}, loin de là, sans l'y ajouter. */
	private static void register(GameTestHelper helper, ServerLevel level, CompoundTag saved) {
		ShipEntity far = new ShipEntity(ModEntities.SHIP, level);
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			far.load(TagValueInput.create(reporter, level.registryAccess(), saved));
		}
		far.setPos(far.getX() + 50_000.0, far.getY(), far.getZ());
		ShipRegistry.get(helper.getLevel().getServer()).update(far);
	}

	/**
	 * Le vaisseau amarré qui porte la batterie n'est pas chargé (cas d'une mort loin de la base) : la station ne se dit pas
	 * alimentée, mais le lien de réapparition reste. Une fois ce vaisseau détruit pour de bon, la station est refusée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void unloadedDockedShipKeepsTheRespawnLink(GameTestHelper helper) {
		DockingTests.Pair pair = dockable(helper);
		helper.startSequence()
			.thenExecuteAfter(3, () -> lock(helper, pair))
			.thenExecuteAfter(3, () -> unload(helper, pair.a()))
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(DockingTests.linked(pair.b(), DockingTests.CONNECTOR_B, DockLink.Kind.CONNECTOR), "lien d'amarrage retenu");
				check(helper, dockedRoom(helper, pair), true, false, "vaisseau de la batterie pas chargé");
				ShipRegistry.get(helper.getLevel().getServer()).remove(pair.a().getUUID());
				check(helper, dockedRoom(helper, pair), false, "vaisseau de la batterie détruit");
				pair.b().discard();
			})
			.thenSucceed();
	}

	/** Comme ci-dessus pour une station du monde et la tête d'un piston qui porte la batterie. */
	@GameTest(maxTicks = 200)
	public void unloadedHeadKeepsTheRespawnLink(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 3), ModBlocks.PISTON, Direction.UP, 1);
		BlockPos room = new BlockPos(3, 1, 2);
		helper.setBlock(room, ROOM);
		ShipEntity[] head = new ShipEntity[1];
		CompoundTag[] saved = new CompoundTag[1];
		helper.startSequence()
			.thenWaitUntil(() -> head[0] = formed(helper, base))
			.thenExecute(() -> {
				base.setAutoHead(false);
				fill(helper.getBlockEntity(new BlockPos(4, 1, 3), BatteryBlockEntity.class), false);
				saved[0] = unload(helper, head[0]);
			})
			.thenExecuteAfter(3, () -> {
				MedicalRoomBlockEntity station = helper.getBlockEntity(room, MedicalRoomBlockEntity.class);
				helper.assertTrue(base.hasHead(), "la base attend sa tête");
				check(helper, station, true, false, "tête pas chargée");
				register(helper, helper.getLevel().getServer().getLevel(Level.NETHER), saved[0]);
				check(helper, station, false, "tête partie dans une autre dimension");
				ShipRegistry.get(helper.getLevel().getServer()).remove(head[0].getUUID());
				check(helper, station, false, "tête détruite");
			})
			.thenSucceed();
	}

	/**
	 * Lien périmé d'une base du monde (chunk sauvegardé avant le départ de sa tête) : le vaisseau cité est chargé et ne porte plus le
	 * lien réciproque. Rien n'est attendu : la station sans énergie est refusée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void staleWorldLinkDoesNotKeepTheRespawnLink(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 3), ModBlocks.PISTON, Direction.UP, 1);
		BlockPos room = new BlockPos(3, 1, 2);
		helper.setBlock(room, ROOM);
		ShipEntity other = DockingTests.spawn(helper, DockingTests.simpleA(), new BlockPos(1, 5, 6));
		helper.startSequence()
			.thenWaitUntil(() -> formed(helper, base))
			.thenExecute(() -> {
				WorldJointLink link = base.worldLink();
				JointTests.discardHead(helper, base);
				fill(helper.getBlockEntity(new BlockPos(4, 1, 3), BatteryBlockEntity.class), false);
				base.setWorldLink(new WorldJointLink(other.getUUID(), link.head(), link.axis(), link.zero()));
				ShipRegistry.get(helper.getLevel().getServer()).update(other);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(base.hasHead(), "lien périmé toujours là");
				check(helper, helper.getBlockEntity(room, MedicalRoomBlockEntity.class), false, "vaisseau du lien chargé, sans lien réciproque");
				base.setWorldLink(null);
				other.discard();
			})
			.thenSucceed();
	}

	/**
	 * Chaîne : salle médicale sur la tête d'un piston, sur un vaisseau amarré par connecteur à celui qui porte la batterie. Alimentée à
	 * travers les deux liens ; la batterie déchargée avec son vaisseau, le lien de réapparition reste, bien que la tête et le
	 * vaisseau du piston soient chargés.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void chainThroughHeadAndConnector(GameTestHelper helper) {
		BlockPos connector = new BlockPos(3, 0, 1);
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(1, 2, 2), ModBlocks.PISTON, Direction.UP, 1,
			storage -> storage.setBlockState(connector, DockingTests.connector(Direction.EAST)));
		ShipBlockStorage tender = DockingTests.simpleB();
		tender.setBlockState(new BlockPos(1, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity supplier = DockingTests.spawn(helper, tender, new BlockPos(5, 2, 3));
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> head[0] = formed(helper, base))
			.thenExecute(() -> {
				head[0].setBlockState(new BlockPos(0, 1, 0), ROOM);
				fill(TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class), false);
				fill(TopologyTests.hosted(helper, supplier, new BlockPos(1, 1, 0), BatteryBlockEntity.class), true);
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(ship, connector, supplier, DockingTests.CONNECTOR_B),
					DockingService.LockResult.LOCKED, "verrouillage");
			})
			.thenExecuteAfter(3, () -> {
				check(helper, TopologyTests.hosted(helper, head[0], new BlockPos(0, 1, 0), MedicalRoomBlockEntity.class), true, "chaîne chargée");
				unload(helper, supplier);
			})
			.thenExecuteAfter(3, () -> {
				MedicalRoomBlockEntity room = TopologyTests.hosted(helper, head[0], new BlockPos(0, 1, 0), MedicalRoomBlockEntity.class);
				check(helper, room, true, false, "bout de la chaîne pas chargé");
				ShipRegistry.get(helper.getLevel().getServer()).remove(supplier.getUUID());
				check(helper, room, false, "bout de la chaîne détruit");
				JointTests.discardHead(helper, base);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Station du monde dont la batterie est sur la même base, dans un chunk pas chargé : le lien de réapparition reste ; chunk
	 * revenu, la batterie compte de nouveau, puis vide elle ne compte plus. Deux chunks du Nether propres à ce test.
	 */
	@GameTest(maxTicks = 800)
	public void partlyLoadedBaseKeepsTheRespawnLink(GameTestHelper helper) {
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		helper.assertTrue(nether != null, "Nether absent");
		BlockPos room = new BlockPos(5135, 100, 5128);
		BlockPos battery = room.east();
		long hidden = ChunkPos.pack(battery.getX() >> 4, battery.getZ() >> 4);
		StaticGridManager grids = StaticGridManager.get(nether);
		Runnable cleanup = () -> {
			TestHooks.setChunkHidden(Level.NETHER, hidden, false);
			grids.simulateChunkAccessibility(hidden, true);
			nether.setBlock(room, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			nether.setBlock(battery, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			OrbitGameTests.forceNether(nether, Vec3.atCenterOf(battery), false);
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, Vec3.atCenterOf(battery)), "chunks du Nether prêts"))
			.thenExecute(guarded(() -> {
				station(nether, room, ROOM);
				nether.setBlock(battery, ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
				fill((BatteryBlockEntity) nether.getBlockEntity(battery), true);
				check(helper, (SEBlockEntity) nether.getBlockEntity(room), true, "base entière");
				TestHooks.setChunkHidden(Level.NETHER, hidden, true);
				grids.simulateChunkAccessibility(hidden, false);
			}, cleanup))
			.thenExecuteAfter(StaticGridManager.REBUILD_COOLDOWN + 2, guarded(() -> {
				helper.assertTrue(grids.gridAt(room) != null && grids.gridAt(battery) == null, "chunk caché : base partielle");
				check(helper, (SEBlockEntity) nether.getBlockEntity(room), true, false, "chunk de la batterie pas chargé");
				TestHooks.setChunkHidden(Level.NETHER, hidden, false);
				grids.simulateChunkAccessibility(hidden, true);
			}, cleanup))
			.thenExecuteAfter(StaticGridManager.REBUILD_COOLDOWN + 2, guarded(() -> {
				SEBlockEntity station = (SEBlockEntity) nether.getBlockEntity(room);
				check(helper, station, true, "chunk de la batterie revenu");
				fill((BatteryBlockEntity) nether.getBlockEntity(battery), false);
				check(helper, station, false, "base entière, batterie vide");
				cleanup.run();
			}, cleanup))
			.thenSucceed();
	}

	/** Pose la station dans le Nether, la case devant sa façade et celle au-dessus dégagées. */
	private static void station(ServerLevel level, BlockPos pos, BlockState state) {
		for (int dy = 0; dy < 2; dy++) {
			level.setBlock(pos.relative(SEBlock.facing(state)).above(dy), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
		}
		level.setBlock(pos, state, Block.UPDATE_ALL);
	}

	/**
	 * Station au bord du dernier chunk chargé, façade vers le suivant : ni son menu ni la mort ne chargent ce chunk, et le lien reste.
	 * Chunks du Nether propres à ce test.
	 */
	@GameTest(maxTicks = 2400)
	public void deathLoadsNoChunkInFrontOfTheStation(GameTestHelper helper) {
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		helper.assertTrue(nether != null, "Nether absent");
		ChunkPos forced = new ChunkPos(340, 340);
		int z = forced.z() * 16 + 8;
		// Pose et retrait sans mise à jour des voisins, qui chargerait le chunk d'à côté.
		int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
		int[] edge = new int[1];
		BlockPos[] room = new BlockPos[1];
		Runnable cleanup = () -> {
			if (room[0] != null) {
				nether.setBlock(room[0], Blocks.AIR.defaultBlockState(), flags);
				nether.setBlock(room[0].below(), Blocks.AIR.defaultBlockState(), flags);
			}
			nether.setChunkForced(forced.x(), forced.z(), false);
		};
		helper.startSequence()
			.thenExecute(() -> nether.setChunkForced(forced.x(), forced.z(), true))
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				// Dernier chunk demandé, une fois prêt : le suivant n'est ni prêt ni demandé.
				int x = forced.x();
				while (nether.getChunkSource().hasChunk(x, forced.z())) {
					x++;
				}
				helper.assertTrue(x > forced.x() && nether.getChunkSource().getChunkNow(x - 1, forced.z()) != null, "bord de la zone chargée prêt");
				edge[0] = x;
			})
			.thenExecute(guarded(() -> {
				int x = edge[0];
				BlockPos front = new BlockPos(x * 16, 100, z);
				room[0] = front.west();
				// Batterie dessous et non derrière : vanilla (signal de comparateur) lirait la case devant la station, à travers elle.
				nether.setBlock(room[0], ROOM.setValue(SEBlock.FACING, Direction.EAST), flags);
				nether.setBlock(room[0].below(), ModBlocks.BATTERY.defaultBlockState(), flags);
				fill((BatteryBlockEntity) nether.getBlockEntity(room[0].below()), true);
				helper.assertTrue(nether.getChunkSource().getChunkNow(x, forced.z()) == null, "chunk devant la station pas chargé après la pose");
				MedicalRoomBlockEntity station = (MedicalRoomBlockEntity) nether.getBlockEntity(room[0]);
				BlockPos cell = station.respawnCell(station.gridContext());
				helper.assertTrue(nether.getChunkSource().getChunkNow(x, forced.z()) == null, "la case d'arrivée a chargé le chunk devant la station");
				helper.assertValueEqual(cell, front, "case d'arrivée");
				check(helper, station, true, "façade vers un chunk pas chargé");
				helper.assertTrue(nether.getChunkSource().getChunkNow(x, forced.z()) == null, "la mort a chargé le chunk devant la station");
				cleanup.run();
			}, cleanup))
			.thenSucceed();
	}
}
