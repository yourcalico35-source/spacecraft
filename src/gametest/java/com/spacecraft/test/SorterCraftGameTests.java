package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity.SorterStatus;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.MachineStatus;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.ConveyorSorterMenu;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.SorterFilter;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Tri et fabrication ensemble (2026-12-23) : un assembleur derrière des trieurs va chercher ses ingrédients dans les cargos triés, dans
 * un sens comme dans l'autre et à travers plusieurs trieurs ; il les garde jusqu'à la fin de sa file, puis ce qui reste est retrié ; un
 * trieur dont le réglage est coupé, à l'arrêt, sans énergie, dont le filtre n'a pas l'objet ou qui est à un autre joueur ne laisse rien
 * passer ; écran ouvert, rien ne repart ; actions et propriétés de l'assembleur et du trieur ; à bord d'un vaisseau.
 */
public class SorterCraftGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	/** Assez pour plusieurs tours de convoyeur. */
	private static final int TURNS = 4 * BlockDefinitions.CONVEYOR_INTERVAL + 2;
	private static final Item SILICON = ModItems.refined(OreType.SILICON);
	private static final Item NICKEL = ModItems.refined(OreType.NICKEL);

	/** Assembleur, tube, trieur tourné vers le cargo (il l'y remplit), cargo ; batterie sur le trieur. */
	private record Rig(MachineBlockEntity assembler, ConveyorSorterBlockEntity sorter, CargoContainerBlockEntity cargo, BlockPos sorterPos) {
	}

	private static Rig rig(GameTestHelper helper, BlockPos origin, boolean battery, Item... filter) {
		helper.setBlock(origin, ModBlocks.ASSEMBLER);
		helper.setBlock(origin.east(), ModBlocks.CONVEYOR_TUBE);
		BlockPos sorterPos = origin.east(2);
		ConveyorSorterBlockEntity sorter = sorter(helper, sorterPos, filter);
		helper.setBlock(origin.east(3), ModBlocks.SMALL_CARGO_CONTAINER);
		if (battery) {
			ShipToolGameTests.placeBattery(helper, sorterPos.above());
		}
		return new Rig(helper.getBlockEntity(origin, MachineBlockEntity.class), sorter,
			helper.getBlockEntity(origin.east(3), CargoContainerBlockEntity.class), sorterPos);
	}

	/** Trieur tourné vers l'est (avant à l'est). */
	private static ConveyorSorterBlockEntity sorter(GameTestHelper helper, BlockPos pos, Item... filter) {
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, pos, ShapeOrientation.EAST_UP);
		ConveyorSorterBlockEntity sorter = helper.getBlockEntity(pos, ConveyorSorterBlockEntity.class);
		for (Item item : filter) {
			helper.assertTrue(sorter.addToFilter(item), "ajout au filtre");
		}
		return sorter;
	}

	private static int count(net.minecraft.world.Container container, Item item) {
		return TopologyTests.count(container, item);
	}

	private static ActionService.Result act(SEBlockEntity source, SEBlockEntity target, String action, ActionArg arg) {
		GridContext context = source.gridContext();
		if (context == null) {
			throw new IllegalStateException("bloc hors de toute grille : " + source);
		}
		return ActionService.perform(context, new Agent.BlockAgent(source), new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action, arg));
	}

	private static ActionService.Result act(SEBlockEntity source, SEBlockEntity target, String action, String text) {
		return act(source, target, action, new ActionArg.Text(text));
	}

	private static double property(SEBlockEntity block, String name) {
		return PropertyRegistry.read(block, name).orElse(-1.0);
	}

	// --- Demandes -----------------------------------------------------------------------------------

	/**
	 * Base entièrement triée : fer derrière un trieur, silicium derrière deux. L'assembleur, sans aucun cargo de son côté, fabrique
	 * deux ordinateurs ; rien de perdu, et rien de plus que le nécessaire ne quitte les cargos.
	 */
	@GameTest(maxTicks = 400)
	public void assemblerFetchesThroughSortersInARow(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT, SILICON);
		sorter(helper, new BlockPos(5, 1, 1), SILICON);
		helper.setBlock(new BlockPos(6, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity far = helper.getBlockEntity(new BlockPos(6, 1, 1), CargoContainerBlockEntity.class);
		rig.cargo().setItem(0, new ItemStack(Items.IRON_INGOT, 10));
		far.setItem(0, new ItemStack(SILICON, 10));
		helper.assertTrue(rig.assembler().craft(ModItems.COMPUTER, 2), "deux ordinateurs commandés");
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(rig.assembler(), ModItems.COMPUTER), 2, "ordinateurs fabriqués");
			helper.assertValueEqual(rig.assembler().queueLength(), 0, "file finie");
			helper.assertValueEqual(count(rig.cargo(), Items.IRON_INGOT), 8, "fer restant, à sa place");
			helper.assertValueEqual(count(far, SILICON), 8, "silicium restant, à sa place");
			helper.assertValueEqual(count(rig.assembler(), Items.IRON_INGOT) + count(rig.assembler(), SILICON), 0, "rien dans la machine");
		});
	}

	/**
	 * Un assembleur devant le trieur (le cargo est à l'arrière) se sert aussi : la demande passe dans les deux sens. Le trieur ne pousse
	 * rien vers la machine, qui n'accepte que ce qu'elle demande.
	 */
	@GameTest(maxTicks = 200)
	public void requestCrossesFromFrontToBackToo(GameTestHelper helper) {
		BlockPos sorterPos = new BlockPos(3, 1, 3);
		helper.setBlock(sorterPos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		sorter(helper, sorterPos, Items.IRON_INGOT);
		helper.setBlock(sorterPos.east(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(sorterPos.east(2), ModBlocks.ASSEMBLER);
		ShipToolGameTests.placeBattery(helper, sorterPos.above());
		CargoContainerBlockEntity cargo = helper.getBlockEntity(sorterPos.west(), CargoContainerBlockEntity.class);
		MachineBlockEntity assembler = helper.getBlockEntity(sorterPos.east(2), MachineBlockEntity.class);
		cargo.setItem(0, new ItemStack(Items.IRON_INGOT, 9));
		helper.startSequence()
			.thenExecuteAfter(TURNS, () -> {
				helper.assertValueEqual(count(cargo, Items.IRON_INGOT), 9, "rien demandé : le fer ne bouge pas");
				helper.assertTrue(assembler.craft(ModItems.STEEL_PLATE, 2), "deux plaques commandées");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(count(assembler, ModItems.STEEL_PLATE), 2, "plaques fabriquées"))
			.thenExecute(() -> helper.assertValueEqual(count(cargo, Items.IRON_INGOT), 3, "six fers pris"))
			.thenSucceed();
	}

	/**
	 * Le nickel posé dans la machine ne sert qu'au second élément de la file : il y reste pendant tout le premier. Il en restait quatre à
	 * la fin ; écran fermé, le trieur les reprend dans la machine et les range, sans cargo de son côté.
	 */
	@GameTest(maxTicks = 400)
	public void inputsStayUntilTheQueueEndsThenAreSorted(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT, NICKEL);
		rig.cargo().setItem(0, new ItemStack(Items.IRON_INGOT, 20));
		rig.assembler().setItem(0, new ItemStack(NICKEL, 5));
		helper.assertTrue(rig.assembler().craft(ModItems.STEEL_PLATE, 2) && rig.assembler().craft(ModItems.MOTOR, 1), "file de deux éléments");
		helper.onEachTick(() -> {
			if (count(rig.assembler(), ModItems.STEEL_PLATE) < 2) {
				helper.assertValueEqual(count(rig.assembler(), NICKEL), 5, "nickel gardé pour le moteur");
			}
			helper.assertValueEqual(count(rig.assembler(), NICKEL) + count(rig.cargo(), NICKEL) + count(rig.assembler(), ModItems.MOTOR), 5,
				"nickel ni perdu ni dupliqué");
		});
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(rig.assembler(), ModItems.STEEL_PLATE), 2, "plaques");
			helper.assertValueEqual(count(rig.assembler(), ModItems.MOTOR), 1, "moteur");
			helper.assertValueEqual(count(rig.cargo(), NICKEL), 4, "nickel restant rangé par le trieur");
			helper.assertValueEqual(count(rig.cargo(), Items.IRON_INGOT), 12, "fer : 20 − 6 − 2");
			helper.assertValueEqual(count(rig.assembler(), NICKEL) + count(rig.assembler(), Items.IRON_INGOT), 0, "machine vidée");
		});
	}

	/**
	 * Un objet qui ne sert à aucun élément de la file repart pendant qu'elle tourne ; un objet utile plus tard cède sa place quand la tête
	 * n'en a plus.
	 */
	@GameTest(maxTicks = 300)
	public void headAlwaysFindsRoom(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT);
		// Cargo du côté de la machine : c'est là que les entrées repartent (tube vers l'est, cargo dessus).
		BlockPos ownPos = new BlockPos(2, 2, 1);
		helper.setBlock(ownPos, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity own = helper.getBlockEntity(ownPos, CargoContainerBlockEntity.class);
		rig.cargo().setItem(0, new ItemStack(Items.IRON_INGOT, 9));
		int inputs = rig.assembler().kind().layout().assemblyInTo() - rig.assembler().kind().layout().assemblyInFrom();
		for (int i = 0; i < inputs; i++) {
			rig.assembler().setItem(rig.assembler().kind().layout().assemblyInFrom() + i, new ItemStack(NICKEL, 64));
		}
		helper.assertTrue(rig.assembler().craft(ModItems.STEEL_PLATE, 1) && rig.assembler().craft(ModItems.MOTOR, 1), "file");
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(rig.assembler(), ModItems.STEEL_PLATE) + count(own, ModItems.STEEL_PLATE), 1, "plaque fabriquée malgré les entrées pleines");
			helper.assertValueEqual(count(rig.assembler(), ModItems.MOTOR) + count(own, ModItems.MOTOR), 1, "moteur ensuite");
			helper.assertValueEqual(count(own, NICKEL), 64 * inputs - 1, "nickel rendu au cargo");
		});
	}

	/**
	 * Le même encombrement sans aucun cargo du côté de la machine : c'est le trieur qui reprend le nickel pour faire place au fer, et l'or,
	 * qui ne sert à rien dans la file, repart sans attendre sa fin.
	 */
	@GameTest(maxTicks = 500)
	public void headFindsRoomThroughTheSorter(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT, NICKEL, Items.GOLD_INGOT);
		rig.cargo().setItem(0, new ItemStack(Items.IRON_INGOT, 9));
		int from = rig.assembler().kind().layout().assemblyInFrom();
		int inputs = rig.assembler().kind().layout().assemblyInTo() - from;
		for (int i = 0; i < inputs; i++) {
			rig.assembler().setItem(from + i, new ItemStack(NICKEL, 64));
		}
		helper.assertTrue(rig.assembler().craft(ModItems.STEEL_PLATE, 1) && rig.assembler().craft(ModItems.MOTOR, 1), "file");
		helper.onEachTick(() -> helper.assertValueEqual(count(rig.assembler(), NICKEL) + count(rig.cargo(), NICKEL)
			+ count(rig.assembler(), ModItems.MOTOR), 64 * inputs, "nickel ni perdu ni dupliqué"));

		Rig useless = rig(helper, new BlockPos(1, 1, 4), true, Items.GOLD_INGOT);
		useless.assembler().setItem(from, new ItemStack(Items.GOLD_INGOT, 5));
		helper.assertTrue(useless.assembler().craft(ModItems.STEEL_PLATE, 1), "file qui attend du fer");
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(rig.assembler(), ModItems.STEEL_PLATE), 1, "plaque fabriquée malgré les entrées pleines");
			helper.assertValueEqual(count(rig.assembler(), ModItems.MOTOR), 1, "moteur ensuite");
			helper.assertValueEqual(count(rig.cargo(), NICKEL), 64 * inputs - 1, "nickel rangé par le trieur");
			helper.assertValueEqual(count(useless.cargo(), Items.GOLD_INGOT), 5, "or rangé");
			helper.assertValueEqual(useless.assembler().queueLength(), 1, "pendant que la file attend");
		});
	}

	/** Neuf piles de fer et un moteur en tête : le fer en trop cède la place au nickel, ce qu'il faut pour le moteur reste. */
	@GameTest(maxTicks = 300)
	public void surplusOfTheHeadMakesRoom(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT, NICKEL);
		rig.cargo().setItem(0, new ItemStack(NICKEL, 5));
		int from = rig.assembler().kind().layout().assemblyInFrom();
		int inputs = rig.assembler().kind().layout().assemblyInTo() - from;
		for (int i = 0; i < inputs; i++) {
			rig.assembler().setItem(from + i, new ItemStack(Items.IRON_INGOT, 64));
		}
		helper.assertTrue(rig.assembler().craft(ModItems.MOTOR, 1), "moteur commandé");

		// Une seule pile de fer, le reste plein de silicium pour la suite : seul le silicium cède sa place, le fer ne bouge pas.
		Rig single = rig(helper, new BlockPos(1, 1, 4), true, Items.IRON_INGOT, NICKEL, SILICON);
		single.cargo().setItem(0, new ItemStack(NICKEL, 5));
		single.assembler().setItem(from, new ItemStack(Items.IRON_INGOT, 64));
		for (int i = 1; i < inputs; i++) {
			single.assembler().setItem(from + i, new ItemStack(SILICON, 64));
		}
		helper.assertTrue(single.assembler().craft(ModItems.MOTOR, 1) && single.assembler().craft(ModItems.COMPUTER, 1), "moteur puis ordinateur");
		helper.onEachTick(() -> {
			if (count(single.assembler(), ModItems.MOTOR) == 0) {
				helper.assertValueEqual(count(single.assembler(), Items.IRON_INGOT), 64, "fer de la tête gardé");
			}
		});
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(rig.assembler(), ModItems.MOTOR), 1, "moteur fabriqué");
			helper.assertValueEqual(count(single.assembler(), ModItems.MOTOR), 1, "moteur fabriqué à la place du silicium");
			helper.assertValueEqual(count(single.assembler(), ModItems.COMPUTER), 1, "ordinateur ensuite");
		});
	}

	/** Réglage coupé, trieur à l'arrêt, sans énergie, objet hors filtre : la demande ne passe pas ; le réglage rétabli, elle passe. */
	@GameTest(maxTicks = 200)
	public void closedSorterStopsRequests(GameTestHelper helper) {
		Rig setting = rig(helper, new BlockPos(1, 1, 0), true, Items.IRON_INGOT);
		Rig off = rig(helper, new BlockPos(1, 1, 2), true, Items.IRON_INGOT);
		// À l'écart : les assemblages voisins, longs de deux cases, se touchent et partagent leur énergie.
		Rig unpowered = rig(helper, new BlockPos(1, 5, 4), false, Items.IRON_INGOT);
		Rig unlisted = rig(helper, new BlockPos(1, 1, 6), true, SILICON);
		helper.assertTrue(setting.sorter().setRequests(false), "réglage coupé");
		off.sorter().setEnabled(false);
		for (Rig rig : new Rig[] {setting, off, unpowered, unlisted}) {
			rig.cargo().setItem(0, new ItemStack(Items.IRON_INGOT, 3));
			helper.assertTrue(rig.assembler().craft(ModItems.STEEL_PLATE, 1), "plaque commandée");
		}
		helper.startSequence()
			.thenExecuteAfter(TURNS, () -> {
				for (Rig rig : new Rig[] {setting, off, unpowered, unlisted}) {
					helper.assertValueEqual(count(rig.cargo(), Items.IRON_INGOT), 3, "rien pris, trieur en " + rig.sorterPos().toShortString());
					helper.assertValueEqual(rig.assembler().status(), MachineStatus.MISSING_INGREDIENTS, "ingrédients manquants");
				}
				helper.assertTrue(setting.sorter().setRequests(true), "réglage rétabli");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(count(setting.assembler(), ModItems.STEEL_PLATE), 1, "plaque fabriquée"))
			.thenSucceed();
	}

	/** Protection active : ni le trieur ni le cargo d'un autre joueur ne servent un assembleur ; ceux du joueur, si. */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void requestsRespectExchangeRights(GameTestHelper helper) {
		UUID owner = UUID.randomUUID();
		UUID stranger = UUID.randomUUID();
		Rig strangerSorter = owned(helper, new BlockPos(1, 1, 1), owner, stranger, owner);
		Rig strangerCargo = owned(helper, new BlockPos(1, 1, 3), owner, owner, stranger);
		Rig own = owned(helper, new BlockPos(1, 1, 5), owner, owner, owner);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(count(own.assembler(), ModItems.STEEL_PLATE), 1, "témoin : plaque fabriquée"))
			.thenExecuteAfter(TURNS, () -> {
				helper.assertValueEqual(count(strangerSorter.cargo(), Items.IRON_INGOT), 3, "trieur d'un autre : fermé");
				helper.assertValueEqual(count(strangerCargo.cargo(), Items.IRON_INGOT), 3, "cargo d'un autre : rien pris");
			})
			.thenSucceed();
	}

	private static Rig owned(GameTestHelper helper, BlockPos origin, UUID assembler, UUID sorter, UUID cargo) {
		Rig rig = rig(helper, origin, true, Items.IRON_INGOT);
		rig.assembler().setPlacer(assembler);
		rig.sorter().setPlacer(sorter);
		rig.cargo().setPlacer(cargo);
		helper.getBlockEntity(rig.sorterPos().above(), BatteryBlockEntity.class).setPlacer(sorter);
		rig.cargo().setItem(0, new ItemStack(Items.IRON_INGOT, 3));
		helper.assertTrue(rig.assembler().craft(ModItems.STEEL_PLATE, 1), "plaque commandée");
		return rig;
	}

	/** Écran ouvert, file vide : ce que le joueur dépose reste (avant de choisir une recette) ; écran fermé, le trieur le range. */
	@GameTest(maxTicks = 200)
	public void openScreenKeepsInputs(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 2));
		player.openMenu(rig.assembler());
		helper.assertTrue(player.containerMenu instanceof MachineMenu, "écran ouvert");
		rig.assembler().setItem(0, new ItemStack(Items.IRON_INGOT, 7));
		helper.startSequence()
			.thenExecuteAfter(TURNS, () -> {
				helper.assertValueEqual(count(rig.assembler(), Items.IRON_INGOT), 7, "écran ouvert : rien ne repart");
				player.closeContainer();
			})
			.thenWaitUntil(() -> helper.assertValueEqual(count(rig.cargo(), Items.IRON_INGOT), 7, "écran fermé : rangé"))
			.thenExecute(() -> ConstructionTests.remove(helper, player))
			.thenSucceed();
	}

	/** Machine éteinte depuis son écran, puis écran fermé : le trieur reprend quand même ce que le joueur y avait mis. */
	@GameTest(maxTicks = 200)
	public void switchedOffMachineReleasesInputsOnceClosed(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 2));
		player.openMenu(rig.assembler());
		rig.assembler().setItem(0, new ItemStack(Items.IRON_INGOT, 7));
		rig.assembler().setEnabled(false);
		helper.startSequence()
			.thenExecuteAfter(TURNS, () -> {
				helper.assertValueEqual(count(rig.assembler(), Items.IRON_INGOT), 7, "écran ouvert : rien ne repart");
				player.closeContainer();
			})
			.thenWaitUntil(() -> helper.assertValueEqual(count(rig.cargo(), Items.IRON_INGOT), 7, "écran fermé : rangé"))
			.thenExecute(() -> ConstructionTests.remove(helper, player))
			.thenSucceed();
	}

	/**
	 * Kit de survie, écran ouvert et file vide : ses lingots raffinés, rangés dans les entrées d'assemblage, restent tant qu'il y a de la
	 * place ; pleins, ils partent vers le cargo et le raffinage reprend.
	 */
	@GameTest(maxTicks = 1200)
	public void fullSurvivalKitStillEmptiesWithItsScreenOpen(GameTestHelper helper) {
		BlockPos kitPos = new BlockPos(2, 2, 2);
		ShipToolGameTests.placeBattery(helper, kitPos.below());
		Footprints.place(helper, ModBlocks.SURVIVAL_KIT, kitPos, ShapeOrientation.EAST_UP);
		MachineBlockEntity kit = helper.getBlockEntity(kitPos, MachineBlockEntity.class);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, kitPos.south(3));
		player.openMenu(kit);
		for (int slot = MachineLayout.SURVIVAL_KIT.refineOutFrom(); slot < MachineLayout.SURVIVAL_KIT.refineOutTo(); slot++) {
			kit.setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
			helper.assertFalse(kit.canConveyorExtract(slot), "écran ouvert : gardé");
		}
		kit.setItem(MachineLayout.SURVIVAL_KIT.refineInput(), new ItemStack(Items.RAW_IRON, 5));
		helper.succeedWhen(() -> {
			helper.assertTrue(kit.canConveyorExtract(MachineLayout.SURVIVAL_KIT.refineOutFrom()), "raffinage sans place : les lingots peuvent partir");
			ConstructionTests.remove(helper, player);
		});
	}

	/** À bord d'un vaisseau assemblé en pleine commande : l'assembleur se sert à travers le trieur du bord. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void requestsWorkAboardAShip(GameTestHelper helper) {
		BlockPos origin = new BlockPos(1, 2, 3);
		Rig rig = rig(helper, origin, true, Items.IRON_INGOT);
		rig.cargo().setItem(0, new ItemStack(Items.IRON_INGOT, 9));
		helper.assertTrue(rig.assembler().craft(ModItems.STEEL_PLATE, 2), "plaques commandées");
		ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(origin.east(3)));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		MachineBlockEntity aboard = TopologyTests.hosted(helper, ship, PressureTests.local(helper, ship, origin), MachineBlockEntity.class);
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, PressureTests.local(helper, ship, origin.east(3)),
			CargoContainerBlockEntity.class);
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(aboard, ModItems.STEEL_PLATE), 2, "plaques fabriquées à bord");
			helper.assertValueEqual(count(cargo, Items.IRON_INGOT), 3, "fer pris à travers le trieur");
			ship.discard();
		});
	}

	// --- Actions, propriétés, réglage ---------------------------------------------------------------

	/** {@code craft} et {@code queue_clear} ; commandes refusées ; propriétés {@code queue}, {@code status}. */
	@GameTest(maxTicks = 100)
	public void craftActionsAndProperties(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT);
		BatteryBlockEntity battery = helper.getBlockEntity(rig.sorterPos().above(), BatteryBlockEntity.class);
		MachineBlockEntity assembler = rig.assembler();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(battery.gridContext() != null && assembler.gridContext() != null, "grille"))
			.thenExecute(() -> {
				helper.assertValueEqual(act(battery, assembler, "craft", "steel_plate 50"), ActionService.Result.OK, "commande");
				helper.assertValueEqual(act(battery, assembler, "craft", "spacecraft:motor"), ActionService.Result.OK, "un moteur, sans quantité");
				helper.assertValueEqual(act(battery, assembler, "craft", "Steel_Plate 10"), ActionService.Result.OK, "ajoutée à la première entrée");
				helper.assertValueEqual(assembler.queueLength(), 2, "deux entrées");
				helper.assertValueEqual(assembler.queued(ModItems.STEEL_PLATE), 60, "plaques à fabriquer");
				helper.assertValueEqual(assembler.queued(ModItems.MOTOR), 1, "moteur à fabriquer");
				helper.assertValueEqual(property(assembler, "queue"), 61.0, "propriété queue");
				for (String refused : new String[] {"", "steel_plate 0", "steel_plate -4", "steel_plate beaucoup", "objet_inconnu 3", "cobblestone 3", "air"}) {
					helper.assertValueEqual(act(battery, assembler, "craft", refused), ActionService.Result.REFUSED, "refusée : « " + refused + " »");
				}
				helper.assertValueEqual(assembler.queued(null), 61, "refus sans effet");
			})
			.thenExecuteAfter(TURNS, () -> {
				helper.assertValueEqual(property(assembler, "status"), (double) MachineStatus.MISSING_INGREDIENTS.ordinal(), "ingrédients manquants");
				helper.assertValueEqual(act(battery, assembler, "queue_clear", ActionArg.NONE), ActionService.Result.OK, "file vidée");
				helper.assertValueEqual(act(battery, assembler, "queue_clear", ActionArg.NONE), ActionService.Result.NO_EFFECT, "déjà vide");
				helper.assertValueEqual(property(assembler, "queue"), 0.0, "file vide");
				int entries = 0;
				for (String item : new String[] {"steel_plate", "motor", "computer", "display", "girder", "construction_component", "interior_plate",
					"small_steel_tube", "large_steel_tube", "metal_grid", "power_cell", "solar_cell", "bulletproof_glass", "radio_component"}) {
					if (act(battery, assembler, "craft", item) == ActionService.Result.OK) {
						entries++;
					}
				}
				helper.assertValueEqual(entries, MachineMenu.QUEUE_SLOTS, "file pleine : les suivantes sont sans effet");
				helper.assertValueEqual(act(battery, assembler, "craft", "steel_plate 5"), ActionService.Result.OK, "file pleine : une recette déjà là s'allonge");
				// Un programme peut vider la file puis commander dans le même lancement : « pleine » ne se juge qu'à l'exécution.
				ActionArg unlisted = new ActionArg.Text("radio_component");
				helper.assertFalse(assembler.refuses("craft", new Agent.BlockAgent(battery), unlisted), "automatisme : pas refusée d'avance");
				ServerPlayer player = ConstructionTests.survivalPlayer(helper, rig.sorterPos().south(2));
				helper.assertTrue(assembler.refuses("craft", new Agent.PlayerAgent(player), unlisted), "joueur : « file pleine »");
				ConstructionTests.remove(helper, player);

				// Au-delà de 999, la commande continue dans les entrées suivantes ; file pleine partout : sans effet, et dit.
				act(battery, assembler, "queue_clear", ActionArg.NONE);
				helper.assertValueEqual(act(battery, assembler, "craft", "steel_plate 999"), ActionService.Result.OK, "une entrée pleine");
				helper.assertValueEqual(act(battery, assembler, "craft", "steel_plate 500"), ActionService.Result.OK, "la suite");
				helper.assertValueEqual(assembler.queued(ModItems.STEEL_PLATE), 1499, "rien de perdu");
				helper.assertValueEqual(assembler.queueLength(), 2, "deux entrées");
				helper.assertValueEqual(act(battery, assembler, "craft", "steel_plate 99999"), ActionService.Result.OK, "autant que la file en tient");
				helper.assertValueEqual(assembler.queued(ModItems.STEEL_PLATE), 999 * MachineMenu.QUEUE_SLOTS, "file entière");
				helper.assertValueEqual(act(battery, assembler, "craft", "steel_plate 1"), ActionService.Result.NO_EFFECT, "plus rien n'entre");

				assembler.setEnabled(false);
				helper.assertValueEqual(property(assembler, "status"), (double) MachineStatus.IDLE.ordinal(), "à l'arrêt : rien à faire");
			})
			.thenSucceed();
	}

	/** {@code filter_add}, {@code filter_remove}, {@code requests_*} ; propriétés {@code requests}, {@code filter_count}, {@code status}. */
	@GameTest(maxTicks = 100)
	public void sorterFilterActions(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true);
		BatteryBlockEntity battery = helper.getBlockEntity(rig.sorterPos().above(), BatteryBlockEntity.class);
		ConveyorSorterBlockEntity sorter = rig.sorter();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(battery.gridContext() != null && sorter.gridContext() != null, "grille"))
			.thenExecute(() -> {
				helper.assertValueEqual(property(sorter, "status"), (double) SorterStatus.EMPTY_FILTER.ordinal(), "filtre vide");
				helper.assertValueEqual(act(battery, sorter, "filter_add", "iron_ingot"), ActionService.Result.OK, "ajout");
				helper.assertValueEqual(act(battery, sorter, "filter_add", "minecraft:iron_ingot"), ActionService.Result.NO_EFFECT, "déjà là");
				helper.assertValueEqual(act(battery, sorter, "filter_add", "steel_plate"), ActionService.Result.OK, "objet du mod");
				helper.assertValueEqual(act(battery, sorter, "filter_add", "objet_inconnu"), ActionService.Result.REFUSED, "objet inconnu");
				helper.assertTrue(sorter.filter().contains(Items.IRON_INGOT) && sorter.filter().contains(ModItems.STEEL_PLATE), "contenu du filtre");
				helper.assertValueEqual(property(sorter, "filter_count"), 2.0, "filter_count");
				helper.assertValueEqual(act(battery, sorter, "filter_remove", "iron_ingot"), ActionService.Result.OK, "retrait");
				helper.assertValueEqual(act(battery, sorter, "filter_remove", "iron_ingot"), ActionService.Result.NO_EFFECT, "déjà retiré");
				helper.assertFalse(sorter.filter().contains(Items.IRON_INGOT), "retiré");
				for (int slot = 0; slot < SorterFilter.SIZE; slot++) {
					sorter.setFilterSlot(slot, new ItemStack(Items.COBBLESTONE));
				}
				helper.assertValueEqual(act(battery, sorter, "filter_add", "iron_ingot"), ActionService.Result.NO_EFFECT, "filtre plein");
				ServerPlayer player = ConstructionTests.survivalPlayer(helper, rig.sorterPos().south(2));
				helper.assertTrue(sorter.refuses("filter_add", new Agent.PlayerAgent(player), new ActionArg.Text("iron_ingot")), "joueur : « filtre plein »");
				ConstructionTests.remove(helper, player);

				helper.assertValueEqual(property(sorter, "requests"), 1.0, "demandes permises par défaut");
				helper.assertValueEqual(act(battery, sorter, "requests_off", ActionArg.NONE), ActionService.Result.OK, "coupées");
				helper.assertValueEqual(act(battery, sorter, "requests_off", ActionArg.NONE), ActionService.Result.NO_EFFECT, "déjà coupées");
				helper.assertValueEqual(property(sorter, "requests"), 0.0, "propriété requests");
				helper.assertValueEqual(act(battery, sorter, "requests_toggle", ActionArg.NONE), ActionService.Result.OK, "bascule");
				helper.assertTrue(sorter.requests(), "rétablies");
			})
			.thenSucceed();
	}

	/** Réglage gardé à la sauvegarde ; un trieur d'avant ce réglage laisse passer les demandes ; bouton de l'écran. */
	@GameTest
	public void requestSettingIsSavedAndEditable(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1), true, Items.IRON_INGOT);
		ConveyorSorterBlockEntity sorter = rig.sorter();
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, rig.sorterPos().south());
		try {
			player.openMenu(sorter);
			helper.assertTrue(player.containerMenu instanceof ConveyorSorterMenu menu && menu.requests(), "écran ouvert, demandes permises");
			helper.assertTrue(player.containerMenu.clickMenuButton(player, ConveyorSorterMenu.BUTTON_REQUESTS), "bouton");
			helper.assertFalse(sorter.requests(), "demandes coupées par le bouton");
			player.closeContainer();
		} finally {
			ConstructionTests.remove(helper, player);
		}
		CompoundTag saved = sorter.saveWithFullMetadata(helper.getLevel().registryAccess());
		helper.assertFalse(reload(helper, rig, saved).requests(), "réglage relu");
		saved.remove(ConveyorSorterBlockEntity.REQUESTS_KEY);
		helper.assertTrue(reload(helper, rig, saved).requests(), "ancien trieur : demandes permises");
		helper.succeed();
	}

	private static ConveyorSorterBlockEntity reload(GameTestHelper helper, Rig rig, CompoundTag saved) {
		BlockEntity copy = BlockEntity.loadStatic(helper.absolutePos(rig.sorterPos()), rig.sorter().getBlockState(), saved,
			helper.getLevel().registryAccess());
		helper.assertTrue(copy instanceof ConveyorSorterBlockEntity, "trieur relu");
		return (ConveyorSorterBlockEntity) copy;
	}
}
