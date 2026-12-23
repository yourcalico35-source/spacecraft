package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.machine.MultiCellMachineBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.PlayerComponentSource;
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
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Kit de survie en relief (fiche 03) : bloc d'une case à 24 orientations (mode dégénéré d'une case de {@code FootprintEntityBlock}),
 * deux ports d'inventaire (flancs est et ouest du modèle, REFONTE_BLOCS_PLAN D5). Pose à l'outil (debout, avant vers le joueur,
 * puis les 24 orientations imposées) et par l'objet ; convoyeurs aux seuls ports dans trois orientations dont une basculée ; meulage
 * qui rend la liste une fois et le contenu à l'unité ; fonctions inchangées : assemblage de base par le flanc est, raffinage par le
 * flanc ouest, oxygène par un flanc et jamais par le dos, point de réapparition devant la façade (tournée), masse par défaut ;
 * désassemblage tourné.
 */
public class SurvivalKitGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	static MultiCellMachineBlock block() {
		return (MultiCellMachineBlock) ModBlocks.SURVIVAL_KIT;
	}

	private static void floor(GameTestHelper helper) {
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
	}

	private static void useOn(ServerPlayer player, BlockPos absolute, Direction face) {
		Vec3 hit = Vec3.atCenterOf(absolute).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, absolute, false)));
	}

	private static AABB zone(GameTestHelper helper) {
		return new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(7, 7, 7)))).inflate(3.0);
	}

	// --- Pose ---------------------------------------------------------------------------------------------

	/**
	 * Outil, survie : joueur au sud qui regarde le nord, le kit se pose debout sur le sol, façade vers lui ({@code SOUTH_UP}), en
	 * squelette, pour une unité ; puis, en créatif, chacune des 24 orientations imposées à l'outil ; enfin l'objet de bloc pose le kit
	 * complet. Aucune propriété {@code part} (une case) et pas d'autre case touchée.
	 */
	@GameTest(maxTicks = 40)
	public void toolPlacesAllTwentyFourOrientations(GameTestHelper helper) {
		floor(helper);
		helper.assertTrue(block().partProperty() == null, "propriété part sur un bloc d'une case");
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 6));
		try {
			player.setYRot(180.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block()), ConstructionSelectPayload.AUTO);
			Item first = ConstructionDefinitions.get(block()).unit(0);
			ConstructionTests.give(player, first, 1);
			BlockPos clicked = new BlockPos(3, 0, 3);
			BlockPos kit = clicked.above();
			useOn(player, helper.absolutePos(clicked), Direction.UP);
			BlockState placed = helper.getBlockState(kit);
			helper.assertTrue(placed.is(block()) && FootprintBlock.orientation(placed) == ShapeOrientation.SOUTH_UP, "pose automatique : " + placed);
			helper.assertValueEqual(BuildStage.of(placed), BuildStage.FRAME, "palier posé");
			helper.assertValueEqual(ConstructionTests.count(player, first), 0, "une unité");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(kit)) != null, "entrée de construction");

			player.setGameMode(GameType.CREATIVE);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				helper.setBlock(kit, Blocks.AIR);
				helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block()),
					ConstructionSelectPayload.AUTO, (byte) orientation.ordinal()), "orientation refusée : " + orientation);
				useOn(player, helper.absolutePos(clicked), Direction.UP);
				BlockState imposed = helper.getBlockState(kit);
				helper.assertTrue(imposed.is(block()) && FootprintBlock.orientation(imposed) == orientation, orientation + " : " + imposed);
			}
			helper.setBlock(kit, Blocks.AIR);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block().asItem()));
			useOn(player, helper.absolutePos(clicked), Direction.UP);
			BlockState item = helper.getBlockState(kit);
			helper.assertTrue(item.is(block()) && FootprintBlock.orientation(item) == ShapeOrientation.SOUTH_UP, "objet de bloc : " + item);
			helper.assertValueEqual(BuildStage.of(item), BuildStage.COMPLETE, "palier de l'objet de bloc");
			helper.assertTrue(helper.getBlockState(kit.north()).isAir() && helper.getBlockState(kit.above()).isAir(), "une seule case");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Convoyeurs ---------------------------------------------------------------------------------------

	/**
	 * Convoyeurs aux seuls ports (flancs est et ouest du modèle) : un tube sur chacune des six faces, dans trois orientations dont une
	 * basculée ; exactement deux bras, vers les images des deux ports.
	 */
	@GameTest(maxTicks = 40)
	public void onlyTheFlankPortsConnect(GameTestHelper helper) {
		BlockPos kit = new BlockPos(3, 3, 3);
		for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.UP_SOUTH}) {
			helper.setBlock(kit, block().mainState(orientation));
			for (Direction side : Direction.values()) {
				helper.setBlock(kit.relative(side), ModBlocks.CONVEYOR_TUBE);
			}
			Direction east = orientation.rotation().apply(Direction.EAST);
			Direction west = orientation.rotation().apply(Direction.WEST);
			int arms = 0;
			for (Direction side : Direction.values()) {
				BlockState tube = helper.getBlockState(kit.relative(side));
				boolean arm = tube.getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(side.getOpposite()));
				helper.assertValueEqual(arm, side == east || side == west, orientation + " : bras du tube " + side.getSerializedName());
				arms += arm ? 1 : 0;
			}
			helper.assertValueEqual(arms, 2, orientation + " : bras vers les ports");
			for (Direction side : Direction.values()) {
				helper.setBlock(kit.relative(side), Blocks.AIR);
			}
			helper.setBlock(kit, Blocks.AIR);
		}
		helper.succeed();
	}

	// --- Conservation -------------------------------------------------------------------------------------

	/** Meulage (survie) : la liste est rendue exactement une fois, le minerai et les lingots du kit sont retrouvés à l'unité. */
	@GameTest(maxTicks = 40)
	public void grindingReturnsTheListOnceAndTheContents(GameTestHelper helper) {
		BlockPos kit = new BlockPos(3, 1, 3);
		helper.setBlock(kit, block().mainState(ShapeOrientation.WEST_UP));
		MachineBlockEntity machine = helper.getBlockEntity(kit, MachineBlockEntity.class);
		machine.setItem(MachineLayout.SURVIVAL_KIT.refineInput(), new ItemStack(Items.RAW_IRON, 7));
		machine.setItem(MachineLayout.SURVIVAL_KIT.assemblyInFrom(), new ItemStack(Items.IRON_INGOT, 11));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			GridContext context = ConstructionTests.context(helper, kit);
			ConstructionTests.grind(context, helper.absolutePos(kit), new PlayerComponentSource(player), player, 20_000);
			helper.assertTrue(helper.getBlockState(kit).isAir(), "kit meulé");
			for (Map.Entry<Item, Integer> entry : ConstructionTests.listOf(block()).entrySet()) {
				// Les lingots de fer sont aussi dans la liste : on compte la liste seule à part du contenu.
				if (entry.getKey() == Items.IRON_INGOT) {
					continue;
				}
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), entry.getValue(), "rendu une fois : " + entry.getKey());
			}
			int listIron = ConstructionTests.listOf(block()).getOrDefault(Items.IRON_INGOT, 0);
			helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), Items.IRON_INGOT) + ConstructionTests.count(player, Items.IRON_INGOT),
				listIron + 11, "fer : liste une fois et contenu à l'unité");
			helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), Items.RAW_IRON) + ConstructionTests.count(player, Items.RAW_IRON), 7,
				"minerai retrouvé");
			helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), block().asItem()) + ConstructionTests.count(player, block().asItem()), 0,
				"objet du kit");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Fonctions ----------------------------------------------------------------------------------------

	/**
	 * Assemblage de base par le flanc est du modèle : un cargo de fer contre lui (kit tourné face à l'est : le flanc est du modèle
	 * regarde le sud), une batterie chargée sous le kit ; une plaque d'acier (recette de base) sort et la batterie se vide.
	 */
	@GameTest(maxTicks = 600)
	public void basicAssemblyThroughTheEastFlankPort(GameTestHelper helper) {
		BlockPos kit = new BlockPos(3, 2, 3);
		helper.setBlock(kit, block().mainState(ShapeOrientation.EAST_UP));
		BlockPos cargoPos = kit.south();
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		BlockPos batteryPos = kit.below();
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(batteryPos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		double before = battery.stored();
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(Items.IRON_INGOT, 20));
		MachineBlockEntity machine = helper.getBlockEntity(kit, MachineBlockEntity.class);
		ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> key = ResourceKey.create(Registries.RECIPE,
			Identifier.fromNamespaceAndPath("spacecraft", "assembling/steel_plate"));
		int index = new MachineRecipes.AssemblyIndex(true).indexOf(helper.getLevel(), key);
		helper.assertTrue(index >= 0 && machine.enqueue(index, 1), "plaque d'acier refusée dans la file du kit");
		helper.succeedWhen(() -> {
			helper.assertTrue(TopologyTests.count(machine, ModItems.STEEL_PLATE) + TopologyTests.count(cargo, ModItems.STEEL_PLATE) >= 1, "aucune plaque");
			helper.assertTrue(battery.stored() < before, "énergie non consommée");
		});
	}

	/**
	 * Raffinage de base par le flanc ouest : un cargo de nickel brut contre le flanc ouest du kit (face au nord), une batterie
	 * chargée contre son dos ; des lingots en sortent.
	 */
	@GameTest(maxTicks = 600)
	public void basicRefiningThroughTheWestFlankPort(GameTestHelper helper) {
		BlockPos kit = new BlockPos(3, 1, 3);
		helper.setBlock(kit, block().mainState(ShapeOrientation.NORTH_UP));
		BlockPos cargoPos = kit.west();
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		BlockPos batteryPos = kit.south();
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		helper.getBlockEntity(batteryPos, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		Item raw = ModItems.raw(OreType.NICKEL);
		Item ingot = ModItems.refined(OreType.NICKEL);
		cargo.setItem(0, new ItemStack(raw, 4));
		MachineBlockEntity machine = helper.getBlockEntity(kit, MachineBlockEntity.class);
		helper.succeedWhen(() -> helper.assertTrue(TopologyTests.count(machine, ingot) + TopologyTests.count(cargo, ingot) >= 1,
			"aucun lingot de nickel"));
	}

	/**
	 * Point de réapparition : devant la façade tournée (kit face à l'est : la case à l'est), au-dessus pour un kit basculé (façade vers
	 * le haut) ; lacet tourné vers le kit. Masse : la valeur par défaut, inchangée.
	 */
	@GameTest(maxTicks = 40)
	public void respawnCellFollowsTheFrontAndMassIsUnchanged(GameTestHelper helper) {
		BlockPos kit = new BlockPos(3, 1, 3);
		helper.setBlock(kit, block().mainState(ShapeOrientation.EAST_UP));
		MachineBlockEntity machine = helper.getBlockEntity(kit, MachineBlockEntity.class);
		helper.assertValueEqual(machine.respawnCell(machine.gridContext()), helper.absolutePos(kit.east()), "réapparition devant la façade (est)");
		helper.assertValueEqual(machine.respawnYaw(), Direction.WEST.toYRot(), "lacet vers le kit");
		helper.setBlock(kit, block().mainState(ShapeOrientation.UP_SOUTH));
		MachineBlockEntity tilted = helper.getBlockEntity(kit, MachineBlockEntity.class);
		helper.assertValueEqual(tilted.respawnCell(tilted.gridContext()), helper.absolutePos(kit.above()), "kit basculé : réapparition au-dessus");
		helper.assertValueEqual(BlockMass.of(helper.getBlockState(kit)), ShipSettings.defaultBlockMass, "masse du kit");
		// Façade vers le bas (DOWN_NORTH) : au-dessus ; à l'envers (NORTH_DOWN), façade au nord : devant elle.
		helper.setBlock(kit, block().mainState(ShapeOrientation.DOWN_NORTH));
		MachineBlockEntity down = helper.getBlockEntity(kit, MachineBlockEntity.class);
		helper.assertValueEqual(down.respawnCell(down.gridContext()), helper.absolutePos(kit.above()), "façade vers le bas : au-dessus");
		helper.setBlock(kit, block().mainState(ShapeOrientation.NORTH_DOWN));
		MachineBlockEntity upsideDown = helper.getBlockEntity(kit, MachineBlockEntity.class);
		helper.assertValueEqual(upsideDown.respawnCell(upsideDown.gridContext()), helper.absolutePos(kit.north()), "à l'envers : devant la façade");
		helper.assertValueEqual(upsideDown.respawnYaw(), Direction.SOUTH.toYRot(), "à l'envers : lacet vers le kit");
		helper.succeed();
	}

	/**
	 * Réapparition à bord d'un vaisseau tourné d'un quart de tour : la case d'arrivée et le lacet sont ceux du repère du vaisseau
	 * (devant la façade du kit, dans les coordonnées locales), quelle que soit la pose du vaisseau dans le monde.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void respawnCellOnATurnedShipIsLocal(GameTestHelper helper) {
		for (int x = 2; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 2, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos kit = new BlockPos(3, 3, 3);
		helper.setBlock(kit, block().mainState(ShapeOrientation.EAST_UP));
		helper.setBlock(new BlockPos(2, 3, 2), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(2, 3, 2), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 2, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		try {
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
			BlockPos local = PressureTests.local(helper, ship, kit);
			MachineBlockEntity machine = (MachineBlockEntity) ship.blockEntityHost().get(local);
			helper.assertTrue(machine != null, "kit hébergé à bord");
			helper.assertValueEqual(machine.respawnCell(ship.gridContext()), local.east(), "à bord : devant la façade, en coordonnées locales");
			helper.assertValueEqual(machine.respawnYaw(), Direction.WEST.toYRot(), "à bord : lacet local vers le kit");
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Gaz par les ports seulement (la station prend l'O2 et l'H2 du réseau de convoyeurs) : réservoir d'O2 contre le flanc ouest du
	 * kit, l'oxygène de la combinaison remonte au plein et le réservoir baisse d'autant.
	 */
	@GameTest(maxTicks = 160)
	public void oxygenComesThroughAFlankPort(GameTestHelper helper) {
		oxygenScenario(helper, Direction.WEST, true);
	}

	/** Réservoir d'O2 contre le dos du kit (aucun port) : rien n'est pris, l'oxygène de la combinaison ne remonte pas. */
	@GameTest(maxTicks = 160)
	public void oxygenTankAtTheBackIsNotConnected(GameTestHelper helper) {
		oxygenScenario(helper, Direction.SOUTH, false);
	}

	/**
	 * Kit face au nord, batterie chargée contre son flanc est (port : une batterie n'a pas d'accès de convoyeur, elle n'y est que
	 * pour l'énergie), réservoir d'O2 plein sur {@code tankSide}, joueur devant la façade, menu ouvert.
	 */
	private static void oxygenScenario(GameTestHelper helper, Direction tankSide, boolean expected) {
		BlockPos kit = new BlockPos(3, 1, 2);
		helper.setBlock(kit, block().mainState(ShapeOrientation.NORTH_UP));
		helper.setBlock(kit.east(), ModBlocks.BATTERY);
		helper.getBlockEntity(kit.east(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		BlockPos tank = kit.relative(tankSide);
		helper.setBlock(tank, ModBlocks.OXYGEN_TANK);
		helper.getBlockEntity(tank, com.spacecraft.content.blockentity.life.GasTankBlockEntity.class)
			.setGasAmount(com.spacecraft.grid.gas.GasType.OXYGEN, 1_000);
		MachineBlockEntity machine = helper.getBlockEntity(kit, MachineBlockEntity.class);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos absolute = helper.absolutePos(kit);
		player.snapTo(absolute.getX() + 0.5, absolute.getY() + 0.5 - player.getEyeHeight(), absolute.getZ() + 0.5 - 2.0, 0.0F, 0.0F);
		com.spacecraft.survival.SuitRuntime suit = com.spacecraft.survival.SuitService.runtime(player);
		suit.setOxygen(50.0);
		player.openMenu(machine);
		helper.runAfterDelay(101, () -> {
			try {
				double litres = helper.getBlockEntity(tank, com.spacecraft.content.blockentity.life.GasTankBlockEntity.class).litres();
				if (expected) {
					helper.assertTrue(suit.oxygen() > com.spacecraft.survival.SuitSettings.oxygenCapacity - 0.1, "O2 rechargé par le flanc : " + suit.oxygen());
					helper.assertTrue(litres < 1_000 - 1.0, "réservoir du flanc sollicité : " + litres);
				} else {
					helper.assertTrue(suit.oxygen() <= 50.0 + 1.0e-6, "O2 pris par le dos : " + suit.oxygen());
					helper.assertValueEqual(litres, 1_000.0, "réservoir du dos intact");
				}
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** À bord, puis désassemblage tourné (lacet et basculement) : le kit revient avec l'orientation composée et son contenu. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void turnedDisassemblyComposesTheOrientation(GameTestHelper helper) {
		for (int x = 2; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 3, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos kit = new BlockPos(3, 4, 3);
		helper.setBlock(kit, block().mainState(ShapeOrientation.NORTH_UP));
		helper.getBlockEntity(kit, MachineBlockEntity.class).setItem(MachineLayout.SURVIVAL_KIT.refineInput(), new ItemStack(Items.RAW_COPPER, 5));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 3, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		Quaterniond turn = new Quaterniond().rotationY(-Math.PI / 2.0).rotateZ(Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), turn);
		AxisRotation rotation = AxisRotation.nearest(turn);
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
		BlockPos found = null;
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			if (helper.getBlockState(pos).is(block())) {
				found = pos.immutable();
			}
		}
		helper.assertTrue(found != null, "kit absent après le désassemblage");
		helper.assertValueEqual(FootprintBlock.orientation(helper.getBlockState(found)), ShapeOrientation.NORTH_UP.then(rotation), "orientation composée");
		helper.assertValueEqual(helper.getBlockEntity(found, MachineBlockEntity.class).getItem(MachineLayout.SURVIVAL_KIT.refineInput()).getCount(), 5,
			"contenu gardé");
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, zone(helper))) {
			helper.assertTrue(false, "objet au sol après le désassemblage : " + item.getItem());
		}
		helper.succeed();
	}
}
