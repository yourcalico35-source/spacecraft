package com.spacecraft.test;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;

/**
 * Contenu et équilibrage (BACKLOG 16–22) : batterie qui garde sa charge une fois cassée, variantes avancées, masses
 * des blocs vanilla, {@code /spacecraft grid info} sur un vaisseau.
 */
public class EnergyGameTests {
	/**
	 * P4 : une batterie n'a plus de table de butin (elle se démonte à la meuleuse, en rendant ses composants) : aucun
	 * objet n'est lâché, chargée ou non. Un objet de batterie qui porte une charge (monde d'avant P4, copie créative) se
	 * pose toujours avec elle.
	 */
	@GameTest
	public void batteryDropsNothingButChargedItemStillPlaces(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		List<Block> batteries = ModBlocks.BATTERIES;
		for (int i = 0; i < batteries.size(); i++) {
			Block block = batteries.get(i);
			BlockPos pos = new BlockPos(1 + 2 * i, 1, 1);
			helper.setBlock(pos, block);
			BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
			double capacity = ((BatteryBlock) block).definition().capacityMWh();
			double charge = 0.3 * capacity;
			battery.setStored(charge);

			List<ItemStack> drops = Block.getDrops(level.getBlockState(helper.absolutePos(pos)), level, helper.absolutePos(pos), battery);
			helper.assertValueEqual(drops.size(), 0, block + " : nombre d'objets lâchés");
			ItemStack drop = new ItemStack(block);
			drop.set(ModDataComponents.STORED_ENERGY, charge);

			helper.setBlock(pos, Blocks.AIR);
			Player player = helper.makeMockPlayer(GameType.SURVIVAL);
			player.setItemInHand(InteractionHand.MAIN_HAND, drop);
			helper.placeAt(player, drop, pos.below(), Direction.UP);
			helper.assertBlockPresent(block, pos);
			// Batterie avancée (2×2×2) : la case posée contre la face visée n'est pas forcément la case principale.
			BlockPos main = ((FootprintBlock) block).mainCell(helper.getBlockState(pos), pos);
			double restored = helper.getBlockEntity(main, BatteryBlockEntity.class).stored();
			helper.assertTrue(Math.abs(restored - charge) < 1.0E-12, block + " : charge restaurée à la pose " + restored);
			helper.assertTrue(drop.isEmpty(), block + " : objet consommé par la pose");

		}
		helper.succeed();
	}

	/** Une charge supérieure à la capacité (objet d'une batterie avancée posé comme batterie de base, valeur forgée) est bornée. */
	@GameTest
	public void restoredChargeIsClampedToCapacity(GameTestHelper helper) {
		BlockPos pos = new BlockPos(1, 1, 1);
		ItemStack stack = new ItemStack(ModBlocks.BATTERY);
		stack.set(ModDataComponents.STORED_ENERGY, BlockDefinitions.ADVANCED_BATTERY.capacityMWh());
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		player.setItemInHand(InteractionHand.MAIN_HAND, stack);
		helper.placeAt(player, stack, pos.below(), Direction.UP);
		double stored = helper.getBlockEntity(pos, BatteryBlockEntity.class).stored();
		helper.assertTrue(Math.abs(stored - BlockDefinitions.BATTERY.capacityMWh()) < 1.0E-12, "charge bornée à la capacité : " + stored);
		helper.succeed();
	}

