package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.menu.linked.ContainerSummary;
import com.spacecraft.content.menu.linked.LinkedContainers.Outcome;
import com.spacecraft.content.menu.linked.LinkedContainers;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.conveyor.ItemTransfer;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.payload.LinkedContainersPayload;
import com.spacecraft.network.payload.OpenLinkedContainerPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.HashedStack;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.jspecify.annotations.Nullable;

/**
 * Conteneurs reliés ({@link LinkedContainers}, 2026-12-24) : qui est listé (contact, tube, trieur, connecteur verrouillé) et qui ne l'est
 * pas (autre grille, autre propriétaire) ; passage de l'un à l'autre avec la pile au curseur, sans rien doubler ni perdre ; fermeture de
 * l'écran distant quand le lien, la cible ou le droit disparaît ; ouverture par le terminal ; demandes forgées et paquets bornés ; coût.
 */
public class LinkedContainerGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String PROTECTION_OFF = TopologyTests.PROTECTION_OFF;
	private static final String WIDE = TopologyTests.WIDE;
	/** Protection active et vaisseaux sans gravité ; lot seul, pour la mesure du coût. */
	private static final String STORE = "spacecraft-test:linked_store";
	/** Lot de {@code DuplicationGameTests} pour les chunks de l'End qui se déchargent. */
	private static final String REMOTE_CHUNKS = "spacecraft-test:save_hold_remote";
	/** Base dans le vide de l'End, loin de celles des autres tests. */
	private static final BlockPos END_BASE = new BlockPos(-5993, 200, 30008);
	/** Le temps que les grilles posées par le test soient à jour. */
	private static final int SETTLE = 15;
	/** Un écran distant dont le lien est coupé se ferme en une demi-seconde au plus. */
	private static final int CLOSE_TICKS = 10;

	// --- Aides --------------------------------------------------------------------------------------------------------

	private static CargoContainerBlockEntity cargo(GameTestHelper helper, BlockPos pos, String name) {
		helper.setBlock(pos, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(pos, CargoContainerBlockEntity.class);
		cargo.setCustomName(name);
		return cargo;
	}

	private static void tubes(GameTestHelper helper, BlockPos from, int count) {
		for (int i = 0; i < count; i++) {
			helper.setBlock(from.east(i), ModBlocks.CONVEYOR_TUBE);
		}
	}

	private static TestPlayers.Probe player(GameTestHelper helper, BlockPos feet) {
		TestPlayers.Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, feet, TestPlayers.uniqueName("coffre"), false);
		RateLimits.forget(player);
		return player;
	}

	private static void open(GameTestHelper helper, ServerPlayer player, CargoContainerBlockEntity cargo) {
		helper.assertTrue(player.openMenu(cargo).isPresent() && player.containerMenu.stillValid(player), "conteneur ouvert");
	}

	private static Outcome go(ServerPlayer player, CargoContainerBlockEntity target) {
		RateLimits.forget(player);
		return LinkedContainers.onOpen(player, new OpenLinkedContainerPayload(player.containerMenu.containerId, target.blockId()));
	}

	private static void switchTo(GameTestHelper helper, ServerPlayer player, CargoContainerBlockEntity target) {
		helper.assertValueEqual(go(player, target), Outcome.OPENED, "passage à « " + target.customName() + " »");
		helper.assertTrue(player.containerMenu.stillValid(player), "menu de « " + target.customName() + " » valide");
	}

	/** Noms de la liste du moment, dans l'ordre ; vide sans panneau. */
	private static List<String> listed(ServerPlayer player) {
		LinkedContainersPayload list = LinkedContainers.describe(player);
		return list == null ? List.of() : list.entries().stream().map(LinkedContainersPayload.Entry::customName).toList();
	}

	private static void click(ServerPlayer player, int slot, int button, ContainerInput input) {
		player.connection.handleContainerClick(new ServerboundContainerClickPacket(player.containerMenu.containerId,
			player.containerMenu.getStateId(), (short) slot, (byte) button, input, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
	}

	private static void add(Map<String, Integer> tally, ItemStack stack) {
		if (!stack.isEmpty()) {
			tally.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath(), stack.getCount(), Integer::sum);
		}
	}

	/** Tous les objets : conteneurs, inventaire et curseur du joueur, objets au sol de la zone de test. */
	private static Map<String, Integer> tally(GameTestHelper helper, ServerPlayer player, CargoContainerBlockEntity... cargos) {
		Map<String, Integer> tally = new TreeMap<>();
		for (CargoContainerBlockEntity cargo : cargos) {
			for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
				add(tally, cargo.getItem(slot));
			}
		}
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			add(tally, player.getInventory().getItem(slot));
		}
		add(tally, player.containerMenu.getCarried());
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0))) {
			add(tally, item.getItem());
		}
		return tally;
	}

	private static int count(CargoContainerBlockEntity cargo, Item item) {
		return TopologyTests.count(cargo, item);
	}

	private static void assertClosed(GameTestHelper helper, ServerPlayer player, String what) {
		helper.assertTrue(player.containerMenu == player.inventoryMenu, what + " : écran encore ouvert");
	}

	// --- Liste --------------------------------------------------------------------------------------------------------

	/**
	 * Contact, tube, puis trieur sans énergie ni filtre : listés, dans l'ordre naturel des noms, le même vu de chacun. Un conteneur d'une
	 * autre grille n'y est pas ; ouvert seul, il n'a pas de panneau. Contenu, remplissage et position de chaque ligne.
	 */
	@GameTest(maxTicks = 100)
	public void touchingPipedAndSortedContainersAreListed(GameTestHelper helper) {
		CargoContainerBlockEntity ten = cargo(helper, new BlockPos(1, 1, 3), "Cargo 10");
		CargoContainerBlockEntity two = cargo(helper, new BlockPos(2, 1, 3), "Cargo 2");
		helper.setBlock(new BlockPos(3, 1, 3), ModBlocks.CONVEYOR_TUBE);
		CargoContainerBlockEntity piped = cargo(helper, new BlockPos(4, 1, 3), "cargo 3");
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, new BlockPos(5, 1, 3), ShapeOrientation.EAST_UP);
		CargoContainerBlockEntity sorted = cargo(helper, new BlockPos(6, 1, 3), "Minerai");
		CargoContainerBlockEntity alone = cargo(helper, new BlockPos(3, 1, 6), "À part");
		two.setItem(0, new ItemStack(Items.IRON_INGOT, 40));
		two.setItem(5, new ItemStack(Items.DIRT, 64));
		two.setItem(9, new ItemStack(Items.IRON_INGOT, 30));
		TestPlayers.Probe player = player(helper, new BlockPos(3, 1, 4));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				List<String> expected = List.of("Cargo 2", "cargo 3", "Cargo 10", "Minerai");
				for (CargoContainerBlockEntity each : List.of(ten, two, piped, sorted)) {
					open(helper, player, each);
					helper.assertValueEqual(listed(player), expected, "liste vue de « " + each.customName() + " »");
					LinkedContainersPayload list = LinkedContainers.describe(player);
					helper.assertValueEqual(list.current(), each.blockId(), "conteneur ouvert");
					helper.assertValueEqual(list.containerId(), player.containerMenu.containerId, "menu visé");
				}
				LinkedContainersPayload.Entry entry = LinkedContainers.describe(player).entries().getFirst();
				helper.assertValueEqual(entry.main(), Items.IRON_INGOT, "objet le plus abondant (70 fers, 64 terres)");
				helper.assertValueEqual(entry.used() + "/" + entry.size(), "3/27", "cases");
				helper.assertValueEqual(entry.pos(), two.gridPos(), "position");
				helper.assertTrue(!entry.aboard() && entry.block() == ModBlocks.SMALL_CARGO_CONTAINER, "bloc du monde");
				helper.assertValueEqual(LinkedContainers.describe(player).entries().get(1).main(), Items.AIR, "vide");
				helper.assertValueEqual(go(player, alone), Outcome.MISSING, "autre grille : demande forgée refusée");
				open(helper, player, alone);
				helper.assertValueEqual(listed(player), List.of(), "conteneur seul : pas de panneau");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(LinkedContainers.lastSent(player) == null, "conteneur seul : rien d'envoyé");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Trieur sous son seuil critique (pas fini de souder, ou abîmé) : il coupe le lien comme un tube en squelette, et l'écran distant se ferme. */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void unfinishedSorterDoesNotLink(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		tubes(helper, new BlockPos(2, 1, 7), 5);
		BlockPos sorter = new BlockPos(7, 1, 7);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorter, ShapeOrientation.EAST_UP);
		tubes(helper, new BlockPos(8, 1, 7), 6);
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(14, 1, 7), "B");
		TestPlayers.Probe player = player(helper, new BlockPos(1, 1, 9));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				switchTo(helper, player, b);
				BlockPos at = helper.absolutePos(sorter);
				ConstructionDefinition def = ConstructionDefinitions.get(helper.getBlockState(sorter));
				ConstructionService.set(ConstructionTests.context(helper, sorter), at, new ConstructionState(def.criticalUnit() + 1, def.criticalIntegrity() - 1.0F));
			})
			.thenExecuteAfter(CLOSE_TICKS, () -> {
				assertClosed(helper, player, "trieur hors service");
				open(helper, player, a);
				helper.assertValueEqual(listed(player), List.of(), "A seul de son côté");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Liste envoyée à l'ouverture, puis seulement quand elle change, une fois par seconde au plus ; vidée quand le réseau est coupé. */
	@GameTest(maxTicks = 200)
	public void listIsSentOnlyWhenItChanges(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 3), "A");
		tubes(helper, new BlockPos(2, 1, 3), 1);
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(3, 1, 3), "B");
		TestPlayers.Probe player = player(helper, new BlockPos(2, 1, 5));
		LinkedContainersPayload[] sent = new LinkedContainersPayload[1];
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> open(helper, player, a))
			.thenExecuteAfter(1, () -> {
				sent[0] = LinkedContainers.lastSent(player);
				helper.assertTrue(sent[0] != null && sent[0].entries().size() == 2, "liste envoyée en fin de tick");
			})
			.thenExecuteAfter(2 * LinkedContainers.REFRESH_TICKS + 2, () -> {
				helper.assertTrue(LinkedContainers.lastSent(player) == sent[0], "rien n'a changé : rien renvoyé");
				b.setItem(0, new ItemStack(Items.GOLD_INGOT, 5));
			})
			.thenExecuteAfter(LinkedContainers.REFRESH_TICKS + 1, () -> {
				LinkedContainersPayload now = LinkedContainers.lastSent(player);
				helper.assertTrue(now != sent[0] && now.entries().get(1).main() == Items.GOLD_INGOT && now.entries().get(1).used() == 1, "contenu à jour");
				helper.setBlock(new BlockPos(2, 1, 3), Blocks.AIR);
			})
			.thenExecuteAfter(LinkedContainers.REFRESH_TICKS + SETTLE, () -> {
				helper.assertTrue(player.containerMenu.stillValid(player) && player.containerMenu != player.inventoryMenu, "conteneur à portée : ouvert");
				helper.assertValueEqual(LinkedContainers.lastSent(player).entries().size(), 0, "réseau coupé : liste vide");
				player.closeContainer();
				helper.assertTrue(LinkedContainers.lastSent(player) == null, "écran fermé : oublié");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	// --- Passage -------------------------------------------------------------------------------------------------------

	/**
	 * Prendre dans A, passer à B hors de portée de main, y poser, y prendre. La pile au curseur suit, le client la reçoit avec le contenu,
	 * et aucun paquet ne ferme l'écran entre les deux (la souris resterait au centre).
	 */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void carriedStackFollowsToAFarContainer(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		tubes(helper, new BlockPos(2, 1, 7), 12);
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(14, 1, 7), "B");
		a.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		b.setItem(3, new ItemStack(Items.GOLD_INGOT, 20));
		TestPlayers.Probe player = player(helper, new BlockPos(1, 1, 9));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				helper.assertTrue(player.openMenu(b).isPresent() && !player.containerMenu.stillValid(player), "B hors de portée de main");
				open(helper, player, a);
				click(player, 0, 0, ContainerInput.PICKUP);
				helper.assertValueEqual(player.containerMenu.getCarried().getCount(), 64, "pile prise dans A");
				player.sentPackets();
				switchTo(helper, player, b);
				boolean opened = false;
				boolean carried = false;
				for (Packet<?> packet : player.sentPackets()) {
					helper.assertTrue(!(packet instanceof ClientboundContainerClosePacket), "aucune fermeture envoyée au client");
					opened |= packet instanceof ClientboundOpenScreenPacket;
					carried |= packet instanceof ClientboundContainerSetContentPacket content && content.containerId() == player.containerMenu.containerId
						&& content.carriedItem().is(Items.IRON_INGOT) && content.carriedItem().getCount() == 64;
				}
				helper.assertTrue(opened && carried, "écran ouvert (" + opened + "), pile envoyée avec le contenu (" + carried + ")");
				helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 0, "rien rendu à l'inventaire");
				click(player, 0, 0, ContainerInput.PICKUP);
				click(player, 3, 0, ContainerInput.QUICK_MOVE);
				helper.assertValueEqual(count(b, Items.IRON_INGOT), 64, "posé dans B");
				helper.assertValueEqual(player.getInventory().countItem(Items.GOLD_INGOT), 20, "pris dans B");
				helper.assertValueEqual(go(player, b), Outcome.UNCHANGED, "déjà ouvert");
			})
			.thenExecuteAfter(30, () -> {
				helper.assertTrue(player.containerMenu != player.inventoryMenu && player.containerMenu.stillValid(player), "B reste ouvert");
				switchTo(helper, player, a);
				helper.assertValueEqual(count(a, Items.IRON_INGOT) + count(b, Items.IRON_INGOT), 64, "total de fer");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Mille clics et passages au hasard entre cinq conteneurs : le total de chaque objet ne change jamais. */
	@GameTest(maxTicks = 100)
	public void randomSwitchesKeepEveryItem(GameTestHelper helper) {
		CargoContainerBlockEntity[] cargos = new CargoContainerBlockEntity[5];
		Item[] items = {Items.IRON_INGOT, Items.DIRT, Items.ENDER_PEARL, Items.COAL, Items.DIAMOND_PICKAXE};
		Random random = new Random(24);
		for (int i = 0; i < cargos.length; i++) {
			cargos[i] = cargo(helper, new BlockPos(1 + i, 1, 3), "Cargo " + (i + 1));
			for (int slot = 0; slot < 27; slot += 1 + random.nextInt(3)) {
				ItemStack stack = new ItemStack(items[random.nextInt(items.length)]);
				stack.setCount(1 + random.nextInt(stack.getMaxStackSize()));
				cargos[i].setItem(slot, stack);
			}
		}
		TestPlayers.Probe player = player(helper, new BlockPos(3, 1, 5));
		ContainerInput[] inputs = {ContainerInput.PICKUP, ContainerInput.PICKUP, ContainerInput.QUICK_MOVE, ContainerInput.SWAP, ContainerInput.PICKUP_ALL};
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, cargos[0]);
				Map<String, Integer> expected = tally(helper, player, cargos);
				int carriedOver = 0;
				for (int step = 0; step < 1000; step++) {
					if (random.nextInt(4) == 0) {
						ItemStack before = player.containerMenu.getCarried().copy();
						CargoContainerBlockEntity target = cargos[random.nextInt(cargos.length)];
						Outcome outcome = go(player, target);
						helper.assertTrue(outcome == Outcome.OPENED || outcome == Outcome.UNCHANGED, "passage " + step + " : " + outcome);
						helper.assertTrue(ItemStack.matches(before, player.containerMenu.getCarried()), "pile au curseur gardée, étape " + step);
						carriedOver += before.isEmpty() || outcome != Outcome.OPENED ? 0 : 1;
					} else {
						click(player, random.nextInt(player.containerMenu.slots.size()), random.nextInt(2), inputs[random.nextInt(inputs.length)]);
					}
					helper.assertValueEqual(tally(helper, player, cargos), expected, "total après l'étape " + step);
					for (CargoContainerBlockEntity cargo : cargos) {
						helper.assertValueEqual(cargo.summary(), ContainerSummary.of(cargo), "résumé à jour après l'étape " + step);
					}
				}
				helper.assertTrue(carriedOver > 20, "passages avec une pile au curseur : " + carriedOver);
				player.closeContainer();
				helper.assertValueEqual(tally(helper, player, cargos), expected, "total après la fermeture");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Conteneur ouvert par le terminal (K), loin du joueur, puis passage à son voisin : valide, et la pile suit. */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void neighbourOfAContainerOpenedFromTheTerminal(GameTestHelper helper) {
		BlockPos terminal = new BlockPos(1, 1, 7);
		tubes(helper, terminal, 12);
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(13, 1, 7), "A");
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(14, 1, 7), "B");
		a.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		TestPlayers.Probe player = player(helper, new BlockPos(1, 1, 9));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				BlockPos at = helper.absolutePos(terminal);
				helper.assertTrue(TerminalService.open(player, new ToolTarget.World(at, Direction.UP, Vec3.atCenterOf(at))), "terminal ouvert");
				helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(player.containerMenu.containerId, a.blockId(),
					TerminalEditPayload.OPEN_SCREEN, "")), TerminalService.Outcome.CHANGED, "A ouvert par le terminal");
				helper.assertValueEqual(listed(player), List.of("A", "B"), "liste depuis le terminal");
				click(player, 0, 0, ContainerInput.PICKUP);
				switchTo(helper, player, b);
				click(player, 0, 0, ContainerInput.PICKUP);
			})
			.thenExecuteAfter(30, () -> {
				helper.assertTrue(player.containerMenu != player.inventoryMenu, "B reste ouvert");
				helper.assertValueEqual(count(b, Items.IRON_INGOT), 64, "posé dans B");
				Vec3 away = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 1, 7))).add(-40.0, 0.0, 0.0);
				player.snapTo(away.x, away.y, away.z, 0.0F, 0.0F);
			})
			.thenExecuteAfter(CLOSE_TICKS, () -> {
				assertClosed(helper, player, "joueur loin du terminal");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * À bord : les conteneurs du vaisseau, puis celui de la station une fois le connecteur verrouillé. Une pile prise à bord est portée dans
	 * celui de la station, hors de portée de main ; le vaisseau se déverrouille : l'écran se ferme, la pile revient au joueur.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 300)
	public void aboardAShipAndAcrossALockedConnector(GameTestHelper helper) {
		CargoContainerBlockEntity ground = cargo(helper, new BlockPos(1, 2, 3), "Station");
		tubes(helper, new BlockPos(2, 2, 3), 10);
		BlockPos stationConnector = new BlockPos(12, 2, 3);
		helper.setBlock(stationConnector, DockingTests.connector(Direction.EAST));
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST));
		storage.setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(13, 2, 3));
		TestPlayers.Probe player = player(helper, new BlockPos(14, 1, 5));
		DockingService docking = DockingTests.docking(helper);
		BlockPos stationAt = helper.absolutePos(stationConnector);
		CargoContainerBlockEntity[] aboard = new CargoContainerBlockEntity[2];
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				for (int i = 0; i < 2; i++) {
					aboard[i] = TopologyTests.hosted(helper, ship, new BlockPos(1 + i, 0, 0), CargoContainerBlockEntity.class);
					aboard[i].setCustomName("Soute " + (i + 1));
				}
				aboard[1].setItem(0, new ItemStack(Items.IRON_INGOT, 64));
				aboard[1].setItem(1, new ItemStack(Items.IRON_INGOT, 64));
				helper.assertTrue(player.openMenu(ground).isPresent() && !player.containerMenu.stillValid(player), "station hors de portée de main");
				open(helper, player, aboard[0]);
				helper.assertValueEqual(listed(player), List.of("Soute 1", "Soute 2"), "non verrouillé : le vaisseau seul");
				helper.assertTrue(LinkedContainers.describe(player).entries().getFirst().aboard(), "à bord");
				helper.assertValueEqual(go(player, ground), Outcome.MISSING, "station non reliée");
				helper.assertValueEqual(docking.lockForTests(null, stationAt, ship, BlockPos.ZERO), DockingService.LockResult.LOCKED, "verrouillage");
			})
			.thenExecuteAfter(SETTLE, () -> {
				helper.assertValueEqual(listed(player), List.of("Soute 1", "Soute 2", "Station"), "verrouillé : la station aussi");
				switchTo(helper, player, aboard[1]);
				click(player, 0, 0, ContainerInput.PICKUP);
				switchTo(helper, player, ground);
				click(player, 0, 0, ContainerInput.PICKUP);
				helper.assertValueEqual(count(ground, Items.IRON_INGOT), 64, "déposé à la station");
				switchTo(helper, player, aboard[1]);
				click(player, 1, 0, ContainerInput.PICKUP);
				switchTo(helper, player, ground);
				helper.assertValueEqual(player.containerMenu.getCarried().getCount(), 64, "seconde pile au curseur");
			})
			.thenExecuteAfter(30, () -> {
				helper.assertTrue(player.containerMenu != player.inventoryMenu && player.containerMenu.stillValid(player), "verrouillé : reste ouvert");
				ConnectorBlockEntity connector = TopologyTests.hosted(helper, ship, BlockPos.ZERO, ConnectorBlockEntity.class);
				helper.assertValueEqual(ConnectorTransferGameTests.act(connector, "unlock"), ActionService.Result.OK, "action « déverrouiller »");
			})
			.thenWaitUntil(() -> helper.assertTrue(!DockingTests.linked(ship, BlockPos.ZERO, DockLink.Kind.CONNECTOR), "pas encore déverrouillé"))
			.thenExecuteAfter(CLOSE_TICKS, () -> {
				assertClosed(helper, player, "vaisseau déverrouillé");
				helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 64, "pile du curseur rendue");
				helper.assertValueEqual(count(ground, Items.IRON_INGOT), 64, "la première est à la station");
				helper.assertValueEqual(tally(helper, player, ground, aboard[0], aboard[1]), Map.of("iron_ingot", 128), "total");
				open(helper, player, aboard[0]);
				ship.discard();
			})
			.thenExecuteAfter(CLOSE_TICKS, () -> {
				assertClosed(helper, player, "vaisseau retiré");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Les deux façons de changer de menu à la demande du client : la fermeture de l'ancien écran, partie avant la réponse, ferme aussi le nouveau. */
	@GameTest(maxTicks = 100)
	public void closingTheOldScreenLeavesNoGhost(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 3), "A");
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(2, 1, 3), "B");
		a.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		TestPlayers.Probe player = player(helper, new BlockPos(2, 1, 5));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				click(player, 0, 0, ContainerInput.PICKUP);
				int before = player.containerMenu.containerId;
				switchTo(helper, player, b);
				int after = player.containerMenu.containerId;
				player.sentPackets();
				close(player, before);
				assertClosed(helper, player, "conteneur relié");
				helper.assertValueEqual(closedOnClient(player), List.of(after), "conteneur relié : le client ferme le nouvel écran");
				helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 64, "pile du curseur rendue");

				BlockPos at = helper.absolutePos(new BlockPos(1, 1, 3));
				helper.assertTrue(TerminalService.open(player, new ToolTarget.World(at, Direction.UP, Vec3.atCenterOf(at))), "terminal ouvert");
				int terminal = player.containerMenu.containerId;
				helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(terminal, a.blockId(),
					TerminalEditPayload.OPEN_SCREEN, "")), TerminalService.Outcome.CHANGED, "A ouvert par le terminal");
				after = player.containerMenu.containerId;
				player.sentPackets();
				close(player, terminal);
				assertClosed(helper, player, "terminal");
				helper.assertValueEqual(closedOnClient(player), List.of(after), "terminal : le client ferme le nouvel écran");

				// Fermetures ordinaires : aucun paquet de retour, il fermerait l'écran suivant.
				open(helper, player, a);
				player.sentPackets();
				close(player, player.containerMenu.containerId);
				assertClosed(helper, player, "fermeture ordinaire");
				close(player, player.inventoryMenu.containerId);
				helper.assertValueEqual(closedOnClient(player), List.of(), "fermetures ordinaires");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	private static void close(ServerPlayer player, int containerId) {
		player.connection.handleContainerClose(new ServerboundContainerClosePacket(containerId));
	}

	/** Numéros des fermetures envoyées au client depuis la lecture précédente. */
	private static List<Integer> closedOnClient(TestPlayers.Probe player) {
		return player.sentPackets().stream().filter(ClientboundContainerClosePacket.class::isInstance)
			.map(packet -> ((ClientboundContainerClosePacket) packet).getContainerId()).toList();
	}

	/** Deux joueurs dans le même conteneur, l'un venu à la main, l'autre par le réseau : mille gestes mêlés, total constant. */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void twoPlayersShareTheSameContainer(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		tubes(helper, new BlockPos(2, 1, 7), 12);
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(14, 1, 7), "B");
		b.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		b.setItem(1, new ItemStack(Items.GOLD_INGOT, 33));
		a.setItem(4, new ItemStack(Items.DIRT, 50));
		TestPlayers.Probe far = player(helper, new BlockPos(1, 1, 9));
		TestPlayers.Probe near = player(helper, new BlockPos(14, 1, 9));
		Random random = new Random(7);
		ContainerInput[] inputs = {ContainerInput.PICKUP, ContainerInput.PICKUP, ContainerInput.QUICK_MOVE, ContainerInput.PICKUP_ALL};
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, near, b);
				open(helper, far, a);
				switchTo(helper, far, b);
				click(far, 0, 0, ContainerInput.PICKUP);
				click(near, 0, 0, ContainerInput.PICKUP);
				helper.assertValueEqual(far.containerMenu.getCarried().getCount(), 64, "premier arrivé, servi");
				helper.assertTrue(near.containerMenu.getCarried().isEmpty(), "le second ne prend rien");
				click(far, 0, 0, ContainerInput.PICKUP);
				Map<String, Integer> expected = both(helper, far, near, a, b);
				helper.assertValueEqual(expected, Map.of("iron_ingot", 64, "gold_ingot", 33, "dirt", 50), "départ");
				for (int step = 0; step < 1000; step++) {
					TestPlayers.Probe player = random.nextBoolean() ? far : near;
					if (random.nextInt(8) == 0) {
						Outcome outcome = go(player, random.nextBoolean() ? a : b);
						helper.assertTrue(outcome == Outcome.OPENED || outcome == Outcome.UNCHANGED, "passage " + step + " : " + outcome);
					} else {
						click(player, random.nextInt(player.containerMenu.slots.size()), random.nextInt(2), inputs[random.nextInt(inputs.length)]);
					}
					helper.assertValueEqual(both(helper, far, near, a, b), expected, "total après l'étape " + step);
				}
				near.closeContainer();
				far.closeContainer();
				helper.assertValueEqual(both(helper, far, near, a, b), expected, "total après les fermetures");
				TestPlayers.disconnect(helper, near);
				TestPlayers.disconnect(helper, far);
			})
			.thenSucceed();
	}

	private static Map<String, Integer> both(GameTestHelper helper, ServerPlayer first, ServerPlayer second, CargoContainerBlockEntity... cargos) {
		Map<String, Integer> tally = tally(helper, first, cargos);
		for (int slot = 0; slot < second.getInventory().getContainerSize(); slot++) {
			add(tally, second.getInventory().getItem(slot));
		}
		add(tally, second.containerMenu.getCarried());
		return tally;
	}

	// --- Accroche et résumé --------------------------------------------------------------------------------------------

	/**
	 * Tout bloc du mod dont la block entity est un conteneur cargo passe son menu à {@link LinkedContainers#opened}, quel que soit ce menu :
	 * sans cela, pas de panneau, et aucun passage vers ou depuis lui. Un futur conteneur qui l'oublierait échoue ici.
	 */
	@GameTest
	public void everyCargoContainerOpensThroughTheHook(GameTestHelper helper) {
		TestPlayers.Probe player = player(helper, new BlockPos(2, 1, 5));
		List<String> found = new ArrayList<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			CargoContainerBlockEntity cargo = cargoOf(block, helper.absolutePos(new BlockPos(2, 1, 3)));
			if (cargo == null) {
				continue;
			}
			String name = BuiltInRegistries.BLOCK.getKey(block).toString();
			AbstractContainerMenu menu = cargo.createMenu(1, player.getInventory(), player);
			helper.assertTrue(menu != null && LinkedContainers.tracks(player, menu), name + " : son menu ne passe pas par LinkedContainers.opened");
			found.add(name);
		}
		SpaceCraft.LOGGER.info("Conteneurs reliés : blocs vérifiés {}", found);
		// Petit, grand ancien et grand de 27 cases, qui a son propre menu.
		helper.assertTrue(found.size() >= 3, "conteneurs trouvés : " + found);
		TestPlayers.disconnect(helper, player);
		helper.succeed();
	}

	/** Block entity du premier état de ce bloc qui en porte une, si c'est un conteneur cargo ; sinon null. */
	private static @Nullable CargoContainerBlockEntity cargoOf(Block block, BlockPos pos) {
		if (!(block instanceof EntityBlock entityBlock) || !BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals(SpaceCraft.MOD_ID)) {
			return null;
		}
		for (BlockState state : block.getStateDefinition().getPossibleStates()) {
			BlockEntity created = entityBlock.newBlockEntity(pos, state);
			if (created != null) {
				return created instanceof CargoContainerBlockEntity cargo ? cargo : null;
			}
		}
		return null;
	}

	/** Le résumé gardé par le bloc suit chaque façon de changer son contenu : cases, entonnoir, convoyeurs, clic, vidage, relecture. */
	@GameTest(maxTicks = 100)
	public void summaryFollowsEveryChange(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 3), "A");
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(2, 1, 3), "B");
		TestPlayers.Probe player = player(helper, new BlockPos(2, 1, 5));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				ConveyorNetwork network = a.gridContext().grid().conveyorNetwork(a.gridPos());
				change(helper, a, "case posée", () -> a.setItem(0, new ItemStack(Items.IRON_INGOT, 10)));
				change(helper, a, "entonnoir, pile complétée", () -> HopperBlockEntity.addItem(null, a, new ItemStack(Items.IRON_INGOT, 5), Direction.UP));
				change(helper, a, "convoyeur, pile complétée", () -> ItemTransfer.insert(a, 0, 27, new ItemStack(Items.IRON_INGOT, 60)));
				change(helper, a, "case retirée en partie", () -> a.removeItem(0, 60));
				change(helper, a, "autre objet majoritaire", () -> a.setItem(5, new ItemStack(Items.GOLD_INGOT, 40)));
				change(helper, a, "tiré par le réseau", () -> network.pull(stack -> stack.is(Items.GOLD_INGOT), 40, null, b, 0, 27));
				change(helper, b, "vidé d'une case sans signal", () -> b.removeItemNoUpdate(0));
				CompoundTag saved = a.saveWithoutMetadata(helper.getLevel().registryAccess());
				change(helper, a, "vidé", a::clearContent);
				change(helper, a, "relu", () -> a.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), saved)));
				helper.assertValueEqual(a.summary(), new ContainerSummary(Items.IRON_INGOT, 2), "relu : 15 lingots dans deux cases");
				open(helper, player, a);
				change(helper, a, "Maj-clic", () -> click(player, 0, 0, ContainerInput.QUICK_MOVE));
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	private static void change(GameTestHelper helper, CargoContainerBlockEntity cargo, String what, Runnable action) {
		ContainerSummary before = cargo.summary();
		int count = TopologyTests.count(cargo, null);
		action.run();
		helper.assertTrue(TopologyTests.count(cargo, null) != count, what + " : le contenu n'a pas changé");
		helper.assertValueEqual(cargo.summary(), ContainerSummary.of(cargo), what + " (avant : " + before + ")");
	}

	// --- Fermeture ----------------------------------------------------------------------------------------------------

	/** Tube cassé entre les deux : l'écran distant se ferme en une demi-seconde, et la pile au curseur revient au joueur. */
	@GameTest(structure = WIDE, maxTicks = 200)
	public void brokenTubeClosesTheFarContainer(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		tubes(helper, new BlockPos(2, 1, 7), 12);
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(14, 1, 7), "B");
		b.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		TestPlayers.Probe player = player(helper, new BlockPos(1, 1, 9));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				switchTo(helper, player, b);
				click(player, 0, 0, ContainerInput.PICKUP);
			})
			.thenExecuteAfter(3, () -> helper.setBlock(new BlockPos(8, 1, 7), Blocks.AIR))
			.thenExecuteAfter(CLOSE_TICKS, () -> {
				assertClosed(helper, player, "tube cassé");
				helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 64, "pile du curseur rendue");
				helper.assertValueEqual(count(b, Items.IRON_INGOT), 0, "pas doublée");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Le pire cas : la grille vient d'être refaite (autre tube cassé un tick plus tôt) et ne le sera plus avant son délai. L'écran se
	 * ferme quand même en une demi-seconde.
	 */
	@GameTest(structure = WIDE, maxTicks = 200)
	public void brokenTubeInABaseUnderWork(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		tubes(helper, new BlockPos(2, 1, 7), 12);
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(14, 1, 7), "B");
		helper.setBlock(new BlockPos(5, 1, 8), ModBlocks.CONVEYOR_TUBE);
		TestPlayers.Probe player = player(helper, new BlockPos(1, 1, 9));
		long[] broken = {-1L};
		long[] closed = {-1L};
		helper.onEachTick(() -> {
			if (broken[0] >= 0 && closed[0] < 0 && player.containerMenu == player.inventoryMenu) {
				closed[0] = helper.getTick();
			}
		});
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				switchTo(helper, player, b);
			})
			.thenExecuteAfter(3, () -> helper.setBlock(new BlockPos(5, 1, 8), Blocks.AIR))
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(player.containerMenu != player.inventoryMenu, "autre tube : le lien tient");
				helper.setBlock(new BlockPos(8, 1, 7), Blocks.AIR);
				broken[0] = helper.getTick();
			})
			.thenExecuteAfter(3 * CLOSE_TICKS, () -> {
				SpaceCraft.LOGGER.info("Conteneurs reliés : base en travaux, écran fermé {} ticks après la casse", closed[0] - broken[0]);
				helper.assertTrue(closed[0] >= 0 && closed[0] - broken[0] <= CLOSE_TICKS, "fermé après " + (closed[0] - broken[0]) + " ticks");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Conteneur ouvert cassé : l'écran se ferme, rien n'est perdu. Ancre cassée : le conteneur ouvert, à portée de main, reste ouvert ;
	 * hors de portée, son écran se ferme.
	 */
	@GameTest(structure = WIDE, maxTicks = 200)
	public void brokenTargetOrAnchor(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		CargoContainerBlockEntity near = cargo(helper, new BlockPos(2, 1, 7), "Proche");
		tubes(helper, new BlockPos(3, 1, 7), 11);
		CargoContainerBlockEntity far = cargo(helper, new BlockPos(14, 1, 7), "Loin");
		far.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		far.setItem(1, new ItemStack(Items.IRON_INGOT, 64));
		TestPlayers.Probe player = player(helper, new BlockPos(1, 1, 9));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				switchTo(helper, player, far);
				click(player, 0, 0, ContainerInput.PICKUP);
				helper.getLevel().destroyBlock(helper.absolutePos(new BlockPos(14, 1, 7)), true);
				click(player, 1, 0, ContainerInput.QUICK_MOVE);
			})
			.thenExecuteAfter(2, () -> {
				assertClosed(helper, player, "conteneur ouvert cassé");
				int left = tally(helper, player, a, near).getOrDefault("iron_ingot", 0);
				helper.assertValueEqual(left, 128, "fer : curseur rendu et contenu tombé");
			})
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				switchTo(helper, player, near);
				helper.setBlock(new BlockPos(1, 1, 7), Blocks.AIR);
			})
			.thenExecuteAfter(LinkedContainers.REFRESH_TICKS + SETTLE, () -> {
				helper.assertTrue(player.containerMenu != player.inventoryMenu, "ancre cassée, conteneur à portée : reste ouvert");
				player.closeContainer();
				cargo(helper, new BlockPos(14, 1, 7), "Loin");
			})
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, near);
				switchTo(helper, player, helper.getBlockEntity(new BlockPos(14, 1, 7), CargoContainerBlockEntity.class));
				helper.setBlock(new BlockPos(2, 1, 7), Blocks.AIR);
			})
			.thenExecuteAfter(CLOSE_TICKS, () -> {
				assertClosed(helper, player, "ancre cassée, conteneur hors de portée");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Le joueur s'éloigne de l'ancre qu'il a ouverte à la main : l'écran distant se ferme, la pile du curseur lui revient. */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void walkingAwayFromTheAnchor(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		tubes(helper, new BlockPos(2, 1, 7), 12);
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(14, 1, 7), "B");
		b.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		TestPlayers.Probe player = player(helper, new BlockPos(1, 1, 9));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				switchTo(helper, player, b);
				click(player, 0, 0, ContainerInput.PICKUP);
				Vec3 near = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 1, 12)));
				player.snapTo(near.x, near.y, near.z, 0.0F, 0.0F);
			})
			.thenExecuteAfter(CLOSE_TICKS, () -> {
				helper.assertTrue(player.containerMenu != player.inventoryMenu, "ancre encore à portée : reste ouvert");
				Vec3 away = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 1, 7))).add(-30.0, 0.0, 0.0);
				player.snapTo(away.x, away.y, away.z, 0.0F, 0.0F);
			})
			.thenExecuteAfter(2, () -> {
				assertClosed(helper, player, "joueur loin de l'ancre");
				helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 64, "pile du curseur rendue");
				helper.assertValueEqual(count(b, Items.IRON_INGOT), 0, "pas doublée");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Mort dans un conteneur relié, pile au curseur : elle tombe ou revient au joueur, une seule fois. Le menu reste le sien jusqu'à sa
	 * réapparition, comme dans le jeu, mais il n'y fait plus rien.
	 */
	@GameTest(structure = WIDE, maxTicks = 200)
	public void dyingWithACarriedStack(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		tubes(helper, new BlockPos(2, 1, 7), 12);
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(14, 1, 7), "B");
		a.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		b.setItem(3, new ItemStack(Items.IRON_INGOT, 30));
		TestPlayers.Probe player = player(helper, new BlockPos(4, 1, 9));
		ServerPlayer[] back = new ServerPlayer[1];
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				click(player, 0, 0, ContainerInput.PICKUP);
				switchTo(helper, player, b);
				helper.assertValueEqual(player.containerMenu.getCarried().getCount(), 64, "pile au curseur");
				player.kill(level);
				helper.assertTrue(player.isDeadOrDying(), "joueur mort");
				helper.assertValueEqual(go(player, a), Outcome.NO_MENU, "mort : plus de passage");
				click(player, 3, 0, ContainerInput.QUICK_MOVE);
				helper.assertValueEqual(count(b, Items.IRON_INGOT), 30, "mort : plus de prise");
			})
			.thenExecuteAfter(5, () -> {
				back[0] = level.getServer().getPlayerList().respawn(player, false, Entity.RemovalReason.KILLED);
			})
			.thenExecuteAfter(2, () -> {
				Map<String, Integer> total = tally(helper, back[0], a, b);
				TestPlayers.disconnect(helper, back[0]);
				helper.assertValueEqual(total, Map.of("iron_ingot", 94), "total");
			})
			.thenSucceed();
	}

	/**
	 * Le chunk du conteneur ouvert à distance se décharge (base plus longue que la distance de vue) : dès qu'il n'est plus accessible, un
	 * clic ne prend rien, et l'écran se ferme ; le total est le même après relecture.
	 */
	@GameTest(environment = REMOTE_CHUNKS, maxTicks = 4000)
	public void targetInAnUnloadingChunk(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		TestPlayers.Probe player = player(helper, new BlockPos(1, 2, 1));
		int first = END_BASE.getX() >> 4;
		int z = END_BASE.getZ() >> 4;
		int last = first + end.getServer().getPlayerList().getViewDistance() + 6;
		BlockPos farAt = new BlockPos((last << 4) + 8, END_BASE.getY(), END_BASE.getZ());
		for (int x = first; x <= last; x++) {
			end.setChunkForced(x, z, true);
			end.getChunk(x, z);
		}
		CargoContainerBlockEntity[] far = new CargoContainerBlockEntity[1];
		int[] taken = new int[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				end.setBlock(END_BASE, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
				for (int x = END_BASE.getX() + 1; x < farAt.getX(); x++) {
					end.setBlock(new BlockPos(x, END_BASE.getY(), END_BASE.getZ()), ModBlocks.CONVEYOR_TUBE.defaultBlockState(), Block.UPDATE_ALL);
				}
				end.setBlock(farAt, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
				far[0] = (CargoContainerBlockEntity) end.getBlockEntity(farAt);
				far[0].setCustomName("Loin");
				for (int slot = 0; slot < 10; slot++) {
					far[0].setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
				}
				player.teleportTo(end, END_BASE.getX() + 0.5, END_BASE.getY() + 1.0, END_BASE.getZ() + 1.5, java.util.Set.of(), 0.0F, 0.0F, true);
				ShipAttachGameTests.acceptTeleport(player);
				player.setNoGravity(true);
			})
			.thenExecuteAfter(30, () -> {
				open(helper, player, (CargoContainerBlockEntity) end.getBlockEntity(END_BASE));
				switchTo(helper, player, far[0]);
				click(player, 0, 0, ContainerInput.PICKUP);
				click(player, 1, 0, ContainerInput.QUICK_MOVE);
				end.setChunkForced(last - 1, z, false);
				end.setChunkForced(last - 2, z, false);
			})
			.thenExecuteAfter(15, () -> {
				helper.assertTrue(end.isLoaded(farAt) && player.containerMenu.stillValid(player), "précondition : chargé, menu ouvert");
				end.setChunkForced(last, z, false);
			})
			.thenWaitUntil(() -> helper.assertTrue(!end.isLoaded(farAt), "chunk encore accessible"))
			.thenExecute(() -> {
				click(player, 5, 0, ContainerInput.QUICK_MOVE);
				taken[0] = player.getInventory().countItem(Items.IRON_INGOT) + player.containerMenu.getCarried().getCount();
				helper.assertValueEqual(taken[0], 128, "rien pris dans un chunk qui se décharge");
			})
			.thenExecuteAfter(CLOSE_TICKS, () -> {
				assertClosed(helper, player, "chunk de la cible déchargé");
				helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 128, "pile du curseur rendue");
				// Le chunk ne quitte la mémoire que si rien n'est chargé autour.
				TestPlayers.disconnect(helper, player);
				for (int x = first; x <= last; x++) {
					end.setChunkForced(x, z, false);
				}
			})
			.thenWaitUntil(() -> {
				if (!far[0].isRemoved()) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(far[0].isRemoved(), "conteneur pas encore déchargé");
			})
			.thenWaitUntil(() -> {
				end.setChunkForced(last, z, true);
				end.getChunk(last, z);
				helper.assertTrue(end.getBlockEntity(farAt) instanceof CargoContainerBlockEntity, "conteneur pas encore relu");
			})
			.thenExecute(() -> {
				int left = count((CargoContainerBlockEntity) end.getBlockEntity(farAt), Items.IRON_INGOT);
				end.setBlock(farAt, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
				end.setChunkForced(last, z, false);
				helper.assertValueEqual(left + taken[0], 640, "total après relecture (conteneur " + left + ", joueur " + taken[0] + ")");
			})
			.thenSucceed();
	}

	/** Déconnexion dans un conteneur relié, pile au curseur : elle est enregistrée une seule fois, avec l'inventaire. */
	@GameTest(maxTicks = 100)
	public void disconnectingWithACarriedStack(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 3), "A");
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(2, 1, 3), "B");
		a.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		TestPlayers.Probe player = player(helper, new BlockPos(2, 1, 5));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				click(player, 0, 0, ContainerInput.PICKUP);
				switchTo(helper, player, b);
				helper.assertValueEqual(player.containerMenu.getCarried().getCount(), 64, "pile au curseur");
				TestPlayers.disconnect(helper, player);
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(DuplicationGameTests.ironOnDisk(helper.getLevel(), player), 64, "inventaire enregistré");
				helper.assertValueEqual(count(a, Items.IRON_INGOT) + count(b, Items.IRON_INGOT), 0, "conteneurs");
				helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0)).isEmpty(), "rien au sol");
			})
			.thenSucceed();
	}

	// --- Droits et demandes forgées ------------------------------------------------------------------------------------

	/**
	 * Protection active : le conteneur d'un autre joueur, relié au même réseau, n'est pas listé et une demande forgée reçoit la même
	 * réponse qu'un identifiant inconnu. Un conteneur dont le propriétaire change pendant qu'il est ouvert se ferme.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 100)
	public void foreignContainersStayHidden(GameTestHelper helper) {
		TestPlayers.Probe player = player(helper, new BlockPos(3, 1, 5));
		CargoContainerBlockEntity own = cargo(helper, new BlockPos(1, 1, 3), "À moi");
		CargoContainerBlockEntity foreign = cargo(helper, new BlockPos(2, 1, 3), "Secret");
		CargoContainerBlockEntity second = cargo(helper, new BlockPos(3, 1, 3), "Second");
		own.setPlacer(player.getUUID());
		foreign.setPlacer(UUID.randomUUID());
		second.setPlacer(player.getUUID());
		foreign.setItem(0, new ItemStack(Items.DIAMOND, 64));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, own);
				helper.assertValueEqual(listed(player), List.of("À moi", "Second"), "celui d'un autre n'est pas listé");
				player.clearMessages();
				helper.assertValueEqual(go(player, foreign), Outcome.MISSING, "demande forgée");
				RateLimits.forget(player);
				helper.assertValueEqual(LinkedContainers.onOpen(player, new OpenLinkedContainerPayload(player.containerMenu.containerId, 123456789L)),
					Outcome.MISSING, "identifiant inconnu");
				helper.assertTrue(player.overlays.isEmpty() && player.messages.isEmpty(), "aucun message : rien n'est révélé");
				helper.assertValueEqual(LinkedContainers.describe(player).omitted(), 0, "ni compté parmi les non listés");
				switchTo(helper, player, second);
				second.setPlacer(UUID.randomUUID());
			})
			.thenExecuteAfter(2, () -> {
				assertClosed(helper, player, "droit perdu");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Droit perdu sur l'ancre seule. Conteneur ouvert à portée de main : il la remplace, et elle quitte la liste. Hors de portée : l'écran
	 * se ferme, le joueur n'y accédait que par elle.
	 */
	@GameTest(environment = PROTECTION, structure = WIDE, maxTicks = 200)
	public void rightLostOnTheAnchorOnly(GameTestHelper helper) {
		TestPlayers.Probe player = player(helper, new BlockPos(1, 1, 9));
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 7), "A");
		CargoContainerBlockEntity near = cargo(helper, new BlockPos(2, 1, 7), "Proche");
		tubes(helper, new BlockPos(3, 1, 7), 11);
		CargoContainerBlockEntity far = cargo(helper, new BlockPos(14, 1, 7), "Loin");
		for (CargoContainerBlockEntity each : List.of(a, near, far)) {
			each.setPlacer(player.getUUID());
		}
		far.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, a);
				switchTo(helper, player, near);
				helper.assertValueEqual(listed(player), List.of("A", "Loin", "Proche"), "avant");
				a.setPlacer(UUID.randomUUID());
				helper.assertValueEqual(listed(player), List.of("Loin", "Proche"), "l'ancienne ancre n'est plus listée");
			})
			.thenExecuteAfter(LinkedContainers.REFRESH_TICKS + 2, () -> {
				helper.assertTrue(player.containerMenu != player.inventoryMenu && player.containerMenu.stillValid(player), "à portée : reste ouvert");
				a.setPlacer(player.getUUID());
				open(helper, player, a);
				switchTo(helper, player, far);
				click(player, 0, 0, ContainerInput.PICKUP);
				a.setPlacer(UUID.randomUUID());
			})
			.thenExecuteAfter(2, () -> {
				assertClosed(helper, player, "hors de portée, droit perdu sur l'ancre");
				helper.assertValueEqual(player.getInventory().countItem(Items.IRON_INGOT), 64, "pile du curseur rendue");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Protection coupée (solo) : tout est listé, quel que soit le propriétaire. */
	@GameTest(environment = PROTECTION_OFF, maxTicks = 100)
	public void withoutProtectionEverythingIsListed(GameTestHelper helper) {
		TestPlayers.Probe player = player(helper, new BlockPos(3, 1, 5));
		CargoContainerBlockEntity own = cargo(helper, new BlockPos(1, 1, 3), "A");
		CargoContainerBlockEntity foreign = cargo(helper, new BlockPos(2, 1, 3), "B");
		own.setPlacer(player.getUUID());
		foreign.setPlacer(UUID.randomUUID());
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				open(helper, player, own);
				helper.assertValueEqual(listed(player), List.of("A", "B"), "liste");
				switchTo(helper, player, foreign);
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Mauvais menu, aucun menu, spectateur, débit : refusés sans rien changer. */
	@GameTest(maxTicks = 100)
	public void forgedRequestsAreRefused(GameTestHelper helper) {
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(1, 1, 3), "A");
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(2, 1, 3), "B");
		TestPlayers.Probe player = player(helper, new BlockPos(2, 1, 5));
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> {
				helper.assertValueEqual(LinkedContainers.onOpen(player, new OpenLinkedContainerPayload(0, b.blockId())), Outcome.NO_MENU, "aucun menu");
				open(helper, player, a);
				int menu = player.containerMenu.containerId;
				helper.assertValueEqual(LinkedContainers.onOpen(player, new OpenLinkedContainerPayload(menu + 1, b.blockId())), Outcome.NO_MENU,
					"autre menu");
				helper.assertValueEqual(LinkedContainers.onOpen(player, new OpenLinkedContainerPayload(menu, 0L)), Outcome.MISSING, "identifiant nul");
				helper.assertTrue(player.containerMenu.containerId == menu, "menu inchangé");
				RateLimits.forget(player);
				int opened = 0;
				for (int i = 0; i < 3 * LinkedContainers.SWITCHES_PER_SECOND; i++) {
					Outcome outcome = LinkedContainers.onOpen(player, new OpenLinkedContainerPayload(player.containerMenu.containerId,
						(i % 2 == 0 ? b : a).blockId()));
					opened += outcome == Outcome.OPENED ? 1 : 0;
					helper.assertTrue(outcome == Outcome.OPENED || outcome == Outcome.UNCHANGED || outcome == Outcome.RATE_LIMITED, "rafale : " + outcome);
				}
				helper.assertTrue(opened >= 1 && opened <= LinkedContainers.SWITCHES_PER_SECOND, "passages d'une rafale : " + opened);
				player.switchMode(GameType.SPECTATOR);
				helper.assertValueEqual(listed(player), List.of(), "spectateur : pas de panneau");
				helper.assertValueEqual(go(player, player.containerMenu.containerId % 2 == 0 ? a : b), Outcome.NO_MENU, "spectateur : refusé");
				TestPlayers.disconnect(helper, player);
			})
			.thenSucceed();
	}

	/** Corps d'un pilote distant : son écran se ferme à la prise en main ; même rouvert de force, ni liste ni passage. */
	@GameTest(environment = RemoteControlGameTests.REMOTE, maxTicks = 100)
	public void remotePilotSeesNothing(GameTestHelper helper) {
		TestPlayers.Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "remote", false);
		RemoteControlGameTests.Drone drone = RemoteControlGameTests.slab(helper, pilot);
		CargoContainerBlockEntity a = cargo(helper, new BlockPos(2, 1, 7), "A");
		CargoContainerBlockEntity b = cargo(helper, new BlockPos(3, 1, 7), "B");
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> { })
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				open(helper, pilot, a);
				helper.assertValueEqual(listed(pilot), List.of("A", "B"), "avant la prise en main");
				helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main");
				assertClosed(helper, pilot, "prise en main");
				pilot.openMenu(a);
				helper.assertValueEqual(listed(pilot), List.of(), "pilote distant : pas de panneau");
				helper.assertValueEqual(go(pilot, b), Outcome.NO_MENU, "pilote distant : refusé");
				RemoteControlGameTests.cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/** Paquets : aller-retour exact, 129 lignes ou un nom trop long refusés à la lecture. */
	@GameTest
	public void payloadsAreBounded(GameTestHelper helper) {
		LinkedContainersPayload.Entry entry = new LinkedContainersPayload.Entry(-7L, "Minerai é", ModBlocks.SMALL_CARGO_CONTAINER, Items.IRON_INGOT, 3, 27,
			new BlockPos(-5, 70, 12), true);
		LinkedContainersPayload full = new LinkedContainersPayload(3, -7L, new ArrayList<>(Collections.nCopies(LinkedContainersPayload.MAX_ENTRIES, entry)), 372);
		RegistryFriendlyByteBuf buf = buffer(helper);
		LinkedContainersPayload.CODEC.encode(buf, full);
		SpaceCraft.LOGGER.info("Conteneurs reliés : paquet de {} lignes, {} octets", full.entries().size(), buf.readableBytes());
		helper.assertValueEqual(LinkedContainersPayload.CODEC.decode(buf), full, "aller-retour");
		helper.assertValueEqual(buf.readableBytes(), 0, "tout est lu");
		OpenLinkedContainerPayload request = new OpenLinkedContainerPayload(9, Long.MIN_VALUE);
		OpenLinkedContainerPayload.CODEC.encode(buf, request);
		helper.assertValueEqual(OpenLinkedContainerPayload.CODEC.decode(buf), request, "aller-retour de la demande");

		RegistryFriendlyByteBuf tooMany = buffer(helper);
		tooMany.writeContainerId(3);
		tooMany.writeLong(1L);
		tooMany.writeVarInt(LinkedContainersPayload.MAX_ENTRIES + 1);
		assertRefused(helper, tooMany, "129 lignes");
		RegistryFriendlyByteBuf longName = buffer(helper);
		longName.writeContainerId(3);
		longName.writeLong(1L);
		longName.writeVarInt(1);
		longName.writeLong(1L);
		longName.writeUtf("x".repeat(LinkedContainersPayload.MAX_NAME + 1));
		assertRefused(helper, longName, "nom trop long");
		RegistryFriendlyByteBuf negative = buffer(helper);
		negative.writeContainerId(3);
		negative.writeLong(1L);
		negative.writeVarInt(0);
		negative.writeVarInt(-1);
		assertRefused(helper, negative, "nombre de non listés négatif");
		helper.succeed();
	}

	private static RegistryFriendlyByteBuf buffer(GameTestHelper helper) {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
	}

	private static void assertRefused(GameTestHelper helper, RegistryFriendlyByteBuf buf, String what) {
		try {
			LinkedContainersPayload.CODEC.decode(buf);
		} catch (DecoderException expected) {
			return;
		}
		throw helper.assertionException(what + " : accepté");
	}

	// --- Coût ---------------------------------------------------------------------------------------------------------

	/**
	 * Une vraie grande base, protection active : deux entrepôts pleins de part et d'autre d'un trieur, 154 conteneurs au joueur et à un
	 * coéquipier, un sur onze à un étranger, et un vaisseau verrouillé à un connecteur au bout du second. Liste bornée, le conteneur ouvert
	 * compris même s'il viendrait après, et le reste compté. Mesures : liste recalculée (une fois par seconde et par joueur), contenu
	 * inchangé puis changé partout ; lien d'un conteneur ouvert à distance relu (toutes les 5 ticks), au plus loin.
	 */
	@GameTest(environment = STORE, structure = WIDE, maxTicks = 200)
	public void costOfAHugeStore(GameTestHelper helper) {
		TestPlayers.Probe player = player(helper, new BlockPos(1, 2, 8));
		TestPlayers.Probe mate = player(helper, new BlockPos(1, 2, 9));
		Scoreboard scoreboard = helper.getLevel().getScoreboard();
		PlayerTeam team = scoreboard.addPlayerTeam(TestPlayers.uniqueName("coffre"));
		scoreboard.addPlayerToTeam(player.getScoreboardName(), team);
		scoreboard.addPlayerToTeam(mate.getScoreboardName(), team);
		UUID stranger = UUID.randomUUID();
		List<Item> items = BuiltInRegistries.ITEM.stream().filter(item -> item != Items.AIR && item.getDefaultMaxStackSize() == 64).limit(27).toList();
		List<CargoContainerBlockEntity> cargos = new ArrayList<>();
		int foreign = 0;
		for (int x = 1; x <= 12; x++) {
			for (int z = 1; z <= 14 && x != 7; z++) {
				CargoContainerBlockEntity cargo = cargo(helper, new BlockPos(x, 1, z), "Cargo " + (cargos.size() + 1));
				cargos.add(cargo);
				boolean secret = cargos.size() % 11 == 0;
				foreign += secret ? 1 : 0;
				cargo.setPlacer(secret ? stranger : cargos.size() % 2 == 0 ? mate.getUUID() : player.getUUID());
				fill(cargo, items, cargos.size());
			}
		}
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, new BlockPos(7, 1, 7), ShapeOrientation.EAST_UP);
		BlockPos stationConnector = new BlockPos(13, 1, 7);
		helper.setBlock(stationConnector, DockingTests.connector(Direction.EAST));
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST));
		for (int y = 0; y < 5; y++) {
			storage.setBlockState(new BlockPos(1, y, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		}
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(14, 1, 7));
		int total = cargos.size() - foreign + 5;
		int size = cargos.size();
		helper.startSequence()
			.thenExecuteAfter(SETTLE, () -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(null, helper.absolutePos(stationConnector),
				ship, BlockPos.ZERO), DockingService.LockResult.LOCKED, "verrouillage"))
			.thenExecuteAfter(SETTLE, () -> {
				CargoContainerBlockEntity near = cargos.getFirst();
				CargoContainerBlockEntity lastAboard = null;
				for (int y = 0; y < 5; y++) {
					lastAboard = TopologyTests.hosted(helper, ship, new BlockPos(1, y, 0), CargoContainerBlockEntity.class);
					lastAboard.setCustomName("Soute " + (y + 1));
					fill(lastAboard, items, y);
				}
				open(helper, player, near);
				helper.assertValueEqual(LinkedContainers.describe(player).omitted(), total - LinkedContainersPayload.MAX_ENTRIES, "conteneurs non listés");
				List<String> names = listed(player);
				helper.assertValueEqual(names.size(), LinkedContainersPayload.MAX_ENTRIES, "liste bornée");
				helper.assertValueEqual(names.getFirst(), "Cargo 1", "premier");
				helper.assertTrue(!names.contains("Cargo 11"), "celui d'un étranger n'y est pas");
				double unchanged = median(() -> LinkedContainers.describe(player));
				double changed = median(() -> {
					cargos.forEach(CargoContainerBlockEntity::setChanged);
					LinkedContainers.describe(player);
				});
				switchTo(helper, player, lastAboard);
				names = listed(player);
				helper.assertValueEqual(names.getLast(), "Soute 5", "le conteneur ouvert, à la place du dernier");
				helper.assertValueEqual(names.size() + LinkedContainers.describe(player).omitted(), total, "listés et non listés");
				CargoContainerBlockEntity far = lastAboard;
				double checked = median(() -> {
					LinkedContainers.forgetLinkCheck(player);
					helper.assertTrue(LinkedContainers.allows(player, far), "lien tenu");
				});
				double held = median(() -> helper.assertTrue(LinkedContainers.allows(player, far), "lien tenu"));
				SpaceCraft.LOGGER.info("Conteneurs reliés : {} au réseau (trieur, vaisseau amarré, {} d'autrui), 128 listés : liste {} ms, contenu changé partout {} ms ;"
					+ " lien relu {} ms, entre deux relectures {} ms", size + 5, size + 5 - total, ms(unchanged), ms(changed), ms(checked), ms(held));
				helper.assertTrue(unchanged < 10.0, "recalcul trop long : " + unchanged + " ms");
				helper.assertTrue(changed < 10.0, "recalcul après changement trop long : " + changed + " ms");
				helper.assertTrue(checked < 1.0, "relecture du lien trop longue : " + checked + " ms");
				ship.discard();
				TestPlayers.disconnect(helper, player);
				TestPlayers.disconnect(helper, mate);
				scoreboard.removePlayerTeam(team);
			})
			.thenSucceed();
	}

	/** Vingt-sept sortes, toutes les cases prises : le conteneur le plus long à résumer. */
	private static void fill(CargoContainerBlockEntity cargo, List<Item> items, int number) {
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			cargo.setItem(slot, new ItemStack(items.get(slot % items.size()), 1 + (slot * 7 + number) % 64));
		}
	}

	private static String ms(double value) {
		return String.format(Locale.ROOT, "%.4f", value);
	}

	private static double median(Runnable task) {
		for (int i = 0; i < 100; i++) {
			task.run();
		}
		long[] times = new long[101];
		for (int i = 0; i < times.length; i++) {
			long start = System.nanoTime();
			task.run();
			times[i] = System.nanoTime() - start;
		}
		Arrays.sort(times);
		return times[times.length / 2] / 1.0e6;
	}
}
