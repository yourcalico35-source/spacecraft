package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

/**
 * Stations de soin (P5, étape 9) : salle médicale (soin, recharge, gaz du réseau, portée, énergie), kit de survie (soin
 * réduit, électrolyse de la glace du joueur), poste de pilotage d'un vaisseau alimenté (recharge, respiration sur
 * l'oxygène du vaisseau).
 */
public class StationGameTests {
	private static final BlockPos ROOM = new BlockPos(2, 1, 2);

	private static void battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		helper.getBlockEntity(pos, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	/** Joueur fictif en survie, l'œil à {@code distance} blocs du centre de la station (vers le sud), menu ouvert. */
	private static ServerPlayer patient(GameTestHelper helper, BlockPos station, double distance, MenuProvider menu) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos absolute = helper.absolutePos(station);
		player.snapTo(absolute.getX() + 0.5, absolute.getY() + 0.5 - player.getEyeHeight(), absolute.getZ() + 0.5 + distance, 180.0F, 0.0F);
		player.setHealth(10.0F);
		SuitRuntime suit = SuitService.runtime(player);
		suit.setEnergy(0.5);
		suit.setOxygen(50.0);
		player.openMenu(menu);
		return player;
	}

	private static void remove(GameTestHelper helper, ServerPlayer player) {
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	/** Salle médicale alimentée, réservoir d'O2 relié, joueur à 2 blocs : +1 PV/s, énergie de 0,5 à 1 en 5 s, gaz du réservoir. */
	@GameTest(maxTicks = 160)
	public void medicalRoomHealsAndRecharges(GameTestHelper helper) {
		helper.setBlock(ROOM, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH));
		battery(helper, ROOM.east());
		helper.setBlock(ROOM.west(), ModBlocks.OXYGEN_TANK);
		helper.getBlockEntity(ROOM.west(), GasTankBlockEntity.class).setGasAmount(GasType.OXYGEN, 1_000);
		MedicalRoomBlockEntity room = helper.getBlockEntity(ROOM, MedicalRoomBlockEntity.class);
		ServerPlayer player = patient(helper, ROOM, 2.0, room);
		helper.runAfterDelay(101, () -> {
			try {
				float healed = player.getHealth() - 10.0F;
				SuitRuntime suit = SuitService.runtime(player);
				helper.assertTrue(healed > 4.5F && healed <= 5.0F + 1.0e-4F, String.format(Locale.ROOT, "soin en 5 s : +%.2f PV", healed));
				helper.assertTrue(suit.energy() > 0.999, "énergie rechargée : " + suit.energy());
				helper.assertTrue(suit.oxygen() > SuitSettings.oxygenCapacity - 0.1, "oxygène rechargé : " + suit.oxygen());
				double tank = helper.getBlockEntity(ROOM.west(), GasTankBlockEntity.class).litres();
				helper.assertTrue(Math.abs(tank - (1_000 - (SuitSettings.oxygenCapacity - 50.0))) < 0.5, "pris au réservoir relié : " + tank);
				helper.assertTrue((suit.status() & SuitState.TREATED) != 0 || suit.energy() > 0.999, "soin signalé");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Trop loin (5 blocs) : menu ouvert mais aucun soin. */
	@GameTest(maxTicks = 80)
	public void medicalRoomOutOfRangeDoesNothing(GameTestHelper helper) {
		helper.setBlock(ROOM, ModBlocks.MEDICAL_ROOM);
		battery(helper, ROOM.east());
		MedicalRoomBlockEntity room = helper.getBlockEntity(ROOM, MedicalRoomBlockEntity.class);
		ServerPlayer player = patient(helper, ROOM, 5.0, room);
		helper.runAfterDelay(40, () -> {
			try {
				helper.assertTrue(player.containerMenu != player.inventoryMenu, "le menu reste ouvert à 5 blocs");
				helper.assertValueEqual(player.getHealth(), 10.0F, "aucun soin hors de portée");
				helper.assertValueEqual(room.demand(), 0.0, "aucune demande d'énergie");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Sans énergie : rien. */
	@GameTest(maxTicks = 80)
	public void medicalRoomWithoutPowerDoesNothing(GameTestHelper helper) {
		helper.setBlock(ROOM, ModBlocks.MEDICAL_ROOM);
		MedicalRoomBlockEntity room = helper.getBlockEntity(ROOM, MedicalRoomBlockEntity.class);
		ServerPlayer player = patient(helper, ROOM, 2.0, room);
		helper.runAfterDelay(40, () -> {
			try {
				helper.assertValueEqual(player.getHealth(), 10.0F, "aucun soin sans énergie");
				helper.assertValueEqual(SuitService.runtime(player).energy(), 0.5, "aucune recharge sans énergie");
				helper.assertValueEqual(room.demand(), BlockDefinitions.MEDICAL_ROOM.powerMW(), "la salle demande sa puissance");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Kit de survie : soin à 0,5 PV/s et électrolyse d'une glace du joueur faute de gaz sur le réseau. */
	@GameTest(maxTicks = 160)
	public void survivalKitHealsAndElectrolysesIce(GameTestHelper helper) {
		BlockPos kit = ROOM;
		helper.setBlock(kit, ModBlocks.SURVIVAL_KIT);
		battery(helper, kit.east());
		MachineBlockEntity machine = helper.getBlockEntity(kit, MachineBlockEntity.class);
		ServerPlayer player = patient(helper, kit, 2.0, machine);
		SuitService.runtime(player).setOxygen(10.0);
		player.getInventory().add(new ItemStack(Items.ICE, 3));
		helper.runAfterDelay(101, () -> {
			try {
				float healed = player.getHealth() - 10.0F;
				helper.assertTrue(healed > 2.2F && healed <= 2.5F + 1.0e-4F, String.format(Locale.ROOT, "soin du kit en 5 s : +%.2f PV", healed));
				helper.assertTrue(SuitService.runtime(player).oxygen() > SuitSettings.oxygenCapacity - 0.1, "O2 électrolysé : " + SuitService.runtime(player).oxygen());
				int ice = player.getInventory().countItem(Items.ICE);
				helper.assertTrue(ice == 2, "une seule glace consommée (la combinaison est pleine ensuite) : " + ice);
				helper.assertTrue(machine.respawnCell(machine.gridContext()) != null, "le kit est un point de réapparition");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Assis au poste d'un vaisseau alimenté avec un réservoir d'O2 relié au poste : énergie +5 %/s, et la respiration
	 * (casque fermé) puise l'oxygène du vaisseau, pas celui de la combinaison.
	 */
	@SuppressWarnings("removal")
	@GameTest(maxTicks = 160, environment = "spacecraft-test:ship_gravity_off")
	public void cockpitRechargesAndBreathesShipOxygen(GameTestHelper helper) {
		BlockPos cockpit = new BlockPos(2, 2, 2);
		Cockpits.place(helper, cockpit, Direction.NORTH);
		battery(helper, cockpit.east());
		// Réservoir contre le port du dos (le poste de 6 cases n'a que deux ports, décision D2 : sous le siège et au dos de la case
		// arrière du bas, derrière le siège).
		BlockPos tankPos = cockpit.south(2);
		helper.setBlock(tankPos, ModBlocks.OXYGEN_TANK);
		helper.getBlockEntity(tankPos, GasTankBlockEntity.class).setGasAmount(GasType.OXYGEN, 1_000);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(cockpit));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos cockpitLocal = GasGameTests.local(helper, ship, cockpit);
		BlockPos tankLocal = GasGameTests.local(helper, ship, tankPos);
		ServerPlayer pilot = helper.makeMockServerPlayerInLevel();
		pilot.setGameMode(GameType.SURVIVAL);
		SuitRuntime suit = SuitService.runtime(pilot);
		suit.setEnergy(0.5);
		suit.setOxygen(SuitSettings.oxygenCapacity);
		suit.set(SuitState.HELMET_CLOSED, true);
		helper.assertTrue(ship.trySeat(pilot, cockpitLocal) == InteractionResult.SUCCESS, "le joueur doit s'asseoir");
		helper.runAfterDelay(101, () -> {
			try {
				helper.assertTrue((suit.status() & SuitState.IN_COCKPIT) != 0, "assis au poste");
				double energy = suit.energy();
				helper.assertTrue(energy > 0.5 + 0.24 && energy <= 0.75 + 1.0e-6, String.format(Locale.ROOT, "énergie en 5 s : %.4f", energy));
				helper.assertValueEqual(suit.oxygen(), SuitSettings.oxygenCapacity, "la combinaison ne respire pas sa réserve");
				double tank = ((GasTankBlockEntity) ship.blockEntityHost().get(tankLocal)).litres();
				helper.assertTrue(tank < 1_000 - 90 * SuitSettings.breathPerTick, "oxygène du vaisseau respiré : " + tank);
			} finally {
				pilot.stopRiding();
				helper.getLevel().getServer().getPlayerList().remove(pilot);
				ship.discard();
			}
			helper.succeed();
		});
	}
}
