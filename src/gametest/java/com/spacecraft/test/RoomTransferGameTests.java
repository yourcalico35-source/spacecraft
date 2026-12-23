package com.spacecraft.test;

import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;

/**
 * Transfert de l'O2 des pièces entre le monde et un vaisseau (P7_DESIGN §16, étape 11). Coquille d'armure de (1, 1, 1) à
 * (5, 5, 5), intérieur de 27 cases (2 700 L) remplie à 60 % (1 620 L).
 * <ul>
 *   <li>assemblée, la pièce passe à bord avec son O2 ; désassemblée, elle revient dans le monde avec son O2 (± 1e-6), sans
 *       décompression ni perte, d'un côté comme de l'autre ;</li>
 *   <li>une pièce dont le plancher reste dans le monde (pierre) n'est pas transférée : retirer ses parois est une brèche.</li>
 * </ul>
 */
public class RoomTransferGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final BlockPos MIN = new BlockPos(1, 1, 1);
	private static final BlockPos MAX = new BlockPos(5, 5, 5);
	private static final BlockPos CENTER = new BlockPos(3, 3, 3);
	private static final double LITRES = 0.6 * 2700.0;

	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 80)
	public void assemblyAndDisassemblyKeepRoomOxygen(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		WorldRoomManager world = PressureTests.world(helper);
		Room room = PressureTests.compute(helper, CENTER);
		helper.assertTrue(room != null && room.isSealed(), "pièce du monde : " + room);
		world.setOxygen(room, LITRES);
		BlockPos worldCenter = helper.absolutePos(CENTER);
		boolean[] blown = new boolean[1];
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(MIN));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ShipRoomManager rooms = ship.rooms();
		helper.assertValueEqual(room.oxygen(), 0.0, "O2 laissé dans la pièce du monde");
		helper.assertValueEqual(rooms.deposits().size(), 1, "dépôts à bord");
		BlockPos center = PressureTests.local(helper, ship, CENTER);
		helper.onEachTick(() -> blown[0] |= PressureTests.blowsAt(world, worldCenter) || !ship.isRemoved() && PressureTests.blowsAt(rooms, center));
		helper.startSequence()
			.thenWaitUntil(() -> {
				Room onBoard = rooms.roomAt(center);
				helper.assertTrue(onBoard != null && onBoard.isSealed() && rooms.deposits().isEmpty(), "pièce de bord pas encore calculée : " + onBoard);
			})
			.thenExecuteAfter(10, () -> {
				Room onBoard = rooms.roomAt(center);
				helper.assertTrue(Math.abs(onBoard.oxygen() - LITRES) < 1.0e-6, "O2 à bord : " + onBoard.oxygen());
				helper.assertValueEqual(rooms.stats().decompressions, 0L, "décompressions à bord");
				helper.assertTrue(!blown[0], "souffle à l'assemblage");
				ShipOperationResult back = ShipDisassembler.disassemble(ship);
				helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
				helper.assertTrue(world.deposits().size() >= 1, "aucun dépôt dans le monde après le désassemblage");
			})
			.thenWaitUntil(() -> {
				Room returned = PressureTests.roomAt(helper, CENTER);
				helper.assertTrue(returned != null && returned.isSealed() && returned.oxygen() > 0.0, "pièce du monde pas encore refaite : " + returned);
			})
			.thenExecuteAfter(10, () -> {
				Room returned = PressureTests.roomAt(helper, CENTER);
				helper.assertTrue(Math.abs(returned.oxygen() - LITRES) < 1.0e-6, "O2 revenu dans le monde : " + returned.oxygen());
				helper.assertTrue(!blown[0], "souffle au désassemblage");
			})
			.thenSucceed();
	}

	/** Plancher de pierre (resté dans le monde) : la pièce n'est pas transférée, l'assemblage la perce (décompression). */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void roomWithAWorldFloorIsNotTransferred(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int x = MIN.getX(); x <= MAX.getX(); x++) {
			for (int z = MIN.getZ(); z <= MAX.getZ(); z++) {
				helper.setBlock(new BlockPos(x, MIN.getY(), z), Blocks.STONE);
			}
		}
		WorldRoomManager world = PressureTests.world(helper);
		Room room = PressureTests.compute(helper, CENTER);
		helper.assertTrue(room != null && room.isSealed(), "pièce du monde : " + room);
		world.setOxygen(room, LITRES);
		BlockPos worldCenter = helper.absolutePos(CENTER);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 2, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		helper.assertTrue(ship.existingRooms() == null || ship.existingRooms().deposits().isEmpty(), "O2 transféré malgré le plancher du monde");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(PressureTests.blowsAt(world, worldCenter), "pas de souffle de la pièce percée"))
			.thenExecute(() -> {
				Room leaking = PressureTests.roomAt(helper, CENTER);
				helper.assertTrue(leaking == null || leaking.status() == RoomStatus.LEAKING, "pièce restée étanche : " + leaking);
				ship.discard();
			})
			.thenSucceed();
	}
}
