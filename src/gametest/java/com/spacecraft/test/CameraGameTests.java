package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.payload.CameraViewPayload;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.ViewAnchor;
import com.spacecraft.remote.camera.CameraActions;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraScan;
import com.spacecraft.remote.camera.CameraViewEnd;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.remote.camera.ScanResult;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import org.jspecify.annotations.Nullable;

/**
 * Caméra (REMOTE_CONTROL_DESIGN, D9, lot 6) : charge et balayage ({@link CameraScan} : vaisseau, joueur, bloc, mur, zone non chargée
 * selon Q2, construction traversée, plafonds par tick), verrouillage ({@link CameraViews#lock} : cible copiée dans les commandes à
 * distance, point fixe d'une station, durée), vues de caméra (ouverture, parcours, fins) et caméra éteinte.
 *
 * <p>Banc commun ({@link #rig}) : vaisseau d'une batterie chargée, d'une caméra à l'est d'elle (lentille à l'est, œil à
 * {@code x + 0,55} du centre de sa case), d'une commande à distance au sud et d'un siège de pilotage au nord. Origine relative
 * {@link #ORIGIN} : œil de la caméra en (3,05 ; 3,5 ; 2,5), rayon le long de {@code y = 3,5}, {@code z = 2,5} vers l'est.
 */
public class CameraGameTests {
	/** Lot des caméras : gravité des vaisseaux coupée. */
	static final String CAMERA = "spacecraft-test:camera";
	/** Plafond de balayages par tick du serveur : lot seul (aucun autre balayage dans le tick). */
	static final String CAMERA_CAP = "spacecraft-test:camera_cap";
	/** Places du plafond partagées entre joueurs et automatismes (revue du lot 8, I-1), par actions directes : lot seul. */
	static final String CAMERA_SLOTS = "spacecraft-test:camera_slots";
	/** Mêmes places, prises par des programmes lancés à chaque tick : lot seul. */
	static final String CAMERA_SLOTS_GS = "spacecraft-test:camera_slots_gs";
	/** Tranches de l'espace (End = tranche 0) : rayon qui traverse les zones non chargées (Q2). */
	static final String SPACE_SLICES = "spacecraft-test:space_slices";

	static final BlockPos ORIGIN = new BlockPos(1, 2, 1);
	static final BlockPos BATTERY = new BlockPos(0, 1, 1);
	static final BlockPos CAMERA_POS = new BlockPos(1, 1, 1);
	static final BlockPos REMOTE = new BlockPos(0, 1, 2);
	static final BlockPos SEAT = new BlockPos(0, 1, 0);
	/** Pieds des joueurs du banc, hors de l'axe de la caméra. */
	static final BlockPos FEET = new BlockPos(1, 1, 6);
	/** Œil de la caméra du banc, relatif au test. */
	static final Vec3 EYE = new Vec3(ORIGIN.getX() + CAMERA_POS.getX() + 0.5 + 0.55, ORIGIN.getY() + CAMERA_POS.getY() + 0.5,
		ORIGIN.getZ() + CAMERA_POS.getZ() + 0.5);

	/** Banc : vaisseau, sa caméra et sa commande à distance. */
	record Rig(ShipEntity ship, BlockPos camera, BlockPos remote) {
		CameraBlockEntity camera(GameTestHelper helper) {
			return TopologyTests.hosted(helper, ship, camera, CameraBlockEntity.class);
		}

		CameraBlockEntity camera(GameTestHelper helper, BlockPos local) {
			return TopologyTests.hosted(helper, ship, local, CameraBlockEntity.class);
		}

		RemoteControlBlockEntity remote(GameTestHelper helper) {
			return TopologyTests.hosted(helper, ship, remote, RemoteControlBlockEntity.class);
		}

		CameraRef ref() {
			return new CameraRef.Ship(ship.getUUID(), camera);
		}
	}

