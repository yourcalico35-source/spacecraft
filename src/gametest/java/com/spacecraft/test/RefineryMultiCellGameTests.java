package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.machine.MultiCellMachineBlock;
import com.spacecraft.content.block.machine.RefineryBlock;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Raffinerie à empreinte (fiche 02, MULTICELL_DESIGN) : 2×4×2 debout, case principale (0,1,0), quatre ports d'inventaire (bas de la
 * façade (1,0,0) nord, dos (0,0,1) sud, dessus de la trémie (0,3,1), dessous (1,0,1)). Pose à l'outil et par l'objet, menu depuis
 * n'importe quelle case, meulage et casse créative de chacune des 16 cases (liste rendue une fois, contenu retrouvé à l'unité),
 * convoyeurs aux seuls ports (trois orientations dont une basculée ; deux raffineries ports face à face en un réseau), raffinage
 * alimenté par la trémie, état visible {@code active} (four allumé pendant le raffinage seulement, sur les 16 cases ; relu allumé :
 * recalculé), une entrée au terminal et 16 t, désassemblage tourné, soudeuse de vaisseau sur une projection vue par une case
 * secondaire, ancienne sauvegarde d'une case relue sans plantage.
 *
 * <p>Les aides statiques servent aussi aux tests qui posent une raffinerie entière ailleurs (stockage de vaisseau, empreinte).
 */
