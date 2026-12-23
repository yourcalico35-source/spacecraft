package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.life.AirVentBlock;
import com.spacecraft.content.block.life.VentStatus;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.AirVentBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bouche d'aération (P7_DESIGN §16, étape 7) sur de vrais réservoirs d'oxygène de P5 : la réserve est le {@code GasPool}
 * du réseau de convoyeurs de la bouche ({@code PressureHooks#CONVEYOR_SUPPLY}), un réservoir collé à une face d'accès.
 *
 * <p>Montage : coquille d'armure légère (1, 1, 1)–(5, 5, 5) (2 700 L), bouche dans la paroi nord en (3, 3, 1), face vers
 * l'intérieur (sud), réservoir d'oxygène derrière elle en (3, 3, 0), batterie chargée collée à la coquille en (2, 3, 0).
 */
public class AirVentGameTests {
	private static final BlockPos MIN = new BlockPos(1, 1, 1);
	private static final BlockPos MAX = new BlockPos(5, 5, 5);
	private static final BlockPos CENTER = new BlockPos(3, 3, 3);
	private static final BlockPos VENT = new BlockPos(3, 3, 1);
	private static final BlockPos VENT_TANK = new BlockPos(3, 3, 0);
	private static final BlockPos BATTERY = new BlockPos(2, 3, 0);
	private static final double TANK = BlockDefinitions.OXYGEN_TANK.capacityLitres();

	private static void build(GameTestHelper helper, boolean battery, boolean depressurize) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		placeVent(helper, VENT, Direction.SOUTH, depressurize);
		if (battery) {
			helper.setBlock(BATTERY, ModBlocks.BATTERY);
			helper.getBlockEntity(BATTERY, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		}
	}

	private static void placeVent(GameTestHelper helper, BlockPos pos, Direction facing, boolean depressurize) {
		BlockState vent = ModBlocks.AIR_VENT.defaultBlockState().setValue(SEBlock.FACING, facing).setValue(AirVentBlock.DEPRESSURIZE, depressurize);
		helper.setBlock(pos, vent);
	}

	private static AirVentBlockEntity vent(GameTestHelper helper) {
		return helper.getBlockEntity(VENT, AirVentBlockEntity.class);
	}

	/** Réservoir d'oxygène réel posé en {@code pos} (relié par contact à la bouche voisine), rempli à {@code litres}. */
	static GasTankBlockEntity tank(GameTestHelper helper, BlockPos pos, double litres) {
		helper.setBlock(pos, ModBlocks.OXYGEN_TANK);
		GasTankBlockEntity tank = helper.getBlockEntity(pos, GasTankBlockEntity.class);
		tank.setGasAmount(GasType.OXYGEN, litres);
		return tank;
	}

	/** Pressurisation : pièce pleine en 135 à 142 ticks, réservoir −2 700 L exactement ; 25 kW pendant le pompage. */
	@GameTest(maxTicks = 220)
	public void ventPressurizesTheRoom(GameTestHelper helper) {
		build(helper, true, false);
		GasTankBlockEntity tank = tank(helper, VENT_TANK, TANK);
		long start = helper.getLevel().getGameTime();
		helper.startSequence()
			.thenExecuteAfter(60, () -> {
				helper.assertValueEqual(vent(helper).status(), VentStatus.PRESSURIZING, "état pendant le pompage");
				helper.assertValueEqual(vent(helper).currentDemand(), PressureSettings.ventPowerMW, "puissance demandée");
			})
			.thenWaitUntil(() -> {
				Room room = PressureTests.roomAt(helper, CENTER);
				helper.assertTrue(room != null && room.oxygen() >= room.capacity() - 1.0e-9, "pièce pas encore pleine");
			})
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - start;
				helper.assertTrue(elapsed >= 135 && elapsed <= 142, "durée de pressurisation : " + elapsed + " ticks");
				helper.assertTrue(Math.abs(tank.litres() - (TANK - 2700.0)) < 1.0e-6, "réservoir : " + tank.litres());
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(vent(helper).status(), VentStatus.FULL, "état pièce pleine");
				helper.assertValueEqual(vent(helper).currentDemand(), 0.0, "puissance à l'arrêt");
			})
			.thenSucceed();
	}

	/** Dépressurisation d'une pièce pleine : vide en 135 à 142 ticks, l'O2 revient au réservoir sans perte. */
	@GameTest(maxTicks = 220)
	public void ventDepressurizesBackIntoTheTank(GameTestHelper helper) {
		build(helper, true, true);
		GasTankBlockEntity tank = tank(helper, VENT_TANK, TANK - 2700.0);
		Room room = PressureTests.compute(helper, CENTER);
		PressureTests.fill(helper, PressureTests.world(helper), room);
		long start = helper.getLevel().getGameTime();
		helper.startSequence()
			.thenWaitUntil(() -> {
				Room current = PressureTests.roomAt(helper, CENTER);
				helper.assertTrue(current != null && current.oxygen() <= 1.0e-9, "pièce pas encore vide");
			})
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - start;
				helper.assertTrue(elapsed >= 135 && elapsed <= 142, "durée de dépressurisation : " + elapsed + " ticks");
				helper.assertTrue(Math.abs(tank.litres() - TANK) < 1.0e-6, "réservoir : " + tank.litres());
			})
			.thenExecuteAfter(2, () -> helper.assertValueEqual(vent(helper).status(), VentStatus.EMPTY, "état"))
			.thenSucceed();
	}

	/** Pièce qui fuit ({@code skyAccess}) : réservoir intact, état « non étanche », aucune demande d'énergie. */
	@GameTest(skyAccess = true, maxTicks = 40)
	public void leakingRoomIsNotPressurized(GameTestHelper helper) {
		build(helper, true, false);
		helper.setBlock(new BlockPos(3, 5, 3), Blocks.AIR);
		GasTankBlockEntity tank = tank(helper, VENT_TANK, TANK);
		helper.startSequence()
			.thenExecuteAfter(20, () -> {
				helper.assertValueEqual(vent(helper).status(), VentStatus.NOT_AIRTIGHT, "état");
				helper.assertValueEqual(vent(helper).currentDemand(), 0.0, "puissance");
				helper.assertValueEqual(tank.litres(), TANK, "réservoir");
			})
			.thenSucceed();
	}

	/** Sans batterie : rien ne passe, état « en attente d'énergie ». Sans réservoir relié : « aucune réserve ». */
	@GameTest(maxTicks = 40)
	public void ventNeedsPowerAndASupply(GameTestHelper helper) {
		build(helper, false, false);
		GasTankBlockEntity tank = tank(helper, VENT_TANK, TANK);
		BlockPos otherVent = new BlockPos(1, 3, 3);
		placeVent(helper, otherVent, Direction.EAST, false);
		helper.startSequence()
			.thenExecuteAfter(20, () -> {
				helper.assertValueEqual(vent(helper).status(), VentStatus.UNPOWERED, "état sans batterie");
				helper.assertValueEqual(tank.litres(), TANK, "réservoir");
				helper.assertValueEqual(helper.getBlockEntity(otherVent, AirVentBlockEntity.class).status(), VentStatus.NO_NETWORK, "bouche sans réservoir");
				helper.assertValueEqual(PressureTests.roomAt(helper, CENTER).oxygen(), 0.0, "O2 de la pièce");
			})
			.thenSucceed();
	}

	/** Sortie contre une paroi : « sortie obstruée » ; réservoir vide : « réservoirs vides » ; pleins en dépressurisation : « pleins ». */
	@GameTest(maxTicks = 40)
	public void ventReportsBlockedEmptyAndFullTanks(GameTestHelper helper) {
		build(helper, true, false);
		tank(helper, VENT_TANK, 0.0);
		BlockPos blocked = new BlockPos(1, 3, 3);
		placeVent(helper, blocked, Direction.WEST, false);
		helper.setBlock(new BlockPos(0, 3, 3), Blocks.STONE);
		BlockPos draining = new BlockPos(5, 3, 3);
		placeVent(helper, draining, Direction.WEST, true);
		tank(helper, new BlockPos(6, 3, 3), TANK);
		Room room = PressureTests.compute(helper, CENTER);
		PressureTests.world(helper).setOxygen(room, 1000.0);
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(vent(helper).status(), VentStatus.NO_OXYGEN, "réservoir vide");
				helper.assertValueEqual(helper.getBlockEntity(blocked, AirVentBlockEntity.class).status(), VentStatus.BLOCKED, "sortie obstruée");
				helper.assertValueEqual(helper.getBlockEntity(draining, AirVentBlockEntity.class).status(), VentStatus.TANKS_FULL, "réservoirs pleins");
			})
			.thenSucceed();
	}

	/** Dépressurisation à l'air libre respirable ({@code skyAccess}, overworld) : la bouche aspire 5 L/tick dans le réservoir. */
	@GameTest(skyAccess = true, maxTicks = 60)
	public void ventDrawsOxygenFromABreathableAtmosphere(GameTestHelper helper) {
		BlockPos vent = new BlockPos(3, 0, 3);
		placeVent(helper, vent, Direction.UP, true);
		helper.setBlock(new BlockPos(2, 0, 3), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(2, 0, 3), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		GasTankBlockEntity tank = tank(helper, new BlockPos(4, 0, 3), 0.0);
		double[] mark = new double[1];
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(helper.getBlockEntity(vent, AirVentBlockEntity.class).status(), VentStatus.INTAKE, "état");
				mark[0] = tank.litres();
			})
			.thenExecuteAfter(20, () -> helper.assertTrue(Math.abs(tank.litres() - mark[0] - 20 * PressureSettings.atmosphereIntakeLitresPerTick) < 1.0e-6,
				"admission sur 20 ticks : " + (tank.litres() - mark[0])))
			.thenSucceed();
	}

	/**
	 * À bord : même pressurisation par la grille du vaisseau (batterie et réservoir embarqués). Le réservoir et la batterie sont en
	 * z = 0, contre le mur de barrières de la zone : une fois assemblé, le vaisseau est décalé d'un bloc vers le sud et posé sur un sol
	 * de pierre (y = 0), loin des barrières.
	 */
	@GameTest(maxTicks = 240)
	public void ventPressurizesOnBoard(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(1, 0, 1, 5, 0, 6)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		build(helper, true, false);
		tank(helper, VENT_TANK, TANK);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(MIN));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos center = PressureTests.local(helper, ship, CENTER);
		BlockPos localTank = PressureTests.local(helper, ship, VENT_TANK);
		if (!(ship.blockEntityHost().get(localTank) instanceof GasTankBlockEntity tank)) {
			throw helper.assertionException("réservoir absent à bord en " + localTank.toShortString());
		}
		ship.setPose(new org.joml.Vector3d(ship.getTransform().position()).add(0.0, 0.0, 1.0), ship.getTransform().rotation());
		long start = helper.getLevel().getGameTime();
		helper.startSequence()
			.thenWaitUntil(() -> {
				Room room = ship.rooms().roomAt(center);
				helper.assertTrue(room != null && room.status() == RoomStatus.SEALED && room.oxygen() >= room.capacity() - 1.0e-9, "pièce de bord pas pleine");
			})
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - start;
				helper.assertTrue(elapsed >= 135 && elapsed <= 145, "durée à bord : " + elapsed + " ticks");
				helper.assertTrue(Math.abs(tank.litres() - (TANK - 2700.0)) < 1.0e-6, "réservoir : " + tank.litres());
				ship.discard();
			})
			.thenSucceed();
	}

	/** Deux bouches : pressurisation deux fois plus rapide (± 2 ticks). */
	@GameTest(maxTicks = 160)
	public void twoVentsHalveTheTime(GameTestHelper helper) {
		build(helper, true, false);
		BlockPos second = new BlockPos(1, 3, 3);
		placeVent(helper, second, Direction.EAST, false);
		tank(helper, VENT_TANK, TANK);
		tank(helper, new BlockPos(0, 3, 3), TANK);
		long start = helper.getLevel().getGameTime();
		helper.startSequence()
			.thenWaitUntil(() -> {
				Room room = PressureTests.roomAt(helper, CENTER);
				helper.assertTrue(room != null && room.oxygen() >= room.capacity() - 1.0e-9, "pièce pas encore pleine");
			})
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - start;
				helper.assertTrue(elapsed >= 67 && elapsed <= 73, "durée avec deux bouches : " + elapsed + " ticks");
			})
			.thenSucceed();
	}
}
