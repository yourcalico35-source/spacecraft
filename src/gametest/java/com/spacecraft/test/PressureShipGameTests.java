package com.spacecraft.test;

import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomAir;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Pièces à bord (P7_DESIGN §16, étape 3) : coquille assemblée en vaisseau, brèche par {@code ShipEntity#setBlockState},
 * O2 sauvegardé avec l'entité, joueur attaché qui respire la pièce du vaisseau, pièces indifférentes au mouvement.
 */
public class PressureShipGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final BlockPos MIN = new BlockPos(1, 1, 1);
	private static final BlockPos MAX = new BlockPos(5, 5, 5);
	private static final BlockPos CENTER = new BlockPos(3, 3, 3);

	private static ShipEntity assembleShell(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(MIN));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/** Coffre à bord : étanche (27 cases) ; une paroi retirée à bord : fuite en au plus 5 ticks, O2 perdu. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void shipRoomIsSealedAndLeaksWhenAWallIsRemoved(GameTestHelper helper) {
		ShipEntity ship = assembleShell(helper);
		BlockPos center = PressureTests.local(helper, ship, CENTER);
		ShipRoomManager rooms = ship.rooms();
		Room room = PressureTests.computeOnShip(helper, ship, center);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce de bord : " + room);
		helper.assertValueEqual(room.volume(), 27, "volume");
		PressureTests.fill(helper, rooms, room);
		long since = PressureTests.now(helper);
		ship.setBlockState(center.east(2), Blocks.AIR.defaultBlockState());
		helper.startSequence()
			.thenWaitUntil(() -> {
				Room leaking = rooms.roomAt(center);
				helper.assertTrue(leaking != null && leaking.status() == RoomStatus.LEAKING, "pas encore de fuite à bord : " + leaking);
			})
			.thenExecute(() -> {
				PressureTests.assertWithin(helper, since, 5, "fuite à bord");
				helper.assertValueEqual(rooms.roomAt(center).oxygen(), 0.0, "O2 restant");
				ship.discard();
			})
			.thenSucceed();
	}

	/** O2 à 60 %, NBT sauvegardé puis relu dans une nouvelle entité : la pièce est retrouvée à 60 %. */
	@GameTest(environment = NO_GRAVITY)
	public void shipOxygenSurvivesSaveAndLoad(GameTestHelper helper) {
		ShipEntity ship = assembleShell(helper);
		BlockPos center = PressureTests.local(helper, ship, CENTER);
		Room room = PressureTests.computeOnShip(helper, ship, center);
		ship.rooms().setOxygen(room, 0.6 * room.capacity());
		CompoundTag saved;
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(com.spacecraft.SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			saved = output.buildResult();
		}
		helper.assertTrue(saved.contains("room_oxygen"), "clé room_oxygen absente");
		ShipEntity loaded = new ShipEntity(ModEntities.SHIP, helper.getLevel());
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(com.spacecraft.SpaceCraft.LOGGER)) {
			loaded.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
		helper.assertValueEqual(loaded.rooms().deposits().size(), 1, "dépôts relus");
		Room reloaded = loaded.rooms().computeNow(center.asLong(), helper.getLevel().getGameTime());
		helper.assertTrue(reloaded != null && reloaded.status() == RoomStatus.SEALED, "pièce relue : " + reloaded);
		helper.assertTrue(Math.abs(reloaded.level() - 0.6) < 1.0e-6, "niveau relu : " + reloaded.level());
		ship.discard();
		helper.succeed();
	}

	/** Joueur attaché dans le coffre de bord à 60 % : il respire la pièce du vaisseau. */
	@GameTest(environment = NO_GRAVITY)
	public void attachedPlayerBreathesTheShipRoom(GameTestHelper helper) {
		ShipEntity ship = assembleShell(helper);
		BlockPos center = PressureTests.local(helper, ship, CENTER);
		Room room = PressureTests.computeOnShip(helper, ship, center);
		ship.rooms().setOxygen(room, 0.6 * room.capacity());
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 3));
		try {
			Vec3 feet = new Vec3(center.getX() + 0.5, center.getY() - 1.0, center.getZ() + 0.5);
			helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "attache refusée");
			RoomAir air = PressureService.airAt(player);
			helper.assertValueEqual(air.kind(), RoomAir.Kind.SEALED, "type d'air");
			helper.assertTrue(air.ship(), "pièce de vaisseau attendue");
			helper.assertTrue(Math.abs(air.level() - 0.6F) < 1.0e-6, "niveau : " + air.level());
			helper.assertTrue(air.breathable(), "air respirable à 60 %");
			double before = room.oxygen();
			double taken = PressureService.consumeBreath(player, 0.00833);
			helper.assertTrue(Math.abs(taken - 0.00833) < 1.0e-9 && Math.abs(room.oxygen() - (before - 0.00833)) < 1.0e-9, "respiration");
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Vaisseau déplacé, tourné et lancé : sa pièce (repère local) ne change ni de statut ni d'O2 pendant 200 ticks. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 260)
	public void shipRoomsIgnoreMotion(GameTestHelper helper) {
		ShipEntity ship = assembleShell(helper);
		BlockPos center = PressureTests.local(helper, ship, CENTER);
		Room room = PressureTests.computeOnShip(helper, ship, center);
		ship.rooms().setOxygen(room, 1234.5);
		// Tenue par une bouche (graine entretenue chaque tick), comme en jeu. Monté de 9 blocs, au-dessus des murs de barrières (y ≤ 8,
		// zone sans plafond) : en tournant, la diagonale du coffre 5 × 5 (7,1 blocs) dépasse la largeur de la zone.
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 9.0, 0.0), new Quaterniond().rotationY(Math.toRadians(30.0)));
		ship.setVelocity(new Vector3d(0.0, 0.5, 0.0));
		ship.setAngularVelocity(new Vector3d(0.0, 0.3, 0.0));
		helper.onEachTick(() -> ship.rooms().requestSeed(center.asLong(), helper.getLevel().getGameTime()));
		helper.startSequence()
			.thenExecuteAfter(200, () -> {
				Room now = ship.rooms().roomAt(center);
				helper.assertTrue(now == room, "pièce recalculée pendant le mouvement : " + now);
				helper.assertValueEqual(now.status(), RoomStatus.SEALED, "statut");
				helper.assertValueEqual(now.oxygen(), 1234.5, "O2");
				helper.assertTrue(ship.getVelocity().length() > 0.1, "le vaisseau ne bouge plus");
				ship.discard();
			})
			.thenSucceed();
	}
}
