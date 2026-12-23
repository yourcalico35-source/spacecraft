package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.machine.MultiCellMachineBlock;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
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
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Assembleur à empreinte (MULTICELL_DESIGN, étape 8, fiche 01) : 1×1×2 couché, tête (case principale, (0,0,0)) vers le joueur ;
 * pose à l'outil et par l'objet, menu depuis l'une ou l'autre case, production alimentée par un conteneur sur le port du dos et
 * énergie consommée, une seule entrée au terminal, masse totale, désassemblage tourné, convoyeurs aux seuls quatre ports dessinés
 * (trois orientations dont une basculée ; deux assembleurs ports face à face forment un réseau), ancienne sauvegarde (avec
 * {@code facing}, sans {@code part}) relue sans plantage.
 */
public class AssemblerMultiCellGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	static MultiCellMachineBlock block() {
		return (MultiCellMachineBlock) ModBlocks.ASSEMBLER;
	}

	static Footprint footprint() {
		return block().spec().footprint();
	}

	/** Les deux cases sont là, à leur place, au palier donné ; block entity sur la seule tête. */
	static void assertWhole(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, BuildStage stage, String what) {
		for (int part = 0; part < 2; part++) {
			BlockPos cell = footprint().cell(main, orientation, part);
			BlockState state = helper.getBlockState(cell);
			helper.assertTrue(block().isCell(state, orientation, part), what + " : case " + part + " en " + cell.toShortString() + " = " + state);
			helper.assertValueEqual(BuildStage.of(state), stage, what + " : palier de la case " + part);
			helper.assertValueEqual(helper.getLevel().getBlockEntity(helper.absolutePos(cell)) instanceof MachineBlockEntity, part == 0,
				what + " : block entity de la case " + part);
		}
	}

	private static void floor(GameTestHelper helper) {
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
	}

	/**
	 * Outil (survie) puis objet de bloc : joueur au sud qui regarde le nord, l'assembleur se pose tête vers lui sur la case visée, la
	 * cellule s'éloigne vers le nord ; les deux cases, une seule unité, entrée sur la tête.
	 */
	@GameTest(maxTicks = 40)
	public void toolAndItemPlaceBothCells(GameTestHelper helper) {
		floor(helper);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 7));
		try {
			player.setYRot(180.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block()), ConstructionSelectPayload.AUTO);
			var first = ConstructionDefinitions.get(block()).unit(0);
			ConstructionTests.give(player, first, 1);
			BlockPos clicked = new BlockPos(2, 0, 4);
			BlockPos absolute = helper.absolutePos(clicked);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false)));
			BlockPos head = clicked.above();
			assertWhole(helper, head, ShapeOrientation.SOUTH_UP, BuildStage.FRAME, "outil");
			helper.assertTrue(block().isCell(helper.getBlockState(head.north()), ShapeOrientation.SOUTH_UP, 1), "cellule au nord de la tête");
			helper.assertValueEqual(ConstructionTests.count(player, first), 0, "une unité");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(head)) != null, "entrée de la tête");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(head.north())) == null, "entrée de la cellule");
			helper.setBlock(head.north(), Blocks.AIR);
			helper.assertTrue(helper.getBlockState(head).isAir(), "tête restée après la casse de la cellule");

			// Objet de bloc (créatif) : même pose, bloc complet.
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block().asItem()));
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false)));
			assertWhole(helper, head, ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE, "objet de bloc");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Clic sur la tête ou sur la cellule : menu de l'assembleur (block entity de la tête). */
	@GameTest(maxTicks = 40)
	public void menuFromEitherCell(GameTestHelper helper) {
		BlockPos head = new BlockPos(3, 1, 3);
		helper.setBlock(head, block().mainState(ShapeOrientation.EAST_UP));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 1));
		try {
			for (int part = 1; part >= 0; part--) {
				player.closeContainer();
				BlockPos cell = footprint().cell(head, ShapeOrientation.EAST_UP, part);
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

	/**
	 * Production : un cargo de fer relié par un tube au port du dos (cellule), une batterie chargée sur la même grille ; une plaque
	 * d'acier en file sort de l'assembleur et la batterie se vide.
	 */
	@GameTest(maxTicks = 600)
	public void productionThroughTheBackPortUsesEnergy(GameTestHelper helper) {
		BlockPos head = new BlockPos(3, 1, 2);
		helper.setBlock(head, block().mainState(ShapeOrientation.NORTH_UP));
		BlockPos back = head.south();
		helper.setBlock(back.south(), ModBlocks.CONVEYOR_TUBE);
		BlockPos cargoPos = back.south(2);
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		BlockPos batteryPos = head.north();
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(batteryPos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		double before = battery.stored();
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(Items.IRON_INGOT, 30));
		MachineBlockEntity assembler = helper.getBlockEntity(head, MachineBlockEntity.class);
		ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> key = ResourceKey.create(Registries.RECIPE,
			Identifier.fromNamespaceAndPath("spacecraft", "assembling/steel_plate"));
		int index = new MachineRecipes.AssemblyIndex(false).indexOf(helper.getLevel(), key);
		helper.assertTrue(assembler.enqueue(index, 1), "plaque d'acier refusée dans la file");
		helper.succeedWhen(() -> {
			int plates = 0;
			for (int slot = 0; slot < assembler.getContainerSize(); slot++) {
				if (assembler.getItem(slot).is(ModItems.STEEL_PLATE)) {
					plates += assembler.getItem(slot).getCount();
				}
			}
			for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
				if (cargo.getItem(slot).is(ModItems.STEEL_PLATE)) {
					plates += cargo.getItem(slot).getCount();
				}
			}
			helper.assertTrue(plates >= 1, "aucune plaque produite");
			helper.assertTrue(battery.stored() < before, "énergie non consommée");
		});
	}

	/**
	 * Soudeuse de vaisseau et projection (relecture MULTICELL, point 1) : soudeuse W orientée vers l'est (sphère de rayon 1,5 centrée
	 * 2 blocs devant), assembleur projeté couché selon z, cellule en W + (1, 0, 1) dans la sphère et tête en W + (1, 0, 2) hors de la
	 * sphère, appuyé par un bloc sous sa cellule : la soudeuse le pose par sa tête (les deux cases), avec une seule unité.
	 */
	@GameTest(maxTicks = 200)
	public void shipWelderPlacesAProjectedBlockSeenThroughItsSecondaryCell(GameTestHelper helper) {
		BlockPos welderPos = new BlockPos(1, 2, 2);
		BlockPos cellPos = welderPos.offset(1, 0, 1);
		BlockPos headPos = welderPos.offset(1, 0, 2);
		BlockPos projectorPos = new BlockPos(5, 1, 6);
		var storage = new com.spacecraft.ship.storage.ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.NORTH));
		BlockState head = block().mainState(ShapeOrientation.SOUTH_UP);
		storage.setBlockState(headPos.subtract(projectorPos), head);
		storage.setBlockState(cellPos.subtract(projectorPos), block().cellState(head, 1));
		helper.assertValueEqual(footprint().cell(headPos, ShapeOrientation.SOUTH_UP, 1), cellPos, "cellule au nord de la tête");
		var plan = com.spacecraft.blueprint.BlueprintData.capture(java.util.UUID.randomUUID(), "Assembleur", java.util.UUID.randomUUID(), "Testeur",
			System.currentTimeMillis(), storage, state -> state.is(ModBlocks.PROJECTOR));
		// Appui : un bloc d'armure sous la cellule (la tête ne touche rien).
		helper.setBlock(cellPos.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		// Projecteur alimenté.
		helper.setBlock(projectorPos.east(), ModBlocks.BATTERY);
		BatteryBlockEntity projectorBattery = helper.getBlockEntity(projectorPos.east(), BatteryBlockEntity.class);
		projectorBattery.setStored(projectorBattery.capacity());
		helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.NORTH));
		helper.getBlockEntity(projectorPos, com.spacecraft.blueprint.ProjectorBlockEntity.class).setPlan(plan);
		// Soudeuse vers l'est, alimentée, plaques d'acier dans un cargo dessous.
		helper.setBlock(welderPos.west(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(welderPos.west(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(welderPos.below(), ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(welderPos.below(), CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
		helper.setBlock(welderPos, ModBlocks.SHIP_WELDER.defaultBlockState().setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.EAST));
		var welder = helper.getBlockEntity(welderPos, com.spacecraft.tools.ShipToolBlockEntity.class);
		welder.setPlacer(ShipToolGameTests.TOOL_OWNER);
		welder.setContinuous(true);
		helper.succeedWhen(() -> {
			BlockState placedHead = helper.getBlockState(headPos);
			helper.assertTrue(block().isCell(placedHead, ShapeOrientation.SOUTH_UP, 0), "tête non posée : " + placedHead);
			helper.assertTrue(block().isCell(helper.getBlockState(cellPos), ShapeOrientation.SOUTH_UP, 1), "cellule non posée");
			helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 0, "une unité prise");
		});
	}

	/**
	 * Objet de bloc porteur de données posé contre un mur (case visée = cellule, relecture MULTICELL, point 4) : les données de block
	 * entity de l'objet vont à la tête, et des propriétés d'état ({@code orientation}, {@code part}) imposées par l'objet gardent
	 * l'empreinte cohérente.
	 */
	@GameTest(maxTicks = 40)
	public void itemDataReachesTheMainCellWhenPlacedBySecondaryCell(GameTestHelper helper) {
		BlockPos wall = new BlockPos(3, 1, 1);
		helper.setBlock(wall, Blocks.STONE);
		helper.setBlock(new BlockPos(1, 1, 6), ModBlocks.ASSEMBLER);
		MachineBlockEntity source = helper.getBlockEntity(new BlockPos(1, 1, 6), MachineBlockEntity.class);
		helper.assertTrue(source.enqueue(0, 4), "file refusée");
		ItemStack stack = new ItemStack(block().asItem());
		stack.set(net.minecraft.core.component.DataComponents.BLOCK_ENTITY_DATA, net.minecraft.world.item.component.TypedEntityData.<net.minecraft.world.level.block.entity.BlockEntityType<?>>of(
			com.spacecraft.registry.ModBlockEntities.ASSEMBLER, source.saveWithoutMetadata(helper.getLevel().registryAccess())));
		ServerPlayer player = ConstructionTests.player(helper, net.minecraft.world.level.GameType.CREATIVE, new BlockPos(3, 1, 5));
		try {
			player.setYRot(180.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, stack);
			BlockPos absoluteWall = helper.absolutePos(wall);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absoluteWall).add(0.0, 0.0, 0.5), Direction.SOUTH, absoluteWall, false)));
			BlockPos cell = wall.south();
			BlockPos head = cell.south();
			assertWhole(helper, head, ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE, "contre le mur");
			helper.assertValueEqual(helper.getBlockEntity(head, MachineBlockEntity.class).queueLength(), 1, "données de l'objet sur la tête");
			// Propriétés d'état imposées par l'objet : orientation et case posée suivies, empreinte cohérente.
			helper.setBlock(head, Blocks.AIR);
			ItemStack forced = new ItemStack(block().asItem());
			forced.set(net.minecraft.core.component.DataComponents.BLOCK_STATE, net.minecraft.world.item.component.BlockItemStateProperties.EMPTY
				.with(FootprintBlock.ORIENTATION, ShapeOrientation.EAST_UP));
			player.setItemInHand(InteractionHand.MAIN_HAND, forced);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absoluteWall).add(0.0, 0.0, 0.5), Direction.SOUTH, absoluteWall, false)));
			BlockState placed = helper.getBlockState(cell);
			helper.assertTrue(placed.is(ModBlocks.ASSEMBLER) && FootprintBlock.orientation(placed) == ShapeOrientation.EAST_UP, "orientation imposée : " + placed);
			BlockPos main = block().mainCell(placed, cell);
			assertWhole(helper, main, ShapeOrientation.EAST_UP, BuildStage.COMPLETE, "orientation imposée par l'objet");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Une seule entrée au terminal pour les deux cases ; masse totale comptée une fois. */
	@GameTest(maxTicks = 40)
	public void oneTerminalEntryAndTotalMass(GameTestHelper helper) {
		BlockPos head = new BlockPos(3, 1, 3);
		helper.setBlock(head, block().mainState(ShapeOrientation.WEST_UP));
		GridContext context = ConstructionTests.context(helper, head);
		long entries = ConstructView.snapshot(context, null, null).entries().stream().filter(entry -> entry.block() == block()).count();
		helper.assertValueEqual(entries, 1L, "assembleurs au terminal");
		double mass = 0.0;
		for (int part = 0; part < 2; part++) {
			mass += BlockMass.of(helper.getBlockState(footprint().cell(head, ShapeOrientation.WEST_UP, part)));
		}
		helper.assertTrue(Math.abs(mass - 2.0 * ShipSettings.defaultBlockMass) < 1.0e-9, "masse totale : " + mass);
		helper.succeed();
	}

	/** À bord, puis désassemblage tourné (lacet et basculement) : les deux cases reviennent, orientation composée. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void turnedDisassemblyKeepsBothCells(GameTestHelper helper) {
		// Pont surélevé : couché sur le flanc, le vaisseau doit trouver sa place sans toucher le sol.
		for (int x = 2; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 3, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos head = new BlockPos(3, 4, 2);
		helper.setBlock(head, block().mainState(ShapeOrientation.NORTH_UP));
		helper.getBlockEntity(head, MachineBlockEntity.class).setItem(0, new ItemStack(Items.IRON_INGOT, 9));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 3, 2)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = PressureTests.local(helper, ship, head);
		helper.assertTrue(block().isCell(ship.getBlockState(local), ShapeOrientation.NORTH_UP, 0), "tête à bord");
		helper.assertTrue(block().isCell(ship.getBlockState(local.south()), ShapeOrientation.NORTH_UP, 1), "cellule à bord");
		Quaterniond turn = new Quaterniond().rotationY(-Math.PI / 2.0).rotateZ(Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), turn);
		AxisRotation rotation = AxisRotation.nearest(turn);
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
		ShapeOrientation turned = ShapeOrientation.NORTH_UP.then(rotation);
		BlockPos found = null;
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(pos);
			if (state.getBlock() == block() && block().isMain(state)) {
				found = pos.immutable();
			}
		}
		helper.assertTrue(found != null, "assembleur absent après le désassemblage");
		assertWhole(helper, found, turned, BuildStage.COMPLETE, "après le désassemblage tourné");
		helper.assertValueEqual(helper.getBlockEntity(found, MachineBlockEntity.class).getItem(0).getCount(), 9, "contenu gardé");
		helper.succeed();
	}

	/**
	 * Convoyeurs aux seuls ports dessinés (flancs et dessous de la tête, dos de la cellule) : un tube contre chaque face de
	 * l'enveloppe, dans trois orientations dont une basculée ; un bras exactement vers chacun des quatre ports.
	 */
	@GameTest(maxTicks = 40)
	public void onlyDrawnPortsConnect(GameTestHelper helper) {
		BlockPos head = new BlockPos(3, 3, 3);
		for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.UP_SOUTH}) {
			helper.setBlock(head, block().mainState(orientation));
			List<BlockPos> tubes = new ArrayList<>();
			List<Boolean> ports = new ArrayList<>();
			for (int part = 0; part < 2; part++) {
				BlockPos cell = footprint().cell(head, orientation, part);
				for (Direction modelFace : Direction.values()) {
					if (footprint().onEnvelope(part, modelFace)) {
						BlockPos tube = cell.relative(orientation.rotation().apply(modelFace));
						helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE);
						tubes.add(tube);
						ports.add(block().spec().hasPort(part, modelFace));
					}
				}
			}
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
			helper.setBlock(head, Blocks.AIR);
		}
		helper.succeed();
	}

	/** Deux assembleurs côte à côte, ports des flancs de tête face à face : un seul réseau de convoyeurs. */
	@GameTest(maxTicks = 100)
	public void facingPortsFormOneNetwork(GameTestHelper helper) {
		BlockPos a = new BlockPos(2, 1, 2);
		BlockPos b = a.east();
		helper.setBlock(a, block().mainState(ShapeOrientation.NORTH_UP));
		helper.setBlock(b, block().mainState(ShapeOrientation.NORTH_UP));
		helper.succeedWhen(() -> {
			StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(a));
			helper.assertTrue(grid != null, "pas de grille");
			ConveyorNetwork network = grid.conveyorNetwork(helper.absolutePos(a));
			helper.assertTrue(network != null && network == grid.conveyorNetwork(helper.absolutePos(b)), "assembleurs côte à côte hors d'un même réseau");
			helper.assertTrue(grid.conveyorNetwork(helper.absolutePos(a.south())) == network, "cellule hors du réseau de sa tête");
		});
	}

	/**
	 * Ancienne sauvegarde (assembleur d'une case : {@code facing}, ni {@code part} ni {@code orientation}) : l'état se relit (case
	 * principale par défaut), la block entity se recharge avec sa file, et le bloc posé dans le monde retrouve sa cellule.
	 */
	@GameTest(maxTicks = 40)
	public void oldAssemblerSaveLoadsWithoutCrash(GameTestHelper helper) {
		CompoundTag old = new CompoundTag();
		old.putString("Name", "spacecraft:assembler");
		CompoundTag properties = new CompoundTag();
		properties.putString("facing", "south");
		properties.putString("build_stage", "complete");
		old.put("Properties", properties);
		BlockState read = NbtUtils.readBlockState(BuiltInRegistries.BLOCK, old);
		helper.assertTrue(read.getBlock() == block() && block().isMain(read), "état relu : " + read);
		helper.assertValueEqual(FootprintBlock.orientation(read), ShapeOrientation.NORTH_UP, "orientation par défaut");
		BlockPos head = new BlockPos(3, 1, 3);
		helper.setBlock(head, read);
		MachineBlockEntity assembler = helper.getBlockEntity(head, MachineBlockEntity.class);
		helper.assertTrue(assembler.enqueue(0, 3), "file refusée");
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		CompoundTag saved = assembler.saveWithFullMetadata(registries);
		BlockEntity reloaded = BlockEntity.loadStatic(assembler.getBlockPos(), read, saved, registries);
		helper.assertTrue(reloaded instanceof MachineBlockEntity machine && machine.queueLength() == 1, "block entity relue : " + reloaded);
		assertWhole(helper, head, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE, "ancien assembleur posé");
		helper.succeed();
	}
}
