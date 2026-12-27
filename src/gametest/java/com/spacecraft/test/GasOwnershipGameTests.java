package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.power.HydrogenEngineBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.content.menu.MedicalRoomMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.pressure.PressureHooks;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.test.OwnershipGameTests.Cast;
import com.spacecraft.test.TestPlayers.Probe;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Gaz d'une grille du monde qui mêle plusieurs propriétaires (audit de sécurité de la 0.3.0, docs/OWNERSHIP.md) : un bloc ne prend, ne
 * dépose et ne montre que le gaz des réservoirs publics ou d'alliés, comme pour les objets ({@code ConveyorNetwork#gasFor}). A possède
 * les réservoirs pleins, B est un étranger, C l'allié de A (même équipe). Un vaisseau amarré suit la même règle, au nom de son
 * propriétaire : son poste et ses propulseurs, par quelque connecteur que ses réseaux touchent ceux de A.
 */
public class GasOwnershipGameTests {
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final double EPSILON = 1.0e-6;

	private static <T extends SEBlockEntity> T put(GameTestHelper helper, BlockPos pos, Block block, Class<T> type, @Nullable ServerPlayer owner) {
		BlockState state = block.defaultBlockState();
		helper.setBlock(pos, state.hasProperty(SEBlock.FACING) ? state.setValue(SEBlock.FACING, Direction.SOUTH) : state);
		T blockEntity = helper.getBlockEntity(pos, type);
		own(blockEntity, owner);
		return blockEntity;
	}

	private static void own(SEBlockEntity blockEntity, @Nullable ServerPlayer owner) {
		blockEntity.setPlacer(owner == null ? null : owner.getUUID(), owner == null ? null : owner.getScoreboardName());
	}

	private static GasTankBlockEntity tank(GameTestHelper helper, BlockPos pos, GasType gas, double litres, @Nullable ServerPlayer owner) {
		GasTankBlockEntity tank = put(helper, pos, gas == GasType.OXYGEN ? ModBlocks.OXYGEN_TANK : ModBlocks.HYDROGEN_TANK, GasTankBlockEntity.class, owner);
		tank.setGasAmount(gas, litres);
		return tank;
	}

	private static void battery(GameTestHelper helper, BlockPos pos, ServerPlayer owner) {
		put(helper, pos, ModBlocks.BATTERY, BatteryBlockEntity.class, owner).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	private static GridContext context(GameTestHelper helper, BlockPos pos) {
		return StaticGridManager.get(helper.getLevel()).contextAt(helper.absolutePos(pos));
	}

	private static ConveyorNetwork network(GameTestHelper helper, BlockPos pos) {
		ConveyorNetwork network = context(helper, pos).grid().conveyorNetwork(helper.absolutePos(pos));
		if (network == null) {
			throw helper.assertionException("aucun réseau de convoyeurs en " + pos.toShortString());
		}
		return network;
	}

	/** Litres reçus par une bouteille d'O2 vide cliquée sur le bloc {@code pos} par {@code player}, par le vrai chemin du serveur. */
	private static double fillBottle(GameTestHelper helper, ServerPlayer player, BlockPos pos) {
		ItemStack bottle = new ItemStack(ModItems.OXYGEN_BOTTLE);
		GasBottleItem.setLitres(bottle, 0.0);
		player.setItemInHand(InteractionHand.MAIN_HAND, bottle);
		BlockPos absolute = helper.absolutePos(pos);
		player.gameMode.useItemOn(player, helper.getLevel(), bottle, InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false));
		double litres = GasBottleItem.litres(player.getMainHandItem());
		player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
		return litres;
	}

	private static void assertLitres(GameTestHelper helper, double actual, double expected, String what) {
		helper.assertTrue(Math.abs(actual - expected) < EPSILON, what + " : " + actual + " L au lieu de " + expected);
	}

