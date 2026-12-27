package com.spacecraft.test;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.life.GasTankBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.power.HydrogenEngineBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.content.menu.GasGeneratorMenu;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.ShipSync;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Gaz (P5, étapes 5 à 8) : réserve d'un réseau de convoyeurs (grilles statiques et vaisseaux), bouteilles, générateur
 * O2/H2 à la glace, propulseur à hydrogène et moteur à hydrogène.
 */
public class GasGameTests {
	private static final double EPSILON = 1.0e-6;

	private static GasPool pool(GameTestHelper helper, BlockPos relative) {
		BlockPos absolute = helper.absolutePos(relative);
		StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(absolute);
		ConveyorNetwork network = grid == null ? null : grid.conveyorNetwork(absolute);
		if (network == null) {
			throw helper.assertionException("aucun réseau de convoyeurs en " + relative.toShortString());
		}
		return network.gas();
	}

	private static GasTankBlockEntity tank(GameTestHelper helper, BlockPos relative) {
		return helper.getBlockEntity(relative, GasTankBlockEntity.class);
	}

	private static void facing(GameTestHelper helper, BlockPos pos, Block block, Direction direction) {
		helper.setBlock(pos, block.defaultBlockState().setValue(SEBlock.FACING, direction));
	}

	private static void battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		helper.getBlockEntity(pos, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	private static ItemStack bottle(Item item, double litres) {
		ItemStack stack = new ItemStack(item);
		GasBottleItem.setLitres(stack, litres);
		return stack;
	}

	// --- Réseau et réservoirs ------------------------------------------------------------------------

	/**
	 * Deux réservoirs d'O2 reliés par un tube, l'un rempli à 10 000 L : la réserve en voit 10 000 ; une extraction de 4000
	 * se répartit au prorata du contenu, une insertion au prorata de la place libre. Un réservoir isolé n'est pas vu.
	 */
	@GameTest(maxTicks = 40)
	public void tanksShareTheirNetworkPool(GameTestHelper helper) {
		BlockPos a = new BlockPos(1, 1, 1);
		BlockPos b = new BlockPos(3, 1, 1);
		BlockPos lone = new BlockPos(5, 1, 1);
		helper.setBlock(a, ModBlocks.OXYGEN_TANK);
		helper.setBlock(a.east(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(b, ModBlocks.OXYGEN_TANK);
		helper.setBlock(lone, ModBlocks.OXYGEN_TANK);
		tank(helper, a).setGasAmount(GasType.OXYGEN, 10_000);
		tank(helper, lone).setGasAmount(GasType.OXYGEN, 5_000);
		helper.runAfterDelay(2, () -> {
			GasPool pool = pool(helper, a);
			helper.assertTrue(pool == pool(helper, b), "même réseau par le tube");
			helper.assertValueEqual(pool.available(GasType.OXYGEN), 10_000.0, "O2 disponible (le réservoir isolé n'est pas vu)");
			helper.assertTrue(Math.abs(pool.extract(GasType.OXYGEN, 4_000) - 4_000) < EPSILON, "extraction de 4000 L");
			helper.assertTrue(Math.abs(tank(helper, a).litres() - 6_000) < EPSILON && tank(helper, b).litres() == 0.0,
				"prorata du contenu : " + tank(helper, a).litres() + " / " + tank(helper, b).litres());
			double inserted = pool.insert(GasType.OXYGEN, 3_400);
			helper.assertTrue(Math.abs(inserted - 3_400) < EPSILON, "insertion de 3400 L");
			helper.assertTrue(Math.abs(tank(helper, a).litres() - (6_000 + 3_400 * 14_000.0 / 34_000.0)) < EPSILON,
				"prorata de la place libre : " + tank(helper, a).litres());
			helper.assertTrue(Math.abs(tank(helper, b).litres() - 3_400 * 20_000.0 / 34_000.0) < EPSILON, "second réservoir : " + tank(helper, b).litres());
			helper.assertValueEqual(tank(helper, lone).litres(), 5_000.0, "le réservoir isolé est intact");
			helper.succeed();
		});
	}

	/** Clic d'une bouteille vide sur un réservoir : bouteille pleine, réservoir diminué d'autant. */
	@GameTest(maxTicks = 40)
	public void bottleFillsFromTank(GameTestHelper helper) {
		BlockPos pos = new BlockPos(1, 1, 1);
		helper.setBlock(pos, ModBlocks.OXYGEN_TANK);
		tank(helper, pos).setGasAmount(GasType.OXYGEN, 1_000);
		helper.runAfterDelay(2, () -> {
			Player player = helper.makeMockPlayer(GameType.SURVIVAL);
			ItemStack stack = bottle(ModItems.OXYGEN_BOTTLE, 0.0);
			player.setItemInHand(InteractionHand.MAIN_HAND, stack);
			helper.useBlock(pos, player);
			helper.assertValueEqual(GasBottleItem.litres(player.getMainHandItem()), BlockDefinitions.GAS_BOTTLE_LITRES, "bouteille pleine");
			helper.assertTrue(Math.abs(tank(helper, pos).litres() - (1_000 - BlockDefinitions.GAS_BOTTLE_LITRES)) < EPSILON,
				"réservoir : " + tank(helper, pos).litres());
			// Une bouteille d'hydrogène ne se remplit pas sur un réservoir d'oxygène.
			ItemStack hydrogen = bottle(ModItems.HYDROGEN_BOTTLE, 0.0);
			player.setItemInHand(InteractionHand.MAIN_HAND, hydrogen);
			helper.useBlock(pos, player);
			helper.assertValueEqual(GasBottleItem.litres(player.getMainHandItem()), 0.0, "mauvais gaz");
			helper.succeed();
		});
	}

	/** Combinaison sous 25 % avec une bouteille dans l'inventaire : remplie, la bouteille vidée d'autant. */
	@GameTest(maxTicks = 40)
	public void suitRefillsFromBottlesBelowAQuarter(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			SuitService.runtime(player).setOxygen(20.0);
			SuitService.runtime(player).setHydrogen(60.0);
			player.getInventory().add(bottle(ModItems.OXYGEN_BOTTLE, 100.0));
			player.getInventory().add(bottle(ModItems.HYDROGEN_BOTTLE, 100.0));
			helper.runAfterDelay(2, () -> {
				helper.assertTrue(SuitService.runtime(player).oxygen() > SuitSettings.oxygenCapacity - 0.1, "O2 rempli depuis la bouteille");
				helper.assertValueEqual(SuitService.runtime(player).hydrogen(), 60.0, "H2 au-dessus de 25 % : pas de recharge");
				ItemStack oxygen = findBottle(player, ModItems.OXYGEN_BOTTLE.asItem());
				helper.assertTrue(Math.abs(GasBottleItem.litres(oxygen) - (20.0 + 2 * SuitSettings.breathPerTick)) < 0.1,
					"bouteille vidée de ce qui manquait : " + GasBottleItem.litres(oxygen));
				helper.getLevel().getServer().getPlayerList().remove(player);
				helper.succeed();
			});
		} catch (RuntimeException e) {
			helper.getLevel().getServer().getPlayerList().remove(player);
			throw e;
		}
	}

	private static ItemStack findBottle(ServerPlayer player, Item item) {
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			if (player.getInventory().getItem(slot).is(item)) {
				return player.getInventory().getItem(slot);
			}
		}
		return ItemStack.EMPTY;
	}

	/** Bouteille utilisée dans le vide : son gaz passe dans la combinaison, dans la limite de la place. */
	@GameTest(maxTicks = 20)
	public void bottleUseTransfersIntoTheSuit(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			SuitService.runtime(player).setHydrogen(40.0);
			ItemStack stack = bottle(ModItems.HYDROGEN_BOTTLE, 100.0);
			player.setItemInHand(InteractionHand.MAIN_HAND, stack);
			stack.getItem().use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
			helper.assertValueEqual(SuitService.runtime(player).hydrogen(), SuitSettings.hydrogenCapacity, "H2 de la combinaison plein");
			helper.assertTrue(Math.abs(GasBottleItem.litres(player.getMainHandItem()) - 40.0) < EPSILON, "reste dans la bouteille");
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
		helper.succeed();
	}

	/** Les mêmes règles à bord d'un vaisseau assemblé : réserve du réseau de bord, bouteille remplie au réservoir de bord. */
	@GameTest(maxTicks = 40, environment = "spacecraft-test:ship_gravity_off")
	public void gasWorksAboardShips(GameTestHelper helper) {
		BlockPos a = new BlockPos(1, 1, 1);
		helper.setBlock(a, ModBlocks.HYDROGEN_TANK);
		helper.setBlock(a.east(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(a.east(2), ModBlocks.HYDROGEN_TANK);
		tank(helper, a).setGasAmount(GasType.HYDROGEN, 8_000);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(a));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		helper.runAfterDelay(2, () -> {
			try {
				ShipBlockEntityHost host = ship.blockEntityHost();
				GasPool pool = host.grid().conveyorNetwork(local(helper, ship, a)).gas();
				helper.assertValueEqual(pool.available(GasType.HYDROGEN), 8_000.0, "H2 du réseau de bord");
				helper.assertValueEqual(pool.capacity(GasType.HYDROGEN), 2 * BlockDefinitions.HYDROGEN_TANK.capacityLitres(), "capacité de bord");
				Player player = helper.makeMockPlayer(GameType.SURVIVAL);
				player.setItemInHand(InteractionHand.MAIN_HAND, bottle(ModItems.HYDROGEN_BOTTLE, 0.0));
				BlockPos far = local(helper, ship, a.east(2));
				BlockState state = ship.getBlockState(far);
				((GasTankBlock) state.getBlock()).useInGrid(host.context(), state, far, player,
					new BlockHitResult(Vec3.ZERO, Direction.UP, far, false));
				helper.assertValueEqual(GasBottleItem.litres(player.getMainHandItem()), BlockDefinitions.GAS_BOTTLE_LITRES, "bouteille remplie à bord");
				helper.assertTrue(Math.abs(pool.available(GasType.HYDROGEN) - 7_900) < EPSILON, "pris au réseau, pas au seul réservoir cliqué");
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Générateur O2/H2 ----------------------------------------------------------------------------

	/** Générateur, batterie, réservoirs d'O2 et d'H2 voisins ; renvoie la position du générateur. */
	private static BlockPos generatorSetup(GameTestHelper helper, boolean powered, boolean tanks) {
		BlockPos generator = new BlockPos(2, 1, 2);
		helper.setBlock(generator, ModBlocks.OXYGEN_HYDROGEN_GENERATOR);
		if (powered) {
			battery(helper, generator.north());
		}
		if (tanks) {
			helper.setBlock(generator.east(), ModBlocks.OXYGEN_TANK);
			helper.setBlock(generator.west(), ModBlocks.HYDROGEN_TANK);
		}
		return generator;
	}

	/** Une glace donne 100 L d'O2 et 200 L d'H2 dans les réservoirs, à la puissance d'une raffinerie. */
	@GameTest(maxTicks = 100)
	public void generatorElectrolysesIceIntoTanks(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, true, true);
		GasGeneratorBlockEntity entity = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		entity.setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.ICE));
		double[] demand = {0.0};
		helper.onEachTick(() -> demand[0] = Math.max(demand[0], entity.demand()));
		helper.succeedWhen(() -> {
			double oxygen = tank(helper, generator.east()).litres();
			double hydrogen = tank(helper, generator.west()).litres();
			helper.assertTrue(Math.abs(oxygen - 100.0) < 1.0e-6 && Math.abs(hydrogen - 200.0) < 1.0e-6,
				String.format(Locale.ROOT, "O2 %.2f L, H2 %.2f L", oxygen, hydrogen));
			helper.assertTrue(entity.getItem(GasGeneratorBlockEntity.SLOT_ICE).isEmpty() && entity.iceReserve() < 1.0e-9, "glace consommée");
			helper.assertValueEqual(demand[0], BlockDefinitions.REFINERY.powerMW(), "demande électrique pendant le travail");
		});
	}

	/** La glace compactée vaut 9 unités. */
	@GameTest(maxTicks = 400)
	public void packedIceIsWorthNine(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, true, true);
		helper.getBlockEntity(generator, GasGeneratorBlockEntity.class).setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.PACKED_ICE));
		helper.succeedWhen(() -> {
			double oxygen = tank(helper, generator.east()).litres();
			helper.assertTrue(Math.abs(oxygen - 900.0) < 1.0e-6, String.format(Locale.ROOT, "O2 %.2f L", oxygen));
			helper.assertTrue(Math.abs(tank(helper, generator.west()).litres() - 1_800.0) < 1.0e-6, "H2 1800 L");
		});
	}

