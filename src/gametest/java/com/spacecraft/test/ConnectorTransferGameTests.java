package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_A;
import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ItemSink;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Transfert Vider/Recevoir des connecteurs (P8_DESIGN §5.7 bis, 2026-10-14) : un vaisseau « vider » se vide dans les cargos
 * d'une station « recevoir » (débit borné par tick, total conservé objet par objet, composants compris) ; réception trop
 * petite (le surplus reste à bord, rien au sol, ligne d'état « pleins ») ; plafond des refus par passage et reprise au curseur ;
 * plusieurs cargos sources ; cargo source retiré et cargo de réception meulé sous son seuil critique en cours de transfert ;
 * modes incompatibles (vider↔normal, vider↔vider : rien ne bouge) puis sens inverse ; vaisseau↔vaisseau déverrouillé par
 * l'action logique en cours de transfert ; droits croisés des propriétaires (protection active) ; réglage par l'écran générique
 * (payload validé, clic accroupi), actions et propriété, sauvegarde du mode. Gravité des vaisseaux coupée.
 */
public class ConnectorTransferGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String PROTECTION = "spacecraft-test:ship_protection";
	/** Station du monde : cargo puis connecteur tourné vers l'est ; second cargo collé au premier (au sud). */
	private static final BlockPos STATION_CARGO = new BlockPos(1, 2, 3);
	private static final BlockPos STATION_CARGO_2 = new BlockPos(1, 2, 4);
	private static final BlockPos STATION_CONNECTOR = new BlockPos(2, 2, 3);
	/** Vaisseau en face : connecteur (0,0,0) tourné vers l'ouest, cargo (1,0,0) ; apparaît en (3,2,3). */
	private static final BlockPos SHIP_CARGO = new BlockPos(1, 0, 0);
	private static final BlockPos SHIP_CARGO_2 = new BlockPos(2, 0, 0);
	/** Dix-sept sortes d'objets (plus que le plafond de refus par passage). */
	private static final List<Item> KINDS = List.of(Items.IRON_INGOT, Items.GOLD_INGOT, Items.COPPER_INGOT, Items.COBBLESTONE, Items.SAND,
		Items.GRAVEL, Items.OAK_LOG, Items.STONE, Items.EMERALD, Items.REDSTONE, Items.COAL, Items.LAPIS_LAZULI, Items.QUARTZ, Items.FLINT,
		Items.CLAY_BALL, Items.BRICK, Items.BONE);

	private record Station(ConnectorBlockEntity connector, CargoContainerBlockEntity cargo, BlockPos connectorAbsolute) {
	}

	private static Station station(GameTestHelper helper, Block cargoBlock) {
		helper.setBlock(STATION_CARGO, cargoBlock);
		helper.setBlock(STATION_CONNECTOR, DockingTests.connector(Direction.EAST));
		return new Station(helper.getBlockEntity(STATION_CONNECTOR, ConnectorBlockEntity.class),
			helper.getBlockEntity(STATION_CARGO, CargoContainerBlockEntity.class), helper.absolutePos(STATION_CONNECTOR));
	}

	/** Vaisseau connecteur + petits cargos en file, juste en face de la station (léger décalage : il sera recalé au verrouillage). */
	private static ShipEntity stationShip(GameTestHelper helper, int cargos) {
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST));
		for (int i = 1; i <= cargos; i++) {
			storage.setBlockState(new BlockPos(i, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		}
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(3, 2, 3));
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
		return ship;
	}

	private static ShipEntity stationShip(GameTestHelper helper) {
		return stationShip(helper, 1);
	}

	private static void lockToStation(GameTestHelper helper, ShipEntity ship, Station station) {
		DockingService docking = DockingTests.docking(helper);
		helper.assertTrue(docking.isReady(ship, CONNECTOR_B) && docking.isReady(null, station.connectorAbsolute()), "connecteurs prêts");
		helper.assertValueEqual(docking.lockForTests(null, station.connectorAbsolute(), ship, CONNECTOR_B), DockingService.LockResult.LOCKED,
			"verrouillage");
	}

	private static CargoContainerBlockEntity cargo(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		return TopologyTests.hosted(helper, ship, local, CargoContainerBlockEntity.class);
	}

	private static ConnectorBlockEntity shipConnector(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		return TopologyTests.hosted(helper, ship, local, ConnectorBlockEntity.class);
	}

	/** Nombre d'objets par sorte (identifiant et composants). */
	private static Map<String, Integer> tally(List<ItemStack> stacks) {
		Map<String, Integer> tally = new TreeMap<>();
		for (ItemStack stack : stacks) {
			if (!stack.isEmpty()) {
				tally.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()) + stack.getComponentsPatch().toString(), stack.getCount(), Integer::sum);
			}
		}
		return tally;
	}

	private static List<ItemStack> stacks(Container... containers) {
		List<ItemStack> stacks = new ArrayList<>();
		for (Container container : containers) {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				stacks.add(container.getItem(slot));
			}
		}
		return stacks;
	}

	private static Map<String, Integer> tally(Container... containers) {
		return tally(stacks(containers));
	}

	/** Objets au sol dans la structure (enfermée dans ses barrières ; les structures voisines sont à 5 blocs au moins). */
	private static List<ItemStack> ground(GameTestHelper helper) {
		List<ItemStack> stacks = new ArrayList<>();
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0))) {
			stacks.add(item.getItem());
		}
		return stacks;
	}

	private static int count(Container... containers) {
		int total = 0;
		for (ItemStack stack : stacks(containers)) {
			total += stack.getCount();
		}
		return total;
	}

	private static String statusKey(ConnectorBlockEntity connector) {
		return connector.statusDetail().key();
	}

	private static void assertNoItemsOnGround(GameTestHelper helper) {
		helper.assertTrue(ground(helper).isEmpty(), "objets au sol");
	}

	/**
	 * Contrôles de chaque tick : total conservé objet par objet ({@code total}), et la réception ({@code received}, qui ne se
	 * remplit que par le transfert) gagne au plus {@link ShipSettings#connectorTransferPerTick} objets par tick.
	 */
	private static void watch(GameTestHelper helper, Supplier<Map<String, Integer>> total, IntSupplier received, Map<String, Integer> expected) {
		int[] last = {received.getAsInt()};
		helper.onEachTick(() -> {
			helper.assertValueEqual(total.get(), expected, "total conservé objet par objet");
			int now = received.getAsInt();
			helper.assertTrue(now >= last[0] && now - last[0] <= ShipSettings.connectorTransferPerTick, "débit par tick : " + last[0] + " → " + now);
			last[0] = now;
		});
	}

	static ActionService.Result act(SEBlockEntity block, String action) {
		GridContext context = block.gridContext();
		if (context == null) {
			throw new AssertionError("bloc hors de toute grille : " + block);
		}
		return ActionService.perform(context, new Agent.BlockAgent(block), new ActionSlot(new ActionTarget.BlockRef(block.blockId()), action,
			ActionArg.NONE));
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	// --- Vaisseau « vider » → station « recevoir » -------------------------------------------------------------------

	/**
	 * Vaisseau minier qui se vide à la base : cargo du vaisseau (sept piles, dont deux de pierre, des perles par 16 et des
	 * bâtons nommés qui ne se mélangent pas aux bâtons ordinaires) vers le cargo vide de la station. En attente avant le
	 * verrouillage ; ensuite au plus 64 objets par tick, tout arrive à la station, total conservé à chaque tick ; « Transfert en
	 * cours », puis « rien à transférer ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void drainShipIntoStation(GameTestHelper helper) {
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);
		station.connector().setTransferMode(TransferMode.RECEIVE);
		ShipEntity ship = stationShip(helper);
		ConnectorBlockEntity drain = shipConnector(helper, ship, CONNECTOR_B);
		drain.setTransferMode(TransferMode.DRAIN);
		CargoContainerBlockEntity shipCargo = cargo(helper, ship, SHIP_CARGO);
		ItemStack named = new ItemStack(Items.STICK, 3);
		named.set(DataComponents.CUSTOM_NAME, Component.literal("Échantillon"));
		List<ItemStack> load = List.of(new ItemStack(Items.IRON_INGOT, 64), new ItemStack(Items.COBBLESTONE, 64), new ItemStack(Items.DIAMOND, 32),
			new ItemStack(Items.ENDER_PEARL, 16), named, new ItemStack(Items.STICK, 5), new ItemStack(Items.COBBLESTONE, 64));
		for (int slot = 0; slot < load.size(); slot++) {
			shipCargo.setItem(slot * 3, load.get(slot).copy());
		}
		Map<String, Integer> expected = tally(shipCargo);
		int total = count(shipCargo);
		helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_WAITING_RECEIVE, "non verrouillé : en attente");
		helper.assertTrue(drain.statusDetail().bad(), "en attente : alerte");
		helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_WAITING_DRAIN, "station : en attente");
		watch(helper, () -> tally(shipCargo, station.cargo()), () -> count(station.cargo()), expected);
		helper.startSequence()
			.thenExecuteAfter(5, () -> lockToStation(helper, ship, station))
			.thenWaitUntil(() -> helper.assertTrue(count(shipCargo) == 0, "cargo du vaisseau pas encore vide : " + count(shipCargo)))
			.thenExecute(() -> {
				helper.assertValueEqual(tally(station.cargo()), expected, "tout est au cargo de la station");
				helper.assertValueEqual(count(station.cargo()), total, "nombre d'objets");
				boolean namedKept = false;
				for (int slot = 0; slot < station.cargo().getContainerSize(); slot++) {
					ItemStack stack = station.cargo().getItem(slot);
					if (stack.is(Items.STICK) && stack.has(DataComponents.CUSTOM_NAME)) {
						namedKept = stack.getCount() == 3 && "Échantillon".equals(stack.getHoverName().getString());
					}
				}
				helper.assertTrue(namedKept, "bâtons nommés gardés à part, nom compris");
				helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_TRANSFERRING, "vaisseau : transfert en cours");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_TRANSFERRING, "station : transfert en cours");
				helper.assertTrue(!drain.statusDetail().bad(), "transfert : pas d'alerte");
				assertNoItemsOnGround(helper);
			})
			.thenExecuteAfter(45, () -> {
				helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_IDLE, "vaisseau vide : rien à transférer");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_IDLE, "station : rien à transférer");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Réception trop petite : cargo de la station presque plein (25 piles de terre, 60 diamants, un emplacement libre). Le
	 * fer prend l'emplacement libre, 4 diamants complètent la pile ; l'or, les émeraudes et les 28 autres diamants restent à
	 * bord ; rien au sol, total conservé, « Cargos de réception pleins » des deux côtés une fois que plus rien ne passe.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void fullReceivingCargoKeepsSurplusAboard(GameTestHelper helper) {
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);
		station.connector().setTransferMode(TransferMode.RECEIVE);
		for (int slot = 0; slot < 25; slot++) {
			station.cargo().setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		station.cargo().setItem(25, new ItemStack(Items.DIAMOND, 60));
		ShipEntity ship = stationShip(helper);
		ConnectorBlockEntity drain = shipConnector(helper, ship, CONNECTOR_B);
		drain.setTransferMode(TransferMode.DRAIN);
		CargoContainerBlockEntity shipCargo = cargo(helper, ship, SHIP_CARGO);
		shipCargo.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		shipCargo.setItem(1, new ItemStack(Items.DIAMOND, 32));
		shipCargo.setItem(2, new ItemStack(Items.GOLD_INGOT, 64));
		shipCargo.setItem(3, new ItemStack(Items.EMERALD, 10));
		Map<String, Integer> expected = tally(shipCargo, station.cargo());
		watch(helper, () -> tally(shipCargo, station.cargo()), () -> count(station.cargo()), expected);
		helper.startSequence()
			.thenExecuteAfter(5, () -> lockToStation(helper, ship, station))
			.thenWaitUntil(() -> helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_FULL, "réception pas encore pleine"))
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(count(shipCargo), 170 - 68, "surplus resté à bord");
				helper.assertValueEqual(shipCargo.getItem(1).getCount(), 28, "diamants restants");
				helper.assertTrue(shipCargo.getItem(2).is(Items.GOLD_INGOT) && shipCargo.getItem(2).getCount() == 64, "or resté à bord");
				helper.assertTrue(shipCargo.getItem(3).is(Items.EMERALD) && shipCargo.getItem(3).getCount() == 10, "émeraudes restées à bord");
				for (int slot = 0; slot < station.cargo().getContainerSize(); slot++) {
					helper.assertTrue(!station.cargo().getItem(slot).isEmpty(), "cargo de la station plein (emplacement " + slot + ")");
				}
				helper.assertTrue(station.cargo().getItem(25).getCount() == 64, "pile de diamants complétée");
				helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_FULL, "vaisseau : réception pleine");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_FULL, "station : réception pleine");
				helper.assertTrue(drain.statusDetail().bad(), "pleins : alerte");
				assertNoItemsOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Plafond des refus et curseur : la réception (pleine de terre, une pile de diamants entamée) refuse les dix-sept sortes
	 * placées devant les diamants du vaisseau. Premier passage : seize refus, arrêt avant les diamants (« pleins ») ; au passage
	 * suivant (après l'attente), le parcours reprend au curseur et les diamants complètent la pile. Rien d'autre ne bouge.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void refusalCapResumesAtCursor(GameTestHelper helper) {
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);
		station.connector().setTransferMode(TransferMode.RECEIVE);
		for (int slot = 0; slot < 26; slot++) {
			station.cargo().setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		station.cargo().setItem(26, new ItemStack(Items.DIAMOND, 32));
		ShipEntity ship = stationShip(helper);
		ConnectorBlockEntity drain = shipConnector(helper, ship, CONNECTOR_B);
		drain.setTransferMode(TransferMode.DRAIN);
		CargoContainerBlockEntity shipCargo = cargo(helper, ship, SHIP_CARGO);
		for (int slot = 0; slot < KINDS.size(); slot++) {
			shipCargo.setItem(slot, new ItemStack(KINDS.get(slot), 1));
		}
		shipCargo.setItem(KINDS.size(), new ItemStack(Items.DIAMOND, 10));
		Map<String, Integer> expected = tally(shipCargo, station.cargo());
		watch(helper, () -> tally(shipCargo, station.cargo()), () -> count(station.cargo()), expected);
		helper.startSequence()
			.thenExecuteAfter(5, () -> lockToStation(helper, ship, station))
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(shipCargo.getItem(KINDS.size()).getCount(), 10, "premier passage arrêté avant les diamants (16 refus)");
				helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_FULL, "premier passage : pleins");
			})
			.thenWaitUntil(() -> helper.assertTrue(shipCargo.getItem(KINDS.size()).isEmpty(), "diamants pas encore passés"))
			.thenExecute(() -> {
				helper.assertValueEqual(station.cargo().getItem(26).getCount(), 42, "pile de diamants complétée par la reprise");
				for (int slot = 0; slot < KINDS.size(); slot++) {
					helper.assertTrue(shipCargo.getItem(slot).is(KINDS.get(slot)) && shipCargo.getItem(slot).getCount() == 1,
						"sorte refusée restée à bord : " + KINDS.get(slot));
				}
				assertNoItemsOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Deux cargos sources en file sur le vaisseau : le parcours passe de l'un à l'autre, tout arrive, au plus 64 par tick. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void drainsSeveralSourceCargos(GameTestHelper helper) {
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);
		station.connector().setTransferMode(TransferMode.RECEIVE);
		ShipEntity ship = stationShip(helper, 2);
		shipConnector(helper, ship, CONNECTOR_B).setTransferMode(TransferMode.DRAIN);
		CargoContainerBlockEntity first = cargo(helper, ship, SHIP_CARGO);
		CargoContainerBlockEntity second = cargo(helper, ship, SHIP_CARGO_2);
		for (int slot = 0; slot < 3; slot++) {
			first.setItem(slot, new ItemStack(KINDS.get(slot), 64));
			second.setItem(slot, new ItemStack(KINDS.get(slot + 3), 64));
		}
		Map<String, Integer> expected = tally(first, second);
		watch(helper, () -> tally(first, second, station.cargo()), () -> count(station.cargo()), expected);
		helper.startSequence()
			.thenExecuteAfter(5, () -> lockToStation(helper, ship, station))
			.thenWaitUntil(() -> helper.assertTrue(count(first, second) == 0, "cargos du vaisseau pas encore vides : " + count(first, second)))
			.thenExecute(() -> {
				helper.assertValueEqual(tally(station.cargo()), expected, "les deux cargos sont passés à la station");
				assertNoItemsOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Cargos perdus en cours de transfert --------------------------------------------------------------------------

	/**
	 * Station « vider » à deux cargos vers un vaisseau « recevoir » ; en cours de transfert, le second cargo de la station est
	 * retiré (son contenu tombe au sol). Rien de ce qu'il contenait n'arrive plus au vaisseau : total (cargos + sol) conservé à
	 * chaque tick ; le transfert finit avec le premier cargo.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void removedSourceCargoIsNotDrained(GameTestHelper helper) {
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(STATION_CARGO_2, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity second = helper.getBlockEntity(STATION_CARGO_2, CargoContainerBlockEntity.class);
		station.connector().setTransferMode(TransferMode.DRAIN);
		for (int slot = 0; slot < 3; slot++) {
			station.cargo().setItem(slot, new ItemStack(KINDS.get(slot), 64));
		}
		for (int slot = 0; slot < 5; slot++) {
			second.setItem(slot, new ItemStack(KINDS.get(slot + 3), 64));
		}
		ShipEntity ship = stationShip(helper);
		shipConnector(helper, ship, CONNECTOR_B).setTransferMode(TransferMode.RECEIVE);
		CargoContainerBlockEntity shipCargo = cargo(helper, ship, SHIP_CARGO);
		Map<String, Integer> expected = tally(station.cargo(), second);
		Supplier<Map<String, Integer>> total = () -> {
			List<ItemStack> all = stacks(station.cargo(), second, shipCargo);
			all.addAll(ground(helper));
			return tally(all);
		};
		watch(helper, total, () -> count(shipCargo), expected);
		int[] spilled = new int[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> lockToStation(helper, ship, station))
			.thenWaitUntil(() -> helper.assertTrue(count(shipCargo) >= 64, "transfert pas encore commencé"))
			.thenExecute(() -> {
				spilled[0] = count(second);
				helper.assertTrue(spilled[0] > 0, "le second cargo contenait encore des objets");
				helper.setBlock(STATION_CARGO_2, Blocks.AIR);
				helper.assertTrue(second.isRemoved(), "second cargo retiré");
			})
			.thenWaitUntil(() -> helper.assertTrue(count(station.cargo()) == 0, "premier cargo pas encore vide"))
			.thenExecuteAfter(5, () -> {
				int onGround = 0;
				for (ItemStack stack : ground(helper)) {
					onGround += stack.getCount();
				}
				helper.assertValueEqual(onGround, spilled[0], "contenu du cargo retiré au sol, rien de plus");
				helper.assertValueEqual(count(shipCargo), 64 * 8 - spilled[0], "le vaisseau a reçu tout le reste, rien du cargo retiré");
				for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0))) {
					item.discard();
				}
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau « vider » vers une station « recevoir » ; en cours de transfert, le cargo de la station est meulé sous son seuil
	 * critique (il garde son contenu, mais n'est plus disponible) : plus rien ne passe, total conservé ; « Aucun cargo relié »
	 * du côté de la station, « … au connecteur d'en face » du côté du vaisseau.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void crippledReceivingCargoStopsTransfer(GameTestHelper helper) {
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);
		station.connector().setTransferMode(TransferMode.RECEIVE);
		ShipEntity ship = stationShip(helper);
		ConnectorBlockEntity drain = shipConnector(helper, ship, CONNECTOR_B);
		drain.setTransferMode(TransferMode.DRAIN);
		CargoContainerBlockEntity shipCargo = cargo(helper, ship, SHIP_CARGO);
		for (int slot = 0; slot < 9; slot++) {
			shipCargo.setItem(slot, new ItemStack(KINDS.get(slot), 64));
		}
		Map<String, Integer> expected = tally(shipCargo);
		watch(helper, () -> tally(shipCargo, station.cargo()), () -> count(station.cargo()), expected);
		ServerPlayer grinder = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("grind"));
		int[] frozen = new int[2];
		helper.startSequence()
			.thenExecuteAfter(5, () -> lockToStation(helper, ship, station))
			.thenWaitUntil(() -> helper.assertTrue(count(station.cargo()) >= 64, "transfert pas encore commencé"))
			.thenExecute(() -> {
				BlockPos absolute = helper.absolutePos(STATION_CARGO);
				GridContext context = ConstructionTests.context(helper, STATION_CARGO);
				ConstructionDefinition definition = ConstructionDefinitions.get(ModBlocks.SMALL_CARGO_CONTAINER);
				int ticks = 0;
				while (context.isFunctional(absolute) && ticks++ < 400) {
					ConstructionService.grind(context, absolute, ComponentSource.CREATIVE, definition.weldPerTick(ConstructionSettings.grinderSpeed), grinder);
				}
				helper.assertTrue(!context.isFunctional(absolute) && helper.getBlockState(STATION_CARGO).is(ModBlocks.SMALL_CARGO_CONTAINER),
					"cargo de la station sous son seuil critique, encore en place");
				frozen[0] = count(station.cargo());
				frozen[1] = count(shipCargo);
				helper.assertTrue(frozen[1] > 0, "transfert encore en cours");
			})
			.thenExecuteAfter(30, () -> {
				helper.assertValueEqual(count(station.cargo()), frozen[0], "cargo meulé : plus rien n'entre");
				helper.assertValueEqual(count(shipCargo), frozen[1], "plus rien ne quitte le vaisseau");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_NO_CARGO, "station : aucun cargo relié");
				helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_NO_PARTNER_CARGO, "vaisseau : aucun cargo en face");
				assertNoItemsOnGround(helper);
				ConstructionTests.remove(helper, grinder);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Grand conteneur de 729 emplacements, plein et « vider », meulé jusqu'au retrait pendant que son connecteur transfère : chaque objet est
	 * dans le vaisseau ou au sol, une seule fois, et plus rien ne passe ensuite. Son dernier emplacement part comme les autres.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 200)
	public void largeCargoGroundDownWhileDraining(GameTestHelper helper) {
		BlockPos connector = new BlockPos(5, 2, 6);
		ShapeOrientation orientation = ShapeOrientation.WEST_UP;
		BlockPos main = Footprints.mainAt(ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, new BlockPos(2, 1, 5), orientation);
		Footprints.place(helper, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, main, orientation);
		helper.setBlock(connector, DockingTests.connector(Direction.EAST));
		Station station = new Station(helper.getBlockEntity(connector, ConnectorBlockEntity.class),
			helper.getBlockEntity(main, CargoContainerBlockEntity.class), helper.absolutePos(connector));
		station.connector().setTransferMode(TransferMode.DRAIN);
		for (int slot = 0; slot < station.cargo().getContainerSize(); slot++) {
			station.cargo().setItem(slot, new ItemStack(slot == 728 ? Items.DIAMOND : KINDS.get(slot % 5), 8));
		}
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), SHIP_CARGO,
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), SHIP_CARGO_2, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(6, 2, 6));
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
		shipConnector(helper, ship, CONNECTOR_B).setTransferMode(TransferMode.RECEIVE);
		CargoContainerBlockEntity first = cargo(helper, ship, SHIP_CARGO);
		CargoContainerBlockEntity second = cargo(helper, ship, SHIP_CARGO_2);
		Map<String, Integer> expected = tally(station.cargo());
		int total = count(station.cargo());
		Supplier<Map<String, Integer>> everything = () -> {
			List<ItemStack> all = stacks(station.cargo(), first, second);
			all.addAll(ground(helper));
			Map<String, Integer> tally = tally(all);
			// Le meulage rend aussi les composants du bloc.
			tally.keySet().retainAll(expected.keySet());
			return tally;
		};
		int[] received = new int[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> lockToStation(helper, ship, station))
			.thenWaitUntil(() -> helper.assertTrue(count(first, second) >= 64, "transfert pas encore commencé"))
			.thenExecute(() -> {
				helper.assertValueEqual(everything.get(), expected, "total pendant le transfert");
				BlockPos corner = helper.absolutePos(new BlockPos(2, 3, 5));
				GridContext context = ConstructionTests.context(helper, main);
				for (int tick = 0; tick < 5_000 && !context.getBlockState(corner).isAir(); tick++) {
					ConstructionService.grind(context, corner, ComponentSource.CREATIVE, 10.0F, ItemSink.dropOrGive(context, corner, null));
				}
				helper.assertTrue(station.cargo().isRemoved() && count(station.cargo()) == 0, "conteneur retiré et vide");
				received[0] = count(first, second);
				helper.assertTrue(received[0] < total, "transfert encore en cours");
				helper.assertValueEqual(everything.get(), expected, "total juste après le meulage");
			})
			.thenExecuteAfter(20, () -> {
				helper.assertValueEqual(count(first, second), received[0], "plus rien n'arrive au vaisseau");
				helper.assertValueEqual(everything.get(), expected, "total à la fin");
				helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(2.0)).forEach(ItemEntity::discard);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Modes incompatibles ---------------------------------------------------------------------------------------------

	/**
	 * Modes incompatibles : vaisseau « vider » contre station « normal », puis contre station « vider » : rien ne bouge (lignes
	 * d'état « en attente », aucune sur un connecteur normal). L'action {@code transfer_receive} met le connecteur du vaisseau
	 * en réception : la station se vide dans le vaisseau (sens inverse), total conservé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void incompatibleModesMoveNothing(GameTestHelper helper) {
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);
		station.cargo().setItem(0, new ItemStack(Items.COBBLESTONE, 20));
		ShipEntity ship = stationShip(helper);
		ConnectorBlockEntity shipConnector = shipConnector(helper, ship, CONNECTOR_B);
		shipConnector.setTransferMode(TransferMode.DRAIN);
		CargoContainerBlockEntity shipCargo = cargo(helper, ship, SHIP_CARGO);
		shipCargo.setItem(0, new ItemStack(Items.IRON_INGOT, 30));
		Map<String, Integer> expected = tally(shipCargo, station.cargo());
		Map<String, Integer> shipBefore = tally(shipCargo);
		Map<String, Integer> stationBefore = tally(station.cargo());
		helper.onEachTick(() -> helper.assertValueEqual(tally(shipCargo, station.cargo()), expected, "total conservé"));
		helper.startSequence()
			.thenExecuteAfter(5, () -> lockToStation(helper, ship, station))
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(tally(shipCargo), shipBefore, "vider↔normal : rien ne quitte le vaisseau");
				helper.assertValueEqual(tally(station.cargo()), stationBefore, "vider↔normal : rien ne quitte la station");
				helper.assertValueEqual(statusKey(shipConnector), ConnectorBlockEntity.STATUS_WAITING_RECEIVE, "vaisseau : en attente d'un receveur");
				helper.assertTrue(station.connector().statusDetail().isEmpty(), "connecteur normal : pas de ligne d'état");
				station.connector().setTransferMode(TransferMode.DRAIN);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(tally(shipCargo), shipBefore, "vider↔vider : rien ne quitte le vaisseau");
				helper.assertValueEqual(tally(station.cargo()), stationBefore, "vider↔vider : rien ne quitte la station");
				helper.assertValueEqual(statusKey(shipConnector), ConnectorBlockEntity.STATUS_WAITING_RECEIVE, "vaisseau : toujours en attente");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_WAITING_RECEIVE, "station : en attente");
				helper.assertValueEqual(act(shipConnector, "transfer_receive"), ActionService.Result.OK, "action « recevoir »");
				helper.assertValueEqual(PropertyRegistry.read(shipConnector, "transfer_mode").orElse(-1), 2.0, "propriété : recevoir");
			})
			.thenWaitUntil(() -> helper.assertTrue(count(station.cargo()) == 0, "cargo de la station pas encore vide"))
			.thenExecute(() -> {
				helper.assertValueEqual(tally(shipCargo), expected, "station vidée dans le vaisseau");
				assertNoItemsOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Vaisseau ↔ vaisseau -------------------------------------------------------------------------------------------

	/**
	 * Deux vaisseaux : B (« vider », neuf piles) verrouillé à A (« recevoir », cargo vide). Le transfert commence (au plus 64
	 * objets par tick) ; déverrouillés en cours de route par l'action logique {@code unlock} (demande traitée en phase
	 * d'amarrage, avant le transfert), plus rien ne passe, total conservé ; les deux connecteurs repassent « en attente ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void shipToShipStopsWhenUnlocked(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.blocks(BlockPos.ZERO, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), CONNECTOR_A,
			DockingTests.connector(Direction.EAST));
		ShipBlockStorage storageB = DockingTests.blocks(CONNECTOR_B, DockingTests.connector(Direction.WEST), SHIP_CARGO,
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), storageA, storageB, new Vector3d(0.15, 0.0, 0.0), 0.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		ConnectorBlockEntity receive = shipConnector(helper, a, CONNECTOR_A);
		ConnectorBlockEntity drain = shipConnector(helper, b, CONNECTOR_B);
		receive.setTransferMode(TransferMode.RECEIVE);
		drain.setTransferMode(TransferMode.DRAIN);
		CargoContainerBlockEntity cargoA = cargo(helper, a, BlockPos.ZERO);
		CargoContainerBlockEntity cargoB = cargo(helper, b, SHIP_CARGO);
		for (int slot = 0; slot < 9; slot++) {
			cargoB.setItem(slot, new ItemStack(KINDS.get(slot), 64));
		}
		Map<String, Integer> expected = tally(cargoB);
		watch(helper, () -> tally(cargoA, cargoB), () -> count(cargoA), expected);
		int[] frozen = new int[2];
		helper.startSequence()
			.thenExecuteAfter(10, () -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(a, CONNECTOR_A, b, CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage"))
			.thenWaitUntil(() -> helper.assertTrue(count(cargoA) >= 64, "transfert pas encore commencé"))
			.thenExecute(() -> {
				helper.assertTrue(count(cargoB) >= 128, "transfert encore en cours au déverrouillage : " + count(cargoB));
				helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_TRANSFERRING, "B : transfert en cours");
				helper.assertValueEqual(statusKey(receive), ConnectorBlockEntity.STATUS_TRANSFERRING, "A : transfert en cours");
				helper.assertValueEqual(act(receive, "unlock"), ActionService.Result.OK, "action « déverrouiller »");
				frozen[0] = count(cargoA);
				frozen[1] = count(cargoB);
			})
			.thenWaitUntil(() -> helper.assertTrue(!DockingTests.linked(a, CONNECTOR_A, DockLink.Kind.CONNECTOR)
				&& !DockingTests.linked(b, CONNECTOR_B, DockLink.Kind.CONNECTOR), "pas encore déverrouillés"))
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(count(cargoA), frozen[0], "déverrouillés : A ne reçoit plus rien");
				helper.assertValueEqual(count(cargoB), frozen[1], "déverrouillés : B ne perd plus rien");
				helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_WAITING_RECEIVE, "B : en attente");
				helper.assertValueEqual(statusKey(receive), ConnectorBlockEntity.STATUS_WAITING_DRAIN, "A : en attente");
				assertNoItemsOnGround(helper);
				a.discard();
				b.discard();
			})
			.thenSucceed();
	}

	// --- Droits ----------------------------------------------------------------------------------------------------------

	/**
	 * Protection active : le vaisseau de Y (« vider », verrouillage automatique) ne se verrouille plus tout seul contre le
	 * connecteur du monde posé par X (« recevoir ») : le connecteur du monde ne consent qu'envers un allié de son poseur (audit
	 * du 2026-12-05, 4.M5 ; avant, le verrouillage automatique ne contrôlait pas l'équipage). Lien fait autrement (opérateur,
	 * vaisseau changé de mains après le verrouillage) : rien ne passe pour autant, « Refusé : autre propriétaire » des deux
	 * côtés, total conservé. Le vaisseau passé à X (même propriétaire), le transfert se fait (droits revérifiés au plus tard 20
	 * ticks plus tard).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 240)
	public void transferNeedsRightsBothWays(GameTestHelper helper) {
		ServerPlayer baseOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("xbase"));
		ServerPlayer shipOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), uniqueName("yship"));
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);
		station.connector().setPlacer(baseOwner.getUUID());
		station.cargo().setPlacer(baseOwner.getUUID());
		station.connector().setTransferMode(TransferMode.RECEIVE);
		ShipEntity ship = stationShip(helper);
		ship.setOwner(shipOwner.getUUID(), shipOwner.getScoreboardName());
		ConnectorBlockEntity drain = shipConnector(helper, ship, CONNECTOR_B);
		drain.setTransferMode(TransferMode.DRAIN);
		drain.setAutoLock(true);
		CargoContainerBlockEntity shipCargo = cargo(helper, ship, SHIP_CARGO);
		for (int slot = 0; slot < 3; slot++) {
			shipCargo.setItem(slot, new ItemStack(KINDS.get(slot), 64));
		}
		Map<String, Integer> expected = tally(shipCargo);
		Map<String, Integer> shipBefore = tally(shipCargo);
		watch(helper, () -> tally(shipCargo, station.cargo()), () -> count(station.cargo()), expected);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.docking(helper).isReady(ship, CONNECTOR_B), "connecteurs pas encore prêts"))
			.thenExecuteAfter(10, () -> {
				helper.assertFalse(DockingTests.linked(ship, CONNECTOR_B, DockLink.Kind.CONNECTOR),
					"le vaisseau de Y s'est verrouillé tout seul au connecteur du monde de X");
				lockToStation(helper, ship, station);
			})
			.thenExecuteAfter(30, () -> {
				helper.assertValueEqual(tally(shipCargo), shipBefore, "autre propriétaire : rien ne quitte le vaisseau");
				helper.assertValueEqual(count(station.cargo()), 0, "autre propriétaire : rien n'entre à la station");
				helper.assertValueEqual(statusKey(drain), ConnectorBlockEntity.STATUS_REFUSED, "vaisseau : refusé");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_REFUSED, "station : refusé");
				helper.assertTrue(drain.statusDetail().bad(), "refusé : alerte");
				ship.setOwner(baseOwner.getUUID(), baseOwner.getScoreboardName());
			})
			.thenWaitUntil(() -> helper.assertTrue(count(shipCargo) == 0, "même propriétaire : transfert pas encore fait"))
			.thenExecute(() -> {
				helper.assertValueEqual(tally(station.cargo()), expected, "même propriétaire : tout est passé");
				ConstructionTests.remove(helper, baseOwner);
				ConstructionTests.remove(helper, shipOwner);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Réglage, actions, sauvegarde ---------------------------------------------------------------------------------

	/**
	 * Réglage du connecteur : clic accroupi → écran générique (plus de bascule directe du verrouillage automatique) ; payload
	 * validé (mode vider, inchangé, éjecter, hors bornes, mauvais type ; verrouillage automatique) ; schéma, valeurs et ligne d'état
	 * de l'écran ; actions {@code transfer_*} et propriété {@code transfer_mode} ; mode et verrouillage automatique sauvegardés
	 * avec le vaisseau, mode d'un connecteur du monde relu (absent du NBT en mode normal).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void transferModeConfigAndPersistence(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 1), uniqueName("conn"));
		Station station = station(helper, ModBlocks.SMALL_CARGO_CONTAINER);

		// Clic accroupi sur le connecteur du monde : écran générique, verrouillage automatique inchangé.
		player.setShiftKeyDown(true);
		BlockPos worldPos = station.connectorAbsolute();
		BlockState worldState = level.getBlockState(worldPos);
		InteractionResult clicked = worldState.useWithoutItem(level, player, new BlockHitResult(Vec3.atCenterOf(worldPos), Direction.UP, worldPos, false));
		helper.assertTrue(clicked.consumesAction() || clicked instanceof InteractionResult.Success, "clic accroupi pris : " + clicked);
		helper.assertTrue(player.containerMenu instanceof BlockConfigMenu menu && menu.configTarget() == station.connector(),
			"accroupi : écran générique du connecteur");
		helper.assertTrue(!station.connector().autoLock(), "le clic accroupi ne bascule plus le verrouillage automatique");
		player.closeContainer();
		player.setShiftKeyDown(false);

		// Vaisseau (à l'écart de la station : le verrouillage automatique réglé plus bas ne doit rien verrouiller) : écran
		// générique ouvert par le service, réglages par payload.
		ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), SHIP_CARGO,
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState()), new BlockPos(3, 3, 5));
		ConnectorBlockEntity connector = shipConnector(helper, ship, CONNECTOR_B);
		helper.assertTrue(BlockConfigService.open(player, ship.blockEntityHost().context(), CONNECTOR_B), "écran ouvert");
		helper.assertTrue(player.containerMenu instanceof BlockConfigMenu menu && menu.configTarget() == connector, "menu générique du connecteur");
		BlockConfigService.resetRate(player);
		helper.assertValueEqual(configure(player, ConnectorBlockEntity.FIELD_TRANSFER_MODE, new ConfigValue.Num(1)), BlockConfigService.Outcome.CHANGED,
			"mode vider");
		helper.assertValueEqual(configure(player, ConnectorBlockEntity.FIELD_TRANSFER_MODE, new ConfigValue.Num(1)),
			BlockConfigService.Outcome.UNCHANGED, "déjà vider");
		helper.assertValueEqual(configure(player, ConnectorBlockEntity.FIELD_TRANSFER_MODE, new ConfigValue.Num(3)), BlockConfigService.Outcome.CHANGED,
			"mode éjecter");
		helper.assertValueEqual(connector.transferMode(), TransferMode.EJECT, "éjecter appliqué");
		helper.assertValueEqual(configure(player, ConnectorBlockEntity.FIELD_TRANSFER_MODE, new ConfigValue.Num(4)), BlockConfigService.Outcome.REFUSED,
			"mode hors bornes");
		helper.assertValueEqual(configure(player, ConnectorBlockEntity.FIELD_TRANSFER_MODE, new ConfigValue.Num(1)), BlockConfigService.Outcome.CHANGED,
			"retour en mode vider");
		helper.assertValueEqual(configure(player, ConnectorBlockEntity.FIELD_TRANSFER_MODE, new ConfigValue.Bool(true)),
			BlockConfigService.Outcome.REFUSED, "mauvais type");
		helper.assertValueEqual(configure(player, ConnectorBlockEntity.FIELD_AUTO_LOCK, new ConfigValue.Bool(true)), BlockConfigService.Outcome.CHANGED,
			"verrouillage automatique");
		helper.assertTrue(connector.transferMode() == TransferMode.DRAIN && connector.autoLock(), "réglages appliqués");
		CompoundTag screen = BlockConfigService.screenState(connector);
		ConfigSchema schema = BlockConfigService.schema(screen);
		helper.assertTrue(schema.field(ConnectorBlockEntity.FIELD_AUTO_LOCK) != null && schema.field(ConnectorBlockEntity.FIELD_TRANSFER_MODE) != null
			&& schema.field(ConnectorBlockEntity.FIELD_TRANSFER_MODE).options().size() == 4, "schéma : deux champs, quatre modes");
		helper.assertTrue(BlockConfigService.values(screen).contains(new BlockConfigService.FieldValue(ConnectorBlockEntity.FIELD_TRANSFER_MODE,
			new ConfigValue.Num(1))), "valeur du mode à l'écran");
		CompoundTag custom = screen.getCompoundOrEmpty(BlockConfigService.CUSTOM);
		helper.assertValueEqual(custom.getStringOr(BlockConfigService.STATUS, ""), ConnectorBlockEntity.STATUS_WAITING_RECEIVE, "ligne d'état");
		helper.assertTrue(custom.getBooleanOr(BlockConfigService.STATUS_BAD, false), "ligne d'état en alerte");
		player.closeContainer();

		// Actions et propriété.
		helper.assertValueEqual(act(connector, "transfer_drain"), ActionService.Result.NO_EFFECT, "déjà vider : sans effet");
		helper.assertValueEqual(PropertyRegistry.read(connector, "transfer_mode").orElse(-1), 1.0, "propriété : vider");
		helper.assertValueEqual(act(connector, "transfer_receive"), ActionService.Result.OK, "action recevoir");
		helper.assertValueEqual(PropertyRegistry.read(connector, "transfer_mode").orElse(-1), 2.0, "propriété : recevoir");
		helper.assertValueEqual(act(connector, "transfer_normal"), ActionService.Result.OK, "action normal");
		helper.assertTrue(connector.statusDetail().isEmpty() && BlockConfigService.screenState(connector).getCompoundOrEmpty(BlockConfigService.CUSTOM)
			.isEmpty(), "mode normal : pas de ligne d'état");
		helper.assertValueEqual(act(connector, "transfer_drain"), ActionService.Result.OK, "action vider");
		helper.assertValueEqual(connector.transferMode(), TransferMode.DRAIN, "vider");

		// Transfert désactivé par le serveur : ligne d'état dédiée (pas « pleins »).
		int perTick = ShipSettings.connectorTransferPerTick;
		try {
			ShipSettings.connectorTransferPerTick = 0;
			helper.assertValueEqual(statusKey(connector), ConnectorBlockEntity.STATUS_DISABLED, "débit nul : transfert désactivé");
		} finally {
			ShipSettings.connectorTransferPerTick = perTick;
		}

		// Sauvegarde du vaisseau : NBT du connecteur.
		CompoundTag saved = TopologyTests.save(helper, ship);
		ShipEntity loaded = TopologyTests.read(helper, saved);
		CompoundTag data = loaded.getStorage().getBlockEntityData(CONNECTOR_B);
		helper.assertTrue(data != null, "NBT du connecteur sauvegardé");
		helper.assertValueEqual(data.getStringOr(ConnectorBlockEntity.TRANSFER_MODE_KEY, ""), "drain", "mode sauvegardé");
		helper.assertTrue(data.getBooleanOr(ConnectorBlockEntity.AUTO_LOCK_KEY, false), "verrouillage automatique sauvegardé");

		// Connecteur du monde : absent en mode normal, relu en mode recevoir.
		CompoundTag normal = station.connector().saveWithoutMetadata(level.registryAccess());
		helper.assertTrue(!normal.contains(ConnectorBlockEntity.TRANSFER_MODE_KEY), "mode normal : pas de clé");
		station.connector().setTransferMode(TransferMode.RECEIVE);
		CompoundTag receiving = station.connector().saveWithFullMetadata(level.registryAccess());
		BlockEntity reloaded = BlockEntity.loadStatic(worldPos, worldState, receiving, level.registryAccess());
		helper.assertTrue(reloaded instanceof ConnectorBlockEntity copy && copy.transferMode() == TransferMode.RECEIVE, "mode relu : " + reloaded);
		CompoundTag unknown = receiving.copy();
		unknown.putString(ConnectorBlockEntity.TRANSFER_MODE_KEY, "inconnu");
		BlockEntity tolerant = BlockEntity.loadStatic(worldPos, worldState, unknown, level.registryAccess());
		helper.assertTrue(tolerant instanceof ConnectorBlockEntity copy && copy.transferMode() == TransferMode.NORMAL, "mode inconnu relu normal");

		ConstructionTests.remove(helper, player);
		ship.discard();
		helper.succeed();
	}

	private static BlockConfigService.Outcome configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return BlockConfigService.onConfig(player, new BlockConfigPayload(player.containerMenu.containerId, fieldId, value));
	}
}