	/** Les variantes avancées lisent leur propre définition : capacité de la batterie, production du panneau au soleil. */
	@GameTest(skyAccess = true, maxTicks = 100)
	public void advancedEnergyBlocksUseTheirDefinitions(GameTestHelper helper) {
		helper.setTime(6000);
		BlockPos advancedBattery = new BlockPos(1, 1, 1);
		helper.setBlock(advancedBattery, ModBlocks.ADVANCED_BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(advancedBattery, BatteryBlockEntity.class);
		battery.setStored(1.0E9);
		helper.assertValueEqual(battery.capacity(), BlockDefinitions.ADVANCED_BATTERY.capacityMWh(), "capacité de la batterie avancée");
		helper.assertValueEqual(battery.stored(), BlockDefinitions.ADVANCED_BATTERY.capacityMWh(), "charge bornée à la capacité avancée");
		helper.assertValueEqual(battery.maxOutput(), BlockDefinitions.ADVANCED_BATTERY.maxOutputMW(), "sortie de la batterie avancée");

		// Deux panneaux isolés l'un de l'autre (pas de grille commune), même exposition.
		BlockPos basic = new BlockPos(1, 1, 4);
		BlockPos advanced = new BlockPos(4, 1, 4);
		helper.setBlock(basic, ModBlocks.SOLAR_PANEL);
		helper.setBlock(advanced, ModBlocks.ADVANCED_SOLAR_PANEL);
		helper.succeedWhen(() -> {
			double basicOutput = helper.getBlockEntity(basic, SolarPanelBlockEntity.class).availableOutput();
			double advancedOutput = helper.getBlockEntity(advanced, SolarPanelBlockEntity.class).availableOutput();
			helper.assertTrue(basicOutput > 0, "le panneau de base ne produit rien à midi");
			double expected = BlockDefinitions.ADVANCED_SOLAR_PANEL.maxOutputMW() / BlockDefinitions.SOLAR_PANEL.maxOutputMW();
			helper.assertTrue(Math.abs(advancedOutput / basicOutput - expected) < 1.0E-6,
				String.format(Locale.ROOT, "rapport avancé / base %.4f, attendu %.4f", advancedOutput / basicOutput, expected));
		});
	}

	/** Masses : matériau (laine, verre, bois, pierre, métal) × volume de la forme ; nos blocs gardent leurs valeurs. */
	@GameTest
	public void blockMassFollowsMaterialAndShape(GameTestHelper helper) {
		double carpet = BlockMass.of(Blocks.CARPET.pick(DyeColor.WHITE).defaultBlockState());
		double wool = BlockMass.of(Blocks.WOOL.pick(DyeColor.WHITE).defaultBlockState());
		double glass = BlockMass.of(Blocks.GLASS.defaultBlockState());
		double planks = BlockMass.of(Blocks.OAK_PLANKS.defaultBlockState());
		double bricks = BlockMass.of(Blocks.STONE_BRICKS.defaultBlockState());
		double concrete = BlockMass.of(Blocks.CONCRETE.pick(DyeColor.WHITE).defaultBlockState());
		double iron = BlockMass.of(Blocks.IRON_BLOCK.defaultBlockState());
		helper.assertTrue(carpet < wool && wool < glass && glass < planks && planks < bricks && bricks < iron,
			String.format(Locale.ROOT, "ordre des masses : tapis %.1f, laine %.1f, verre %.1f, planches %.1f, briques %.1f, fer %.1f",
				carpet, wool, glass, planks, bricks, iron));
		helper.assertValueEqual(wool, BlockMass.WOOL_KG, "laine");
		helper.assertValueEqual(glass, BlockMass.GLASS_KG, "verre");
		helper.assertValueEqual(planks, BlockMass.WOOD_KG, "planches");
		helper.assertValueEqual(bricks, BlockMass.STONE_KG, "briques de pierre");
		helper.assertValueEqual(concrete, BlockMass.STONE_KG, "béton");
		helper.assertValueEqual(iron, BlockMass.METAL_KG, "bloc de fer");
		helper.assertTrue(Math.abs(carpet - BlockMass.WOOL_KG / 16.0) < 1.0E-9, "tapis : 1/16 de laine, " + carpet);
		helper.assertTrue(BlockMass.of(Blocks.GLASS_PANE.defaultBlockState()) < glass / 4, "vitre plus légère qu'un quart de bloc de verre");

		BlockState slab = Blocks.STONE_BRICK_SLAB.defaultBlockState();
		helper.assertTrue(Math.abs(BlockMass.of(slab) - BlockMass.STONE_KG / 2) < 1.0E-9, "dalle : moitié d'un bloc");
		helper.assertTrue(Math.abs(BlockMass.of(slab.setValue(SlabBlock.TYPE, SlabType.DOUBLE)) - BlockMass.STONE_KG) < 1.0E-9, "dalle double");
		helper.assertTrue(Math.abs(BlockMass.of(Blocks.STONE_BRICK_STAIRS.defaultBlockState()) - 0.75 * BlockMass.STONE_KG) < 1.0E-9,
			"escalier : trois quarts d'un bloc");

		helper.assertValueEqual(BlockMass.of(ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState()), 500.0, "armure légère");
		helper.assertValueEqual(BlockMass.of(ModBlocks.SURVIVAL_KIT.defaultBlockState()), ShipSettings.defaultBlockMass, "kit de survie");
		// Blocs à empreinte : la masse se répartit sur les cases posées, leur somme est la masse du bloc (comptée une fois).
		assertPlacedMass(helper, ModBlocks.REFINERY, new BlockPos(1, 2, 1), 16, 16_000.0, "raffinerie : 16 t sur 16 cases");
		assertPlacedMass(helper, ModBlocks.ADVANCED_BATTERY, new BlockPos(5, 1, 5), 8, 8_000.0, "batterie avancée : 8 t sur 8 cases");
		helper.assertValueEqual(BlockMass.of(Blocks.AIR.defaultBlockState()), 0.0, "air");
		helper.succeed();
	}

	/**
	 * Convoyeurs : tube 200 kg, jonction 450 kg (1 t chacun jusqu'au 2026-12-22, « tube convoyeur trop lourd »), sous le trieur (800 kg) ;
	 * au choc, un point d'intégrité ne leur coûte jamais plus qu'à l'armure lourde. Blocs de minerai brut : la masse du bloc de fer brut
	 * (pierre, 2 t). La masse d'un vaisseau est la somme de celles de ses blocs.
	 */
	@GameTest
	public void conveyorAndRawOreBlockMasses(GameTestHelper helper) {
		helper.assertValueEqual(BlockMass.of(ModBlocks.CONVEYOR_TUBE.defaultBlockState()), 200.0, "tube convoyeur");
		helper.assertValueEqual(BlockMass.of(ModBlocks.CONVEYOR_JUNCTION.defaultBlockState()), 450.0, "jonction de convoyeurs");
		helper.assertValueEqual(BlockMass.of(ModBlocks.CONVEYOR_SORTER.defaultBlockState()), 800.0, "trieur de convoyeurs");
		double heavy = energyPerPoint(ModBlocks.HEAVY_ARMOR_BLOCK);
		for (Block block : List.of(ModBlocks.CONVEYOR_TUBE, ModBlocks.CONVEYOR_JUNCTION, ModBlocks.CONVEYOR_SORTER)) {
			helper.assertTrue(energyPerPoint(block) <= heavy, String.format(Locale.ROOT, "%s : %.0f J par point, armure lourde %.0f J", block,
				energyPerPoint(block), heavy));
		}

		double rawIron = BlockMass.of(Blocks.RAW_IRON_BLOCK.defaultBlockState());
		helper.assertValueEqual(rawIron, BlockMass.STONE_KG, "bloc de fer brut");
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.CONVEYOR_TUBE.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.CONVEYOR_JUNCTION.defaultBlockState());
		int blocks = 0;
		for (OreType ore : OreType.values()) {
			BlockState raw = ModBlocks.rawBlock(ore).defaultBlockState();
			helper.assertValueEqual(BlockMass.of(raw), rawIron, raw.getBlock() + " : masse du bloc de fer brut");
			storage.setBlockState(new BlockPos(++blocks, 0, 0), raw);
		}
		// Vaisseau hors du monde : seule sa masse compte.
		double ship = ShipEntity.create(helper.getLevel(), storage, BlockPos.ZERO).getMass();
		helper.assertTrue(Math.abs(ship - (650.0 + blocks * rawIron)) < 1.0E-6, "vaisseau : " + ship + " kg");
		helper.succeed();
	}