	/**
	 * Réservoirs collés de A (1 000 L), de B, public et de C : une bouteille de B sur son réservoir vide ou sur le réservoir public reste
	 * vide ; celle de C se remplit chez A ; celle de A aussi, sans toucher aux 500 L de B, qui remplit alors sa propre bouteille.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void bottlesOnlyTakeTheGasOfAllies(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 5));
		BlockPos posA = new BlockPos(2, 1, 2);
		GasTankBlockEntity a = tank(helper, posA, GasType.OXYGEN, 1_000, cast.a);
		GasTankBlockEntity b = tank(helper, posA.east(), GasType.OXYGEN, 0, cast.b);
		tank(helper, posA.west(), GasType.OXYGEN, 0, null);
		tank(helper, posA.south(), GasType.OXYGEN, 0, cast.c);
		helper.startSequence()
			.thenExecuteAfter(2, cast.last(helper, () -> {
				helper.assertValueEqual(network(helper, posA).gasNodes().size(), 4, "réservoirs reliés");
				assertLitres(helper, fillBottle(helper, cast.b, posA.east()), 0.0, "bouteille de B sur son réservoir vide");
				assertLitres(helper, fillBottle(helper, cast.b, posA.west()), 0.0, "bouteille de B sur le réservoir public vide");
				assertLitres(helper, a.litres(), 1_000.0, "réservoir de A");
				double full = BlockDefinitions.GAS_BOTTLE_LITRES;
				assertLitres(helper, fillBottle(helper, cast.c, posA.south()), full, "bouteille de l'allié C");
				b.setGasAmount(GasType.OXYGEN, 500);
				assertLitres(helper, fillBottle(helper, cast.a, posA), full, "bouteille de A");
				assertLitres(helper, a.litres(), 1_000.0 - 2.0 * full, "réservoir de A après C et A");
				assertLitres(helper, b.litres(), 500.0, "réservoir de B");
				assertLitres(helper, fillBottle(helper, cast.b, posA.east()), full, "bouteille de B, son propre gaz");
				assertLitres(helper, b.litres(), 500.0 - full, "réservoir de B après sa bouteille");
			}))
			.thenSucceed();
	}

	/**
	 * Moteurs collés au réservoir d'H2 de A : celui de B reste vide, celui de A se remplit d'autant que le réservoir baisse. Générateur
	 * O2/H2 de B entre un réservoir d'O2 de A et un réservoir d'H2 à lui : rien ne passe chez A, son H2 va chez lui.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void machinesOnlyShareGasWithAllies(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 7));
		BlockPos hydrogen = new BlockPos(1, 1, 2);
		GasTankBlockEntity source = tank(helper, hydrogen, GasType.HYDROGEN, 10_000, cast.a);
		HydrogenEngineBlockEntity strangerEngine = put(helper, hydrogen.north(), ModBlocks.HYDROGEN_ENGINE, HydrogenEngineBlockEntity.class, cast.b);
		HydrogenEngineBlockEntity ownEngine = put(helper, hydrogen.south(), ModBlocks.HYDROGEN_ENGINE, HydrogenEngineBlockEntity.class, cast.a);
		BlockPos generatorPos = new BlockPos(5, 1, 2);
		GasGeneratorBlockEntity generator = put(helper, generatorPos, ModBlocks.OXYGEN_HYDROGEN_GENERATOR, GasGeneratorBlockEntity.class, cast.b);
		battery(helper, generatorPos.north(), cast.b);
		GasTankBlockEntity oxygenOfA = tank(helper, generatorPos.east(), GasType.OXYGEN, 0, cast.a);
		GasTankBlockEntity hydrogenOfB = tank(helper, generatorPos.west(), GasType.HYDROGEN, 0, cast.b);
		generator.setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.ICE));
		helper.startSequence()
			.thenExecuteAfter(90, cast.last(helper, () -> {
				helper.assertValueEqual(strangerEngine.buffer(), 0.0, "tampon du moteur de B");
				helper.assertTrue(ownEngine.buffer() > 0.0, "tampon du moteur de A vide");
				assertLitres(helper, source.litres(), 10_000.0 - ownEngine.buffer(), "réservoir d'H2 de A");
				assertLitres(helper, hydrogenOfB.litres() + generator.gasAmount(GasType.HYDROGEN), 200.0, "H2 produit par B, chez lui");
				helper.assertTrue(hydrogenOfB.litres() > 0.0, "réservoir de B vide : générateur à l'arrêt");
				helper.assertValueEqual(oxygenOfA.litres(), 0.0, "O2 de B versé chez A");
				helper.assertTrue(generator.gasAmount(GasType.OXYGEN) > 0.0, "O2 gardé dans le tampon du générateur");
			}))
			.thenSucceed();
	}

	/** Joueur devant la station, blessé, combinaison entamée, menu ouvert. */
	private static SuitRuntime patient(GameTestHelper helper, Probe player, BlockPos station, MenuProvider menu) {
		Vec3 center = Vec3.atCenterOf(helper.absolutePos(station));
		player.snapTo(center.x, center.y - player.getEyeHeight(), center.z + 2.0, 180.0F, 0.0F);
		player.setHealth(4.0F);
		SuitRuntime suit = SuitService.runtime(player);
		suit.setEnergy(0.2);
		suit.setOxygen(30.0);
		player.openMenu(menu);
		return suit;
	}