public class RefineryMultiCellGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	static MultiCellMachineBlock block() {
		return (MultiCellMachineBlock) ModBlocks.REFINERY;
	}

	static Footprint footprint() {
		return block().spec().footprint();
	}

	/** Case principale (relative) d'une raffinerie d'orientation {@code orientation} dont la boîte commence en {@code min}. */
	static BlockPos mainFor(BlockPos min, ShapeOrientation orientation) {
		int[] box = footprint().bounds(orientation);
		return min.offset(-box[0], -box[1], -box[2]);
	}

	/** Case principale telle que la case {@code (x, y, z)} du modèle tombe en {@code at}. */
	static BlockPos mainWithCellAt(BlockPos at, ShapeOrientation orientation, int x, int y, int z) {
		return at.subtract(footprint().offset(orientation, footprint().part(x, y, z)));
	}

	/** Les 16 cases d'une raffinerie complète dans un stockage de vaisseau (aucun {@code onPlace} hors du monde). */
	static void put(ShipBlockStorage storage, BlockPos main, ShapeOrientation orientation) {
		BlockState mainState = block().mainState(orientation);
		for (int part = 0; part < footprint().parts(); part++) {
			storage.setBlockState(footprint().cell(main, orientation, part), block().cellState(mainState, part));
		}
	}

	/** Les 16 cases sont là, à leur place, au palier donné ; block entity sur la seule case principale. */
	static void assertWhole(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, BuildStage stage, String what) {
		for (int part = 0; part < footprint().parts(); part++) {
			BlockPos cell = footprint().cell(main, orientation, part);
			BlockState state = helper.getBlockState(cell);
			helper.assertTrue(block().isCell(state, orientation, part), what + " : case " + part + " en " + cell.toShortString() + " = " + state);
			helper.assertValueEqual(BuildStage.of(state), stage, what + " : palier de la case " + part);
			helper.assertValueEqual(helper.getLevel().getBlockEntity(helper.absolutePos(cell)) instanceof MachineBlockEntity,
				part == footprint().mainPart(), what + " : block entity de la case " + part);
		}
	}

	static void assertGone(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, String what) {
		for (int part = 0; part < footprint().parts(); part++) {
			BlockPos cell = footprint().cell(main, orientation, part);
			helper.assertTrue(helper.getBlockState(cell).isAir(), what + " : case " + part + " restée en " + cell.toShortString());
		}
	}

	/** Case principale (relative) de la raffinerie trouvée dans la zone, ou null. */
	static BlockPos findMain(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(pos);
			if (state.getBlock() == block() && block().isMain(state)) {
				return pos.immutable();
			}
		}
		return null;
	}

	private static void floor(GameTestHelper helper) {
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
	}

	private static AABB zone(GameTestHelper helper) {
		return new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(7, 7, 7)))).inflate(3.0);
	}

	private static void clearGroundItems(GameTestHelper helper) {
		helper.getLevel().getEntitiesOfClass(ItemEntity.class, zone(helper)).forEach(ItemEntity::discard);
	}

	// --- Pose ---------------------------------------------------------------------------------------------

	/**
	 * Outil (survie) puis objet de bloc : joueur au sud qui regarde le nord, la raffinerie se pose debout sur le sol, bouche vers lui ;
	 * les 16 cases en squelette pour une seule unité, entrée sur la seule case principale ; puis l'objet de bloc pose le bloc complet.
	 */
	@GameTest(maxTicks = 40)
	public void toolAndItemPlaceAllSixteenCells(GameTestHelper helper) {
		floor(helper);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 7));
		try {
			player.setYRot(180.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block()), ConstructionSelectPayload.AUTO);
			Item first = ConstructionDefinitions.get(block()).unit(0);
			ConstructionTests.give(player, first, 1);
			BlockPos clicked = new BlockPos(3, 0, 3);
			BlockPos absolute = helper.absolutePos(clicked);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false)));
			BlockPos main = findMain(helper);
			helper.assertTrue(main != null, "raffinerie non posée à l'outil");
			assertWhole(helper, main, ShapeOrientation.SOUTH_UP, BuildStage.FRAME, "outil");
			helper.assertTrue(helper.getBlockState(clicked.above()).is(block()), "case posée sur la case visée");
			int[] box = footprint().bounds(ShapeOrientation.SOUTH_UP);
			helper.assertValueEqual(main.getY() + box[1], 1, "pied de la tour sur le sol");
			helper.assertValueEqual(ConstructionTests.count(player, first), 0, "une unité pour 16 cases");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main)) != null, "entrée de la case principale");
			for (int part = 0; part < footprint().parts(); part++) {
				BlockPos cell = footprint().cell(main, ShapeOrientation.SOUTH_UP, part);
				helper.assertTrue(part == footprint().mainPart() || ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(cell)) == null,
					"entrée sur la case " + part);
			}
			helper.setBlock(main, Blocks.AIR);
			assertGone(helper, main, ShapeOrientation.SOUTH_UP, "retrait de la case principale");

			// Objet de bloc (créatif) : même pose, bloc complet.
			player.setGameMode(GameType.CREATIVE);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block().asItem()));
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false)));
			BlockPos placed = findMain(helper);
			helper.assertTrue(placed != null, "raffinerie non posée par l'objet");
			assertWhole(helper, placed, ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE, "objet de bloc");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Clic sur la trémie, sur une case du pied ou sur la case principale : menu de la raffinerie (block entity de la principale). */
	@GameTest(maxTicks = 40)
	public void menuFromAnyCell(GameTestHelper helper) {
		BlockPos main = mainFor(new BlockPos(3, 1, 3), ShapeOrientation.EAST_UP);
		helper.setBlock(main, block().mainState(ShapeOrientation.EAST_UP));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			int[] parts = {footprint().part(0, 3, 1), footprint().part(1, 0, 1), footprint().mainPart()};
			for (int part : parts) {
				player.closeContainer();
				BlockPos cell = footprint().cell(main, ShapeOrientation.EAST_UP, part);
				GridContext context = ConstructionTests.context(helper, cell);
				block().useInGrid(context, helper.getBlockState(cell), helper.absolutePos(cell), player,
					new BlockHitResult(Vec3.atCenterOf(helper.absolutePos(cell)), Direction.UP, helper.absolutePos(cell), false));
				helper.assertTrue(player.containerMenu instanceof MachineMenu, "menu depuis la case " + part + " : " + player.containerMenu);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Casse ----------------------------------------------------------------------------------------------

	/**
	 * Meulage par chacune des 16 cases (survie) : tout le bloc disparaît, la liste est rendue exactement une fois au joueur, le minerai
	 * et les lingots de la raffinerie sont retrouvés à l'unité près (au sol ou dans l'inventaire), aucun objet du bloc.
	 */
	@GameTest(maxTicks = 40)
	public void grindingAnyCellReturnsTheListOnce(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.WEST_UP;
		BlockPos main = mainFor(new BlockPos(3, 1, 3), orientation);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			Map<Item, Integer> list = ConstructionTests.listOf(block());
			Item raw = Items.RAW_COPPER;
			for (int part = 0; part < footprint().parts(); part++) {
				player.getInventory().clearContent();
				helper.setBlock(main, block().mainState(orientation));
				MachineBlockEntity refinery = helper.getBlockEntity(main, MachineBlockEntity.class);
				refinery.setItem(MachineLayout.REFINERY.refineInput(), new ItemStack(raw, 13));
				refinery.setItem(MachineLayout.REFINERY.refineOutFrom(), new ItemStack(Items.COPPER_INGOT, 5));
				BlockPos cell = footprint().cell(main, orientation, part);
				GridContext context = ConstructionTests.context(helper, cell);
				ConstructionTests.grind(context, helper.absolutePos(cell), new PlayerComponentSource(player), player, 20_000);
				assertGone(helper, main, orientation, "meulage par la case " + part);
				helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main)) == null, "entrée restée (case " + part + ")");
				for (Map.Entry<Item, Integer> entry : list.entrySet()) {
					helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), entry.getValue(),
						"rendu une fois par la case " + part + " : " + entry.getKey());
				}
				helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), raw) + ConstructionTests.count(player, raw), 13,
					"minerai retrouvé (case " + part + ")");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), Items.COPPER_INGOT) + ConstructionTests.count(player, Items.COPPER_INGOT),
					5, "lingots retrouvés (case " + part + ")");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), block().asItem()) + ConstructionTests.count(player, block().asItem()),
					0, "objet du bloc (case " + part + ")");
				clearGroundItems(helper);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Casse créative de chacune des 16 cases : tout le bloc disparaît sans objet du bloc ; le contenu tombe au sol à l'unité près. */
	@GameTest(maxTicks = 40)
	public void creativeBreakOfAnyCellRemovesTheWholeTower(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(3, 1, 3), orientation);
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1));
		try {
			ServerLevel level = helper.getLevel();
			for (int part = 0; part < footprint().parts(); part++) {
				helper.setBlock(main, block().mainState(orientation));
				MachineBlockEntity refinery = helper.getBlockEntity(main, MachineBlockEntity.class);
				refinery.setItem(MachineLayout.REFINERY.refineInput(), new ItemStack(Items.RAW_IRON, 9));
				BlockPos cell = footprint().cell(main, orientation, part);
				creative.gameMode.handleBlockBreakAction(helper.absolutePos(cell), ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
					Direction.UP, level.getMaxY(), part + 1);
				assertGone(helper, main, orientation, "casse de la case " + part);
				helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), Items.RAW_IRON), 9, "minerai au sol (case " + part + ")");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), block().asItem()), 0, "objet du bloc lâché (case " + part + ")");
				clearGroundItems(helper);
			}
		} finally {
			ConstructionTests.remove(helper, creative);
		}
		helper.succeed();
	}

	// --- Convoyeurs ---------------------------------------------------------------------------------------

	/**
	 * Convoyeurs aux seuls ports dessinés : un tube contre chacune des 40 faces de l'enveloppe, dans trois orientations dont une
	 * basculée ; un bras exactement vers chacun des quatre ports.
	 */
	@GameTest(maxTicks = 40)
	public void onlyDrawnPortsConnect(GameTestHelper helper) {
		for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.UP_SOUTH}) {
			BlockPos main = mainFor(new BlockPos(2, 2, 2), orientation);
			helper.setBlock(main, block().mainState(orientation));
			List<BlockPos> tubes = new ArrayList<>();
			List<Boolean> ports = new ArrayList<>();
			for (int part = 0; part < footprint().parts(); part++) {
				BlockPos cell = footprint().cell(main, orientation, part);
				for (Direction modelFace : Direction.values()) {
					if (footprint().onEnvelope(part, modelFace)) {
						BlockPos tube = cell.relative(orientation.rotation().apply(modelFace));
						helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE);
						tubes.add(tube);
						ports.add(block().spec().hasPort(part, modelFace));
					}
				}
			}
			helper.assertValueEqual(tubes.size(), 40, orientation + " : faces de l'enveloppe");
			int arms = 0;
			for (int i = 0; i < tubes.size(); i++) {
				BlockState tube = helper.getBlockState(tubes.get(i));
				boolean arm = false;
				for (Direction direction : Direction.values()) {
					BlockPos next = tubes.get(i).relative(direction);
					if (helper.getBlockState(next).getBlock() == block() && tube.getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(direction))) {
						arm = true;
					}
				}
				helper.assertValueEqual(arm, ports.get(i), orientation + " : bras du tube en " + tubes.get(i).toShortString());
				arms += arm ? 1 : 0;
			}
			helper.assertValueEqual(arms, 4, orientation + " : bras vers les ports");
			for (BlockPos tube : tubes) {
				helper.setBlock(tube, Blocks.AIR);
			}
			helper.setBlock(main, Blocks.AIR);
		}
		helper.succeed();
	}

	/**
	 * Deux raffinerie face au nord, la seconde au sud de la première et décalée d'une case vers l'ouest : le port du dos de l'une
	 * touche le port de la façade de l'autre ; un seul réseau de convoyeurs (les autres faces en contact n'ont pas de port).
	 */
	@GameTest(maxTicks = 100)
	public void facingPortsFormOneNetwork(GameTestHelper helper) {
		BlockPos a = mainFor(new BlockPos(3, 1, 1), ShapeOrientation.NORTH_UP);
		BlockPos b = a.offset(-1, 0, 2);
		helper.setBlock(a, block().mainState(ShapeOrientation.NORTH_UP));
		helper.setBlock(b, block().mainState(ShapeOrientation.NORTH_UP));
		assertWhole(helper, a, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE, "raffinerie A");
		assertWhole(helper, b, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE, "raffinerie B");
		BlockPos backPortA = footprint().cell(a, ShapeOrientation.NORTH_UP, footprint().part(0, 0, 1));
		BlockPos frontPortB = footprint().cell(b, ShapeOrientation.NORTH_UP, footprint().part(1, 0, 0));
		helper.assertValueEqual(frontPortB, backPortA.south(), "ports face à face");
		helper.succeedWhen(() -> {
			StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(a));
			helper.assertTrue(grid != null, "pas de grille");
			ConveyorNetwork network = grid.conveyorNetwork(helper.absolutePos(a));
			helper.assertTrue(network != null && network == grid.conveyorNetwork(helper.absolutePos(b)), "raffineries ports face à face hors d'un même réseau");
		});
	}

	// --- Fonctionnement -----------------------------------------------------------------------------------

	/**
	 * Raffinage par les ports : un cargo de cuivre brut posé sur la trémie (port du dessus), un cargo vide au bout d'un tube sur le
	 * port du bas de la façade, une batterie chargée contre le flanc ; tout le cuivre est raffiné, les lingots partent dans les cargos
	 * et la batterie se vide.
	 */
	@GameTest(maxTicks = 600)
	public void refiningThroughTheHopperUsesEnergy(GameTestHelper helper) {
		BlockPos main = mainFor(new BlockPos(2, 1, 2), ShapeOrientation.NORTH_UP);
		helper.setBlock(main, block().mainState(ShapeOrientation.NORTH_UP));
		BlockPos hopper = footprint().cell(main, ShapeOrientation.NORTH_UP, footprint().part(0, 3, 1));
		BlockPos front = footprint().cell(main, ShapeOrientation.NORTH_UP, footprint().part(1, 0, 0));
		BlockPos inputPos = hopper.above();
		BlockPos outputPos = front.north(2);
		helper.setBlock(inputPos, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(front.north(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(outputPos, ModBlocks.SMALL_CARGO_CONTAINER);
		BlockPos batteryPos = new BlockPos(1, 1, 2);
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(batteryPos, BatteryBlockEntity.class);
		battery.setStored(BlockDefinitions.BATTERY.capacityMWh());
		double before = battery.stored();
		CargoContainerBlockEntity input = helper.getBlockEntity(inputPos, CargoContainerBlockEntity.class);
		CargoContainerBlockEntity output = helper.getBlockEntity(outputPos, CargoContainerBlockEntity.class);
		input.setItem(0, new ItemStack(Items.RAW_COPPER, 4));
		helper.succeedWhen(() -> {
			MachineBlockEntity refinery = helper.getBlockEntity(main, MachineBlockEntity.class);
			helper.assertValueEqual(TopologyTests.count(input, Items.RAW_COPPER) + TopologyTests.count(refinery, Items.RAW_COPPER), 0, "cuivre brut restant");
			helper.assertValueEqual(TopologyTests.count(input, Items.COPPER_INGOT) + TopologyTests.count(output, Items.COPPER_INGOT), 4, "lingots livrés aux cargos");
			helper.assertTrue(battery.stored() < before, "énergie non consommée");
		});
	}

	/** Les 16 cases sont celles de la raffinerie et leur état {@code active} vaut {@code expected}. */
	static void assertActive(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, boolean expected, String what) {
		for (int part = 0; part < footprint().parts(); part++) {
			BlockPos cell = footprint().cell(main, orientation, part);
			BlockState state = helper.getBlockState(cell);
			helper.assertTrue(block().isCell(state, orientation, part), what + " : case " + part + " en " + cell.toShortString() + " = " + state);
			helper.assertValueEqual(state.getValue(RefineryBlock.ACTIVE), expected, what + " : four de la case " + part + " en " + cell.toShortString());
		}
	}

	/**
	 * État visible {@code active} (refonte M7) : au repos, les 16 cases sont éteintes ; du minerai sans énergie ne l'allume pas (prête,
	 * sans énergie) ; une batterie chargée contre le flanc, toute la tour s'allume et le reste tant qu'elle raffine, sans clignoter
	 * entre deux minerais (trois cuivres bruts d'affilée) ; le minerai épuisé, elle s'éteint au plus {@code ACTIVE_HOLD_TICKS} (plus
	 * le battement) après le dernier tick de raffinage. L'état de la case principale ne change que deux fois en tout : aucune écriture
	 * tant qu'il ne change pas.
	 */
	@GameTest(maxTicks = 400)
	public void activeOnlyWhileRefining(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		helper.setBlock(main, block().mainState(orientation));
		MachineBlockEntity refinery = helper.getBlockEntity(main, MachineBlockEntity.class);
		int input = MachineLayout.REFINERY.refineInput();
		BlockPos batteryPos = new BlockPos(1, 1, 2);
		int[] changes = {0};
		boolean[] shown = {false};
		helper.onEachTick(() -> {
			BlockState state = helper.getBlockState(main);
			if (state.getBlock() == block() && state.getValue(RefineryBlock.ACTIVE) != shown[0]) {
				shown[0] = !shown[0];
				changes[0]++;
			}
		});
		helper.startSequence()
			.thenExecuteAfter(20, () -> {
				assertActive(helper, main, orientation, false, "au repos");
				refinery.setItem(input, new ItemStack(Items.RAW_COPPER, 3));
			})
			.thenExecuteAfter(30, () -> {
				helper.assertValueEqual(TopologyTests.count(refinery, Items.RAW_COPPER), 3, "sans énergie : rien n'est raffiné");
				assertActive(helper, main, orientation, false, "minerai sans énergie");
				helper.setBlock(batteryPos, ModBlocks.BATTERY);
				BatteryBlockEntity battery = helper.getBlockEntity(batteryPos, BatteryBlockEntity.class);
				battery.setStored(battery.capacity());
			})
			.thenWaitUntil(() -> assertActive(helper, main, orientation, true, "en raffinage"))
			.thenExecuteFor(60, () -> {
				if (TopologyTests.count(refinery, Items.RAW_COPPER) > 0) {
					assertActive(helper, main, orientation, true, "en raffinage, entre deux minerais");
				}
			})
			.thenWaitUntil(() -> helper.assertValueEqual(TopologyTests.count(refinery, Items.RAW_COPPER), 0, "cuivre brut restant"))
			.thenExecute(() -> helper.assertValueEqual(TopologyTests.count(refinery, Items.COPPER_INGOT), 3, "lingots produits"))
			.thenWaitUntil(() -> assertActive(helper, main, orientation, false, "minerai épuisé"))
			.thenExecuteFor(30, () -> assertActive(helper, main, orientation, false, "minerai épuisé, ensuite"))
			.thenExecute(() -> helper.assertValueEqual(changes[0], 2, "changements de l'état de la case principale"))
			.thenSucceed();
	}

	/**
	 * Raffinerie relue allumée (état {@code active} vrai sur ses 16 cases, block entity neuve, comme au chargement d'un chunk) sans
	 * rien à raffiner : la lueur tient le temps de reprendre ({@code ACTIVE_HOLD_TICKS}), puis l'état est recalculé et toute la tour
	 * s'éteint.
	 */
	@GameTest(maxTicks = 100)
	public void reloadedActiveRefineryIsRecomputed(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.EAST_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		helper.setBlock(main, block().mainState(orientation).setValue(RefineryBlock.ACTIVE, true));
		assertActive(helper, main, orientation, true, "posée allumée");
		helper.startSequence()
			.thenExecuteAfter(5, () -> assertActive(helper, main, orientation, true, "relue : lueur gardée le temps de reprendre"))
			.thenExecuteAfter(MachineBlockEntity.ACTIVE_HOLD_TICKS + 10, () -> assertActive(helper, main, orientation, false,
				"rien à raffiner : recalculée, éteinte"))
			.thenSucceed();
	}

	/** Une seule entrée au terminal pour les 16 cases ; masse totale de 16 t comptée une fois. */
	@GameTest(maxTicks = 40)
	public void oneTerminalEntryAndTotalMass(GameTestHelper helper) {
		BlockPos main = mainFor(new BlockPos(3, 1, 3), ShapeOrientation.SOUTH_UP);
		helper.setBlock(main, block().mainState(ShapeOrientation.SOUTH_UP));
		GridContext context = ConstructionTests.context(helper, main);
		long entries = ConstructView.snapshot(context, null, null).entries().stream().filter(entry -> entry.block() == block()).count();
		helper.assertValueEqual(entries, 1L, "raffineries au terminal");
		double mass = 0.0;
		for (int part = 0; part < footprint().parts(); part++) {
			mass += BlockMass.of(helper.getBlockState(footprint().cell(main, ShapeOrientation.SOUTH_UP, part)));
		}
		helper.assertTrue(Math.abs(mass - 16.0 * ShipSettings.defaultBlockMass) < 1.0e-9, "masse totale : " + mass);
		helper.succeed();
	}

	/** À bord, puis désassemblage tourné (lacet et basculement) : les 16 cases reviennent, orientation composée, contenu gardé. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void turnedDisassemblyKeepsAllCells(GameTestHelper helper) {
		for (int x = 2; x <= 3; x++) {
			for (int z = 2; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 2, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos main = mainFor(new BlockPos(2, 3, 2), ShapeOrientation.NORTH_UP);
		helper.setBlock(main, block().mainState(ShapeOrientation.NORTH_UP));
		helper.getBlockEntity(main, MachineBlockEntity.class).setItem(MachineLayout.REFINERY.refineInput(), new ItemStack(Items.RAW_COPPER, 9));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 2, 2)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = PressureTests.local(helper, ship, main);
		for (int part = 0; part < footprint().parts(); part++) {
			helper.assertTrue(block().isCell(ship.getBlockState(footprint().cell(local, ShapeOrientation.NORTH_UP, part)), ShapeOrientation.NORTH_UP, part),
				"case " + part + " à bord");
		}
		Quaterniond turn = new Quaterniond().rotationY(-Math.PI / 2.0).rotateZ(Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), turn);
		AxisRotation rotation = AxisRotation.nearest(turn);
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
		ShapeOrientation turned = ShapeOrientation.NORTH_UP.then(rotation);
		BlockPos found = findMain(helper);
		helper.assertTrue(found != null, "raffinerie absente après le désassemblage");
		assertWhole(helper, found, turned, BuildStage.COMPLETE, "après le désassemblage tourné");
		helper.assertValueEqual(helper.getBlockEntity(found, MachineBlockEntity.class).getItem(MachineLayout.REFINERY.refineInput()).getCount(), 9,
			"contenu gardé");
		helper.succeed();
	}

	/**
	 * Soudeuse de vaisseau et projection : soudeuse W orientée vers l'est (sphère de rayon 1,5 centrée 2 blocs devant), raffinerie
	 * projetée dont la case du sommet (0,3,0) tombe au centre de la sphère et dont la case principale (0,1,0), deux blocs plus bas,
	 * reste hors de la sphère ; appuyée par un bloc sous une case du pied : la soudeuse pose les 16 cases pour une seule unité.
	 */
	@GameTest(maxTicks = 200)
	public void shipWelderPlacesAProjectedRefinerySeenThroughASecondaryCell(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos welderPos = new BlockPos(1, 4, 2);
		BlockPos top = welderPos.east(2);
		BlockPos main = mainWithCellAt(top, orientation, 0, 3, 0);
		helper.assertValueEqual(main, top.below(2), "case principale deux blocs sous le sommet");
		BlockPos projectorPos = new BlockPos(6, 1, 6);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		put(storage, main.subtract(projectorPos), orientation);
		var plan = com.spacecraft.blueprint.BlueprintData.capture(java.util.UUID.randomUUID(), "Raffinerie", java.util.UUID.randomUUID(), "Testeur",
			System.currentTimeMillis(), storage, state -> state.is(ModBlocks.PROJECTOR));
		// Appui : un bloc d'armure sous la case (1,0,1) du pied (la case principale ne touche rien).
		helper.setBlock(footprint().cell(main, orientation, footprint().part(1, 0, 1)).below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		// Projecteur alimenté.
		helper.setBlock(projectorPos.west(), ModBlocks.BATTERY);
		BatteryBlockEntity projectorBattery = helper.getBlockEntity(projectorPos.west(), BatteryBlockEntity.class);
		projectorBattery.setStored(projectorBattery.capacity());
		helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		helper.getBlockEntity(projectorPos, com.spacecraft.blueprint.ProjectorBlockEntity.class).setPlan(plan);
		// Soudeuse vers l'est, alimentée, une plaque d'acier dans un cargo dessous.
		helper.setBlock(welderPos.west(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(welderPos.west(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(welderPos.below(), ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(welderPos.below(), CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
		helper.setBlock(welderPos, ModBlocks.SHIP_WELDER.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		var welder = helper.getBlockEntity(welderPos, com.spacecraft.tools.ShipToolBlockEntity.class);
		welder.setPlacer(ShipToolGameTests.TOOL_OWNER);
		welder.setContinuous(true);
		helper.succeedWhen(() -> {
			assertWhole(helper, main, orientation, BuildStage.FRAME, "raffinerie soudée depuis la projection");
			helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 0, "une unité prise");
		});
	}

	/**
	 * Ancienne sauvegarde (raffinerie d'une case : {@code facing}, ni {@code part} ni {@code orientation}), par le vrai chemin de
	 * chargement : le stockage d'un vaisseau (une armure, la raffinerie et sa block entity) est encodé, la palette réécrite comme
	 * l'aurait écrite le mod d'avant, puis relu par {@link ShipBlockStorage#decode} (aucun {@code onPlace}). L'état se relit en case
	 * principale {@code NORTH_UP}, seule (les 15 autres cases ne sont pas inventées), sans plantage ; à bord, la block entity garde son
	 * minerai ; meulée, la case rend la liste de construction une fois et le minerai à l'unité.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldRefinerySaveLoadsWithoutCrash(GameTestHelper helper) {
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		BlockPos local = new BlockPos(0, 1, 0);
		BlockState placeholder = block().mainState(ShapeOrientation.EAST_UP);
		ShipBlockStorage source = new ShipBlockStorage();
		source.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		source.setBlockState(local, placeholder);
		MachineBlockEntity machine = new MachineBlockEntity(com.spacecraft.content.blockentity.MachineKind.REFINERY, local, placeholder);
		machine.setItem(MachineLayout.REFINERY.refineInput(), new ItemStack(Items.RAW_GOLD, 6));
		source.setBlockEntityData(local, machine.saveWithFullMetadata(registries));
		net.minecraft.nbt.Tag saved = ShipBlockStorage.CODEC.encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, source).getOrThrow();
		helper.assertValueEqual(oldPalette(saved), 1, "entrée de palette de la raffinerie réécrite");
		ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
		helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
		ShipBlockStorage storage = result.storage();
		BlockState read = storage.getBlockState(local.getX(), local.getY(), local.getZ());
		helper.assertTrue(read.getBlock() == block() && block().isMain(read), "état relu : " + read);
		helper.assertValueEqual(FootprintBlock.orientation(read), ShapeOrientation.NORTH_UP, "orientation par défaut");
		helper.assertValueEqual(BuildStage.of(read), BuildStage.COMPLETE, "palier relu");
		helper.assertValueEqual(storage.blockCount(), 2, "case principale seule (avec l'armure)");

		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			BlockEntity hosted = ship.blockEntityHost().get(local);
			helper.assertTrue(hosted instanceof MachineBlockEntity refinery && refinery.getItem(MachineLayout.REFINERY.refineInput()).getCount() == 6,
				"block entity à bord : " + hosted);
			int cells = 0;
			for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-2, -2, -2), new BlockPos(3, 5, 3))) {
				cells += ship.getBlockState(pos).is(block()) ? 1 : 0;
			}
			helper.assertValueEqual(cells, 1, "cases de raffinerie à bord");
			ConstructionTests.grind(ship.gridContext(), local, new PlayerComponentSource(player), player, 20_000);
			helper.assertTrue(ship.getBlockState(local).isAir(), "case principale meulée");
			for (Map.Entry<Item, Integer> entry : ConstructionTests.listOf(block()).entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), entry.getValue(), "rendu une fois : " + entry.getKey());
			}
			helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper).inflate(8.0), Items.RAW_GOLD) + ConstructionTests.count(player, Items.RAW_GOLD),
				6, "minerai retrouvé");
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Réécrit, dans le NBT d'un stockage, l'entrée de palette de la raffinerie comme le mod d'avant (bloc d'une case :
	 * {@code facing}, {@code build_stage}) ; renvoie le nombre d'entrées réécrites.
	 */
	private static int oldPalette(net.minecraft.nbt.Tag tag) {
		int rewritten = 0;
		if (tag instanceof CompoundTag compound) {
			if ("spacecraft:refinery".equals(compound.getStringOr("Name", "")) && compound.get("Properties") != null) {
				CompoundTag properties = new CompoundTag();
				properties.putString("facing", "south");
				properties.putString("build_stage", "complete");
				compound.put("Properties", properties);
				return 1;
			}
			for (String key : compound.keySet()) {
				rewritten += oldPalette(compound.get(key));
			}
		} else if (tag instanceof net.minecraft.nbt.ListTag list) {
			for (net.minecraft.nbt.Tag element : list) {
				rewritten += oldPalette(element);
			}
		}
		return rewritten;
	}

	// --- Chocs (relecture : une seule cellule de propagation pour tout le bloc) ----------------------------------------

	/** Énergie (J) d'un impact de {@code impulse} N·s à 10 m/s (vitesse sûre 5 m/s) : 3,75 × impulsion. */
	private static double impactEnergy(double impulse) {
		return com.spacecraft.grid.construction.GridDamage.dissipatedEnergy(impulse, 10.0, com.spacecraft.grid.construction.ConstructionSettings.impactSafeSpeed);
	}

	/** Un choc de vaisseau sur chacune des cases données (bloc local, face {@code face} : celle que touche l'obstacle). */
	private static List<com.spacecraft.ship.collision.ShipImpact> impacts(ShipEntity ship, List<BlockPos> locals, Direction face, double impulse) {
		List<com.spacecraft.ship.collision.ShipImpact> impacts = new ArrayList<>();
		Vec3 normal = new Vec3(-face.getStepX(), -face.getStepY(), -face.getStepZ());
		for (BlockPos cell : locals) {
			Vec3 local = Vec3.atCenterOf(cell).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
			impacts.add(new com.spacecraft.ship.collision.ShipImpact(local, ship.getTransform().toWorld(local), ship.getTransform().toWorldDir(normal),
				impulse, 10.0));
		}
		return impacts;
	}

	/**
	 * Relecture, point 1 : raffinerie {@code NORTH_UP} sur le flanc est d'un vaisseau (une colonne d'armure légère contre son flanc
	 * ouest), heurtée par l'est : les 8 graines tombent sur la colonne x = 1 du modèle, toutes des cases secondaires. Toute la tour
	 * encaisse sur son intégrité commune (une seule entrée, sur la case principale, −ΣE/Q) et rien ne traverse vers l'armure derrière.
	 * (Avant le correctif, les cases secondaires transmettaient sans rien absorber : seule (0,1,0) encaissait, l'armure était abîmée.)
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void crashOnTheFlankIsAbsorbedByTheWholeTower(GameTestHelper helper) {
		BlockPos main = mainFor(new BlockPos(3, 1, 2), ShapeOrientation.NORTH_UP);
		helper.setBlock(main, block().mainState(ShapeOrientation.NORTH_UP));
		List<BlockPos> armor = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(2, 1, 2), new BlockPos(2, 4, 3))) {
			helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
			armor.add(pos.immutable());
		}
		List<BlockPos> east = new ArrayList<>();
		for (int y = 0; y < 4; y++) {
			for (int z = 0; z < 2; z++) {
				east.add(footprint().cell(main, ShapeOrientation.NORTH_UP, footprint().part(1, y, z)));
			}
		}
		crashAndCheck(helper, main, armor, east, Direction.EAST, "flanc est");
	}

	/** Relecture, point 1, choc par le sommet : la tour posée sur un pont d'armure encaisse, le pont n'est pas touché. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void crashOnTheTopIsAbsorbedByTheWholeTower(GameTestHelper helper) {
		BlockPos main = mainFor(new BlockPos(3, 2, 2), ShapeOrientation.NORTH_UP);
		helper.setBlock(main, block().mainState(ShapeOrientation.NORTH_UP));
		List<BlockPos> deck = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(3, 1, 2), new BlockPos(4, 1, 3))) {
			helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
			deck.add(pos.immutable());
		}
		List<BlockPos> top = new ArrayList<>();
		for (int x = 0; x < 2; x++) {
			for (int z = 0; z < 2; z++) {
				top.add(footprint().cell(main, ShapeOrientation.NORTH_UP, footprint().part(x, 3, z)));
			}
		}
		crashAndCheck(helper, main, deck, top, Direction.UP, "sommet");
	}

	private static void crashAndCheck(GameTestHelper helper, BlockPos main, List<BlockPos> behind, List<BlockPos> hit, Direction face, String what) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(behind.getFirst()));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos localMain = PressureTests.local(helper, ship, main);
		List<BlockPos> localHit = hit.stream().map(pos -> PressureTests.local(helper, ship, pos)).toList();
		List<BlockPos> localBehind = behind.stream().map(pos -> PressureTests.local(helper, ship, pos)).toList();
		for (BlockPos cell : localHit) {
			helper.assertTrue(!cell.equals(localMain) && ship.getBlockState(cell).is(block()), what + " : case secondaire visée en " + cell);
		}
		double impulse = 40_000.0;
		double energy = impactEnergy(impulse) * localHit.size();
		double perPoint = com.spacecraft.grid.construction.GridDamage.energyPerPoint(ship.getBlockState(localMain), ConstructionDefinitions.get(block()));
		float max = ConstructionDefinitions.get(block()).maxIntegrity();
		helper.assertTrue(energy / perPoint < max * 0.6, what + " : choc trop fort pour le scénario (" + energy / perPoint + " points)");
		com.spacecraft.grid.construction.GridDamage.applyImpacts(helper.getLevel(), ship, impacts(ship, localHit, face, impulse));
		helper.succeedWhen(() -> {
			helper.assertTrue(!com.spacecraft.grid.construction.GridDamage.hasPendingCrash(ship), what + " : propagation en cours");
			var state = ship.getConstructionState(localMain);
			helper.assertTrue(state != null, what + " : aucune entrée sur la case principale");
			helper.assertTrue(Math.abs(state.integrity() - (max - energy / perPoint)) < 1.0, what + " : intégrité " + state.integrity() + ", attendu "
				+ (max - energy / perPoint));
			for (BlockPos cell : localBehind) {
				helper.assertTrue(ship.getConstructionState(cell) == null && ship.getBlockState(cell).is(ModBlocks.LIGHT_ARMOR_BLOCK),
					what + " : armure touchée derrière la tour en " + cell);
			}
			helper.assertValueEqual(ship.getStorage().constructionCount(), 1, what + " : entrées de dégâts");
			ship.discard();
		});
	}

	/**
	 * Relecture, point 2 : une raffinerie de station (monde) heurtée de face par un vaisseau sur ses 8 cases avant ; la part « monde »
	 * de chaque contact s'additionne sur l'entrée de la case principale (8 parts, et non la plus forte seule).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void stationRefineryTakesTheSumOfItsCells(GameTestHelper helper) {
		BlockPos main = mainFor(new BlockPos(3, 1, 3), ShapeOrientation.NORTH_UP);
		helper.setBlock(main, block().mainState(ShapeOrientation.NORTH_UP));
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(3, 1, 1), new BlockPos(4, 4, 1))) {
			helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ship.setOwner(java.util.UUID.randomUUID(), "station-crasher");
		double impulse = 40_000.0;
		List<com.spacecraft.ship.collision.ShipImpact> impacts = new ArrayList<>();
		for (int y = 0; y < 4; y++) {
			for (int x = 0; x < 2; x++) {
				BlockPos cell = footprint().cell(main, ShapeOrientation.NORTH_UP, footprint().part(x, y, 0));
				Vec3 world = Vec3.atCenterOf(helper.absolutePos(cell)).add(0.0, 0.0, -0.5);
				Vec3 shipFace = Vec3.atCenterOf(helper.absolutePos(cell.north(2))).add(0.0, 0.0, 0.5);
				impacts.add(new com.spacecraft.ship.collision.ShipImpact(ship.getTransform().toLocal(shipFace), world, new Vec3(0.0, 0.0, -1.0), impulse, 10.0));
			}
		}
		com.spacecraft.grid.construction.GridDamage.applyImpacts(helper.getLevel(), ship, impacts);
		double perPoint = com.spacecraft.grid.construction.GridDamage.energyPerPoint(helper.getBlockState(main), ConstructionDefinitions.get(block()));
		double expected = 8 * impactEnergy(impulse) * com.spacecraft.grid.construction.ConstructionSettings.worldBlockShare / perPoint;
		var state = ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main));
		float max = ConstructionDefinitions.get(block()).maxIntegrity();
		helper.assertTrue(state != null && Math.abs(max - state.integrity() - expected) < 0.5,
			"points de la station : " + (state == null ? "aucun" : max - state.integrity()) + ", attendu " + expected + " (8 cases)");
		for (int part = 0; part < footprint().parts(); part++) {
			BlockPos cell = footprint().cell(main, ShapeOrientation.NORTH_UP, part);
			helper.assertTrue(cell.equals(main) || ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(cell)) == null, "entrée sur la case " + part);
		}
		ship.discard();
		helper.succeed();
	}

	/**
	 * Relecture, point 2 : résistance au choc par point. Un bloc à empreinte prend la densité d'une case (masse / nombre de cases) :
	 * la raffinerie revient à la résistance 1 (1 t par case, 1,45 kg par point) ; et aucun bloc fonctionnel (à block entity) ne
	 * résiste plus par point que l'armure lourde (dans SE, les machines sont plus fragiles que l'armure : plafond
	 * {@code functionalMaxResistance}, qui ramène le kit de survie, la batterie, le panneau solaire, le petit cargo et la salle médicale
	 * de 2,4–3 à 2).
	 */
	@GameTest(maxTicks = 5)
	public void functionalBlocksResistNoMoreThanHeavyArmor(GameTestHelper helper) {
		BlockState heavy = ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState();
		double heavyPerPoint = com.spacecraft.grid.construction.GridDamage.energyPerPoint(heavy, ConstructionDefinitions.get(heavy));
		BlockState refinery = block().defaultBlockState();
		helper.assertValueEqual(com.spacecraft.grid.construction.GridDamage.energyPerPoint(refinery, ConstructionDefinitions.get(refinery)),
			com.spacecraft.grid.construction.ConstructionSettings.impactEnergyPerPoint, "raffinerie : résistance 1");
		List<String> above = new ArrayList<>();
		for (net.minecraft.world.level.block.Block candidate : BuiltInRegistries.BLOCK) {
			if (!BuiltInRegistries.BLOCK.getKey(candidate).getNamespace().equals(com.spacecraft.SpaceCraft.MOD_ID)
				|| !(candidate instanceof net.minecraft.world.level.block.EntityBlock) || !ConstructionDefinitions.isDeclared(candidate)) {
				continue;
			}
			BlockState state = candidate.defaultBlockState();
			double perPoint = com.spacecraft.grid.construction.GridDamage.energyPerPoint(state, ConstructionDefinitions.get(state));
			if (perPoint > heavyPerPoint + 1.0e-9) {
				above.add(BuiltInRegistries.BLOCK.getKey(candidate) + " " + perPoint);
			}
		}
		helper.assertTrue(above.isEmpty(), "blocs fonctionnels plus résistants par point que l'armure lourde (" + heavyPerPoint + " J) : " + above);
		double q = com.spacecraft.grid.construction.ConstructionSettings.impactEnergyPerPoint;
		double cap = com.spacecraft.grid.construction.ConstructionSettings.functionalMaxResistance;
		// Les blocs fonctionnels légers en points (1 t par défaut) sont ramenés au plafond, 2 × Q.
		for (net.minecraft.world.level.block.Block capped : List.of(ModBlocks.SURVIVAL_KIT, ModBlocks.BATTERY, ModBlocks.SOLAR_PANEL,
			ModBlocks.SMALL_CARGO_CONTAINER, ModBlocks.MEDICAL_ROOM)) {
			BlockState state = capped.defaultBlockState();
			helper.assertValueEqual(com.spacecraft.grid.construction.GridDamage.energyPerPoint(state, ConstructionDefinitions.get(state)), cap * q,
				BuiltInRegistries.BLOCK.getKey(capped) + " : plafond des blocs fonctionnels");
		}
		// Un bloc sans block entity garde sa résistance par densité ; le plafond vaut celle de l'armure lourde.
		double heavyDensity = BlockMass.of(heavy) / ConstructionDefinitions.get(heavy).maxIntegrity();
		double heavyResistance = Math.clamp(heavyDensity / com.spacecraft.grid.construction.ConstructionSettings.impactReferenceDensity, 1.0,
			com.spacecraft.grid.construction.ConstructionSettings.impactMaxResistance);
		helper.assertValueEqual(heavyPerPoint, heavyResistance * q, "armure lourde : résistance par densité");
		helper.assertValueEqual(cap, heavyResistance, "plafond des blocs fonctionnels = résistance de l'armure lourde");
		helper.succeed();
	}

}