	/** Énergie (J) qui retire un point d'intégrité au bloc complet, dans un choc. */
	private static double energyPerPoint(Block block) {
		return GridDamage.energyPerPoint(block.defaultBlockState(), ConstructionDefinitions.get(block));
	}

	/**
	 * Pose le bloc à empreinte {@code block} entier (case principale {@code main}, {@code north_up}) et somme {@link BlockMass#of} sur
	 * chacune de ses {@code cells} cases posées : {@code totalKg} attendu.
	 */
	private static void assertPlacedMass(GameTestHelper helper, Block block, BlockPos main, int cells, double totalKg, String what) {
		Footprints.place(helper, block, main, ShapeOrientation.NORTH_UP);
		List<BlockPos> placed = Footprints.cells(block, main, ShapeOrientation.NORTH_UP);
		helper.assertValueEqual(placed.size(), cells, what + " : nombre de cases");
		double total = 0.0;
		for (BlockPos cell : placed) {
			BlockState state = helper.getBlockState(cell);
			helper.assertTrue(state.is(block), what + " : case manquante en " + cell.toShortString() + " = " + state);
			total += BlockMass.of(state);
		}
		helper.assertTrue(Math.abs(total - totalKg) < 1.0E-6, String.format(Locale.ROOT, "%s : %.1f kg posés, attendu %.1f", what, total, totalKg));
	}

	/**
	 * {@code /spacecraft grid info <pos>} sur un bloc de vaisseau : la commande lit la grille du vaisseau (elle renvoie son
	 * nombre de blocs), là où il n'y a plus de grille statique.
	 */
	@GameTest
	public void gridInfoReadsShipGrid(GameTestHelper helper) throws CommandSyntaxException {
		BlockPos battery = new BlockPos(2, 1, 2);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.setBlock(battery.east(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(battery.east(2), ModBlocks.SOLAR_PANEL);
		BlockPos absolute = helper.absolutePos(battery);
		helper.assertValueEqual(gridInfo(helper, absolute), 3, "grille statique avant l'assemblage");

		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), absolute);
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		try {
			helper.assertValueEqual(gridInfo(helper, absolute), 3, "grille du vaisseau à la position de la batterie");
			helper.assertValueEqual(gridInfo(helper, absolute.above(3)), 0, "aucune grille dans le vide");
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	private static int gridInfo(GameTestHelper helper, BlockPos pos) throws CommandSyntaxException {
		ServerLevel level = helper.getLevel();
		CommandSourceStack source = level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput();
		return level.getServer().getCommands().getDispatcher()
			.execute(String.format(Locale.ROOT, "spacecraft grid info %d %d %d", pos.getX(), pos.getY(), pos.getZ()), source);
	}
}
