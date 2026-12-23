package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorGroups;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Porte coulissante (P7_DESIGN §16, étape 6) : une pile de deux blocs dans la paroi sud d'une coquille d'armure. Fermée,
 * la pièce est étanche ; un clic ouvre tout le groupe en 9 ticks ; refermée, la pièce redevient étanche ; un joueur dans le
 * passage inverse la fermeture ; une porte partielle fuit même fermée ; sous son seuil critique, elle refuse le clic ; à
 * bord, même scénario par le contexte du vaisseau. Depuis la porte de 2 blocs (P7_DESIGN §9.6), ces blocs sont des anciennes
 * portes d'une case ({@code half=single}, état par défaut) : ces tests gardent leur comportement d'avant ; la porte de 2 blocs
 * est couverte par {@code TallDoorGameTests}.
 */
public class SlidingDoorGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final BlockPos MIN = new BlockPos(1, 1, 1);
	private static final BlockPos MAX = new BlockPos(5, 5, 5);
	private static final BlockPos CENTER = new BlockPos(3, 3, 3);
	private static final BlockPos LOWER = new BlockPos(3, 2, 5);
	private static final BlockPos UPPER = new BlockPos(3, 3, 5);

	private static void build(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockState door = ModBlocks.SLIDING_DOOR.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH);
		helper.setBlock(LOWER, door);
		helper.setBlock(UPPER, door);
	}

	private static GridContext context(GameTestHelper helper) {
		return ConstructionTests.context(helper, LOWER);
	}

	private static void click(GridContext context, BlockPos gridPos, Player player) {
		BlockState state = context.getBlockState(gridPos);
		((SlidingDoorBlock) state.getBlock()).useInGrid(context, state, gridPos, player,
			new BlockHitResult(Vec3.atCenterOf(gridPos), Direction.SOUTH, gridPos, false));
	}

	private static int phase(GameTestHelper helper, BlockPos relative) {
		return helper.getBlockState(relative).getValue(SlidingDoorBlock.PHASE);
	}

	private static boolean open(GameTestHelper helper, BlockPos relative) {
		return helper.getBlockState(relative).getValue(SlidingDoorBlock.OPEN);
	}

	@GameTest
	public void closedDoorKeepsTheRoomSealed(GameTestHelper helper) {
		build(helper);
		Room room = PressureTests.compute(helper, CENTER);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce : " + room);
		helper.assertValueEqual(room.volume(), 27, "volume (la porte fermée est une paroi)");
		helper.assertValueEqual(DoorGroups.collect(context(helper), helper.absolutePos(UPPER)).size(), 2, "groupe de la porte");
		helper.succeed();
	}

	/**
	 * Clic : les deux blocs passent à « ouverte », phase 3 en 9 ± 1 ticks, la pièce fuit ({@code skyAccess}) ; nouveau clic :
	 * fermeture, et la pièce redevient étanche au plus 5 ticks après la phase 0.
	 */
	@GameTest(skyAccess = true, maxTicks = 80)
	public void doorOpensWholeGroupAndClosesAirtight(GameTestHelper helper) {
		build(helper);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		RoomManager rooms = PressureTests.world(helper);
		long seed = helper.absolutePos(CENTER).asLong();
		// Une bouche (graine entretenue) garde la pièce, même quand elle fuit.
		helper.onEachTick(() -> rooms.requestSeed(seed, helper.getLevel().getGameTime()));
		Room sealed = PressureTests.compute(helper, CENTER);
		helper.assertTrue(sealed != null && sealed.isSealed(), "pièce fermée : " + sealed);
		long[] closedAt = new long[1];
		helper.startSequence()
			.thenExecute(() -> {
				click(context(helper), helper.absolutePos(LOWER), player);
				helper.assertTrue(open(helper, LOWER) && open(helper, UPPER), "cible « ouverte » non appliquée au groupe");
			})
			.thenExecuteAfter(8, () -> helper.assertTrue(phase(helper, LOWER) >= 2, "phase après 8 ticks : " + phase(helper, LOWER)))
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(phase(helper, LOWER), SlidingDoorBlock.OPEN_PHASE, "phase du bas après 10 ticks");
				helper.assertValueEqual(phase(helper, UPPER), SlidingDoorBlock.OPEN_PHASE, "phase du haut après 10 ticks");
				Room room = rooms.roomAt(seed);
				helper.assertTrue(room != null && room.status() == RoomStatus.LEAKING, "porte ouverte sur le ciel, pièce : " + room);
				click(context(helper), helper.absolutePos(UPPER), player);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(phase(helper, LOWER), 0, "phase de fermeture"))
			.thenExecute(() -> closedAt[0] = PressureTests.now(helper))
			.thenWaitUntil(() -> {
				Room room = rooms.roomAt(seed);
				helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "porte refermée, pièce : " + room);
			})
			.thenExecute(() -> {
				PressureTests.assertWithin(helper, closedAt[0], 5, "étanchéité après la phase 0");
				helper.assertValueEqual(rooms.roomAt(seed).volume(), 27, "volume");
			})
			.thenSucceed();
	}

	/** Un joueur dans le passage : la fermeture s'inverse (porte d'ascenseur), la porte se rouvre. */
	@GameTest(maxTicks = 60)
	public void playerInTheDoorwayReversesTheClosing(GameTestHelper helper) {
		build(helper);
		BlockState opened = helper.getBlockState(LOWER).setValue(SlidingDoorBlock.OPEN, true).setValue(SlidingDoorBlock.PHASE, SlidingDoorBlock.OPEN_PHASE);
		helper.setBlock(LOWER, opened);
		helper.setBlock(UPPER, opened);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, LOWER);
		helper.startSequence()
			.thenExecute(() -> {
				click(context(helper), helper.absolutePos(LOWER), player);
				helper.assertTrue(!open(helper, LOWER), "fermeture non demandée");
			})
			.thenExecuteAfter(10, () -> helper.assertTrue(open(helper, LOWER) && open(helper, UPPER), "la porte s'est refermée sur le joueur"))
			.thenWaitUntil(() -> helper.assertValueEqual(phase(helper, LOWER), SlidingDoorBlock.OPEN_PHASE, "porte rouverte"))
			.thenExecute(() -> ConstructionTests.remove(helper, player))
			.thenSucceed();
	}

	/** Porte partielle (au-dessus du seuil critique) : la pièce fuit même fermée ; sous le seuil, le clic est refusé. */
	@GameTest(skyAccess = true, maxTicks = 40)
	public void incompleteDoorLeaksAndRefusesBelowCritical(GameTestHelper helper) {
		build(helper);
		GridContext context = context(helper);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR);
		int last = def.unitCount() - 1;
		ConstructionService.set(context, helper.absolutePos(LOWER), new ConstructionState(last, def.cumulative(last)));
		helper.assertValueEqual(BuildStage.of(helper.getBlockState(LOWER)), BuildStage.PARTIAL, "palier");
		Room room = PressureTests.compute(helper, CENTER);
		helper.assertTrue(room != null && room.status() == RoomStatus.LEAKING, "porte partielle étanche : " + room);
		int critical = def.criticalUnit();
		ConstructionService.set(context, helper.absolutePos(UPPER), new ConstructionState(critical, def.cumulative(critical)));
		helper.assertTrue(!context.isFunctional(helper.absolutePos(UPPER)), "bloc sous le seuil jugé fonctionnel");
		click(context, helper.absolutePos(UPPER), helper.makeMockPlayer(GameType.SURVIVAL));
		helper.assertTrue(!open(helper, UPPER) && !open(helper, LOWER), "clic accepté sous le seuil critique");
		helper.succeed();
	}

	/** À bord : clic par le contexte du vaisseau, phases à bord, pièce qui fuit hors de la boîte du vaisseau puis étanche. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void doorWorksOnBoard(GameTestHelper helper) {
		build(helper);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(MIN));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		GridContext context = ship.gridContext();
		BlockPos lower = PressureTests.local(helper, ship, LOWER);
		BlockPos upper = PressureTests.local(helper, ship, UPPER);
		BlockPos center = PressureTests.local(helper, ship, CENTER);
		RoomManager rooms = ship.rooms();
		helper.onEachTick(() -> rooms.requestSeed(center.asLong(), helper.getLevel().getGameTime()));
		Room sealed = rooms.computeNow(center.asLong(), helper.getLevel().getGameTime());
		helper.assertTrue(sealed != null && sealed.isSealed() && sealed.volume() == 27, "pièce de bord fermée : " + sealed);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		helper.startSequence()
			.thenExecute(() -> click(context, lower, player))
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(ship.getBlockState(lower).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE, "phase du bas");
				helper.assertValueEqual(ship.getBlockState(upper).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE, "phase du haut");
				Room room = rooms.roomAt(center);
				helper.assertTrue(room != null && room.status() == RoomStatus.LEAKING, "porte de bord ouverte, pièce : " + room);
				click(context, upper, player);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(ship.getBlockState(lower).getValue(SlidingDoorBlock.PHASE), 0, "fermeture"))
			.thenWaitUntil(() -> {
				Room room = rooms.roomAt(center);
				helper.assertTrue(room != null && room.isSealed(), "porte de bord refermée, pièce : " + room);
			})
			.thenExecute(ship::discard)
			.thenSucceed();
	}
}