	/** Stockage du banc ; {@code extra} en plus. */
	static ShipBlockStorage rigStorage() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BATTERY, ModBlocks.BATTERY.defaultBlockState());
		Footprints.put(storage, ModBlocks.CAMERA, CAMERA_POS, ShapeOrientation.EAST_UP);
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, REMOTE, ShapeOrientation.EAST_UP);
		storage.setBlockState(SEAT, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		return storage;
	}

	static Rig rig(GameTestHelper helper, BlockPos origin, @Nullable Probe owner, ShipBlockStorage storage) {
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		if (owner != null) {
			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		}
		RemoteControlGameTests.charge(helper, ship, BATTERY);
		return new Rig(ship, CAMERA_POS, REMOTE);
	}

	static Rig rig(GameTestHelper helper, @Nullable Probe owner) {
		return rig(helper, ORIGIN, owner, rigStorage());
	}

	static Probe player(GameTestHelper helper, String prefix) {
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, FEET, TestPlayers.uniqueName(prefix), false);
		RateLimits.forget(player);
		return player;
	}

	/** Vaisseau cible d'une case d'armure, sans propriétaire, posé en {@code origin} (relatif). */
	static ShipEntity target(GameTestHelper helper, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		return TopologyTests.spawn(helper, storage, origin);
	}

	/** Mur de bedrock en {@code x} (relatif), y de 0 à 6, z de 0 à 7. */
	static void wall(GameTestHelper helper, int x) {
		RemoteControlGameTests.backstop(helper, x);
	}

	/**
	 * Attend un tick où le serveur peut encore faire {@code scans} balayages. Le plafond ({@value CameraScan#MAX_PER_TICK} par tick) vaut
	 * pour tout le serveur : les tests du lot, partis ensemble et alimentés au même tick, balaieraient tous à ce tick-là et les derniers
	 * seraient refusés (« serveur occupé »). Placé dans l'attente qui précède chaque balayage d'un test, pas seulement le premier : le
	 * balayage suit dans le même tick.
	 */
	static void waitScanSlots(GameTestHelper helper, int scans) {
		helper.assertTrue(CameraScan.serverSlotsLeft(helper.getLevel().getServer()) >= scans, "balayages du serveur déjà pris ce tick");
	}

	static CameraScan.Outcome scan(CameraBlockEntity camera, double meters, @Nullable Probe scanner) {
		return CameraScan.scan(camera, meters, scanner);
	}

	static ScanResult hit(GameTestHelper helper, CameraScan.Outcome outcome, String what) {
		helper.assertTrue(outcome.act() && outcome.result() != null, what + " : balayage refusé (" + outcome.refusal() + ")");
		return outcome.result();
	}

	static String describe(ScanResult result) {
		return String.format(Locale.ROOT, "%s à %.2f m (point %s, cible %s, balayé %.0f m%s)", result.kind(), result.distance(), result.point(),
			result.target().map(Object::toString).orElse("—"), result.range(), result.unloaded() ? ", zone non chargée" : "");
	}

	static boolean request(Probe player, CameraViewRequestPayload.Op op) {
		RateLimits.forget(player);
		return RemoteServerHandlers.onCameraRequest(player, CameraViewRequestPayload.of(op));
	}

	static boolean enter(Probe player, CameraRef ref) {
		RateLimits.forget(player);
		return RemoteServerHandlers.onCameraRequest(player, CameraViewRequestPayload.enter(ref));
	}

	static void waitPowered(GameTestHelper helper, CameraBlockEntity camera) {
		helper.assertTrue(camera.isPowered(), "caméra alimentée");
	}

	static void cleanup(GameTestHelper helper, List<? extends Probe> players, ShipEntity... ships) {
		for (Probe player : players) {
			CameraViews.exit(player);
		}
		RemoteControlGameTests.cleanup(helper, players, ships);
	}

	// --- Charge et balayage ------------------------------------------------------------------------------------------

	/**
	 * Un balayage consomme la longueur demandée (bornée par la charge), même s'il touche plus tôt ; la charge remonte de 100 m par
	 * tick ; sans charge, refus sans effet. Le résultat est noté sur la caméra.
	 */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void scanConsumesCharge(GameTestHelper helper) {
		Rig rig = rig(helper, null);
		double[] before = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				CameraBlockEntity camera = rig.camera(helper);
				camera.setScanCharge(500.0);
				ScanResult result = hit(helper, scan(camera, 300.0, null), "300 m");
				helper.assertValueEqual(result.range(), 300.0, "longueur balayée");
				helper.assertTrue(Math.abs(camera.scanCharge() - 200.0) < 1.0e-6, "charge restante : " + camera.scanCharge());
				helper.assertValueEqual(camera.lastScan(), result, "dernier résultat noté sur la caméra");
			})
			.thenExecuteAfter(1, () -> {
				CameraBlockEntity camera = rig.camera(helper);
				before[0] = camera.scanCharge();
				helper.assertTrue(before[0] > 200.0 && before[0] <= 300.0 + 1.0e-6, "recharge d'un tick : " + before[0]);
			})
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				CameraBlockEntity camera = rig.camera(helper);
				before[0] = camera.scanCharge();
				ScanResult result = hit(helper, scan(camera, 1.0e9, null), "tout");
				helper.assertTrue(Math.abs(result.range() - before[0]) < 1.0e-6, "bornée par la charge : " + result.range() + " / " + before[0]);
				helper.assertTrue(camera.scanCharge() < 1.0e-6, "charge vidée : " + camera.scanCharge());
			})
			.thenExecuteAfter(1, () -> {
				CameraBlockEntity camera = rig.camera(helper);
				camera.setScanCharge(0.0);
				CameraScan.Outcome refused = scan(camera, 100.0, null);
				helper.assertTrue(!refused.act() && refused.refusal() == CameraScan.Refusal.NO_CHARGE, "sans charge : refus " + refused.refusal());
				helper.assertValueEqual(camera.scanCharge(), 0.0, "rien consommé");
			})
			.thenExecuteAfter(5, () -> {
				try {
					CameraBlockEntity camera = rig.camera(helper);
					helper.assertTrue(camera.scanCharge() >= 400.0 - 1.0e-6, "recharge de 100 m par tick : " + camera.scanCharge());
				} finally {
					cleanup(helper, List.of(), rig.ship());
				}
			})
			.thenSucceed();
	}

	/** Le rayon touche un vaisseau (son UUID, sans propriétaire), puis un joueur d'un autre équipage, puis un bloc du monde. */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void scanHitsShipBlockAndPlayer(GameTestHelper helper) {
		Probe owner = player(helper, "camOwner");
		Rig rig = rig(helper, owner);
		wall(helper, 7);
		ShipEntity[] target = new ShipEntity[1];
		Probe[] stranger = new Probe[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				rig.camera(helper).setScanCharge(1000.0);
				target[0] = target(helper, new BlockPos(5, 3, 2));
				ScanResult result = hit(helper, scan(rig.camera(helper), 50.0, owner), "vaisseau");
				helper.assertValueEqual(result.kind(), ScanResult.Kind.SHIP, "vaisseau touché : " + describe(result));
				helper.assertValueEqual(result.target(), Optional.of(target[0].getUUID()), "UUID du vaisseau");
				helper.assertTrue(Math.abs(result.distance() - (5.0 - EYE.x)) < 0.05, "distance : " + describe(result));
				helper.assertValueEqual(result.relation(), ScanResult.UNOWNED, "vaisseau sans propriétaire");
				target[0].discard();
			})
			.thenIdle(1)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				stranger[0] = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(5, 3, 2), TestPlayers.uniqueName("camStranger"), false);
				ScanResult result = hit(helper, scan(rig.camera(helper), 50.0, owner), "joueur");
				helper.assertValueEqual(result.kind(), ScanResult.Kind.PLAYER, "joueur touché : " + describe(result));
				helper.assertValueEqual(result.target(), Optional.of(stranger[0].getUUID()), "UUID du joueur");
				helper.assertValueEqual(result.relation(), ScanResult.OTHER, "joueur d'un autre équipage");
				ConstructionTests.remove(helper, stranger[0]);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				try {
					ScanResult result = hit(helper, scan(rig.camera(helper), 50.0, owner), "bloc");
					helper.assertValueEqual(result.kind(), ScanResult.Kind.BLOCK, "mur touché : " + describe(result));
					helper.assertTrue(Math.abs(result.distance() - (7.0 - EYE.x)) < 0.05, "distance du mur : " + describe(result));
					helper.assertTrue(Math.abs(result.point().x - helper.absoluteVec(new Vec3(7.0, 0.0, 0.0)).x) < 0.05, "point sur la face du mur");
				} finally {
					cleanup(helper, List.of(owner), rig.ship());
				}
			})
			.thenSucceed();
	}

	/** Un mur entre la caméra et la cible arrête le rayon : ni le vaisseau ni le joueur derrière ne sont vus. */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void scanBlockedByWall(GameTestHelper helper) {
		Rig rig = rig(helper, null);
		for (int y = 2; y <= 5; y++) {
			for (int z = 1; z <= 4; z++) {
				helper.setBlock(new BlockPos(4, y, z), Blocks.STONE);
			}
		}
		ShipEntity[] target = new ShipEntity[1];
		Probe[] behind = new Probe[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				rig.camera(helper).setScanCharge(1000.0);
				target[0] = target(helper, new BlockPos(6, 3, 2));
				behind[0] = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(5, 3, 2), TestPlayers.uniqueName("camBehind"), false);
				ScanResult result = hit(helper, scan(rig.camera(helper), 50.0, null), "mur");
				try {
					helper.assertValueEqual(result.kind(), ScanResult.Kind.BLOCK, "mur touché d'abord : " + describe(result));
					helper.assertTrue(Math.abs(result.distance() - (4.0 - EYE.x)) < 0.05, "arrêté au mur : " + describe(result));
					helper.assertTrue(result.target().isEmpty(), "aucune cible derrière le mur");
				} finally {
					cleanup(helper, List.of(behind[0]), rig.ship(), target[0]);
				}
			})
			.thenSucceed();
	}

	/**
	 * Q2 : dans une tranche de l'espace (End), le rayon traverse les chunks non chargés comme du vide et balaie toute sa longueur ;
	 * dans l'overworld, le même rayon s'arrête à l'entrée du premier chunk non chargé et le dit.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 400)
	public void scanThroughUnloadedSpace(GameTestHelper helper) {
		ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
		helper.assertTrue(end != null, "le serveur de test a un End");
		BlockPos column = new BlockPos(-4000, 200, -4000);
		force(end, column, true);
		ShipEntity space = ShipEntity.create(end, rigStorage(), column);
		helper.assertTrue(end.addFreshEntity(space), "vaisseau ajouté dans la tranche");
		RemoteControlGameTests.charge(helper, space, BATTERY);
		Rig inSpace = new Rig(space, CAMERA_POS, REMOTE);
		Rig witness = rig(helper, new BlockPos(1, 40, 1), null, rigStorage());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(inSpace.camera(helper).isPowered() && witness.camera(helper).isPowered(),
				"caméras alimentées"))
			.thenExecute(() -> {
				try {
					inSpace.camera(helper).setScanCharge(2000.0);
					witness.camera(helper).setScanCharge(2000.0);
					ScanResult open = hit(helper, scan(inSpace.camera(helper), 600.0, null), "espace");
					helper.assertValueEqual(open.kind(), ScanResult.Kind.NONE, "rien dans le vide : " + describe(open));
					helper.assertTrue(!open.unloaded(), "zones non chargées traversées : " + describe(open));
					helper.assertTrue(Math.abs(open.distance() - 600.0) < 1.0e-6, "toute la longueur : " + describe(open));
					ScanResult stopped = hit(helper, scan(witness.camera(helper), 2000.0, null), "overworld");
					helper.assertValueEqual(stopped.kind(), ScanResult.Kind.NONE, "rien touché dans l'overworld : " + describe(stopped));
					helper.assertTrue(stopped.unloaded(), "arrêté à une zone non chargée : " + describe(stopped));
					helper.assertTrue(stopped.distance() < 2000.0 && stopped.range() == 2000.0, "arrêt avant le bout : " + describe(stopped));
				} finally {
					space.discard();
					force(end, column, false);
					cleanup(helper, List.of(), witness.ship());
				}
			})
			.thenSucceed();
	}

	/** Force (ou rend) les 3 × 3 chunks autour de {@code column} et les génère tout de suite (mise en place de test seulement). */
	static void force(ServerLevel level, BlockPos column, boolean force) {
		ChunkPos chunk = ChunkPos.containing(column);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				level.setChunkForced(chunk.x() + dx, chunk.z() + dz, force);
				if (force) {
					level.getChunk(chunk.x() + dx, chunk.z() + dz);
				}
			}
		}
	}

	/**
	 * Le rayon traverse la construction de la caméra : une case de son propre vaisseau devant la lentille, puis un vaisseau amarré par
	 * connecteur. Avant l'amarrage, ce second vaisseau est touché ; amarré, il est traversé et le mur derrière est touché.
	 */
	@GameTest(environment = CAMERA, maxTicks = 120)
	public void scanIgnoresOwnConstruction(GameTestHelper helper) {
		ShipBlockStorage storage = rigStorage();
		BlockPos ownBlock = CAMERA_POS.east();
		BlockPos connector = ownBlock.south();
		storage.setBlockState(ownBlock, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(connector, DockingTests.connector(Direction.EAST));
		Rig rig = rig(helper, new BlockPos(0, 2, 1), null, storage);
		// B : connecteur face à l'ouest contre celui de A, deux cases d'armure dans l'axe de la caméra.
		ShipBlockStorage docked = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(0, 0, -1),
			DockingTests.armor(), new BlockPos(1, 0, -1), DockingTests.armor());
		ShipEntity other = TopologyTests.spawn(helper, docked, new BlockPos(3, 3, 3));
		wall(helper, 6);
		double eyeX = 0 + CAMERA_POS.getX() + 0.5 + 0.55;
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				rig.camera(helper).setScanCharge(1000.0);
				ScanResult before = hit(helper, scan(rig.camera(helper), 50.0, null), "avant l'amarrage");
				helper.assertValueEqual(before.kind(), ScanResult.Kind.SHIP, "vaisseau voisin touché : " + describe(before));
				helper.assertValueEqual(before.target(), Optional.of(other.getUUID()), "le vaisseau voisin, pas le sien");
				DockingService docking = DockingTests.docking(helper);
				helper.assertValueEqual(docking.lockForTests(rig.ship(), connector, other, BlockPos.ZERO), DockingService.LockResult.LOCKED,
					"amarrage");
			})
			.thenIdle(2)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				try {
					ScanResult after = hit(helper, scan(rig.camera(helper), 50.0, null), "amarré");
					helper.assertValueEqual(after.kind(), ScanResult.Kind.BLOCK, "construction traversée, mur touché : " + describe(after));
					helper.assertTrue(Math.abs(after.distance() - (6.0 - eyeX)) < 0.1, "distance du mur : " + describe(after));
				} finally {
					cleanup(helper, List.of(), rig.ship(), other);
				}
			})
			.thenSucceed();
	}

	/**
	 * Plafonds : un balayage par caméra et par tick (le second est refusé sans rien consommer), {@value CameraScan#MAX_PER_TICK} par
	 * tick pour tout le serveur (le suivant est refusé) ; au tick suivant, la caméra refusée balaie.
	 */
	@GameTest(environment = CAMERA_CAP, maxTicks = 100)
	public void scanCapPerTick(GameTestHelper helper) {
		int count = CameraScan.MAX_PER_TICK + 1;
		// Deux étages de caméras (lentilles à l'est) contre une rangée de batteries : 5 + 4 caméras dans la zone de test.
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> places = new ArrayList<>();
		for (int z = 0; z < 5; z++) {
			storage.setBlockState(new BlockPos(0, 1, z), ModBlocks.BATTERY.defaultBlockState());
			places.add(new BlockPos(1, 1, z));
			if (places.size() < count) {
				places.add(new BlockPos(1, 2, z));
			}
		}
		for (BlockPos place : places) {
			Footprints.put(storage, ModBlocks.CAMERA, place, ShapeOrientation.EAST_UP);
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
		for (int z = 0; z < 5; z++) {
			RemoteControlGameTests.charge(helper, ship, new BlockPos(0, 1, z));
		}
		Rig rig = new Rig(ship, places.getFirst(), REMOTE);
		List<CameraBlockEntity> cameras = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> {
				cameras.clear();
				for (BlockPos place : places) {
					CameraBlockEntity camera = rig.camera(helper, place);
					helper.assertTrue(camera.isPowered(), "caméra " + place.toShortString() + " alimentée");
					cameras.add(camera);
				}
			})
			.thenExecute(() -> {
				for (CameraBlockEntity camera : cameras) {
					camera.setScanCharge(500.0);
				}
				helper.assertValueEqual(CameraScan.serverSlotsLeft(helper.getLevel().getServer()), CameraScan.MAX_PER_TICK, "aucun balayage ce tick");
				hit(helper, scan(cameras.get(0), 20.0, null), "premier");
				CameraScan.Outcome again = scan(cameras.get(0), 20.0, null);
				helper.assertTrue(!again.act() && again.refusal() == CameraScan.Refusal.CAMERA_BUSY, "second de la même caméra : " + again.refusal());
				helper.assertTrue(Math.abs(cameras.get(0).scanCharge() - 480.0) < 1.0e-6, "rien consommé par le refus : " + cameras.get(0).scanCharge());
				for (int i = 1; i < CameraScan.MAX_PER_TICK; i++) {
					hit(helper, scan(cameras.get(i), 20.0, null), "caméra " + i);
				}
				CameraBlockEntity last = cameras.get(count - 1);
				CameraScan.Outcome refused = scan(last, 20.0, null);
				helper.assertTrue(!refused.act() && refused.refusal() == CameraScan.Refusal.SERVER_BUSY, "plafond du serveur : " + refused.refusal());
				helper.assertValueEqual(last.scanCharge(), 500.0, "charge intacte");
				helper.assertValueEqual(CameraScan.serverSlotsLeft(helper.getLevel().getServer()), 0, "plafond atteint");
			})
			.thenExecuteAfter(1, () -> {
				try {
					hit(helper, scan(cameras.get(count - 1), 20.0, null), "tick suivant");
				} finally {
					cleanup(helper, List.of(), ship);
				}
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau des places du plafond : deux batteries chargées, quatre caméras devant elles (deux étages, lentilles à l'est, nommées
	 * « C0 » à « C3 »), un bloc programmable au-dessus de la première batterie ; de propriétaire {@code owner}.
	 */
	static ShipEntity slotShip(GameTestHelper helper, BlockPos origin, UUID owner, String ownerName) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int z = 0; z < 2; z++) {
			storage.setBlockState(new BlockPos(0, 1, z), ModBlocks.BATTERY.defaultBlockState());
			Footprints.put(storage, ModBlocks.CAMERA, new BlockPos(1, 1, z), ShapeOrientation.EAST_UP);
			Footprints.put(storage, ModBlocks.CAMERA, new BlockPos(1, 2, z), ShapeOrientation.EAST_UP);
		}
		storage.setBlockState(SLOT_PROGRAM, ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(owner, ownerName);
		for (int z = 0; z < 2; z++) {
			RemoteControlGameTests.charge(helper, ship, new BlockPos(0, 1, z));
		}
		return ship;
	}

	static final BlockPos SLOT_PROGRAM = new BlockPos(0, 2, 0);

	/** Les quatre caméras d'un {@link #slotShip}, dans l'ordre de leurs noms ; nommées au premier appel. */
	static List<CameraBlockEntity> slotCameras(GameTestHelper helper, ShipEntity ship) {
		List<CameraBlockEntity> cameras = new ArrayList<>();
		for (int z = 0; z < 2; z++) {
			for (int y = 1; y <= 2; y++) {
				CameraBlockEntity camera = TopologyTests.hosted(helper, ship, new BlockPos(1, y, z), CameraBlockEntity.class);
				camera.setCustomName("C" + cameras.size());
				cameras.add(camera);
			}
		}
		return cameras;
	}

	/** Action {@code scan} de 20 m sur {@code camera}, par l'auteur {@code agent} (chemin réel : droits, refus du moment, action). */
	static ActionService.Result actScan(CameraBlockEntity camera, Agent agent) {
		return ActionService.perform(camera.gridContext(), agent, new ActionSlot(new ActionTarget.BlockRef(camera.blockId()), CameraActions.SCAN,
			new ActionArg.Num(20.0)));
	}

	/**
	 * Revue du lot 8, I-1 : les places du plafond sont partagées. Les automatismes (ici la batterie de chaque vaisseau, qui agit pour
	 * son propriétaire) en prennent au plus {@value CameraScan#MAX_AUTOMATED_PER_OWNER} par propriétaire et
	 * {@value CameraScan#MAX_AUTOMATED_PER_TICK} en tout : deux propriétaires ont chacun leur part, un troisième est refusé (refus du
	 * moment et {@code SERVER_BUSY}, charge intacte) ; un joueur prend les places restantes, jusqu'au plafond
	 * ({@value CameraScan#MAX_PER_TICK}) ; au tick suivant, tout est rendu, et le troisième, refusé faute de place, a une place gardée
	 * même si les deux autres redemandent d'abord leur part entière (tourniquet, revue finale, M-1).
	 */
	@GameTest(environment = CAMERA_SLOTS, maxTicks = 100)
	public void scanSlotsSharedWithAutomations(GameTestHelper helper) {
		Probe player = player(helper, "camSlots");
		List<ShipEntity> ships = List.of(slotShip(helper, new BlockPos(1, 2, 0), UUID.randomUUID(), "slots-a"),
			slotShip(helper, new BlockPos(1, 2, 3), UUID.randomUUID(), "slots-b"), slotShip(helper, new BlockPos(1, 5, 0), UUID.randomUUID(), "slots-c"));
		TestCleanups.always(helper, () -> cleanup(helper, List.of(player), ships.toArray(ShipEntity[]::new)));
		List<List<CameraBlockEntity>> cameras = new ArrayList<>();
		List<Agent> agents = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> {
				cameras.clear();
				agents.clear();
				for (ShipEntity ship : ships) {
					List<CameraBlockEntity> own = slotCameras(helper, ship);
					for (CameraBlockEntity camera : own) {
						waitPowered(helper, camera);
					}
					cameras.add(own);
					agents.add(new Agent.BlockAgent(TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class)));
				}
			})
			.thenExecute(() -> {
				MinecraftServer server = helper.getLevel().getServer();
				for (List<CameraBlockEntity> own : cameras) {
					for (CameraBlockEntity camera : own) {
						camera.setScanCharge(500.0);
					}
				}
				helper.assertValueEqual(CameraScan.serverSlotsLeft(server), CameraScan.MAX_PER_TICK, "aucun balayage ce tick");
				helper.assertValueEqual(CameraScan.automatedSlotsLeft(server, ships.getFirst().owner()), CameraScan.MAX_AUTOMATED_PER_OWNER,
					"part d'un propriétaire");
				// Deux propriétaires d'automatismes : chacun sa part, la suivante refusée.
				for (int s = 0; s < 2; s++) {
					List<CameraBlockEntity> own = cameras.get(s);
					for (int i = 0; i < CameraScan.MAX_AUTOMATED_PER_OWNER; i++) {
						helper.assertValueEqual(actScan(own.get(i), agents.get(s)), ActionService.Result.OK, "automatisme " + s + ", caméra " + i);
						helper.assertValueEqual(own.get(i).lastScanTick(), helper.getLevel().getGameTime(), "balayage fait " + s + "/" + i);
					}
					CameraBlockEntity extra = own.get(CameraScan.MAX_AUTOMATED_PER_OWNER);
					helper.assertTrue(extra.refuses(CameraActions.SCAN, agents.get(s)), "part du propriétaire " + s + " prise : refus du moment");
					helper.assertValueEqual(actScan(extra, agents.get(s)), ActionService.Result.REFUSED, "au-delà de la part du propriétaire " + s);
					helper.assertValueEqual(extra.scanCharge(), 500.0, "charge intacte " + s);
				}
				// Part des automatismes prise : un troisième propriétaire est refusé, au refus du moment comme au balayage.
				CameraBlockEntity third = cameras.get(2).getFirst();
				helper.assertValueEqual(CameraScan.automatedSlotsLeft(server, ships.get(2).owner()), 0, "part des automatismes prise");
				helper.assertTrue(third.refuses(CameraActions.SCAN, agents.get(2)), "troisième propriétaire : refus du moment");
				helper.assertValueEqual(actScan(third, agents.get(2)), ActionService.Result.REFUSED, "troisième propriétaire");
				CameraScan.Outcome busy = CameraScan.scanAutomated(third, 20.0, ships.get(2).owner());
				helper.assertTrue(!busy.act() && busy.refusal() == CameraScan.Refusal.SERVER_BUSY, "automatisme refusé : " + busy.refusal());
				helper.assertValueEqual(third.scanCharge(), 500.0, "charge intacte du troisième");
				// Le joueur : les places restantes, jusqu'au plafond.
				helper.assertValueEqual(CameraScan.serverSlotsLeft(server), CameraScan.MAX_PER_TICK - CameraScan.MAX_AUTOMATED_PER_TICK,
					"places laissées aux joueurs");
				helper.assertTrue(!third.refuses(CameraActions.SCAN, new Agent.PlayerAgent(player)), "joueur : accepté");
				List<CameraBlockEntity> free = List.of(cameras.get(0).get(2), cameras.get(1).get(2), cameras.get(2).get(0), cameras.get(2).get(1));
				for (int i = 0; i < free.size(); i++) {
					hit(helper, scan(free.get(i), 20.0, player), "joueur, place " + i);
				}
				CameraScan.Outcome full = scan(cameras.get(0).get(3), 20.0, player);
				helper.assertTrue(!full.act() && full.refusal() == CameraScan.Refusal.SERVER_BUSY, "plafond du serveur : " + full.refusal());
				helper.assertValueEqual(CameraScan.serverSlotsLeft(server), 0, "plafond atteint");
			})
			.thenExecuteAfter(1, () -> {
				// Tick suivant : la part des automatismes est rendue. Revue finale, M-1 : le troisième propriétaire, refusé faute de place,
				// est prioritaire (tourniquet) ; même si les deux premiers redemandent d'abord leur part entière, une place lui est gardée.
				MinecraftServer server = helper.getLevel().getServer();
				helper.assertValueEqual(CameraScan.automatedSlotsLeft(server, ships.getFirst().owner()), CameraScan.MAX_AUTOMATED_PER_OWNER,
					"tick suivant : part entière du premier");
				helper.assertValueEqual(actScan(cameras.get(0).get(0), agents.get(0)), ActionService.Result.OK, "tick suivant, premier 0");
				helper.assertValueEqual(actScan(cameras.get(0).get(1), agents.get(0)), ActionService.Result.OK, "tick suivant, premier 1");
				helper.assertValueEqual(actScan(cameras.get(1).get(0), agents.get(1)), ActionService.Result.OK, "tick suivant, deuxième 0");
				helper.assertValueEqual(CameraScan.automatedSlotsLeft(server, ships.get(1).owner()), 0, "place gardée au troisième");
				helper.assertTrue(cameras.get(1).get(1).refuses(CameraActions.SCAN, agents.get(1)), "deuxième : la place du troisième est gardée");
				helper.assertValueEqual(actScan(cameras.get(1).get(1), agents.get(1)), ActionService.Result.REFUSED, "deuxième, au-delà");
				helper.assertValueEqual(actScan(cameras.get(2).getFirst(), agents.get(2)), ActionService.Result.OK, "tick suivant : troisième");
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 8, I-1 : deux propriétaires font balayer huit caméras par des programmes lancés à chaque tick ; un autre joueur,
	 * assis au poste de son banc, verrouille quand même. Le verrouillage est envoyé comme un paquet du joueur : traité entre deux ticks,
	 * après le passage des programmes du tick (fin du tick serveur), dont les automatismes ont alors pris toute leur part.
	 */
	@GameTest(environment = CAMERA_SLOTS_GS, maxTicks = 200)
	public void programmedCamerasLeavePlayerLock(GameTestHelper helper) {
		Probe player = player(helper, "camSlotsGs");
		Rig rig = rig(helper, player);
		ShipEntity target = target(helper, new BlockPos(5, 3, 2));
		List<ShipEntity> ships = List.of(slotShip(helper, new BlockPos(1, 2, 5), UUID.randomUUID(), "slots-gs-a"),
			slotShip(helper, new BlockPos(1, 5, 5), UUID.randomUUID(), "slots-gs-b"));
		List<ShipEntity> all = new ArrayList<>(ships);
		all.add(rig.ship());
		all.add(target);
		TestCleanups.always(helper, () -> cleanup(helper, List.of(player), all.toArray(ShipEntity[]::new)));
		List<CameraBlockEntity> cameras = new ArrayList<>();
		List<ProgrammableBlockEntity> programs = new ArrayList<>();
		int[] slotsBefore = {-1};
		boolean[] locked = new boolean[2];
		helper.startSequence()
			.thenWaitUntil(() -> {
				cameras.clear();
				programs.clear();
				waitPowered(helper, rig.camera(helper));
				for (ShipEntity ship : ships) {
					for (CameraBlockEntity camera : slotCameras(helper, ship)) {
						waitPowered(helper, camera);
						cameras.add(camera);
					}
					ProgrammableBlockEntity program = TopologyTests.hosted(helper, ship, SLOT_PROGRAM, ProgrammableBlockEntity.class);
					helper.assertTrue(program.isPowered(), "programme alimenté");
					programs.add(program);
				}
			})
			.thenExecute(() -> {
				for (ProgrammableBlockEntity program : programs) {
					var error = program.setSource("""
						act(block("C0"), "scan", 20)
						act(block("C1"), "scan", 20)
						act(block("C2"), "scan", 20)
						act(block("C3"), "scan", 20)
						""");
					helper.assertTrue(error == null, "programme refusé : " + error);
					program.setFrequency(ProgrammableBlockEntity.Frequency.TICK_1);
				}
				helper.onEachTick(() -> {
					for (CameraBlockEntity camera : cameras) {
						camera.setScanCharge(2000.0);
					}
				});
				rig.camera(helper).setScanCharge(2000.0);
				helper.assertValueEqual(rig.ship().trySeat(player, SEAT), InteractionResult.SUCCESS, "assis au poste");
				helper.assertTrue(request(player, CameraViewRequestPayload.Op.NEXT), "caméra du banc");
				helper.assertTrue(rig.ref().equals(CameraViews.cameraOf(player)), "vue sur la caméra du banc");
			})
			.thenWaitUntil(() -> {
				for (ProgrammableBlockEntity program : programs) {
					helper.assertTrue(program.runs() >= 3, "programmes lancés");
					helper.assertTrue(program.error() == null, "erreur d'un programme : " + program.error());
				}
			})
			.thenExecute(() -> {
				MinecraftServer server = helper.getLevel().getServer();
				// Paquet du joueur : traité entre deux ticks, avec le compteur du tick qui vient de finir.
				server.schedule(server.wrapRunnable(() -> {
					slotsBefore[0] = CameraScan.serverSlotsLeft(server);
					locked[0] = request(player, CameraViewRequestPayload.Op.LOCK);
					locked[1] = true;
				}));
			})
			.thenWaitUntil(() -> helper.assertTrue(locked[1], "verrouillage traité"))
			.thenExecute(() -> {
				for (ProgrammableBlockEntity program : programs) {
					program.setFrequency(ProgrammableBlockEntity.Frequency.NONE);
				}
				helper.assertValueEqual(slotsBefore[0], CameraScan.MAX_PER_TICK - CameraScan.MAX_AUTOMATED_PER_TICK,
					"places libres avant le verrouillage (les programmes du tick ont pris leur part)");
				helper.assertTrue(locked[0], "verrouillage accepté");
				TargetLock lock = rig.camera(helper).rawLock();
				helper.assertTrue(lock != null && lock.ship().equals(Optional.of(target.getUUID())), "cible verrouillée : " + lock);
			})
			.thenSucceed();
	}

	// --- Verrouillage ------------------------------------------------------------------------------------------------

	/**
	 * Assis au poste du banc, le joueur ouvre la caméra et verrouille un vaisseau : la cible est notée sur la caméra et copiée dans les
	 * deux commandes à distance de la construction (la plus proche d'abord) ; une commande d'un vaisseau qui n'est pas de la
	 * construction ne reçoit rien.
	 */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void lockCopiesTargetToRemoteControls(GameTestHelper helper) {
		Probe owner = player(helper, "camLock");
		ShipBlockStorage storage = rigStorage();
		BlockPos secondRemote = REMOTE.south();
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, secondRemote, ShapeOrientation.EAST_UP);
		Rig rig = rig(helper, ORIGIN, owner, storage);
		ShipEntity target = target(helper, new BlockPos(5, 3, 2));
		Rig stranger = rig(helper, new BlockPos(1, 2, 6), owner, rigStorage());
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitPowered(helper, stranger.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				rig.camera(helper).setScanCharge(2000.0);
				helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
				helper.assertTrue(enter(owner, rig.ref()), "vue ouverte");
				helper.assertTrue(CameraViews.isViewing(owner) && rig.ref().equals(CameraViews.cameraOf(owner)), "caméra du banc");
				helper.assertValueEqual(CameraViews.originOf(owner), CameraViews.Origin.SEAT, "ouverte depuis le poste");
				helper.assertTrue(RemoteView.anchorOf(owner, ViewAnchor.Kind.LOCAL_CAMERA) instanceof ViewAnchor.Camera camera
					&& camera.ship() == rig.ship() && camera.pos().equals(CAMERA_POS), "suivi des chunks centré sur la caméra");
				owner.clearMessages();
				helper.assertTrue(request(owner, CameraViewRequestPayload.Op.LOCK), "verrouillage");
				TargetLock lock = rig.camera(helper).rawLock();
				helper.assertTrue(lock != null && lock.kind() == TargetLock.Kind.SHIP && lock.ship().equals(Optional.of(target.getUUID())),
					"verrou de la caméra : " + lock);
				for (BlockPos local : List.of(REMOTE, secondRemote)) {
					TargetLock copy = TopologyTests.hosted(helper, rig.ship(), local, RemoteControlBlockEntity.class).rawTargetLock();
					helper.assertTrue(copy != null && copy.sameTarget(lock), "copié dans la commande " + local.toShortString() + " : " + copy);
				}
				helper.assertTrue(stranger.remote(helper).rawTargetLock() == null, "commande hors de la construction : rien");
				RemoteControlGameTests.assertTold(helper, owner, "message.spacecraft.camera.lock.locked", "verrou annoncé");
			})
			.thenExecuteAfter(1, () -> {
				try {
					// Vue sans siège : levé, la vue finit au tick suivant.
					owner.stopRiding();
				} catch (RuntimeException e) {
					cleanup(helper, List.of(owner), rig.ship(), target, stranger.ship());
					throw e;
				}
			})
			.thenExecuteAfter(2, () -> {
				try {
					helper.assertTrue(!CameraViews.isViewing(owner), "levé : vue finie");
					helper.assertTrue(RemoteView.anchorOf(owner, ViewAnchor.Kind.LOCAL_CAMERA) == null, "suivi rendu au corps");
					RemoteControlGameTests.assertTold(helper, owner, CameraViewEnd.ORIGIN_LOST.messageKey(), "fin annoncée");
				} finally {
					cleanup(helper, List.of(owner), rig.ship(), target, stranger.ship());
				}
			})
			.thenSucceed();
	}

	/** Une station (grille du monde) verrouillée donne un point fixe : le point touché, copié dans la commande à distance. */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void lockOnStationGivesFixedPoint(GameTestHelper helper) {
		Probe owner = player(helper, "camStation");
		Rig rig = rig(helper, owner);
		for (int y = 2; y <= 5; y++) {
			for (int z = 1; z <= 4; z++) {
				helper.setBlock(new BlockPos(5, y, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				try {
					rig.camera(helper).setScanCharge(2000.0);
					helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.NEXT), "première caméra");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.LOCK), "verrouillage");
					TargetLock lock = rig.camera(helper).rawLock();
					helper.assertTrue(lock != null && lock.kind() == TargetLock.Kind.POINT && lock.ship().isEmpty(), "point fixe : " + lock);
					Vec3 face = helper.absoluteVec(new Vec3(5.0, EYE.y, EYE.z));
					helper.assertTrue(lock.point().distanceTo(face) < 0.05, "point touché " + lock.point() + ", attendu " + face);
					TargetLock copy = rig.remote(helper).rawTargetLock();
					helper.assertTrue(copy != null && copy.sameTarget(lock), "copié dans la commande : " + copy);
				} finally {
					cleanup(helper, List.of(owner), rig.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Durée du verrou : un verrou qui arrive à son terme est oublié (caméra et commande) ; un balayage qui touche la cible le prolonge
	 * de 60 s ; un vaisseau verrouillé retiré fait perdre le verrou ; au-delà de 2 km de celui qui le tient, il ne vaut plus.
	 */
	@GameTest(environment = CAMERA, maxTicks = 200)
	public void lockExpires(GameTestHelper helper) {
		Rig rig = rig(helper, null);
		ShipEntity target = target(helper, new BlockPos(5, 3, 2));
		ServerLevel level = helper.getLevel();
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				long now = level.getGameTime();
				// Verrou d'un point qui expire dans 5 ticks, et un verrou du vaisseau cible qui expire aussi dans 5 ticks.
				TargetLock point = TargetLock.point(helper.absoluteVec(new Vec3(5.0, 6.5, 6.5)), level.dimension(),
					now + 5 - TargetLock.DURATION_TICKS);
				rig.remote(helper).setTargetLock(point);
				TargetLock ship = TargetLock.ship(target.getUUID(), target.getWorldBounds().getCenter(), level.dimension(),
					now + 5 - TargetLock.DURATION_TICKS);
				rig.camera(helper).setLock(ship);
				rig.camera(helper).setScanCharge(1000.0);
				helper.assertTrue(rig.camera(helper).lock(level, now) != null, "verrou valide avant son terme");
				// Le balayage touche le vaisseau verrouillé : prolongé de 60 s.
				hit(helper, scan(rig.camera(helper), 50.0, null), "balayage de la cible");
				TargetLock refreshed = rig.camera(helper).rawLock();
				helper.assertTrue(refreshed != null && refreshed.ticksLeft(now) == TargetLock.DURATION_TICKS, "prolongé : " + refreshed);
				helper.assertTrue(rig.remote(helper).rawTargetLock() == point, "le point n'est pas touché : pas prolongé");
				TargetLock far = TargetLock.point(Vec3.ZERO, level.dimension(), now);
				helper.assertTrue(!far.check(level, new Vec3(TargetLock.MAX_DISTANCE + 10.0, 0.0, 0.0), now).valid(), "à plus de 2 km : perdu");
				helper.assertTrue(far.check(level, new Vec3(TargetLock.MAX_DISTANCE - 10.0, 0.0, 0.0), now).valid(), "à moins de 2 km : gardé");
			})
			// Contrôle de la commande toutes les 20 ticks.
			.thenWaitUntil(() -> helper.assertTrue(rig.remote(helper).rawTargetLock() == null, "point expiré oublié par la commande"))
			.thenExecute(() -> {
				helper.assertTrue(rig.camera(helper).lock(level, level.getGameTime()) != null, "verrou prolongé encore valide");
				target.discard();
				helper.assertTrue(rig.camera(helper).lock(level, level.getGameTime()) == null, "vaisseau retiré : verrou perdu");
				helper.assertTrue(rig.camera(helper).rawLock() == null, "oublié par la caméra");
			})
			.thenExecute(() -> cleanup(helper, List.of(), rig.ship()))
			.thenSucceed();
	}

	// --- Vues et caméra éteinte --------------------------------------------------------------------------------------

	/**
	 * Caméra éteinte : vue refusée, balayage refusé ; une vue ouverte finit quand la caméra s'éteint. Debout, ou assis à un autre poste,
	 * une caméra d'une construction sans antenne n'est pas liée (lot 6B : refus « aucune antenne ne vous atteint »).
	 */
	@GameTest(environment = CAMERA, maxTicks = 120)
	public void cameraOffRefusesViewAndScan(GameTestHelper helper) {
		Probe owner = player(helper, "camOff");
		Rig rig = rig(helper, owner);
		Rig elsewhere = rig(helper, new BlockPos(1, 2, 6), owner, rigStorage());
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitPowered(helper, elsewhere.camera(helper));
			})
			.thenExecute(() -> {
				helper.assertTrue(!enter(owner, rig.ref()), "debout : pas de vue");
				RemoteControlGameTests.assertTold(helper, owner, CameraViews.Refusal.NO_LINK.messageKey(), "refus debout, sans antenne");
				helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
				helper.assertTrue(!enter(owner, elsewhere.ref()), "caméra d'un autre vaisseau refusée");
				RemoteControlGameTests.assertTold(helper, owner, CameraViews.Refusal.NO_LINK.messageKey(), "refus hors construction, sans antenne");
				helper.assertTrue(enter(owner, rig.ref()), "vue ouverte");
				rig.camera(helper).setEnabled(false);
			})
			.thenWaitUntil(() -> helper.assertTrue(!CameraViews.isViewing(owner), "caméra éteinte : vue finie"))
			.thenExecute(() -> {
				try {
					RemoteControlGameTests.assertTold(helper, owner, CameraViewEnd.CAMERA_OFF.messageKey(), "fin annoncée");
					helper.assertTrue(!enter(owner, rig.ref()), "caméra éteinte : vue refusée");
					RemoteControlGameTests.assertTold(helper, owner, CameraViews.Refusal.OFF.messageKey(), "refus annoncé");
					rig.camera(helper).setScanCharge(1000.0);
					CameraScan.Outcome refused = scan(rig.camera(helper), 50.0, owner);
					helper.assertTrue(!refused.act() && refused.refusal() == CameraScan.Refusal.OFF, "balayage refusé : " + refused.refusal());
					helper.assertValueEqual(rig.camera(helper).scanCharge(), 1000.0, "rien consommé");
				} finally {
					cleanup(helper, List.of(owner), rig.ship(), elsewhere.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Parcours : deux caméras nommées « B » et « A » ; NEXT ouvre « A », puis « B », puis revient à la vue normale ; PREV ouvre la
	 * dernière ; EXIT ferme. L'action de barre {@code view} ouvre la caméra visée.
	 */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void viewCyclesThroughCamerasByName(GameTestHelper helper) {
		Probe owner = player(helper, "camCycle");
		ShipBlockStorage storage = rigStorage();
		BlockPos second = CAMERA_POS.above();
		storage.setBlockState(BATTERY.above(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		Footprints.put(storage, ModBlocks.CAMERA, second, ShapeOrientation.EAST_UP);
		Rig rig = rig(helper, ORIGIN, owner, storage);
		CameraRef a = new CameraRef.Ship(rig.ship().getUUID(), second);
		CameraRef b = rig.ref();
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitPowered(helper, rig.camera(helper, second));
			})
			.thenExecute(() -> {
				try {
					rig.camera(helper).setCustomName("B");
					rig.camera(helper, second).setCustomName("A");
					helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.NEXT), "suivante");
					helper.assertValueEqual(CameraViews.cameraOf(owner), a, "« A » d'abord (ordre des noms)");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.NEXT), "suivante");
					helper.assertValueEqual(CameraViews.cameraOf(owner), b, "puis « B »");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.NEXT), "après la dernière");
					helper.assertTrue(!CameraViews.isViewing(owner), "retour à la vue normale");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.PREV), "précédente sans vue");
					helper.assertValueEqual(CameraViews.cameraOf(owner), b, "la dernière");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.EXIT), "sortie");
					helper.assertTrue(!CameraViews.isViewing(owner) && RemoteView.anchorOf(owner, ViewAnchor.Kind.LOCAL_CAMERA) == null,
						"sortie : vue et suivi rendus");
					var action = com.spacecraft.logic.BlockActions.find(com.spacecraft.registry.ModBlockEntities.CAMERA, "view");
					helper.assertTrue(action != null && com.spacecraft.logic.BlockActions.isPlayerOnly(com.spacecraft.registry.ModBlockEntities.CAMERA,
						"view"), "action « view » réservée aux joueurs");
					helper.assertTrue(action.exec().execute(new com.spacecraft.logic.ActionCall(rig.camera(helper, second).gridContext(),
						rig.camera(helper, second), com.spacecraft.logic.ActionArg.NONE, new com.spacecraft.logic.Agent.PlayerAgent(owner))),
						"action « view »");
					helper.assertValueEqual(CameraViews.cameraOf(owner), a, "caméra de l'action");
				} finally {
					cleanup(helper, List.of(owner), rig.ship());
				}
			})
			.thenSucceed();
	}

	// --- Revue du lot 6 ------------------------------------------------------------------------------------------------

	/**
	 * I-1 : pourquoi rien n'est verrouillé. Banc haut dans l'overworld (aucun bloc sur l'axe) : sur 2 km, le rayon s'arrête au premier
	 * chunk non chargé (« zone non chargée à N m », N la distance d'arrêt) ; un cochon devant la lentille (« Cochon à N m, non
	 * verrouillable ») ; sur 4 m sans rien, « rien sur 4 m », seulement parce que le rayon est allé au bout.
	 */
	@GameTest(environment = CAMERA, maxTicks = 120)
	public void lockSaysWhyNothingWasLocked(GameTestHelper helper) {
		Probe owner = player(helper, "camWhy");
		BlockPos origin = new BlockPos(1, 40, 1);
		Rig rig = rig(helper, origin, owner, rigStorage());
		Vec3 eye = new Vec3(origin.getX() + CAMERA_POS.getX() + 0.5 + 0.55, origin.getY() + CAMERA_POS.getY() + 0.5,
			origin.getZ() + CAMERA_POS.getZ() + 0.5);
		Entity[] pig = new Entity[1];
		// Même en cas d'échec : un pilote resté assis fait tourner son vaisseau pendant le gel du serveur d'un autre test.
		TestCleanups.always(helper, () -> {
			if (pig[0] != null && !pig[0].isRemoved()) {
				pig[0].discard();
			}
			cleanup(helper, List.of(owner), rig.ship());
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
				helper.assertTrue(enter(owner, rig.ref()), "vue ouverte");
				owner.clearMessages();
				rig.camera(helper).setScanCharge(2000.0);
				CameraViews.LockOutcome outcome = CameraViews.lock(owner);
				helper.assertTrue(outcome.act() && outcome.lock() == null, "balayage sans verrou : " + outcome);
				Object[] args = RemoteControlGameTests.chatArgs(owner, "message.spacecraft.camera.lock.unloaded");
				helper.assertTrue(args != null && args.length == 1 && args[0] instanceof Number stop && stop.longValue() > 0L
					&& stop.longValue() < 2000L, "zone non chargée, à la distance d'arrêt : " + owner.messages);
				helper.assertTrue(!owner.told("message.spacecraft.camera.lock.nothing"), "pas « rien sur 2000 m » : " + owner.messages);
				RemoteControlGameTests.assertTold(helper, owner, "message.spacecraft.camera.lock.unloaded", "zone non chargée annoncée");
				Pig spawned = helper.spawnWithNoFreeWill(EntityTypes.PIG, new Vec3(eye.x + 3.0, eye.y - 0.4, eye.z));
				spawned.setNoGravity(true);
				pig[0] = spawned;
			})
			.thenIdle(1)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				rig.camera(helper).setScanCharge(2000.0);
				CameraViews.LockOutcome outcome = CameraViews.lock(owner);
				helper.assertTrue(outcome.act() && outcome.lock() == null, "créature : pas de verrou : " + outcome);
				Object[] args = RemoteControlGameTests.chatArgs(owner, "message.spacecraft.camera.lock.unlockable");
				helper.assertTrue(args != null && args.length == 2 && args[0] instanceof Component name
					&& name.getContents() instanceof TranslatableContents contents && contents.getKey().equals(EntityTypes.PIG.getDescriptionId())
					&& args[1] instanceof Number at && at.longValue() >= 2L && at.longValue() <= 3L, "cochon à 3 m, non verrouillable : " + owner.messages);
				RemoteControlGameTests.assertTold(helper, owner, "message.spacecraft.camera.lock.unlockable", "créature annoncée");
				pig[0].discard();
			})
			.thenIdle(1)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				rig.camera(helper).setScanCharge(4.0);
				CameraViews.LockOutcome outcome = CameraViews.lock(owner);
				helper.assertTrue(outcome.act() && outcome.lock() == null, "rien : pas de verrou : " + outcome);
				Object[] args = RemoteControlGameTests.chatArgs(owner, "message.spacecraft.camera.lock.nothing");
				helper.assertTrue(args != null && args.length == 1 && args[0] instanceof Number range && range.longValue() == 4L,
					"rien sur 4 m : " + owner.messages);
				RemoteControlGameTests.assertTold(helper, owner, "message.spacecraft.camera.lock.nothing", "rien annoncé");
			})
			.thenSucceed();
	}

	/**
	 * Audit de sécurité de la 0.3.0, fiche 85 : la caméra ne dit pas qui elle voit. Un joueur hors de l'équipage est « un joueur », sans son
	 * nom ; invisible, le balayage le traverse : ni message, ni résultat pour un programme. Un équipier est nommé, invisible compris (il se
	 * voit déjà en jeu), et une créature invisible n'est pas concernée.
	 */
	@GameTest(environment = CAMERA, maxTicks = 120)
	public void strangersAreNeitherNamedNorSeenThroughInvisibility(GameTestHelper helper) {
		Probe owner = player(helper, "camAnon");
		Probe seen = player(helper, "camSeen");
		// Plus haut que le banc de lockSaysWhyNothingWasLocked, dont le rayon de 2 km suit la même rangée de tests.
		BlockPos origin = new BlockPos(1, 50, 1);
		Rig rig = rig(helper, origin, owner, rigStorage());
		Vec3 ahead = helper.absoluteVec(new Vec3(origin.getX() + CAMERA_POS.getX() + 4.05, origin.getY() + CAMERA_POS.getY() - 0.6,
			origin.getZ() + CAMERA_POS.getZ() + 0.5));
		PlayerTeam team = helper.getLevel().getScoreboard().addPlayerTeam(TestPlayers.uniqueName("cam"));
		TestCleanups.always(helper, () -> {
			helper.getLevel().getScoreboard().removePlayerTeam(team);
			cleanup(helper, List.of(owner, seen), rig.ship());
		});
		String unlockable = "message.spacecraft.camera.lock.unlockable";
		String name = seen.getScoreboardName();
		seen.setNoGravity(true);
		seen.snapTo(ahead.x, ahead.y, ahead.z, 0.0F, 0.0F);
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
				helper.assertTrue(enter(owner, rig.ref()), "vue ouverte");
				ScanResult result = lockAhead(helper, rig, owner);
				helper.assertValueEqual(result.kind(), ScanResult.Kind.PLAYER, "joueur visible balayé");
				Object[] args = RemoteControlGameTests.chatArgs(owner, unlockable);
				helper.assertTrue(args != null && args[0] instanceof Component shown && shown.getContents() instanceof TranslatableContents contents
					&& contents.getKey().equals("message.spacecraft.camera.lock.player"), "« un joueur » : " + owner.messages);
				helper.assertFalse(owner.messages.toString().contains(name), "nom d'un joueur hors équipage montré : " + owner.messages);
				seen.setInvisible(true);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				ScanResult result = lockAhead(helper, rig, owner);
				helper.assertTrue(result.kind() != ScanResult.Kind.PLAYER, "joueur invisible balayé : " + result);
				helper.assertTrue(RemoteControlGameTests.chatArgs(owner, unlockable) == null, "joueur invisible annoncé : " + owner.messages);
				helper.assertFalse(owner.messages.toString().contains(name), "nom d'un joueur invisible montré : " + owner.messages);
				for (String member : List.of(owner.getScoreboardName(), name)) {
					helper.getLevel().getScoreboard().addPlayerToTeam(member, team);
				}
			})
			.thenIdle(1)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				ScanResult result = lockAhead(helper, rig, owner);
				helper.assertValueEqual(result.kind(), ScanResult.Kind.PLAYER, "équipier invisible balayé");
				Object[] args = RemoteControlGameTests.chatArgs(owner, unlockable);
				helper.assertTrue(args != null && args[0] instanceof Component shown && shown.getString().contains(name), "équipier nommé : " + owner.messages);
			})
			.thenSucceed();
	}

	/** Balayage de verrouillage sur 8 m, messages remis à zéro ; le résultat noté sur la caméra, que lisent aussi les programmes. */
	private static ScanResult lockAhead(GameTestHelper helper, Rig rig, Probe owner) {
		owner.clearMessages();
		rig.camera(helper).setScanCharge(8.0);
		CameraViews.LockOutcome outcome = CameraViews.lock(owner);
		helper.assertTrue(outcome.act() && outcome.lock() == null, "balayage sans verrou : " + outcome);
		ScanResult result = rig.camera(helper).lastScan();
		helper.assertTrue(result != null, "résultat noté");
		return result;
	}

	/**
	 * M-5 et décision de la revue du lot 6 : un vaisseau d'un autre équipage amarré au banc arrête le rayon (seules les grilles du même
	 * équipage sont traversées). Verrouillé, il n'est nommé ni dans le chat (« vaisseau ») ni au HUD (nom vide : « Vaisseau ») ; sa
	 * commande à distance ne reçoit pas le verrou (I-4 : {@code controls = 0}, le banc n'en a pas).
	 */
	@GameTest(environment = CAMERA, maxTicks = 120)
	public void foreignDockedShipStopsTheRayAndStaysUnnamed(GameTestHelper helper) {
		Probe owner = player(helper, "camForeign");
		Probe stranger = player(helper, "camStranger");
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BATTERY, ModBlocks.BATTERY.defaultBlockState());
		Footprints.put(storage, ModBlocks.CAMERA, CAMERA_POS, ShapeOrientation.EAST_UP);
		storage.setBlockState(SEAT, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		BlockPos ownBlock = CAMERA_POS.east();
		BlockPos connector = ownBlock.south();
		storage.setBlockState(ownBlock, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(connector, DockingTests.connector(Direction.EAST));
		Rig rig = rig(helper, new BlockPos(0, 2, 1), owner, storage);
		// Vaisseau de l'étranger : connecteur contre celui du banc, deux cases d'armure dans l'axe, une commande à distance.
		ShipBlockStorage docked = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(0, 0, -1),
			DockingTests.armor(), new BlockPos(1, 0, -1), DockingTests.armor());
		BlockPos foreignRemote = new BlockPos(1, 0, 0);
		Footprints.put(docked, ModBlocks.REMOTE_CONTROL, foreignRemote, ShapeOrientation.EAST_UP);
		ShipEntity other = TopologyTests.spawn(helper, docked, new BlockPos(3, 3, 3));
		other.setOwner(stranger.getUUID(), stranger.getScoreboardName());
		other.setCustomName(Component.literal("Secret-7"));
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, rig.camera(helper)))
			.thenExecute(() -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(rig.ship(), connector, other, BlockPos.ZERO),
				DockingService.LockResult.LOCKED, "amarrage"))
			.thenIdle(2)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				rig.camera(helper).setScanCharge(1000.0);
				ScanResult hit = hit(helper, scan(rig.camera(helper), 50.0, null), "amarré, autre équipage");
				helper.assertValueEqual(hit.kind(), ScanResult.Kind.SHIP, "vaisseau d'autrui touché, pas traversé : " + describe(hit));
				helper.assertValueEqual(hit.target(), Optional.of(other.getUUID()), "le vaisseau amarré de l'étranger");
			})
			.thenIdle(1)
			.thenWaitUntil(() -> waitScanSlots(helper, 1))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
					helper.assertTrue(enter(owner, rig.ref()), "vue ouverte");
					owner.clearMessages();
					rig.camera(helper).setScanCharge(1000.0);
					CameraViews.LockOutcome outcome = CameraViews.lock(owner);
					helper.assertTrue(outcome.act() && outcome.lock() != null && outcome.lock().ship().equals(Optional.of(other.getUUID())),
						"vaisseau d'autrui verrouillé : " + outcome);
					helper.assertValueEqual(outcome.controls(), 0, "aucune commande à distance d'un autre équipage");
					helper.assertTrue(TopologyTests.hosted(helper, other, foreignRemote, RemoteControlBlockEntity.class).rawTargetLock() == null,
						"commande de l'étranger : rien");
					Object[] args = RemoteControlGameTests.chatArgs(owner, "message.spacecraft.camera.lock.locked_alone");
					helper.assertTrue(args != null && args.length == 2 && args[0] instanceof Component name
						&& name.getContents() instanceof TranslatableContents contents && contents.getKey().equals("message.spacecraft.camera.lock.ship"),
						"verrou annoncé sans le nom du vaisseau : " + owner.messages);
					helper.assertTrue(owner.messages.stream().noneMatch(message -> message.getString().contains("Secret-7")),
						"le nom du vaisseau d'autrui n'apparaît pas : " + owner.messages);
					RemoteControlGameTests.assertTold(helper, owner, "message.spacecraft.camera.lock.locked_alone", "verrou annoncé");
					CameraViewPayload.Target shown = CameraViews.shownTarget(owner, helper.getLevel(),
						rig.camera(helper).lock(helper.getLevel(), helper.getLevel().getGameTime()));
					helper.assertTrue(shown.kind() == CameraViewPayload.Target.SHIP && shown.shipId() == other.getId() && shown.name().isEmpty(),
						"HUD : vaisseau sans nom : " + shown);
				} finally {
					cleanup(helper, List.of(owner, stranger), rig.ship(), other);
				}
			})
			.thenSucceed();
	}

	/**
	 * M-2 et M-3 : les droits passent avant l'état. Un étranger assis à son propre banc demande la caméra du propriétaire : refusée
	 * comme « introuvable » (revue du lot 6B, M-a : même refus qu'une caméra inconnue, rien à sonder), caméra allumée ou éteinte (on ne
	 * sonde pas son état), comme une caméra inconnue (I-4). Le propriétaire
	 * qui perd ses droits pendant sa vue (vaisseau passé à l'étranger) ne balaie plus : sa vue finit au verrouillage, rien consommé.
	 */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void rightsComeBeforeCameraState(GameTestHelper helper) {
		Probe owner = player(helper, "camRights");
		Probe stranger = player(helper, "camProbe");
		Rig rig = rig(helper, owner);
		Rig own = rig(helper, new BlockPos(1, 2, 6), stranger, rigStorage());
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitPowered(helper, own.camera(helper));
			})
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(own.ship().trySeat(stranger, SEAT), InteractionResult.SUCCESS, "l'étranger assis à son banc");
					helper.assertTrue(!enter(stranger, rig.ref()), "caméra d'autrui refusée");
					RemoteControlGameTests.assertTold(helper, stranger, CameraViews.Refusal.NOT_FOUND.messageKey(), "pas le droit : introuvable");
					helper.assertTrue(!stranger.told(CameraViews.Refusal.NO_RIGHTS.messageKey()), "pas de « pas le droit » à sonder");
					rig.camera(helper).setEnabled(false);
					helper.assertTrue(!enter(stranger, rig.ref()), "caméra d'autrui éteinte refusée");
					RemoteControlGameTests.assertTold(helper, stranger, CameraViews.Refusal.NOT_FOUND.messageKey(), "éteinte : toujours introuvable");
					helper.assertTrue(!stranger.told(CameraViews.Refusal.OFF.messageKey()), "l'état de la caméra d'autrui n'est pas dit");
					helper.assertTrue(!enter(stranger, new CameraRef.Ship(UUID.randomUUID(), CAMERA_POS)), "caméra inconnue refusée");
					RemoteControlGameTests.assertTold(helper, stranger, CameraViews.Refusal.NOT_FOUND.messageKey(), "introuvable");
					rig.camera(helper).setEnabled(true);
				} catch (RuntimeException e) {
					cleanup(helper, List.of(owner, stranger), rig.ship(), own.ship());
					throw e;
				}
			})
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
					helper.assertTrue(enter(owner, rig.ref()), "vue ouverte");
					rig.ship().setOwner(stranger.getUUID(), stranger.getScoreboardName());
					rig.camera(helper).setScanCharge(1000.0);
					owner.clearMessages();
					CameraViews.LockOutcome outcome = CameraViews.lock(owner);
					helper.assertTrue(!outcome.act() && outcome.lock() == null, "droits perdus : pas de balayage");
					helper.assertValueEqual(rig.camera(helper).scanCharge(), 1000.0, "rien consommé");
					helper.assertTrue(!CameraViews.isViewing(owner), "droits perdus : vue finie");
					RemoteControlGameTests.assertTold(helper, owner, CameraViewEnd.RIGHTS_LOST.messageKey(), "fin annoncée");
				} finally {
					cleanup(helper, List.of(owner, stranger), rig.ship(), own.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * I-4 et M-12 : débits sans {@code RateLimits.forget}. Dans le même tick, {@value RemoteServerHandlers#CAMERA_VIEW_PER_SECOND} ENTER
	 * passent (en alternant deux caméras), le suivant et l'action {@code view} sont refusés sans rien changer ; deux LOCK passent sur
	 * deux ticks, le troisième, dans la même seconde, est refusé sans balayer ni rien dire.
	 */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void rateLimitsHoldWithoutForgetting(GameTestHelper helper) {
		Probe owner = player(helper, "camRate");
		ShipBlockStorage storage = rigStorage();
		BlockPos second = CAMERA_POS.above();
		storage.setBlockState(BATTERY.above(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		Footprints.put(storage, ModBlocks.CAMERA, second, ShapeOrientation.EAST_UP);
		Rig rig = rig(helper, ORIGIN, owner, storage);
		CameraRef a = rig.ref();
		CameraRef b = new CameraRef.Ship(rig.ship().getUUID(), second);
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitPowered(helper, rig.camera(helper, second));
				waitScanSlots(helper, 1);
			})
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
					int accepted = 0;
					for (int i = 0; i <= RemoteServerHandlers.CAMERA_VIEW_PER_SECOND; i++) {
						if (RemoteServerHandlers.onCameraRequest(owner, CameraViewRequestPayload.enter(i % 2 == 0 ? a : b))) {
							accepted++;
						}
					}
					helper.assertValueEqual(accepted, RemoteServerHandlers.CAMERA_VIEW_PER_SECOND, "ENTER acceptés dans la seconde");
					CameraRef last = RemoteServerHandlers.CAMERA_VIEW_PER_SECOND % 2 == 0 ? b : a;
					helper.assertValueEqual(CameraViews.cameraOf(owner), last, "l'ENTER refusé ne change pas la vue");
					var action = com.spacecraft.logic.BlockActions.find(com.spacecraft.registry.ModBlockEntities.CAMERA, "view");
					CameraBlockEntity other = last.equals(a) ? rig.camera(helper, second) : rig.camera(helper);
					helper.assertTrue(action != null && !action.exec().execute(new com.spacecraft.logic.ActionCall(other.gridContext(), other,
						com.spacecraft.logic.ActionArg.NONE, new com.spacecraft.logic.Agent.PlayerAgent(owner))), "action « view » au même débit : refusée");
					helper.assertValueEqual(CameraViews.cameraOf(owner), last, "l'action refusée ne change pas la vue");
					rig.camera(helper, last.equals(a) ? CAMERA_POS : second).setScanCharge(500.0);
					helper.assertTrue(RemoteServerHandlers.onCameraRequest(owner, CameraViewRequestPayload.of(CameraViewRequestPayload.Op.LOCK)),
						"premier LOCK");
				} catch (RuntimeException e) {
					cleanup(helper, List.of(owner), rig.ship());
					throw e;
				}
			})
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(RemoteServerHandlers.onCameraRequest(owner, CameraViewRequestPayload.of(CameraViewRequestPayload.Op.LOCK)),
						"deuxième LOCK");
				} catch (RuntimeException e) {
					cleanup(helper, List.of(owner), rig.ship());
					throw e;
				}
			})
			.thenExecuteAfter(1, () -> {
				try {
					CameraBlockEntity viewed = rig.camera(helper, CameraViews.cameraOf(owner).pos());
					viewed.setScanCharge(500.0);
					owner.clearMessages();
					helper.assertTrue(!RemoteServerHandlers.onCameraRequest(owner, CameraViewRequestPayload.of(CameraViewRequestPayload.Op.LOCK)),
						"troisième LOCK dans la seconde : refusé");
					helper.assertValueEqual(viewed.scanCharge(), 500.0, "rien balayé");
					helper.assertTrue(owner.messages.isEmpty() && owner.overlays.isEmpty(), "refus muet : " + owner.messages);
				} finally {
					cleanup(helper, List.of(owner), rig.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * I-4 : vue ouverte depuis une session (drone pris en main) : caméra du drone, origine REMOTE, suivi centré sur elle ; la main
	 * rendue, la vue finit (« origine perdue ») et le suivi revient au corps.
	 */
	@GameTest(environment = CAMERA, maxTicks = 100)
	public void viewFromARemoteSession(GameTestHelper helper) {
		Probe owner = player(helper, "camRemote");
		BlockPos cameraPos = new BlockPos(2, 1, 4);
		RemoteControlGameTests.Drone drone = RemoteControlGameTests.slab(helper, RemoteControlGameTests.DRONE_ORIGIN, owner,
			storage -> Footprints.put(storage, ModBlocks.CAMERA, cameraPos, ShapeOrientation.EAST_UP));
		CameraRef ref = new CameraRef.Ship(drone.ship().getUUID(), cameraPos);
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(drone.ready(helper), "drone prêt");
				waitPowered(helper, TopologyTests.hosted(helper, drone.ship(), cameraPos, CameraBlockEntity.class));
			})
			.thenExecute(() -> {
				try {
					helper.assertTrue(RemoteControlGameTests.take(owner, drone), "prise en main");
					RemoteControlGameTests.assertControls(helper, owner, drone);
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.NEXT), "caméra du drone");
					helper.assertValueEqual(CameraViews.cameraOf(owner), ref, "la caméra du drone");
					helper.assertValueEqual(CameraViews.originOf(owner), CameraViews.Origin.REMOTE, "ouverte depuis la session");
					helper.assertTrue(RemoteView.anchorOf(owner, ViewAnchor.Kind.LOCAL_CAMERA) instanceof ViewAnchor.Camera camera
						&& camera.ship() == drone.ship() && camera.pos().equals(cameraPos), "suivi centré sur la caméra du drone");
					owner.clearMessages();
					helper.assertTrue(RemoteControlGameTests.release(owner), "main rendue");
				} catch (RuntimeException e) {
					cleanup(helper, List.of(owner), drone.ship());
					throw e;
				}
			})
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(!CameraViews.isViewing(owner), "main rendue : vue finie");
					helper.assertTrue(RemoteView.anchorOf(owner, ViewAnchor.Kind.LOCAL_CAMERA) == null
						&& RemoteView.anchorOf(owner, ViewAnchor.Kind.DRONE) == null, "suivi rendu au corps");
					RemoteControlGameTests.assertTold(helper, owner, CameraViewEnd.ORIGIN_LOST.messageKey(), "fin annoncée");
				} finally {
					cleanup(helper, List.of(owner), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * I-4 : une station dans la construction. Le banc s'amarre par connecteur à une station (connecteur, caméra « Station », batterie
	 * posés dans le monde) : avant, sa caméra est hors de la construction ; amarré, le parcours passe de « Bord » à « Station », vue
	 * d'une grille du monde (suivi centré sur la caméra de la station), puis revient à la vue normale.
	 */
	@GameTest(environment = CAMERA, maxTicks = 120)
	public void stationCameraJoinsTheConstruction(GameTestHelper helper) {
		Probe owner = player(helper, "camStationView");
		ShipBlockStorage storage = rigStorage();
		BlockPos connector = CAMERA_POS.south();
		storage.setBlockState(connector, DockingTests.connector(Direction.SOUTH));
		Rig rig = rig(helper, ORIGIN, owner, storage);
		BlockPos stationConnector = ORIGIN.offset(connector).south();
		BlockPos stationCamera = stationConnector.east();
		BlockPos stationBattery = stationCamera.south();
		helper.setBlock(stationConnector, DockingTests.connector(Direction.NORTH));
		Footprints.place(helper, ModBlocks.CAMERA, stationCamera, ShapeOrientation.EAST_UP);
		helper.setBlock(stationBattery, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(stationBattery, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		BlockPos stationAbsolute = helper.absolutePos(stationCamera);
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, rig.camera(helper));
				waitPowered(helper, helper.getBlockEntity(stationCamera, CameraBlockEntity.class));
			})
			.thenExecute(() -> {
				try {
					CameraBlockEntity station = helper.getBlockEntity(stationCamera, CameraBlockEntity.class);
					station.setCustomName("Station");
					rig.camera(helper).setCustomName("Bord");
					helper.assertValueEqual(rig.ship().trySeat(owner, SEAT), InteractionResult.SUCCESS, "assis au poste");
					helper.assertTrue(!enter(owner, CameraViews.refOf(station)), "station pas encore amarrée : refusée");
					// Lot 6B : hors de la construction, la caméra serait liée ; posée sans poseur, protection active : sans propriétaire (Q3).
					RemoteControlGameTests.assertTold(helper, owner, CameraViews.Refusal.OWNERLESS.messageKey(), "hors de la construction");
					helper.assertValueEqual(DockingTests.docking(helper).lockForTests(rig.ship(), connector, null,
						helper.absolutePos(stationConnector)), DockingService.LockResult.LOCKED, "amarrage à la station");
				} catch (RuntimeException e) {
					cleanup(helper, List.of(owner), rig.ship());
					throw e;
				}
			})
			.thenExecuteAfter(2, () -> {
				try {
					CameraBlockEntity station = helper.getBlockEntity(stationCamera, CameraBlockEntity.class);
					CameraRef stationRef = CameraViews.refOf(station);
					helper.assertTrue(stationRef instanceof CameraRef.World world && world.pos().equals(stationAbsolute),
						"caméra d'une grille du monde : " + stationRef);
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.NEXT), "suivante");
					helper.assertValueEqual(CameraViews.cameraOf(owner), rig.ref(), "« Bord » d'abord (ordre des noms)");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.NEXT), "suivante");
					helper.assertValueEqual(CameraViews.cameraOf(owner), stationRef, "puis « Station »");
					helper.assertValueEqual(CameraViews.originOf(owner), CameraViews.Origin.SEAT, "ouverte depuis le poste");
					helper.assertTrue(RemoteView.anchorOf(owner, ViewAnchor.Kind.LOCAL_CAMERA) instanceof ViewAnchor.Camera camera
						&& camera.ship() == null && camera.pos().equals(stationAbsolute), "suivi centré sur la caméra de la station");
					helper.assertTrue(request(owner, CameraViewRequestPayload.Op.NEXT), "après la dernière");
					helper.assertTrue(!CameraViews.isViewing(owner), "retour à la vue normale");
					helper.assertTrue(enter(owner, stationRef), "ENTER sur la caméra de la station");
					helper.assertValueEqual(CameraViews.cameraOf(owner), stationRef, "vue de la station");
				} finally {
					cleanup(helper, List.of(owner), rig.ship());
				}
			})
			.thenSucceed();
	}
}