	/**
	 * Station alimentée de B collée au réservoir d'O2 de A : B y est soigné et son énergie remonte, mais pas d'un litre d'O2 pris chez A.
	 * La station passe à l'allié C, qui s'y soigne à son tour : l'O2 vient du réservoir.
	 */
	private static void stationGas(GameTestHelper helper, Block block) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		BlockPos pos = new BlockPos(3, 1, 2);
		SEBlockEntity station = put(helper, pos, block, SEBlockEntity.class, cast.b);
		battery(helper, pos.east(), cast.b);
		GasTankBlockEntity source = tank(helper, pos.west(), GasType.OXYGEN, 1_000, cast.a);
		SuitRuntime suit = patient(helper, cast.b, pos, (MenuProvider) station);
		SuitRuntime[] ally = new SuitRuntime[1];
		helper.startSequence()
			.thenExecuteAfter(40, cast.guard(helper, () -> {
				helper.assertTrue(suit.energy() > 0.21, "préparation : station au travail, énergie " + suit.energy());
				helper.assertTrue(suit.oxygen() <= 30.0, "O2 reçu du réservoir de A : " + suit.oxygen());
				helper.assertValueEqual(source.litres(), 1_000.0, "réservoir de A");
				if (cast.b.containerMenu instanceof MedicalRoomMenu menu) {
					helper.assertValueEqual(menu.gas(0), 0, "O2 affiché par la station de B");
				}
				own(station, cast.c);
				ally[0] = patient(helper, cast.c, pos, (MenuProvider) station);
			}))
			.thenExecuteAfter(40, cast.last(helper, () -> {
				helper.assertTrue(ally[0].oxygen() > 31.0, "O2 de la station de l'allié : " + ally[0].oxygen());
				assertLitres(helper, source.litres(), 1_000.0 - (ally[0].oxygen() - 30.0), "réservoir de A");
				if (cast.c.containerMenu instanceof MedicalRoomMenu menu) {
					helper.assertTrue(menu.gas(0) > 0, "O2 affiché par la station de l'allié");
				}
			}))
			.thenSucceed();
	}

	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void medicalRoomOnlyGivesTheGasOfAllies(GameTestHelper helper) {
		stationGas(helper, ModBlocks.MEDICAL_ROOM);
	}

	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void survivalKitOnlyGivesTheGasOfAllies(GameTestHelper helper) {
		stationGas(helper, ModBlocks.SURVIVAL_KIT);
	}

	/** Bouche d'aération collée au réservoir d'O2 de A : aucune réserve pour B ni pour une bouche publique ; celle de A pour A et C. */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void ventsOnlyBreatheTheGasOfAllies(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 5));
		BlockPos pos = new BlockPos(2, 1, 2);
		tank(helper, pos.west(), GasType.OXYGEN, 1_000, cast.a);
		SEBlockEntity vent = put(helper, pos, ModBlocks.AIR_VENT, SEBlockEntity.class, cast.b);
		// Le réservoir touche la bouche par son côté de convoyeur, à l'arrière.
		helper.setBlock(pos, vent.getBlockState().setValue(SEBlock.FACING, Direction.EAST));
		helper.startSequence()
			.thenExecuteAfter(2, cast.last(helper, () -> {
				SEBlockEntity placed = helper.getBlockEntity(pos, SEBlockEntity.class);
				own(placed, cast.b);
				helper.assertTrue(supply(helper, pos) == null, "bouche de B : réserve de A");
				own(placed, null);
				helper.assertTrue(supply(helper, pos) == null, "bouche publique : réserve de A");
				for (ServerPlayer owner : new ServerPlayer[] {cast.a, cast.c}) {
					own(placed, owner);
					PressureHooks.OxygenSupply supply = supply(helper, pos);
					helper.assertTrue(supply != null && supply.available() == 1_000.0, "bouche de " + owner.getScoreboardName() + " : réserve " + supply);
				}
			}))
			.thenSucceed();
	}

	private static PressureHooks.@Nullable OxygenSupply supply(GameTestHelper helper, BlockPos pos) {
		return PressureHooks.CONVEYOR_SUPPLY.supplyFor(context(helper, pos), helper.absolutePos(pos));
	}

	/**
	 * Réserve par propriétaire : même instance d'un appel à l'autre, réserve entière du réseau pour qui a droit à tout ; B rejoint l'équipe
	 * de A : tout le réseau en une seconde ; il la quitte : plus que le sien en une seconde. Le réseau, lui, n'a pas été refait.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 100)
	public void alliancesAreReadAgainWithinASecond(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 5));
		BlockPos posA = new BlockPos(2, 1, 2);
		GasTankBlockEntity a = tank(helper, posA, GasType.OXYGEN, 1_000, cast.a);
		GasTankBlockEntity b = tank(helper, posA.east(), GasType.OXYGEN, 50, cast.b);
		ConveyorNetwork[] network = new ConveyorNetwork[1];
		GasPool[] alone = new GasPool[1];
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				network[0] = network(helper, posA);
				alone[0] = network[0].gasFor(b);
				assertLitres(helper, alone[0].available(GasType.OXYGEN), 50.0, "réserve de B");
				assertLitres(helper, network[0].gasFor(a).available(GasType.OXYGEN), 1_000.0, "réserve de A");
				assertLitres(helper, network[0].gas().available(GasType.OXYGEN), 1_050.0, "réserve entière");
				helper.assertTrue(network[0].gasFor(b) == alone[0], "réserve de B refaite à chaque appel");
			}))
			.thenExecuteAfter(25, cast.guard(helper, () -> {
				helper.assertTrue(network[0].gasFor(b) == alone[0], "réserve de B refaite sans changement de droits");
				helper.getLevel().getScoreboard().addPlayerToTeam(cast.b.getScoreboardName(), cast.team);
			}))
			.thenExecuteAfter(21, cast.guard(helper, () -> {
				helper.assertTrue(network[0].gasFor(b) == network[0].gas(), "B allié : réseau entier");
				helper.getLevel().getScoreboard().removePlayerFromTeam(cast.b.getScoreboardName(), cast.team);
			}))
			.thenExecuteAfter(21, cast.last(helper, () -> {
				assertLitres(helper, network[0].gasFor(b).available(GasType.OXYGEN), 50.0, "réserve de B, alliance rompue");
				helper.assertTrue(network(helper, posA) == network[0], "réseau refait pendant le test");
			}))
			.thenSucceed();
	}

	/** Rien ne change entre alliés ni sur un vaisseau : la réserve de chaque bloc est celle du réseau elle-même. */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void alliesAndShipsUseTheWholeNetwork(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 5));
		BlockPos posA = new BlockPos(2, 1, 2);
		GasTankBlockEntity a = tank(helper, posA, GasType.OXYGEN, 1_000, cast.a);
		GasTankBlockEntity c = tank(helper, posA.east(), GasType.OXYGEN, 0, cast.c);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.OXYGEN_TANK.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), ModBlocks.OXYGEN_TANK.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 4, 4));
		cast.later(ship, ship::discard);
		ship.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		helper.startSequence()
			.thenExecuteAfter(2, cast.last(helper, () -> {
				ConveyorNetwork network = network(helper, posA);
				helper.assertTrue(network.gasFor(a) == network.gas() && network.gasFor(c) == network.gas(), "réserve partielle entre alliés");
				ConveyorNetwork aboard = ship.gridContext().grid().conveyorNetwork(BlockPos.ZERO);
				GasTankBlockEntity hosted = TopologyTests.hosted(helper, ship, BlockPos.ZERO, GasTankBlockEntity.class);
				helper.assertTrue(aboard != null && aboard.gasFor(hosted) == aboard.gas() && aboard.gasNodes().size() == 2, "réserve partielle à bord");
				for (ServerPlayer owner : new ServerPlayer[] {cast.a, null}) {
					ship.setOwner(owner == null ? null : owner.getUUID(), owner == null ? null : owner.getScoreboardName());
					helper.assertTrue(aboard.gasFor(ship.level(), ship.owner(), ship.ownerName()) == aboard.gas(),
						"réserve partielle pour le vaisseau seul " + (owner == null ? "public" : "de A"));
				}
			}))
			.thenSucceed();
	}

	private static void owner(ShipEntity ship, @Nullable ServerPlayer owner) {
		ship.setOwner(owner == null ? null : owner.getUUID(), owner == null ? null : owner.getScoreboardName());
	}

	private static void seated(GameTestHelper helper, ShipEntity ship, Probe player, BlockPos seat) {
		SuitRuntime suit = SuitService.runtime(player);
		suit.setEnergy(0.2);
		suit.setOxygen(30.0);
		helper.assertValueEqual(ship.trySeat(player, seat), InteractionResult.SUCCESS, player.getScoreboardName() + " assis");
	}

	/**
	 * B pose son connecteur contre le réservoir d'O2 de A (vrai clic) et y amarre son vaisseau : les réseaux sont réunis, mais son poste ne
	 * lui donne que l'oxygène de son propre réservoir, et rien de celui de A ; devenu public, le vaisseau n'en prend pas davantage.
	 * Vaisseau et connecteur à l'allié C : son poste le recharge sur le réservoir de A.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void dockedCockpitsOnlyGiveTheOxygenOfAllies(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(1, 1, 5));
		BlockPos base = new BlockPos(1, 2, 3);
		BlockPos port = base.east();
		GasTankBlockEntity source = tank(helper, base, GasType.OXYGEN, 1_000, cast.a);
		// Vaisseau : connecteur à l'ouest, jonction, réservoir et batterie contre elle, poste au-dessus (accès de convoyeur par le dessous).
		BlockPos junction = new BlockPos(1, 0, 0);
		BlockPos ownTank = junction.south();
		BlockPos seat = junction.above();
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST),
			junction, ModBlocks.CONVEYOR_JUNCTION.defaultBlockState(), ownTank, ModBlocks.OXYGEN_TANK.defaultBlockState(),
			junction.east(), ModBlocks.BATTERY.defaultBlockState());
		Cockpits.put(storage, seat, Direction.EAST);
		ShipEntity ship = DockingTests.spawn(helper, storage, port.east());
		cast.later(ship, ship::discard);
		owner(ship, cast.b);
		TopologyTests.hosted(helper, ship, junction.east(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		GasTankBlockEntity[] own = new GasTankBlockEntity[1];
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				ItemStack held = new ItemStack(ModBlocks.CONNECTOR);
				cast.b.setItemInHand(InteractionHand.MAIN_HAND, held);
				BlockPos clicked = helper.absolutePos(base);
				// Accroupi : le clic pose contre le réservoir au lieu de s'en servir.
				cast.b.setShiftKeyDown(true);
				InteractionResult posed = cast.b.gameMode.useItemOn(cast.b, helper.getLevel(), held, InteractionHand.MAIN_HAND,
					new BlockHitResult(Vec3.atCenterOf(clicked).add(0.5, 0.0, 0.0), Direction.EAST, clicked, false));
				cast.b.setShiftKeyDown(false);
				helper.assertTrue(posed.consumesAction(), "préparation : pose du connecteur " + posed);
				cast.b.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
				ConnectorBlockEntity connector = helper.getBlockEntity(port, ConnectorBlockEntity.class);
				helper.assertValueEqual(connector.placer(), cast.b.getUUID(), "poseur du connecteur");
				helper.assertValueEqual(SEBlock.facing(connector.getBlockState()), Direction.EAST, "face du connecteur");
			}))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(null, helper.absolutePos(port), ship, BlockPos.ZERO),
					DockingService.LockResult.LOCKED, "verrouillage");
				seated(helper, ship, cast.b, seat);
				own[0] = TopologyTests.hosted(helper, ship, ownTank, GasTankBlockEntity.class);
			}))
			.thenExecuteAfter(25, cast.guard(helper, () -> {
				ConveyorNetwork network = ship.gridContext().grid().conveyorNetwork(seat);
				helper.assertTrue(network != null && network.gasNodes().contains(source) && network.gasNodes().contains(own[0]),
					"préparation : réseaux du vaisseau et de la base réunis");
				SuitRuntime suit = SuitService.runtime(cast.b);
				helper.assertTrue(suit.energy() > 0.2, "préparation : poste au travail, énergie " + suit.energy());
				helper.assertTrue(suit.oxygen() <= 30.0, "O2 reçu du réservoir de A : " + suit.oxygen());
				helper.assertValueEqual(source.litres(), 1_000.0, "réservoir de A, vaisseau de B");
				own[0].setGasAmount(GasType.OXYGEN, 500);
			}))
			.thenExecuteAfter(15, cast.guard(helper, () -> {
				helper.assertTrue(SuitService.runtime(cast.b).oxygen() > 31.0, "B rechargé sur son propre réservoir");
				helper.assertTrue(own[0].litres() < 500.0, "réservoir de B");
				helper.assertValueEqual(source.litres(), 1_000.0, "réservoir de A, réservoir de B plein");
				own[0].setGasAmount(GasType.OXYGEN, 0);
				SuitService.runtime(cast.b).setOxygen(30.0);
				owner(ship, null);
			}))
			.thenExecuteAfter(25, cast.guard(helper, () -> {
				helper.assertTrue(ship.gridContext().grid().conveyorNetwork(seat).gasNodes().contains(source), "préparation : réseaux du vaisseau public réunis");
				helper.assertTrue(SuitService.runtime(cast.b).oxygen() <= 30.0, "O2 de A reçu dans un vaisseau public");
				helper.assertValueEqual(source.litres(), 1_000.0, "réservoir de A, vaisseau public");
				cast.b.stopRiding();
				own(helper.getBlockEntity(port, ConnectorBlockEntity.class), cast.c);
				owner(ship, cast.c);
			}))
			.thenExecuteAfter(5, cast.guard(helper, () -> seated(helper, ship, cast.c, seat)))
			.thenExecuteAfter(25, cast.last(helper, () -> {
				helper.assertTrue(SuitService.runtime(cast.c).oxygen() > 31.0, "O2 de l'allié : " + SuitService.runtime(cast.c).oxygen());
				helper.assertTrue(source.litres() < 1_000.0, "réservoir de A, vaisseau de l'allié : " + source.litres());
			}))
			.thenSucceed();
	}

	/** Propulseur de {@link #hydrogenShip}. */
	private static final BlockPos HYDROGEN_SHIP_THRUSTER = new BlockPos(1, -1, 0);

	/** Vaisseau à hydrogène sans réservoir : connecteur à l'ouest (0, 0, 0), jonction, propulseur dessous (tuyère en bas), plateau, poste. */
	private static ShipBlockStorage hydrogenShip() {
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST),
			HYDROGEN_SHIP_THRUSTER.above(), ModBlocks.CONVEYOR_JUNCTION.defaultBlockState());
		Footprints.put(storage, ModBlocks.HYDROGEN_THRUSTER, HYDROGEN_SHIP_THRUSTER, FootprintThrusters.orientation(Direction.DOWN));
		TopologyTests.box(storage, new BlockPos(2, 0, -1), new BlockPos(5, 0, 1), TopologyTests.armor());
		Cockpits.put(storage, new BlockPos(3, 1, 0), Direction.EAST);
		return storage;
	}

	/**
	 * Le même vaisseau, amarré au connecteur que B a collé au réservoir d'H2 de la base de A : à B, puis public, ses propulseurs n'ont
	 * aucune poussée à attendre du gaz de A et ne lui en prennent pas ; vaisseau et connecteur à l'allié C, ils l'ont.
	 */
	@GameTest(environment = PROTECTION, structure = TopologyTests.WIDE, maxTicks = 100)
	public void thrustersDockedToABaseOnlyCountTheHydrogenOfAllies(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 12));
		BlockPos base = new BlockPos(1, 4, 6);
		BlockPos port = base.east();
		GasTankBlockEntity source = tank(helper, base, GasType.HYDROGEN, 1_000, cast.a);
		helper.setBlock(port, DockingTests.connector(Direction.EAST));
		own(helper.getBlockEntity(port, ConnectorBlockEntity.class), cast.b);
		ShipEntity ship = DockingTests.spawn(helper, hydrogenShip(), port.east());
		cast.later(ship, ship::discard);
		owner(ship, cast.b);
		PilotInput up = new PilotInput(0, 1, 0, 0, 0, 0);
		Runnable push = () -> ship.applyPilotInput(up, false);
		Runnable nothing = cast.guard(helper, () -> {
			String who = ship.owner() == null ? "vaisseau public" : "vaisseau de B";
			ConveyorNetwork network = ship.gridContext().grid().conveyorNetwork(HYDROGEN_SHIP_THRUSTER);
			helper.assertTrue(network != null && network.gasNodes().contains(source), "préparation : réseaux réunis, " + who);
			helper.assertValueEqual(source.litres(), 1_000.0, "H2 de A, " + who);
			helper.assertTrue(ShipController.struggleThrust(ship, up, new Vector3d()).length() < EPSILON, "poussée promise, " + who);
		});
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> helper.assertValueEqual(
				DockingTests.docking(helper).lockForTests(null, helper.absolutePos(port), ship, BlockPos.ZERO), DockingService.LockResult.LOCKED,
				"verrouillage")))
			.thenExecuteAfter(2, cast.guard(helper, push))
			.thenExecuteFor(6, push)
			.thenExecute(nothing)
			.thenExecute(() -> owner(ship, null))
			.thenExecuteFor(6, push)
			.thenExecute(nothing)
			.thenExecute(() -> {
				own(helper.getBlockEntity(port, ConnectorBlockEntity.class), cast.c);
				owner(ship, cast.c);
			})
			.thenExecuteFor(4, push)
			.thenExecute(cast.last(helper, () -> helper.assertTrue(ShipController.struggleThrust(ship, up, new Vector3d()).length() > 0.0,
				"poussée de l'allié")))
			.thenSucceed();
	}

	/**
	 * Vaisseau à hydrogène sans réservoir, relié au réservoir d'H2 du vaisseau de A par un vaisseau public qui les tient tous deux : à B, puis
	 * public, il ne trouve aucun carburant et n'en brûle pas ; à l'allié C, il brûle celui de A et pousse.
	 */
	@GameTest(environment = PROTECTION, structure = TopologyTests.WIDE, maxTicks = 100)
	public void dockedThrustersOnlyBurnTheHydrogenOfAllies(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 12));
		BlockPos origin = new BlockPos(1, 4, 6);
		ShipEntity supply = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, ModBlocks.HYDROGEN_TANK.defaultBlockState(),
			new BlockPos(1, 0, 0), DockingTests.connector(Direction.EAST)), origin);
		cast.later(supply, supply::discard);
		owner(supply, cast.a);
		ShipEntity bridge = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST),
			new BlockPos(1, 0, 0), ModBlocks.CONVEYOR_JUNCTION.defaultBlockState(), new BlockPos(2, 0, 0), DockingTests.connector(Direction.EAST)),
			origin.east(2));
		cast.later(bridge, bridge::discard);
		BlockPos thrusterPos = HYDROGEN_SHIP_THRUSTER;
		ShipEntity ship = DockingTests.spawn(helper, hydrogenShip(), origin.east(5));
		cast.later(ship, ship::discard);
		owner(ship, cast.b);
		GasTankBlockEntity source = TopologyTests.hosted(helper, supply, BlockPos.ZERO, GasTankBlockEntity.class);
		source.setGasAmount(GasType.HYDROGEN, 1_000);
		ThrusterBlockEntity thruster = TopologyTests.hosted(helper, ship, thrusterPos, ThrusterBlockEntity.class);
		PilotInput up = new PilotInput(0, 1, 0, 0, 0, 0);
		Runnable push = () -> ship.applyPilotInput(up, false);
		Runnable nothing = cast.guard(helper, () -> {
			String who = ship.owner() == null ? "vaisseau public" : "vaisseau de B";
			ConveyorNetwork network = ship.gridContext().grid().conveyorNetwork(thrusterPos);
			helper.assertTrue(network != null && network.gasNodes().contains(source), "préparation : réseaux réunis, " + who);
			helper.assertValueEqual(source.litres(), 1_000.0, "H2 de A, " + who);
			helper.assertValueEqual(thruster.fuelSatisfaction(), 0.0, "carburant, " + who);
			helper.assertTrue(ShipController.struggleThrust(ship, up, new Vector3d()).length() < EPSILON, "poussée promise, " + who);
		});
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				DockingService docking = DockingTests.docking(helper);
				helper.assertValueEqual(docking.lockForTests(supply, new BlockPos(1, 0, 0), bridge, BlockPos.ZERO), DockingService.LockResult.LOCKED,
					"réservoir et vaisseau public");
				helper.assertValueEqual(docking.lockForTests(bridge, new BlockPos(2, 0, 0), ship, BlockPos.ZERO), DockingService.LockResult.LOCKED,
					"vaisseau public et vaisseau à hydrogène");
			}))
			.thenExecuteAfter(2, cast.guard(helper, push))
			.thenExecuteFor(6, push)
			.thenExecute(nothing)
			.thenExecute(() -> owner(ship, null))
			.thenExecuteFor(6, push)
			.thenExecute(nothing)
			.thenExecute(() -> owner(ship, cast.c))
			.thenExecuteFor(4, push)
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(source.litres() < 1_000.0, "H2 de A, vaisseau de l'allié : " + source.litres());
				helper.assertValueEqual(thruster.fuelSatisfaction(), 1.0, "carburant de l'allié");
				helper.assertTrue(ShipController.struggleThrust(ship, up, new Vector3d()).length() > 0.0, "poussée de l'allié");
			}))
			.thenSucceed();
	}

	/** Protection coupée (solo) : le gaz d'une grille mêlée reste commun, comme avant. */
	@GameTest(environment = TopologyTests.PROTECTION_OFF, maxTicks = 40)
	public void withoutProtectionTheGasIsShared(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 5), false);
		BlockPos posA = new BlockPos(2, 1, 2);
		GasTankBlockEntity a = tank(helper, posA, GasType.OXYGEN, 1_000, cast.a);
		GasTankBlockEntity b = tank(helper, posA.east(), GasType.OXYGEN, 0, cast.b);
		helper.startSequence()
			.thenExecuteAfter(2, cast.last(helper, () -> {
				helper.assertTrue(network(helper, posA).gasFor(b) == network(helper, posA).gas(), "réserve partielle sans protection");
				assertLitres(helper, fillBottle(helper, cast.b, posA.east()), BlockDefinitions.GAS_BOTTLE_LITRES, "bouteille de B");
				assertLitres(helper, a.litres(), 1_000.0 - BlockDefinitions.GAS_BOTTLE_LITRES, "réservoir de A");
			}))
			.thenSucceed();
	}
}
