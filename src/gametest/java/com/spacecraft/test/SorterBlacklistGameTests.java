package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity.SorterStatus;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.MachineStatus;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.ConveyorSorterMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.SorterFilter;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.SettingsCopyService;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Liste noire du trieur de convoyeurs (2026-12-26) : tout passe sauf les objets de la liste, vide tout passe ; sens changé en marche sans
 * toucher à la liste ; demandes des assembleurs dans les deux sens et les deux modes ; sens gardé à la sauvegarde, à l'assemblage, à la
 * scission et à la fusion, liste blanche pour un trieur d'avant ; écran, réglage générique, actions, copie ; réservé à l'équipage. La
 * liste blanche : {@link ConveyorSorterGameTests}, {@link SorterCraftGameTests}.
 */
public class SorterBlacklistGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	/** Assez pour plusieurs tours de convoyeur. */
	private static final int TURNS = 4 * BlockDefinitions.CONVEYOR_INTERVAL + 2;

	/** Ligne « arrière, trieur tourné vers l'est, avant » ; batterie sur le trieur. */
	private record Rig(CargoContainerBlockEntity back, ConveyorSorterBlockEntity sorter, CargoContainerBlockEntity front, BlockPos sorterPos) {
		int total(Item item) {
			return count(back, item) + count(front, item);
		}
	}

	private static Rig rig(GameTestHelper helper, BlockPos origin) {
		helper.setBlock(origin, ModBlocks.SMALL_CARGO_CONTAINER);
		ConveyorSorterBlockEntity sorter = sorter(helper, origin.east());
		helper.setBlock(origin.east(2), ModBlocks.SMALL_CARGO_CONTAINER);
		return new Rig(helper.getBlockEntity(origin, CargoContainerBlockEntity.class), sorter,
			helper.getBlockEntity(origin.east(2), CargoContainerBlockEntity.class), origin.east());
	}

	private static ConveyorSorterBlockEntity sorter(GameTestHelper helper, BlockPos pos) {
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, pos, ShapeOrientation.EAST_UP);
		ShipToolGameTests.placeBattery(helper, pos.above());
		return helper.getBlockEntity(pos, ConveyorSorterBlockEntity.class);
	}

	private static int count(Container container, Item item) {
		return TopologyTests.count(container, item);
	}

	private static ActionService.Result act(SEBlockEntity source, SEBlockEntity target, String action) {
		GridContext context = source.gridContext();
		if (context == null) {
			throw new IllegalStateException("bloc hors de toute grille : " + source);
		}
		return ActionService.perform(context, new Agent.BlockAgent(source), new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action,
			ActionArg.NONE));
	}

	private static double property(SEBlockEntity block, String name) {
		return PropertyRegistry.read(block, name).orElse(-1.0);
	}

	// --- Tri ----------------------------------------------------------------------------------------

	/** Pierre taillée bloquée : elle ne passe à aucun tick, tout le reste passe (outil usé compris), rien de perdu ni de doublé. */
	@GameTest(maxTicks = 160)
	public void blacklistPassesEverythingElse(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1));
		ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
		worn.setDamageValue(40);
		rig.back().setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		rig.back().setItem(1, new ItemStack(Items.RAW_IRON, 50));
		rig.back().setItem(2, worn);
		rig.back().setItem(3, new ItemStack(Items.COBBLESTONE, 10));
		rig.back().setItem(4, new ItemStack(ModItems.STEEL_PLATE, 20));
		rig.sorter().setFilterSlot(5, new ItemStack(Items.COBBLESTONE));
		helper.assertTrue(rig.sorter().setBlacklist(true) && !rig.sorter().setBlacklist(true), "liste noire réglée une fois");
		helper.onEachTick(() -> {
			helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), 0, "la pierre taillée ne passe jamais");
			helper.assertValueEqual(count(rig.back(), Items.COBBLESTONE), 74, "elle reste à l'arrière");
			helper.assertValueEqual(rig.total(Items.RAW_IRON), 50, "fer conservé");
			helper.assertValueEqual(rig.total(Items.IRON_PICKAXE), 1, "pioche conservée");
			helper.assertValueEqual(rig.total(ModItems.STEEL_PLATE), 20, "plaques conservées");
			helper.assertTrue(rig.sorter().lastMoved() <= BlockDefinitions.SORTER_ITEMS_PER_CYCLE, "débit : " + rig.sorter().lastMoved());
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(count(rig.front(), Items.RAW_IRON) == 50 && count(rig.front(), Items.IRON_PICKAXE) == 1
				&& count(rig.front(), ModItems.STEEL_PLATE) == 20, "tout le reste passe"))
			.thenExecuteAfter(TURNS, () -> helper.assertValueEqual(rig.sorter().status(), SorterStatus.IDLE,
				"il ne reste que la pierre bloquée : rien à trier"))
			.thenSucceed();
	}

	/** Liste vide : tout passe en liste noire, à la consommation normale ; rien en liste blanche (témoin), sans rien consommer. */
	@GameTest(maxTicks = 120)
	public void emptyBlacklistPassesEverything(GameTestHelper helper) {
		Rig black = rig(helper, new BlockPos(1, 1, 1));
		Rig white = rig(helper, new BlockPos(1, 1, 4));
		for (Rig rig : new Rig[] {black, white}) {
			rig.back().setItem(0, new ItemStack(Items.COBBLESTONE, 40));
			rig.back().setItem(1, new ItemStack(Items.RAW_IRON, 40));
		}
		double power = BlockDefinitions.CONVEYOR_SORTER.powerMW();
		helper.assertValueEqual(black.sorter().status(), SorterStatus.EMPTY_FILTER, "trieur neuf : liste blanche vide");
		helper.assertTrue(black.sorter().setBlacklist(true), "liste noire");
		helper.assertTrue(black.sorter().status() != SorterStatus.EMPTY_FILTER, "liste noire vide : pas « rien ne passe »");
		helper.assertValueEqual(black.sorter().demand(), power, "liste noire vide : consommation normale");
		helper.assertValueEqual(black.sorter().maxDemand(), power, "maximum");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(black.back().isEmpty(), "tout est passé"))
			.thenExecute(() -> {
				helper.assertValueEqual(black.total(Items.COBBLESTONE) + black.total(Items.RAW_IRON), 80, "rien de perdu");
				helper.assertFalse(black.sorter().statusDetail().bad(), "aucune alerte");
				helper.assertTrue(white.front().isEmpty(), "liste blanche vide : rien ne passe");
				helper.assertValueEqual(white.sorter().status(), SorterStatus.EMPTY_FILTER, "état filtre vide");
				helper.assertTrue(white.sorter().demand() == 0.0 && white.sorter().maxDemand() == 0.0, "liste blanche vide : aucune demande");
				// Vider la liste ne change pas son sens ; arrêté, un trieur en liste noire ne demande rien.
				black.sorter().setFilterSlot(0, new ItemStack(Items.DIRT));
				helper.assertTrue(black.sorter().clearFilter() && black.sorter().filter().blacklist(), "liste vidée, toujours noire");
				black.sorter().setEnabled(false);
				helper.assertTrue(black.sorter().demand() == 0.0 && black.sorter().status() == SorterStatus.OFF, "à l'arrêt");
			})
			.thenSucceed();
	}

	/** Sens changé pendant le tri, dans un sens puis dans l'autre : la règle change aussitôt, la liste ne bouge pas, rien ne se perd. */
	@GameTest(maxTicks = 200)
	public void modeSwitchesWhileSorting(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1));
		for (int slot = 0; slot < 8; slot++) {
			rig.back().setItem(slot, new ItemStack(slot % 2 == 0 ? Items.COBBLESTONE : Items.RAW_IRON, 64));
		}
		rig.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		rig.sorter().setFilterSlot(17, new ItemStack(Items.DIAMOND));
		int[] before = new int[4];
		int[] stone = {0};
		int[] iron = {0};
		helper.onEachTick(() -> {
			int stoneNow = count(rig.front(), Items.COBBLESTONE);
			int ironNow = count(rig.front(), Items.RAW_IRON);
			boolean blacklist = rig.sorter().filter().blacklist();
			helper.assertTrue(blacklist ? stoneNow == stone[0] : ironNow == iron[0], "objet bloqué passé, liste noire " + blacklist);
			stone[0] = stoneNow;
			iron[0] = ironNow;
			helper.assertTrue(rig.total(Items.COBBLESTONE) == 256 && rig.total(Items.RAW_IRON) == 256, "totaux conservés");
			helper.assertTrue(rig.sorter().filter().get(0).is(Items.COBBLESTONE) && rig.sorter().filter().get(17).is(Items.DIAMOND)
				&& rig.sorter().filter().count() == 2, "liste intacte");
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(count(rig.front(), Items.COBBLESTONE) > 0, "liste blanche : la pierre passe"))
			.thenExecute(() -> {
				helper.assertValueEqual(count(rig.front(), Items.RAW_IRON), 0, "pas le fer");
				before[0] = count(rig.front(), Items.COBBLESTONE);
				helper.assertTrue(rig.sorter().setBlacklist(true), "liste noire en marche");
			})
			.thenWaitUntil(() -> helper.assertTrue(count(rig.front(), Items.RAW_IRON) > 0, "liste noire : le fer passe"))
			.thenExecute(() -> {
				helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), before[0], "la pierre s'est arrêtée");
				before[1] = count(rig.front(), Items.RAW_IRON);
				helper.assertTrue(rig.sorter().setBlacklist(false), "retour en liste blanche");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(count(rig.front(), Items.COBBLESTONE), 256, "la pierre reprend"))
			.thenExecute(() -> helper.assertValueEqual(count(rig.front(), Items.RAW_IRON), before[1], "le fer s'est arrêté"))
			.thenSucceed();
	}

	// --- Demandes des assembleurs -------------------------------------------------------------------

	/** Assembleur à l'arrière et cargo à l'avant ({@code forward}), ou l'inverse. */
	private record CraftRig(MachineBlockEntity assembler, ConveyorSorterBlockEntity sorter, CargoContainerBlockEntity cargo) {
	}

	private static CraftRig craftRig(GameTestHelper helper, BlockPos origin, boolean forward, boolean blacklist, Item... list) {
		BlockPos sorterPos = origin.east(2);
		BlockPos assemblerPos = forward ? origin : origin.east(4);
		BlockPos cargoPos = forward ? origin.east(4) : origin;
		helper.setBlock(assemblerPos, ModBlocks.ASSEMBLER);
		helper.setBlock(origin.east(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(origin.east(3), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		ConveyorSorterBlockEntity sorter = sorter(helper, sorterPos);
		for (Item item : list) {
			helper.assertTrue(sorter.addToFilter(item), "ajout à la liste");
		}
		sorter.setBlacklist(blacklist);
		CraftRig rig = new CraftRig(helper.getBlockEntity(assemblerPos, MachineBlockEntity.class), sorter,
			helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class));
		rig.cargo().setItem(0, new ItemStack(Items.IRON_INGOT, 3));
		helper.assertTrue(rig.assembler().craft(ModItems.STEEL_PLATE, 1), "plaque commandée");
		return rig;
	}

	/** Plaques fabriquées, où qu'elles soient : une liste noire range aussi ce que fait l'assembleur. */
	private static int plates(CraftRig rig) {
		return count(rig.assembler(), ModItems.STEEL_PLATE) + count(rig.cargo(), ModItems.STEEL_PLATE);
	}

	/**
	 * Une demande suit la règle du tri, dans les deux sens : fer bloqué par la liste noire, jamais demandé à travers le trieur, que le cargo
	 * soit à l'avant ou à l'arrière ; fer hors de la liste, demandé. Sens changé, la demande en attente passe. Montages écartés : un
	 * assembleur, long de deux cases, se raccorderait au cargo du voisin.
	 */
	@GameTest(structure = TopologyTests.WIDE, maxTicks = 300)
	public void requestsFollowTheMode(GameTestHelper helper) {
		CraftRig[] blocked = {craftRig(helper, new BlockPos(1, 1, 1), true, true, Items.IRON_INGOT),
			craftRig(helper, new BlockPos(1, 1, 5), false, true, Items.IRON_INGOT)};
		CraftRig[] open = {craftRig(helper, new BlockPos(1, 1, 9), true, true, Items.GOLD_INGOT),
			craftRig(helper, new BlockPos(1, 1, 13), false, true, Items.GOLD_INGOT)};
		CraftRig[] others = {craftRig(helper, new BlockPos(9, 1, 1), true, true), craftRig(helper, new BlockPos(9, 1, 5), true, false, Items.IRON_INGOT)};
		CraftRig closed = craftRig(helper, new BlockPos(9, 1, 9), true, false, Items.GOLD_INGOT);
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (CraftRig rig : open) {
					helper.assertValueEqual(plates(rig), 1, "liste noire sans le fer : plaque fabriquée");
				}
				helper.assertValueEqual(plates(others[0]), 1, "liste noire vide : plaque fabriquée");
				helper.assertValueEqual(plates(others[1]), 1, "liste blanche avec le fer : plaque fabriquée");
			})
			.thenExecuteAfter(TURNS, () -> {
				for (CraftRig rig : new CraftRig[] {blocked[0], blocked[1], closed}) {
					helper.assertValueEqual(count(rig.cargo(), Items.IRON_INGOT), 3, "fer bloqué : rien pris");
					helper.assertValueEqual(plates(rig), 0, "rien fabriqué");
					helper.assertValueEqual(rig.assembler().status(), MachineStatus.MISSING_INGREDIENTS, "ingrédients manquants");
				}
				blocked[0].sorter().setBlacklist(false);
				blocked[1].sorter().setBlacklist(false);
				closed.sorter().setBlacklist(true);
			})
			.thenWaitUntil(() -> {
				for (CraftRig rig : new CraftRig[] {blocked[0], blocked[1], closed}) {
					helper.assertValueEqual(plates(rig), 1, "sens changé : plaque fabriquée");
				}
			})
			.thenSucceed();
	}

	/** Réglage des demandes coupé : une liste noire n'y change rien, l'assembleur n'est pas servi. */
	@GameTest(maxTicks = 100)
	public void blacklistStillObeysTheRequestSetting(GameTestHelper helper) {
		CraftRig rig = craftRig(helper, new BlockPos(1, 1, 1), true, true);
		helper.assertTrue(rig.sorter().setRequests(false), "demandes coupées");
		helper.runAfterDelay(TURNS, () -> {
			helper.assertValueEqual(count(rig.cargo(), Items.IRON_INGOT), 3, "rien pris");
			helper.assertValueEqual(plates(rig), 0, "rien fabriqué");
			helper.succeed();
		});
	}

	// --- Sauvegarde ---------------------------------------------------------------------------------

	private static void assertBlack(GameTestHelper helper, ConveyorSorterBlockEntity sorter, String when) {
		helper.assertTrue(sorter.filter().blacklist() && sorter.filter().get(0).is(Items.COBBLESTONE) && sorter.filter().get(17).is(Items.RAW_IRON)
			&& sorter.filter().count() == 2, "liste noire et ses deux objets " + when);
	}

	private static void blacken(ConveyorSorterBlockEntity sorter) {
		sorter.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		sorter.setFilterSlot(17, new ItemStack(Items.RAW_IRON));
		sorter.setBlacklist(true);
	}

	/** Sens relu : NBT du monde, assemblage, sauvegarde du vaisseau, désassemblage ; un trieur d'avant, sans le champ, reste en liste blanche. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void blacklistSurvivesSaveAndAssembly(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos sorterPos = new BlockPos(3, 2, 3);
		helper.setBlock(sorterPos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		ConveyorSorterBlockEntity sorter = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
		blacken(sorter);
		CompoundTag saved = sorter.saveWithFullMetadata(level.registryAccess());
		assertBlack(helper, reload(helper, sorterPos, saved), "relus dans le monde");
		saved.remove(SorterFilter.BLACKLIST_KEY);
		ConveyorSorterBlockEntity old = reload(helper, sorterPos, saved);
		helper.assertTrue(!old.filter().blacklist() && old.filter().allows(Items.COBBLESTONE) && !old.filter().allows(Items.DIRT) && old.filter().count() == 2,
			"trieur d'avant : liste blanche, mêmes objets");

		ShipOperationResult assembled = ShipAssembler.assemble(level, helper.absolutePos(sorterPos.west()));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		BlockPos local = PressureTests.local(helper, ship, sorterPos);
		assertBlack(helper, TopologyTests.hosted(helper, ship, local, ConveyorSorterBlockEntity.class), "à bord");
		CompoundTag data = TopologyTests.read(helper, TopologyTests.save(helper, ship)).getStorage().getBlockEntityData(local);
		helper.assertTrue(data != null && data.getBooleanOr(SorterFilter.BLACKLIST_KEY, false), "sauvegardée avec le vaisseau");
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
		assertBlack(helper, helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class), "après le désassemblage");
		helper.succeed();
	}

	private static ConveyorSorterBlockEntity reload(GameTestHelper helper, BlockPos pos, CompoundTag saved) {
		BlockEntity copy = BlockEntity.loadStatic(helper.absolutePos(pos), helper.getBlockState(pos), saved, helper.getLevel().registryAccess());
		helper.assertTrue(copy instanceof ConveyorSorterBlockEntity, "trieur relu");
		return (ConveyorSorterBlockEntity) copy;
	}

	/** Le trieur part avec un morceau détaché, puis son vaisseau est absorbé par un autre : toujours en liste noire, mêmes objets. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void blacklistSurvivesSplitAndMerge(GameTestHelper helper) {
		// Dalle de quatre blocs, pont en (4, 0, 0), puis bloc de fusion, armure et trieur.
		BlockPos bridge = new BlockPos(4, 0, 0);
		BlockPos mergeBlock = new BlockPos(6, 0, 1);
		BlockPos sorterPos = new BlockPos(6, 1, 0);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(6, 0, 0), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(3, 1, 0), TopologyTests.armor());
		Footprints.put(storage, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		storage.setBlockState(mergeBlock, merge(Direction.SOUTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 20, 2));
		blacken(TopologyTests.hosted(helper, ship, sorterPos, ConveyorSorterBlockEntity.class));
		TopologyTests.removeAndSplit(ship, bridge);
		ShipEntity piece = TopologyTests.onlyChild(helper, ship);
		assertBlack(helper, TopologyTests.hosted(helper, piece, sorterPos, ConveyorSorterBlockEntity.class), "après la scission");

		BlockPos survivorBlock = new BlockPos(0, 0, 3);
		ShipBlockStorage large = new ShipBlockStorage();
		TopologyTests.box(large, new BlockPos(-2, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		large.setBlockState(survivorBlock, merge(Direction.SOUTH));
		ShipEntity survivor = TopologyTests.spawn(helper, large, new BlockPos(3, 2, 1));
		helper.runAfterDelay(2, () -> {
			try {
				// Demi-tour : le bloc de fusion du morceau, tourné vers le sud, fait face à celui du survivant.
				AxisRotation half = AxisRotation.nearest(new Quaterniond().rotateY(Math.PI));
				ShipMergeGameTests.align(survivor, survivorBlock, Direction.SOUTH, piece, mergeBlock, half, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(survivor, survivorBlock, piece, mergeBlock), MergeService.Result.MERGED, "fusion");
				BlockPos merged = LocalMapping.merge(half, mergeBlock, survivorBlock, Direction.SOUTH).apply(sorterPos);
				assertBlack(helper, TopologyTests.hosted(helper, survivor, merged, ConveyorSorterBlockEntity.class), "après la fusion");
			} finally {
				survivor.discard();
				piece.discard();
				ship.discard();
			}
			helper.succeed();
		});
	}

	private static BlockState merge(Direction facing) {
		return ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	// --- Réglage ------------------------------------------------------------------------------------

	private static BlockConfigService.Outcome configure(ServerPlayer player, ConfigValue value) {
		return BlockConfigService.onConfig(player, new BlockConfigPayload(player.containerMenu.containerId, ConveyorSorterBlockEntity.FIELD_BLACKLIST, value));
	}

	/**
	 * Boutons de l'écran (chacun fixe le sens : deux clics de suite ne l'inversent pas), écran générique (hors bornes et mauvais type
	 * refusés), actions et propriété {@code blacklist}, « Coller » (le sens suit) et « Appliquer à tous » (jamais le sens).
	 */
	@GameTest(maxTicks = 100)
	public void modeIsSetFromEveryScreen(GameTestHelper helper) {
		Rig rig = rig(helper, new BlockPos(1, 1, 1));
		// Second trieur de la même grille, contre la batterie du premier.
		BlockPos otherPos = rig.sorterPos().above(2);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, otherPos, ShapeOrientation.EAST_UP);
		ConveyorSorterBlockEntity other = helper.getBlockEntity(otherPos, ConveyorSorterBlockEntity.class);
		ConveyorSorterBlockEntity sorter = rig.sorter();
		BatteryBlockEntity battery = helper.getBlockEntity(rig.sorterPos().above(), BatteryBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, rig.sorterPos().south(2), "liste-" + UUID.randomUUID().toString()
			.substring(0, 6));
		TestCleanups.always(helper, () -> {
			SettingsCopyService.forget(player);
			player.closeContainer();
			ConstructionTests.remove(helper, player);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(battery.gridContext() != null && sorter.gridContext() != null && other.gridContext() != null
				&& sorter.gridContext().grid() == other.gridContext().grid(), "une seule grille"))
			.thenExecute(() -> {
				player.openMenu(sorter);
				ConveyorSorterMenu menu = (ConveyorSorterMenu) player.containerMenu;
				helper.assertFalse(menu.blacklist(), "liste blanche à l'ouverture");
				for (int click = 0; click < 2; click++) {
					helper.assertTrue(menu.clickMenuButton(player, ConveyorSorterMenu.BUTTON_BLOCK), "bouton « Bloquer »");
					helper.assertTrue(sorter.filter().blacklist() && menu.blacklist(), "liste noire, clic " + (click + 1));
				}
				helper.assertTrue(menu.clickMenuButton(player, ConveyorSorterMenu.BUTTON_ALLOW) && !menu.blacklist(), "bouton « Laisser passer »");
				helper.assertFalse(menu.clickMenuButton(player, ConveyorSorterMenu.BUTTON_BLOCK + 1), "bouton inconnu");
				player.closeContainer();

				helper.assertTrue(BlockConfigService.open(player, sorter.gridContext(), sorter.gridPos()), "écran générique");
				BlockConfigService.resetRate(player);
				helper.assertValueEqual(configure(player, new ConfigValue.Num(1)), BlockConfigService.Outcome.CHANGED, "bloquer");
				helper.assertValueEqual(configure(player, new ConfigValue.Num(1)), BlockConfigService.Outcome.UNCHANGED, "déjà bloquer");
				helper.assertValueEqual(configure(player, new ConfigValue.Num(2)), BlockConfigService.Outcome.REFUSED, "hors bornes");
				helper.assertValueEqual(configure(player, new ConfigValue.Bool(false)), BlockConfigService.Outcome.REFUSED, "mauvais type");
				helper.assertTrue(BlockConfigService.values(BlockConfigService.screenState(sorter)).contains(
					new BlockConfigService.FieldValue(ConveyorSorterBlockEntity.FIELD_BLACKLIST, new ConfigValue.Num(1))), "valeur à l'écran");

				// Écran ouvert sur le premier trieur, en liste noire et demandes coupées : l'autre ne reçoit que les demandes.
				sorter.setRequests(false);
				settings(player, BlockSettingsPayload.Op.COPY);
				settings(player, BlockSettingsPayload.Op.APPLY_ALL);
				helper.assertTrue(!other.requests() && !other.filter().blacklist(), "« Appliquer à tous » : pas le sens de la liste");
				player.closeContainer();
				helper.assertTrue(BlockConfigService.open(player, other.gridContext(), other.gridPos()), "écran de l'autre trieur");
				settings(player, BlockSettingsPayload.Op.PASTE);
				helper.assertTrue(other.filter().blacklist(), "« Coller » : le sens suit");
				player.closeContainer();

				helper.assertValueEqual(property(sorter, "blacklist"), 1.0, "propriété blacklist");
				helper.assertValueEqual(act(battery, sorter, "blacklist_on"), ActionService.Result.NO_EFFECT, "déjà en liste noire");
				helper.assertValueEqual(act(battery, sorter, "blacklist_off"), ActionService.Result.OK, "liste blanche");
				helper.assertValueEqual(property(sorter, "blacklist"), 0.0, "propriété à zéro");
				helper.assertValueEqual(property(sorter, "status"), (double) SorterStatus.EMPTY_FILTER.ordinal(), "liste blanche vide");
				helper.assertValueEqual(act(battery, sorter, "blacklist_toggle"), ActionService.Result.OK, "bascule");
				helper.assertTrue(sorter.filter().blacklist() && property(sorter, "status") != SorterStatus.EMPTY_FILTER.ordinal(), "liste noire vide");
			})
			.thenSucceed();
	}

	private static void settings(ServerPlayer player, BlockSettingsPayload.Op op) {
		RateLimits.forget(player);
		SettingsCopyService.onSettings(player, new BlockSettingsPayload(player.containerMenu.containerId, op));
	}

	/** Protection active : ni l'écran forcé, ni le réglage générique, ni l'action d'un bloc d'un étranger ne changent le sens ; le propriétaire, si. */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void onlyTheCrewChangesTheMode(GameTestHelper helper) {
		UUID ownerId = UUID.randomUUID();
		String ownerName = "liste-" + ownerId.toString().substring(0, 6);
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 1), ownerName, ownerId);
		ServerPlayer outsider = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 2), "autre-" + UUID.randomUUID().toString()
			.substring(0, 6));
		TestCleanups.always(helper, () -> {
			ConstructionTests.remove(helper, owner);
			ConstructionTests.remove(helper, outsider);
		});
		BlockPos sorterPos = new BlockPos(3, 2, 2);
		ConveyorSorterBlockEntity sorter = sorter(helper, sorterPos);
		sorter.setPlacer(ownerId, ownerName);
		BatteryBlockEntity mine = helper.getBlockEntity(sorterPos.above(), BatteryBlockEntity.class);
		mine.setPlacer(ownerId, ownerName);
		BatteryBlockEntity theirs = ShipToolGameTests.placeBattery(helper, sorterPos.south());
		theirs.setPlacer(outsider.getUUID(), outsider.getScoreboardName());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(theirs.gridContext() != null && sorter.gridContext() != null
				&& theirs.gridContext().grid() == sorter.gridContext().grid(), "une seule grille"))
			.thenExecute(() -> {
				outsider.openMenu(sorter);
				helper.assertTrue(outsider.containerMenu instanceof ConveyorSorterMenu, "écran forcé");
				helper.assertFalse(outsider.containerMenu.clickMenuButton(outsider, ConveyorSorterMenu.BUTTON_BLOCK), "bouton refusé");
				outsider.closeContainer();
				BlockConfigService.open(outsider, sorter.gridContext(), sorter.gridPos());
				BlockConfigService.resetRate(outsider);
				helper.assertTrue(configure(outsider, new ConfigValue.Num(1)) != BlockConfigService.Outcome.CHANGED, "réglage générique refusé");
				outsider.closeContainer();
				helper.assertValueEqual(act(theirs, sorter, "blacklist_on"), ActionService.Result.REFUSED, "action d'un bloc étranger refusée");
				helper.assertFalse(sorter.filter().blacklist(), "toujours en liste blanche");

				owner.openMenu(sorter);
				helper.assertTrue(owner.containerMenu.clickMenuButton(owner, ConveyorSorterMenu.BUTTON_BLOCK) && sorter.filter().blacklist(),
					"le propriétaire règle");
				owner.closeContainer();
				helper.assertValueEqual(act(mine, sorter, "blacklist_off"), ActionService.Result.OK, "action de son bloc");
			})
			.thenSucceed();
	}
}
