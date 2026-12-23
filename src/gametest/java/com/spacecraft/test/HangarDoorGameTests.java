package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorGroups;
import com.spacecraft.content.block.door.HangarDoorBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.grid.GridContext;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Porte de hangar (P7_DESIGN §9.5, §16 étape 11) : grille de 4 × 3 portes dans une paroi.
 * <ul>
 *   <li>fermée, la pièce est étanche ; un clic ouvre tout le groupe (rideau levé en trois phases), seule la rangée du haut garde
 *       une collision (caisson), la pièce fuit ; refermée, elle redevient étanche ;</li>
 *   <li>un petit vaisseau passe sous la porte ouverte et s'arrête contre la porte fermée ;</li>
 *   <li>la porte ne se referme pas sur un vaisseau engagé dans l'ouverture ;</li>
 *   <li>les actions logiques de la porte coulissante (P9 : {@code open}, {@code close}) pilotent aussi la porte de hangar.</li>
 * </ul>
 */
public class HangarDoorGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	/** Coquille de la pièce : (1, 0, 1)–(6, 4, 6) ; porte dans la paroi sud (z = 6), x de 2 à 5, y de 0 à 2... */
	private static final BlockPos MIN = new BlockPos(1, 0, 1);
	private static final BlockPos MAX = new BlockPos(6, 4, 6);
	private static final BlockPos CENTER = new BlockPos(3, 2, 3);
	private static final int DOOR_Z = 6;
	private static final int DOOR_X0 = 2;
	private static final int DOOR_X1 = 5;
	/** ... rangées y = 1 à 3 (le plancher y = 0 reste une paroi). */
	private static final int DOOR_Y0 = 1;
	private static final int DOOR_Y1 = 3;
	/** Ticks d'une ouverture complète, plus une marge. */
	private static final int OPENING_TICKS = 3 * PressureSettings.hangarDoorPhaseTicks + 4;

	private static void doorGrid(GameTestHelper helper, int z, int y0, int y1) {
		BlockState door = ModBlocks.HANGAR_DOOR.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH);
		for (int x = DOOR_X0; x <= DOOR_X1; x++) {
			for (int y = y0; y <= y1; y++) {
				helper.setBlock(new BlockPos(x, y, z), door);
			}
		}
	}

	private static void click(GridContext context, BlockPos gridPos, Player player) {
		BlockState state = context.getBlockState(gridPos);
		((SlidingDoorBlock) state.getBlock()).useInGrid(context, state, gridPos, player,
			new BlockHitResult(Vec3.atCenterOf(gridPos), Direction.SOUTH, gridPos, false));
	}

	private static int phase(GameTestHelper helper, int x, int y, int z) {
		return helper.getBlockState(new BlockPos(x, y, z)).getValue(SlidingDoorBlock.PHASE);
	}

	private static boolean allAt(GameTestHelper helper, int z, int y0, int y1, int phase) {
		for (int x = DOOR_X0; x <= DOOR_X1; x++) {
			for (int y = y0; y <= y1; y++) {
				if (phase(helper, x, y, z) != phase) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Fermée : étanche (porte = paroi). Clic : les 12 blocs s'ouvrent ensemble ; ouverte, collision vide sauf la rangée du
	 * caisson (haut), la pièce fuit vers le ciel ; nouveau clic : refermée, étanche au plus 5 ticks après la phase 0.
	 */
	@GameTest(skyAccess = true, maxTicks = 140)
	public void hangarDoorGridSealsOpensAndCloses(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		doorGrid(helper, DOOR_Z, DOOR_Y0, DOOR_Y1);
		GridContext context = ConstructionTests.context(helper, new BlockPos(DOOR_X0, DOOR_Y0, DOOR_Z));
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		RoomManager rooms = PressureTests.world(helper);
		long seed = helper.absolutePos(CENTER).asLong();
		helper.onEachTick(() -> rooms.requestSeed(seed, helper.getLevel().getGameTime()));
		Room sealed = PressureTests.compute(helper, CENTER);
		helper.assertTrue(sealed != null && sealed.isSealed(), "pièce, porte fermée : " + sealed);
		helper.assertValueEqual(sealed.volume(), 4 * 3 * 4, "volume (la porte fermée est une paroi)");
		helper.assertValueEqual(DoorGroups.collect(context, helper.absolutePos(new BlockPos(3, 2, DOOR_Z))).size(), 12, "groupe de la porte");
		long[] closedAt = new long[1];
		helper.startSequence()
			.thenExecute(() -> click(context, helper.absolutePos(new BlockPos(4, 1, DOOR_Z)), player))
			.thenWaitUntil(() -> helper.assertTrue(allAt(helper, DOOR_Z, DOOR_Y0, DOOR_Y1, SlidingDoorBlock.OPEN_PHASE), "porte pas encore ouverte"))
			.thenExecute(() -> {
				for (int x = DOOR_X0; x <= DOOR_X1; x++) {
					for (int y = DOOR_Y0; y <= DOOR_Y1; y++) {
						BlockPos pos = new BlockPos(x, y, DOOR_Z);
						BlockState state = helper.getBlockState(pos);
						boolean top = y == DOOR_Y1;
						helper.assertValueEqual(state.getValue(HangarDoorBlock.HOUSING), top, "caisson en " + pos.toShortString());
						boolean empty = state.getCollisionShape(helper.getLevel(), helper.absolutePos(pos)).isEmpty();
						helper.assertValueEqual(empty, !top, "collision vide (porte ouverte) en " + pos.toShortString());
					}
				}
				Room room = rooms.roomAt(seed);
				helper.assertTrue(room != null && room.status() == RoomStatus.LEAKING, "porte ouverte sur le ciel, pièce : " + room);
				// Le caisson reste cliquable : il referme toute la porte.
				click(context, helper.absolutePos(new BlockPos(3, DOOR_Y1, DOOR_Z)), player);
			})
			.thenWaitUntil(() -> helper.assertTrue(allAt(helper, DOOR_Z, DOOR_Y0, DOOR_Y1, 0), "porte pas encore fermée"))
			.thenExecute(() -> closedAt[0] = PressureTests.now(helper))
			.thenWaitUntil(() -> {
				Room room = rooms.roomAt(seed);
				helper.assertTrue(room != null && room.isSealed(), "porte refermée, pièce : " + room);
			})
			.thenExecute(() -> PressureTests.assertWithin(helper, closedAt[0], 5, "étanchéité après la phase 0"))
			.thenSucceed();
	}

	/** Mur (z = 4) percé d'une porte de hangar de 4 × 3 (y de 0 à 2) et petit vaisseau d'un bloc à y = 1, lancé vers +z. */
	private static ShipEntity wallAndShip(GameTestHelper helper, boolean open) {
		for (int x = 0; x <= 7; x++) {
			for (int y = 0; y <= 4; y++) {
				helper.setBlock(new BlockPos(x, y, 4), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		doorGrid(helper, 4, 0, 2);
		if (open) {
			for (int x = DOOR_X0; x <= DOOR_X1; x++) {
				for (int y = 0; y <= 2; y++) {
					BlockPos pos = new BlockPos(x, y, 4);
					helper.setBlock(pos, helper.getBlockState(pos).setValue(SlidingDoorBlock.OPEN, true)
						.setValue(SlidingDoorBlock.PHASE, SlidingDoorBlock.OPEN_PHASE).setValue(HangarDoorBlock.HOUSING, y == 2));
				}
			}
		}
		helper.setBlock(new BlockPos(3, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	private static double relativeZ(GameTestHelper helper, ShipEntity ship) {
		return ship.getTransform().position().z() - helper.absolutePos(BlockPos.ZERO).getZ();
	}

	/** Porte ouverte : le vaisseau passe sous le caisson et franchit le mur ; aucun bloc abîmé. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void smallShipPassesUnderOpenHangarDoor(GameTestHelper helper) {
		ShipEntity ship = wallAndShip(helper, true);
		ship.setVelocity(new Vector3d(0.0, 0.0, 3.0));
		helper.succeedWhen(() -> {
			double z = relativeZ(helper, ship);
			helper.assertTrue(z > 5.6, String.format(Locale.ROOT, "vaisseau pas encore passé : z %.2f, vitesse %s", z, ship.getVelocity()));
			ship.discard();
		});
	}

	/** Porte fermée : le vaisseau s'arrête contre le rideau, sans le traverser. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void closedHangarDoorStopsTheShip(GameTestHelper helper) {
		ShipEntity ship = wallAndShip(helper, false);
		ship.setVelocity(new Vector3d(0.0, 0.0, 3.0));
		helper.startSequence()
			.thenExecuteAfter(60, () -> {
				double z = relativeZ(helper, ship);
				helper.assertTrue(z < 4.0 && z > 3.0, String.format(Locale.ROOT, "vaisseau en z %.2f (attendu contre le rideau, z < 4)", z));
				helper.assertTrue(helper.getBlockState(new BlockPos(3, 1, 4)).is(ModBlocks.HANGAR_DOOR), "porte détruite par le choc");
				ship.discard();
			})
			.thenSucceed();
	}

	/** Vaisseau arrêté dans l'ouverture : la fermeture s'inverse (porte d'ascenseur), la porte reste ouverte. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void hangarDoorDoesNotCloseOnAShip(GameTestHelper helper) {
		ShipEntity ship = wallAndShip(helper, true);
		ship.setVelocity(new Vector3d(0.0, 0.0, 3.0));
		GridContext context = ConstructionTests.context(helper, new BlockPos(DOOR_X0, 0, 4));
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(relativeZ(helper, ship) > 4.4, "vaisseau pas encore dans l'ouverture"))
			.thenExecute(() -> {
				ship.setVelocity(new Vector3d());
				click(context, helper.absolutePos(new BlockPos(3, 2, 4)), player);
				helper.assertTrue(!helper.getBlockState(new BlockPos(3, 1, 4)).getValue(SlidingDoorBlock.OPEN), "fermeture non demandée");
			})
			.thenExecuteAfter(OPENING_TICKS, () -> {
				helper.assertTrue(helper.getBlockState(new BlockPos(3, 1, 4)).getValue(SlidingDoorBlock.OPEN), "la porte s'est refermée sur le vaisseau");
				helper.assertTrue(allAt(helper, 4, 0, 2, SlidingDoorBlock.OPEN_PHASE), "porte pas rouverte en entier");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Actions logiques (P9) : la porte de hangar partage la block entity de la porte coulissante, donc ses actions et sa propriété
	 * {@code open} ; {@code open} puis {@code close} sur un bloc de la grille pilotent toute la porte.
	 */
	@GameTest(maxTicks = 120)
	public void logicActionsDriveTheHangarDoor(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		doorGrid(helper, DOOR_Z, DOOR_Y0, DOOR_Y1);
		SlidingDoorBlockEntity source = (SlidingDoorBlockEntity) helper.getBlockEntity(new BlockPos(DOOR_X0, DOOR_Y0, DOOR_Z), SlidingDoorBlockEntity.class);
		SlidingDoorBlockEntity target = (SlidingDoorBlockEntity) helper.getBlockEntity(new BlockPos(DOOR_X1, DOOR_Y1, DOOR_Z), SlidingDoorBlockEntity.class);
		helper.startSequence()
			.thenExecute(() -> helper.assertValueEqual(act(source, target, "open"), ActionService.Result.OK, "action « open »"))
			.thenWaitUntil(() -> helper.assertTrue(allAt(helper, DOOR_Z, DOOR_Y0, DOOR_Y1, SlidingDoorBlock.OPEN_PHASE), "porte pas ouverte par l'action"))
			.thenExecute(() -> {
				helper.assertValueEqual(PropertyRegistry.read(target, "open").orElse(-1), 1.0, "propriété open");
				helper.assertValueEqual(act(source, target, "close"), ActionService.Result.OK, "action « close »");
			})
			.thenWaitUntil(() -> helper.assertTrue(allAt(helper, DOOR_Z, DOOR_Y0, DOOR_Y1, 0), "porte pas fermée par l'action"))
			.thenSucceed();
	}

	private static ActionService.Result act(SEBlockEntity source, SEBlockEntity target, String action) {
		GridContext context = source.gridContext();
		if (context == null) {
			throw new AssertionError("source hors de toute grille : " + source);
		}
		return ActionService.perform(context, new Agent.BlockAgent(source), new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action,
			ActionArg.NONE));
	}
}