	/** Sans énergie : rien n'est produit, la glace reste, le générateur demande de l'énergie. */
	@GameTest(maxTicks = 60)
	public void generatorWithoutPowerProducesNothing(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, false, true);
		GasGeneratorBlockEntity entity = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		entity.setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.ICE, 3));
		helper.runAfterDelay(40, () -> {
			helper.assertValueEqual(tank(helper, generator.east()).litres(), 0.0, "aucun oxygène");
			helper.assertValueEqual(entity.getItem(GasGeneratorBlockEntity.SLOT_ICE).getCount(), 3, "glace intacte");
			helper.assertTrue(entity.status() == GasGeneratorBlockEntity.Status.NO_POWER, "état : " + entity.status());
			helper.assertValueEqual(entity.demand(), BlockDefinitions.REFINERY.powerMW(), "il demande l'énergie d'une raffinerie");
			helper.succeed();
		});
	}

	/** Réservoirs et tampons pleins : production arrêtée, plus de demande, la glace reste. */
	@GameTest(maxTicks = 60)
	public void fullTanksStopTheGenerator(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, true, true);
		GasGeneratorBlockEntity entity = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		tank(helper, generator.east()).setGasAmount(GasType.OXYGEN, BlockDefinitions.OXYGEN_TANK.capacityLitres());
		tank(helper, generator.west()).setGasAmount(GasType.HYDROGEN, BlockDefinitions.HYDROGEN_TANK.capacityLitres());
		entity.setGasAmount(GasType.OXYGEN, BlockDefinitions.OXYGEN_HYDROGEN_GENERATOR.oxygenBuffer());
		entity.setGasAmount(GasType.HYDROGEN, BlockDefinitions.OXYGEN_HYDROGEN_GENERATOR.hydrogenBuffer());
		entity.setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.ICE, 2));
		helper.runAfterDelay(30, () -> {
			helper.assertTrue(entity.status() == GasGeneratorBlockEntity.Status.FULL, "état : " + entity.status());
			helper.assertValueEqual(entity.demand(), 0.0, "plus aucune demande");
			helper.assertValueEqual(entity.getItem(GasGeneratorBlockEntity.SLOT_ICE).getCount(), 2, "glace intacte");
			helper.succeed();
		});
	}

	/** La glace est tirée d'un conteneur cargo relié. */
	@GameTest(maxTicks = 100)
	public void generatorPullsIceFromCargo(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, true, true);
		BlockPos cargo = generator.south();
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).setItem(0, new ItemStack(Items.ICE, 5));
		helper.succeedWhen(() -> {
			int left = helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).getItem(0).getCount();
			helper.assertTrue(left < 5, "glace tirée du cargo : il en reste " + left);
			helper.assertTrue(tank(helper, generator.east()).litres() > 0.0, "oxygène produit");
		});
	}

	/** Sans réservoir, une bouteille se remplit dans les tampons du générateur. */
	@GameTest(maxTicks = 100)
	public void bottleFillsFromGeneratorBuffer(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, true, false);
		GasGeneratorBlockEntity entity = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		entity.setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.ICE, 4));
		helper.succeedWhen(() -> {
			helper.assertTrue(entity.gasAmount(GasType.OXYGEN) >= 100.0, "tampon d'O2 : " + entity.gasAmount(GasType.OXYGEN));
			Player player = helper.makeMockPlayer(GameType.SURVIVAL);
			player.setItemInHand(InteractionHand.MAIN_HAND, bottle(ModItems.OXYGEN_BOTTLE, 0.0));
			double before = entity.gasAmount(GasType.OXYGEN);
			helper.useBlock(generator, player);
			helper.assertValueEqual(GasBottleItem.litres(player.getMainHandItem()), BlockDefinitions.GAS_BOTTLE_LITRES, "bouteille remplie");
			helper.assertTrue(Math.abs(before - entity.gasAmount(GasType.OXYGEN) - BlockDefinitions.GAS_BOTTLE_LITRES) < 1.0e-6, "pris au tampon");
		});
	}

	private static double bottleLitres(GasGeneratorBlockEntity generator, int bottle) {
		return GasBottleItem.litres(generator.getItem(GasGeneratorBlockEntity.SLOT_BOTTLES + bottle));
	}

	/**
	 * Cases à bouteilles, sans énergie : deux bouteilles d'O2 (vide, à 40 L) et une pleine, une d'H2 dont il n'y a pas de gaz.
	 * Remplies peu à peu, exactement ce que le réservoir a perdu ; l'H2 arrive ensuite et remplit la dernière.
	 */
	@GameTest(maxTicks = 100)
	public void bottleSlotsFillFromTheNetwork(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, false, true);
		tank(helper, generator.east()).setGasAmount(GasType.OXYGEN, 1_000);
		GasGeneratorBlockEntity entity = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		helper.runAfterDelay(2, () -> {
			entity.setItem(GasGeneratorBlockEntity.SLOT_BOTTLES, bottle(ModItems.OXYGEN_BOTTLE, 0.0));
			entity.setItem(GasGeneratorBlockEntity.SLOT_BOTTLES + 1, bottle(ModItems.HYDROGEN_BOTTLE, 0.0));
			entity.setItem(GasGeneratorBlockEntity.SLOT_BOTTLES + 2, bottle(ModItems.OXYGEN_BOTTLE, 100.0));
			entity.setItem(GasGeneratorBlockEntity.SLOT_BOTTLES + 5, bottle(ModItems.OXYGEN_BOTTLE, 40.0));
		});
		helper.runAfterDelay(7, () -> {
			double first = bottleLitres(entity, 0);
			helper.assertTrue(first > 0.0 && first < 100.0, "remplissage progressif : " + first + " L");
			helper.assertTrue(Math.abs(bottleLitres(entity, 5) - 40.0 - first) < 1.0e-3, "même débit pour chaque bouteille");
		});
		helper.runAfterDelay(30, () -> {
			helper.assertValueEqual(bottleLitres(entity, 0), 100.0, "bouteille vide remplie");
			helper.assertValueEqual(bottleLitres(entity, 5), 100.0, "bouteille entamée remplie");
			helper.assertValueEqual(bottleLitres(entity, 2), 100.0, "bouteille pleine inchangée");
			helper.assertValueEqual(bottleLitres(entity, 1), 0.0, "pas d'hydrogène dans le réseau");
			helper.assertTrue(Math.abs(tank(helper, generator.east()).litres() - 840.0) < 1.0e-6, "réservoir : " + tank(helper, generator.east()).litres());
			tank(helper, generator.west()).setGasAmount(GasType.HYDROGEN, 70);
		});
		helper.runAfterDelay(60, () -> {
			helper.assertTrue(Math.abs(bottleLitres(entity, 1) - 70.0) < 1.0e-3, "tout l'hydrogène du réseau : " + bottleLitres(entity, 1));
			helper.assertTrue(tank(helper, generator.west()).litres() < 1.0e-6, "réservoir d'H2 vidé");
			helper.succeed();
		});
	}

	/** Générateur relié à rien : une bouteille se remplit de ses tampons ; éteint, il ne remplit rien. */
	@GameTest(maxTicks = 100)
	public void bottleSlotsUseTheBuffersAndTheSwitch(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, false, false);
		GasGeneratorBlockEntity entity = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		entity.setGasAmount(GasType.OXYGEN, 150);
		entity.setEnabled(false);
		entity.setItem(GasGeneratorBlockEntity.SLOT_BOTTLES + 3, bottle(ModItems.OXYGEN_BOTTLE, 0.0));
		helper.runAfterDelay(30, () -> {
			helper.assertValueEqual(bottleLitres(entity, 3), 0.0, "générateur éteint");
			entity.setEnabled(true);
		});
		helper.runAfterDelay(60, () -> {
			helper.assertValueEqual(bottleLitres(entity, 3), 100.0, "bouteille remplie des tampons");
			helper.assertTrue(Math.abs(entity.gasAmount(GasType.OXYGEN) - 50.0) < 1.0e-6, "tampon : " + entity.gasAmount(GasType.OXYGEN));
			helper.succeed();
		});
	}

	/**
	 * Écran du générateur : Maj + clic range une bouteille à remplir dans sa case, laisse une pleine dans l'inventaire et reprend
	 * celle d'une case ; une case à bouteille refuse tout le reste. Entonnoirs : la glace seule, comme avant.
	 */
	@GameTest(maxTicks = 40)
	public void bottleSlotsInTheMenu(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, false, false);
		GasGeneratorBlockEntity entity = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		player.getInventory().setItem(9, bottle(ModItems.HYDROGEN_BOTTLE, 30.0));
		player.getInventory().setItem(10, bottle(ModItems.OXYGEN_BOTTLE, 100.0));
		player.getInventory().setItem(11, new ItemStack(Items.ICE, 7));
		GasGeneratorMenu menu = (GasGeneratorMenu) entity.createMenu(1, player.getInventory(), player);
		int inventory = GasGeneratorBlockEntity.SLOT_COUNT;
		menu.quickMoveStack(player, inventory);
		menu.quickMoveStack(player, inventory + 1);
		menu.quickMoveStack(player, inventory + 2);
		helper.assertTrue(entity.getItem(GasGeneratorBlockEntity.SLOT_BOTTLES).is(ModItems.HYDROGEN_BOTTLE) && bottleLitres(entity, 0) == 30.0,
			"bouteille entamée dans la première case, contenu gardé");
		helper.assertTrue(entity.getItem(GasGeneratorBlockEntity.SLOT_BOTTLES + 1).isEmpty(), "une bouteille pleine n'y va pas");
		helper.assertValueEqual(entity.getItem(GasGeneratorBlockEntity.SLOT_ICE).getCount(), 7, "glace dans sa case");
		menu.quickMoveStack(player, GasGeneratorBlockEntity.SLOT_BOTTLES);
		helper.assertTrue(entity.getItem(GasGeneratorBlockEntity.SLOT_BOTTLES).isEmpty(), "bouteille reprise");
		int bottles = player.getInventory().countItem(ModItems.HYDROGEN_BOTTLE) * 10 + player.getInventory().countItem(ModItems.OXYGEN_BOTTLE);
		helper.assertValueEqual(bottles, 11, "une bouteille de chaque dans l'inventaire");
		for (int slot = 0; slot < GasGeneratorBlockEntity.SLOT_COUNT; slot++) {
			boolean ice = slot == GasGeneratorBlockEntity.SLOT_ICE;
			helper.assertValueEqual(menu.getSlot(slot).mayPlace(new ItemStack(Items.ICE)), ice, "glace, case " + slot);
			helper.assertValueEqual(menu.getSlot(slot).mayPlace(bottle(ModItems.OXYGEN_BOTTLE, 0.0)), !ice, "bouteille, case " + slot);
			helper.assertFalse(menu.getSlot(slot).mayPlace(new ItemStack(Items.GLASS_BOTTLE)), "fiole vanilla, case " + slot);
			for (Direction side : Direction.values()) {
				helper.assertFalse(entity.canPlaceItemThroughFace(slot, bottle(ModItems.OXYGEN_BOTTLE, 0.0), side)
					|| entity.canTakeItemThroughFace(slot, bottle(ModItems.OXYGEN_BOTTLE, 100.0), side), "entonnoir, case " + slot);
			}
		}
		helper.succeed();
	}

	/** Sauvegarde : bouteilles, contenu et case gardés ; un générateur d'avant (une seule case) garde sa glace. */
	@GameTest(maxTicks = 40)
	public void bottleSlotsAreSaved(GameTestHelper helper) {
		BlockPos generator = generatorSetup(helper, false, false);
		GasGeneratorBlockEntity entity = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		var registries = helper.getLevel().registryAccess();
		entity.setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.PACKED_ICE, 3));
		CompoundTag before = entity.saveWithFullMetadata(registries);
		entity.setItem(GasGeneratorBlockEntity.SLOT_BOTTLES + 4, bottle(ModItems.OXYGEN_BOTTLE, 62.5));
		CompoundTag after = entity.saveWithFullMetadata(registries);
		GasGeneratorBlockEntity old = (GasGeneratorBlockEntity) BlockEntity.loadStatic(entity.getBlockPos(), entity.getBlockState(), before, registries);
		GasGeneratorBlockEntity read = (GasGeneratorBlockEntity) BlockEntity.loadStatic(entity.getBlockPos(), entity.getBlockState(), after, registries);
		helper.assertValueEqual(old.getItem(GasGeneratorBlockEntity.SLOT_ICE).getCount(), 3, "glace d'avant");
		helper.assertValueEqual(old.getContainerSize(), GasGeneratorBlockEntity.SLOT_COUNT, "cases d'un générateur d'avant");
		helper.assertValueEqual(read.getItem(GasGeneratorBlockEntity.SLOT_ICE).getCount(), 3, "glace");
		helper.assertValueEqual(bottleLitres(read, 4), 62.5, "contenu de la bouteille");
		helper.succeed();
	}

	// --- Moteur à hydrogène -----------------------------------------------------------------------------

	/**
	 * Moteur, réservoir d'H2 et raffinerie au travail (120 kW) : le moteur la sert et brûle 1,2 L/tick. Raffinerie de 2×4×2 cases
	 * au nord du moteur, dos contre lui (case principale (2,2,1), empreinte x 2–3, y 1–4, z 1–2).
	 */
	@GameTest(maxTicks = 200)
	public void hydrogenEnginePowersTheGrid(GameTestHelper helper) {
		BlockPos engine = new BlockPos(2, 1, 3);
		helper.setBlock(engine, ModBlocks.HYDROGEN_ENGINE);
		helper.setBlock(engine.east(), ModBlocks.HYDROGEN_TANK);
		BlockPos refinery = new BlockPos(2, 2, 1);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		tank(helper, engine.east()).setGasAmount(GasType.HYDROGEN, 10_000);
		helper.getBlockEntity(refinery, MachineBlockEntity.class).setItem(0, new ItemStack(ModItems.raw(OreType.NICKEL), 64));
		HydrogenEngineBlockEntity entity = helper.getBlockEntity(engine, HydrogenEngineBlockEntity.class);
		double[] sample = {Double.NaN};
		helper.runAfterDelay(80, () -> {
			helper.assertTrue(entity.buffer() > BlockDefinitions.HYDROGEN_ENGINE.bufferLitres() - 30.0, "tampon rempli depuis le réseau : " + entity.buffer());
			sample[0] = tank(helper, engine.east()).litres();
		});
		helper.runAfterDelay(100, () -> {
			PowerReport report = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(engine)).power().lastReport();
			helper.assertTrue(Math.abs(report.fuelUsed() - BlockDefinitions.REFINERY.powerMW()) < 1.0e-9,
				"puissance du moteur : " + report.fuelUsed());
			double burnt = sample[0] - tank(helper, engine.east()).litres();
			double expected = 20 * BlockDefinitions.REFINERY.powerMW() / BlockDefinitions.HYDROGEN_ENGINE.maxOutputMW()
				* BlockDefinitions.HYDROGEN_ENGINE.hydrogenPerTick();
			helper.assertTrue(Math.abs(burnt - expected) < 0.05, String.format(Locale.ROOT, "H2 brûlé en 20 ticks : %.3f L (attendu %.3f)", burnt, expected));
			helper.succeed();
		});
	}

	/** Moteur arrêté, ou sans hydrogène : aucune production. */
	@GameTest(maxTicks = 60)
	public void hydrogenEngineOffOrDryProducesNothing(GameTestHelper helper) {
		BlockPos dry = new BlockPos(1, 1, 1);
		helper.setBlock(dry, ModBlocks.HYDROGEN_ENGINE);
		BlockPos off = new BlockPos(4, 1, 1);
		helper.setBlock(off, ModBlocks.HYDROGEN_ENGINE);
		helper.setBlock(off.east(), ModBlocks.HYDROGEN_TANK);
		tank(helper, off.east()).setGasAmount(GasType.HYDROGEN, 5_000);
		helper.getBlockEntity(off, HydrogenEngineBlockEntity.class).setEnabled(false);
		helper.runAfterDelay(30, () -> {
			helper.assertValueEqual(helper.getBlockEntity(dry, HydrogenEngineBlockEntity.class).availableOutput(), 0.0, "sans hydrogène");
			helper.assertValueEqual(helper.getBlockEntity(off, HydrogenEngineBlockEntity.class).availableOutput(), 0.0, "moteur arrêté");
			helper.assertValueEqual(tank(helper, off.east()).litres(), 5_000.0, "un moteur arrêté ne puise rien");
			helper.succeed();
		});
	}

	/** Ordre de résolution : le solaire d'abord, le moteur complète (raffinerie de 2×4×2 au nord du moteur, dos contre lui). */
	@GameTest(maxTicks = 200, skyAccess = true)
	public void solarIsUsedBeforeTheEngine(GameTestHelper helper) {
		helper.setTime(6000);
		BlockPos engine = new BlockPos(2, 1, 3);
		helper.setBlock(engine, ModBlocks.HYDROGEN_ENGINE);
		helper.setBlock(engine.east(), ModBlocks.HYDROGEN_TANK);
		helper.setBlock(engine.west(), ModBlocks.SOLAR_PANEL);
		BlockPos refinery = new BlockPos(2, 2, 1);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		tank(helper, engine.east()).setGasAmount(GasType.HYDROGEN, 10_000);
		helper.getBlockEntity(refinery, MachineBlockEntity.class).setItem(0, new ItemStack(ModItems.raw(OreType.NICKEL), 64));
		helper.succeedWhen(() -> {
			PowerReport report = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(engine)).power().lastReport();
			helper.assertTrue(report.renewableAvailable() > 0.0, "le panneau produit");
			double renewableForLoad = Math.min(report.renewableAvailable(), BlockDefinitions.REFINERY.powerMW());
			helper.assertTrue(Math.abs(report.fuelUsed() - (BlockDefinitions.REFINERY.powerMW() - renewableForLoad)) < 1.0e-9,
				String.format(Locale.ROOT, "solaire %.4f MW, moteur %.4f MW", report.renewableUsed(), report.fuelUsed()));
		});
	}

	// --- Propulseur à hydrogène -------------------------------------------------------------------------

	/**
	 * Vaisseau : poste, réservoir d'H2, propulseur H2 tuyère vers le bas sous le réservoir, sans batterie ni électricité.
	 * Il décolle à la commande « monter » ; l'H2 baisse de 10 L par tick à pleine commande ; le statut du pilote donne le
	 * remplissage. Réservoir vidé : poussée nulle, il retombe. Ciel ouvert : à 20 g, le vaisseau heurterait vite le plafond
	 * de barrières de la structure, et le choc (P4) détruirait son réservoir.
	 */
	@GameTest(maxTicks = 120, skyAccess = true, environment = "spacecraft-test:ship_gravity")
	public void hydrogenThrusterLiftsAShipWithoutElectricity(GameTestHelper helper) {
		BlockPos cockpit = new BlockPos(2, 3, 2);
		Cockpits.place(helper, cockpit, Direction.NORTH);
		helper.setBlock(cockpit.east(), ModBlocks.HYDROGEN_TANK);
		helper.setBlock(cockpit.east().below(), FootprintThrusters.state(ModBlocks.HYDROGEN_THRUSTER, Direction.DOWN));
		tank(helper, cockpit.east()).setGasAmount(GasType.HYDROGEN, 1_000);
		boolean gravityBefore = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = true;
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(cockpit));
		if (!result.success()) {
			ShipSettings.gravityEnabled = gravityBefore;
			throw helper.assertionException("assemblage refusé : " + result.message().getString());
		}
		ShipEntity ship = result.ship();
		BlockPos tankLocal = local(helper, ship, cockpit.east());
		BlockPos thrusterLocal = local(helper, ship, cockpit.east().below());
		double startY = ship.getTransform().position().y();
		double[] litres = new double[2];
		helper.onEachTick(() -> {
			if (!ship.isRemoved()) {
				ship.applyPilotInput(new PilotInput(0, 1, 0, 0, 0, 0), false);
			}
		});
		helper.runAfterDelay(10, () -> litres[0] = hostedTank(helper, ship, tankLocal).litres());
		helper.runAfterDelay(30, () -> {
			try {
				litres[1] = hostedTank(helper, ship, tankLocal).litres();
				helper.assertTrue(ship.getTransform().position().y() > startY + 1.0, "le vaisseau doit décoller : " + (ship.getTransform().position().y() - startY));
				double burnt = litres[0] - litres[1];
				helper.assertTrue(Math.abs(burnt - 20 * BlockDefinitions.HYDROGEN_THRUSTER_FLOW) <= BlockDefinitions.HYDROGEN_THRUSTER_FLOW + 1.0e-6,
					String.format(Locale.ROOT, "H2 brûlé en 20 ticks : %.2f L", burnt));
				float fraction = ShipSync.pilotStatus(ship, -1).hydrogenFraction();
				helper.assertTrue(Math.abs(fraction - litres[1] / BlockDefinitions.HYDROGEN_TANK.capacityLitres()) < 1.0e-4, "statut du pilote : " + fraction);
				helper.assertValueEqual(ShipSync.pilotStatus(ship, -1).oxygenFraction(), -1.0F, "aucun réservoir d'O2");
				hostedTank(helper, ship, tankLocal).setGasAmount(GasType.HYDROGEN, 0.0);
			} catch (RuntimeException | AssertionError e) {
				ShipSettings.gravityEnabled = gravityBefore;
				ship.discard();
				throw e;
			}
		});
		double[] apex = new double[1];
		helper.runAfterDelay(34, () -> apex[0] = ship.getVelocity().y());
		helper.runAfterDelay(44, () -> {
			try {
				helper.assertTrue(ship.getVelocity().y() < apex[0] - 1.0, "sans hydrogène, plus de poussée : " + ship.getVelocity().y());
				ThrusterBlockEntity thruster = (ThrusterBlockEntity) ship.blockEntityHost().get(thrusterLocal);
				helper.assertValueEqual(thruster.fuelSatisfaction(), 0.0, "carburant reçu");
			} finally {
				ShipSettings.gravityEnabled = gravityBefore;
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Un propulseur H2 relié à rien ne pousse pas, même avec un réservoir plein ailleurs à bord. */
	@GameTest(maxTicks = 60, environment = "spacecraft-test:ship_gravity_off")
	public void unconnectedHydrogenThrusterDoesNotPush(GameTestHelper helper) {
		BlockPos cockpit = new BlockPos(2, 2, 2);
		Cockpits.place(helper, cockpit, Direction.NORTH);
		helper.setBlock(cockpit.east(), ModBlocks.HYDROGEN_TANK);
		helper.setBlock(cockpit.west(), ModBlocks.LIGHT_ARMOR_BLOCK);
		// La tuyère touche l'armure, pas le réservoir : relié à rien.
		helper.setBlock(cockpit.west().below(), FootprintThrusters.state(ModBlocks.HYDROGEN_THRUSTER, Direction.DOWN));
		tank(helper, cockpit.east()).setGasAmount(GasType.HYDROGEN, 10_000);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(cockpit));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos tankLocal = local(helper, ship, cockpit.east());
		helper.onEachTick(() -> {
			if (!ship.isRemoved()) {
				ship.applyPilotInput(new PilotInput(0, 1, 0, 0, 0, 0), false);
			}
		});
		helper.runAfterDelay(20, () -> {
			try {
				helper.assertTrue(ship.getVelocity().length() < 1.0e-6, "aucune poussée : " + ship.getVelocity());
				helper.assertValueEqual(hostedTank(helper, ship, tankLocal).litres(), 10_000.0, "réservoir intact");
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Construction (P4) ---------------------------------------------------------------------------

	/**
	 * Sous leur seuil critique (P4), réservoir, générateur et moteur restent des nœuds du réseau mais n'échangent rien : le
	 * réservoir d'O2 n'est plus vu par la réserve (ni puisé ni rempli), le générateur ne produit ni ne demande rien, le
	 * moteur ne puise pas l'H2 voisin. Soudés jusqu'au bout, tout repart.
	 */
	@GameTest(maxTicks = 240)
	public void gasBlocksBelowCriticalThresholdDoNothing(GameTestHelper helper) {
		BlockPos oxygen = new BlockPos(1, 1, 1);
		BlockPos generator = new BlockPos(2, 1, 1);
		BlockPos hydrogen = new BlockPos(3, 1, 1);
		BlockPos engine = new BlockPos(4, 1, 1);
		// Seuils (ordinateur monté) : réservoir 451, générateur 471, moteur 491 ; 11 points dessous.
		partial(helper, oxygen, ModBlocks.OXYGEN_TANK, new ConstructionState(8, 440.0F));
		partial(helper, generator, ModBlocks.OXYGEN_HYDROGEN_GENERATOR, new ConstructionState(8, 460.0F));
		helper.setBlock(hydrogen, ModBlocks.HYDROGEN_TANK);
		partial(helper, engine, ModBlocks.HYDROGEN_ENGINE, new ConstructionState(8, 480.0F));
		battery(helper, new BlockPos(5, 1, 1));
		tank(helper, oxygen).setGasAmount(GasType.OXYGEN, 1_000);
		tank(helper, hydrogen).setGasAmount(GasType.HYDROGEN, 1_000);
		GasGeneratorBlockEntity electrolyser = helper.getBlockEntity(generator, GasGeneratorBlockEntity.class);
		electrolyser.setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.ICE, 16));
		HydrogenEngineBlockEntity motor = helper.getBlockEntity(engine, HydrogenEngineBlockEntity.class);
		helper.startSequence()
			.thenExecuteAfter(40, () -> {
				GasPool pool = pool(helper, hydrogen);
				helper.assertTrue(!pool.handles(GasType.OXYGEN) && pool.available(GasType.OXYGEN) == 0.0,
					"réserve d'O2 d'un réservoir et d'un générateur non fonctionnels : " + pool.available(GasType.OXYGEN));
				helper.assertValueEqual(tank(helper, oxygen).litres(), 1_000.0, "réservoir d'O2 intact");
				helper.assertValueEqual(electrolyser.getItem(GasGeneratorBlockEntity.SLOT_ICE).getCount(), 16, "glace d'un générateur non fonctionnel");
				helper.assertValueEqual(electrolyser.demand(), 0.0, "demande d'un générateur non fonctionnel");
				helper.assertValueEqual(motor.buffer(), 0.0, "tampon d'un moteur non fonctionnel");
				helper.assertValueEqual(motor.availableOutput(), 0.0, "sortie d'un moteur non fonctionnel");
				helper.assertValueEqual(tank(helper, hydrogen).litres(), 1_000.0, "H2 non puisé");
				for (BlockPos pos : List.of(oxygen, generator, engine)) {
					ConstructionService.weld(ConstructionTests.context(helper, pos), helper.absolutePos(pos), ComponentSource.CREATIVE, 2_000.0F);
				}
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(tank(helper, oxygen).litres() > 1_000.0, "le générateur soudé remplit le réservoir d'O2 : " + tank(helper, oxygen).litres());
				helper.assertTrue(motor.buffer() > 0.0, "le moteur soudé puise l'H2");
				helper.assertTrue(pool(helper, hydrogen).available(GasType.OXYGEN) > 1_000.0, "réservoir d'O2 de nouveau dans la réserve");
			})
			.thenSucceed();
	}

	// --- Commande de remplissage --------------------------------------------------------------------

	/** {@code /spacecraft gas fill hydrogen <rayon>} depuis cette position du monde : nombre de réservoirs pleins. */
	private static int fillAround(GameTestHelper helper, Vec3 center, int radius) {
		CommandSourceStack source = helper.getLevel().getServer().createCommandSourceStack().withSuppressedOutput().withLevel(helper.getLevel())
			.withPosition(center);
		try {
			return source.getServer().getCommands().getDispatcher().execute("spacecraft gas fill hydrogen " + radius, source);
		} catch (CommandSyntaxException e) {
			throw helper.assertionException("commande refusée : " + e.getMessage());
		}
	}

	/**
	 * Au sol : les réservoirs d'hydrogène du rayon sont pleins, même à l'arrêt ; celui d'oxygène, celui en construction et celui
	 * qui est trop loin gardent leur contenu.
	 */
	@GameTest(maxTicks = 40)
	public void fillCommandFillsTanksAround(GameTestHelper helper) {
		BlockPos near = new BlockPos(1, 1, 1);
		BlockPos stopped = new BlockPos(3, 1, 1);
		BlockPos oxygen = new BlockPos(1, 1, 3);
		BlockPos unfinished = new BlockPos(3, 1, 3);
		BlockPos far = new BlockPos(6, 1, 1);
		helper.setBlock(near, ModBlocks.HYDROGEN_TANK);
		helper.setBlock(stopped, ModBlocks.HYDROGEN_TANK);
		helper.setBlock(oxygen, ModBlocks.OXYGEN_TANK);
		partial(helper, unfinished, ModBlocks.HYDROGEN_TANK, new ConstructionState(8, 440.0F));
		helper.setBlock(far, ModBlocks.HYDROGEN_TANK);
		tank(helper, near).setGasAmount(GasType.HYDROGEN, 1_000);
		tank(helper, stopped).setEnabled(false);
		helper.runAfterDelay(3, () -> {
			helper.assertValueEqual(fillAround(helper, Vec3.atCenterOf(helper.absolutePos(near)), 4), 2, "réservoirs remplis");
			double capacity = tank(helper, near).capacity();
			helper.assertValueEqual(tank(helper, near).litres(), capacity, "réservoir proche");
			helper.assertValueEqual(tank(helper, stopped).litres(), capacity, "réservoir à l'arrêt");
			helper.assertValueEqual(tank(helper, oxygen).litres(), 0.0, "réservoir d'oxygène");
			helper.assertValueEqual(tank(helper, unfinished).litres(), 0.0, "réservoir en construction");
			helper.assertValueEqual(tank(helper, far).litres(), 0.0, "réservoir trop loin");
			helper.succeed();
		});
	}

	/** À bord : le réservoir d'un vaisseau tourné de 45° est rempli selon sa vraie position dans le monde. */
	@GameTest(maxTicks = 40)
	public void fillCommandReachesShipTanks(GameTestHelper helper) {
		BlockPos close = new BlockPos(0, 0, 0);
		BlockPos away = new BlockPos(5, 0, 0);
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x <= 5; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		storage.setBlockState(close, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		storage.setBlockState(away, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(1, 3, 3)));
		ship.setAnchored(true);
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationY(Math.PI / 4.0));
		helper.runAfterDelay(3, () -> {
			helper.assertValueEqual(fillAround(helper, ship.getTransform().toWorld(Vec3.atCenterOf(close)), 3), 1, "réservoirs remplis à bord");
			helper.assertValueEqual(hostedTank(helper, ship, close).litres(), hostedTank(helper, ship, close).capacity(), "réservoir proche");
			helper.assertValueEqual(hostedTank(helper, ship, away).litres(), 0.0, "réservoir trop loin");
			ship.discard();
			helper.succeed();
		});
	}

	/** Bloc partiel avec l'état de construction donné (sous son seuil critique). */
	private static void partial(GameTestHelper helper, BlockPos pos, Block block, ConstructionState state) {
		helper.setBlock(pos, block.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		helper.assertTrue(ConstructionService.set(ConstructionTests.context(helper, pos), helper.absolutePos(pos), state),
			"état de construction refusé en " + pos.toShortString());
	}

	private static GasTankBlockEntity hostedTank(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		if (!(ship.blockEntityHost().get(local) instanceof GasTankBlockEntity tank)) {
			throw helper.assertionException("réservoir absent à bord en " + local.toShortString());
		}
		return tank;
	}

	/** Position locale d'un bloc juste après l'assemblage (le repère local part du coin minimal des blocs). */
	static BlockPos local(GameTestHelper helper, ShipEntity ship, BlockPos relative) {
		return BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(relative))));
	}
}
