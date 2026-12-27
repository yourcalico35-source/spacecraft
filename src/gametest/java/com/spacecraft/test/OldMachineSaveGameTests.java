package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Anciennes sauvegardes des machines de la refonte (REFONTE_BLOCS_PLAN, lot J ; le monde de test est jetable : aucune conversion).
 * Même chemin que {@link OldThrusterSaveGameTests} : le stockage d'un vaisseau (bloc d'une case, sa block entity et ses voisins) est
 * encodé, l'entrée de palette du bloc réécrite comme l'écrivait main, puis relue par {@link ShipBlockStorage#decode} (aucun
 * {@code onPlace}). Le bloc est relu en <b>case principale seule</b> : les cases secondaires de sa nouvelle empreinte ne sont pas
 * inventées, et les voisins posés là où elles iraient restent. Le vaisseau apparaît, la machine fonctionne (contenu conservé), puis il
 * est désassemblé (pose silencieuse) et la case principale meulée dans le monde : la liste de construction et le contenu sont rendus
 * une fois, aucun voisin n'est effacé.
 * <ul>
 *   <li>Kit de survie (1×1×1 avant comme après le lot ; seuls ses ports changent) : relu tel quel, orientation comprise.</li>
 *   <li>Batterie avancée d'une case (devenue 2×2×2) : orientation gardée, énergie conservée (la jauge suit la nouvelle capacité),
 *       masse d'une case (1 t au lieu de 8).</li>
 *   <li>Petit réacteur d'une case (devenu 2×2×2) : orientation gardée, uranium et lingot entamé conservés, le cœur s'allume sur la
 *       case principale (case visuelle), masse d'une case sur huit.</li>
 *   <li>Grand réacteur orientable ({@code facing}, devenu 3×3×3) : l'orientation et la case manquent et prennent les valeurs de
 *       l'état par défaut ({@code north_up}, case principale (1, 0, 1)) ; uranium conservé, réacteur en marche ; masse d'une case sur
 *       vingt-sept. Un ancien {@code active=true}, relu tel quel, est ramené au repos dès la première recopie de l'état visible :
 *       la case principale n'est pas visuelle ({@code VisualStateSync#writeCells}).</li>
 * </ul>
 * Non couvert : un ancien bloc posé dans le monde, relu depuis la palette d'un chunk (même codec des états ; accepté, monde de test
 * jetable).
 */
public class OldMachineSaveGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	/** Origine du vaisseau dans la zone (comme {@link OldThrusterSaveGameTests}) : loin des barrières, sous le plafond. */
	private static final BlockPos ORIGIN = new BlockPos(3, 3, 3);
	/** Case du bloc relu, dans le repère du vaisseau. */
	private static final BlockPos MAIN = new BlockPos(0, 1, 0);

	/** Kit de survie de main (orientation est, minerai dans son entrée) : relu en case principale {@code east_up}, minerai conservé. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldSurvivalKitLoadsWithoutCrash(GameTestHelper helper) {
		Block block = ModBlocks.SURVIVAL_KIT;
		int slot = MachineLayout.SURVIVAL_KIT.refineInput();
		ItemStack ore = new ItemStack(Items.RAW_COPPER, 5);
		Map<BlockPos, BlockState> neighbours = neighbours(block, ShapeOrientation.EAST_UP);
		ShipBlockStorage storage = reload(helper, block, neighbours, entity -> ((Container) entity).setItem(slot, ore.copy()),
			Map.of("orientation", "east_up", "build_stage", "complete"), ShapeOrientation.EAST_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		helper.runAfterDelay(2, () -> {
			try {
				MachineBlockEntity kit = TopologyTests.hosted(helper, ship, MAIN, MachineBlockEntity.class);
				helper.assertTrue(ItemStack.matches(kit.getItem(slot), ore), "minerai du kit relu : " + kit.getItem(slot));
				assertMainMass(helper, ship, neighbours);
			} catch (RuntimeException | AssertionError failure) {
				ship.discard();
				throw failure;
			}
			disassembleAndGrind(helper, ship, block, neighbours, Map.of(Items.RAW_COPPER, 5));
		});
	}

	/**
	 * Batterie avancée de main, d'une case (orientation est, charge affichée 2, 50 kWh) : relue en case principale seule {@code east_up}
	 * de la 2×2×2, énergie conservée ; sa jauge suit la nouvelle capacité (5 % de 0,96 MWh : charge 1) sur la case principale, les
	 * cases secondaires manquantes sont sautées sans rien poser.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldAdvancedBatteryLoadsWithoutCrash(GameTestHelper helper) {
		Block block = ModBlocks.ADVANCED_BATTERY;
		double stored = 0.05;
		Map<BlockPos, BlockState> neighbours = neighbours(block, ShapeOrientation.EAST_UP);
		ShipBlockStorage storage = reload(helper, block, neighbours, entity -> ((BatteryBlockEntity) entity).setStored(stored),
			Map.of("orientation", "east_up", "charge", "2", "build_stage", "complete"), ShapeOrientation.EAST_UP);
		helper.assertValueEqual(read(storage, MAIN).getValue(BatteryBlock.CHARGE), 2, "charge relue");
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		helper.runAfterDelay(2, () -> {
			try {
				BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, MAIN, BatteryBlockEntity.class);
				helper.assertTrue(Math.abs(battery.stored() - stored) < 1.0e-9, "énergie relue : " + battery.stored() + " MWh");
				helper.assertValueEqual(battery.capacity(), BlockDefinitions.ADVANCED_BATTERY.capacityMWh(), "capacité de la 2×2×2");
				helper.assertValueEqual(ship.getBlockState(MAIN).getValue(BatteryBlock.CHARGE), BatteryBlock.chargeLevel(stored / battery.capacity()),
					"jauge de la case principale");
				assertNeighboursOnBoard(helper, ship, neighbours);
				assertMainMass(helper, ship, neighbours);
			} catch (RuntimeException | AssertionError failure) {
				ship.discard();
				throw failure;
			}
			disassembleAndGrind(helper, ship, block, neighbours, Map.of());
		});
	}

	/**
	 * Petit réacteur de main, d'une case (orientation ouest, éteint, 3 lingots d'uranium et un lingot entamé) : relu en case
	 * principale seule {@code west_up} du 2×2×2, uranium et lingot entamé conservés ; en marche, son cœur s'allume sur la case
	 * principale (case visuelle), les cases secondaires manquantes sont sautées sans rien poser.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldSmallReactorLoadsWithoutCrash(GameTestHelper helper) {
		Block block = ModBlocks.SMALL_REACTOR;
		double fuel = 0.05;
		Map<BlockPos, BlockState> neighbours = neighbours(block, ShapeOrientation.WEST_UP);
		ShipBlockStorage storage = reload(helper, block, neighbours, entity -> fuel((ReactorBlockEntity) entity, 3, fuel),
			Map.of("orientation", "west_up", "active", "false", "build_stage", "complete"), ShapeOrientation.WEST_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		helper.runAfterDelay(2, () -> {
			try {
				ReactorBlockEntity reactor = TopologyTests.hosted(helper, ship, MAIN, ReactorBlockEntity.class);
				helper.assertValueEqual(reactor.ingots(), 3, "uranium relu");
				helper.assertTrue(Math.abs(reactor.fuelMWh() - fuel) < 1.0e-9, "lingot entamé relu : " + reactor.fuelMWh() + " MWh");
				helper.assertTrue(reactor.ready(), "réacteur relu en marche");
				helper.assertTrue(ship.getBlockState(MAIN).getValue(ReactorBlock.ACTIVE), "cœur allumé sur la case principale");
				assertNeighboursOnBoard(helper, ship, neighbours);
				assertMainMass(helper, ship, neighbours);
			} catch (RuntimeException | AssertionError failure) {
				ship.discard();
				throw failure;
			}
			disassembleAndGrind(helper, ship, block, neighbours, Map.of(uraniumItem(), 3));
		});
	}

	/**
	 * Grand réacteur de main, orientable ({@code facing} est, allumé, 4 lingots d'uranium) : relu en case principale seule du 3×3×3,
	 * orientation et case par défaut ({@code north_up}, case (1, 0, 1)), uranium conservé, en marche ; la ceinture visuelle manque et
	 * est sautée sans rien poser.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldLargeReactorLoadsWithoutCrash(GameTestHelper helper) {
		Block block = ModBlocks.LARGE_REACTOR;
		Map<BlockPos, BlockState> neighbours = neighbours(block, ShapeOrientation.NORTH_UP);
		ShipBlockStorage storage = reload(helper, block, neighbours, entity -> fuel((ReactorBlockEntity) entity, 4, 0.0),
			Map.of("facing", "east", "active", "true", "build_stage", "complete"), ShapeOrientation.NORTH_UP);
		FootprintEntityBlock footprint = Footprints.block(block);
		helper.assertValueEqual(footprint.part(read(storage, MAIN)), footprint.spec().footprint().part(1, 0, 1), "case relue : la principale");
		helper.assertTrue(read(storage, MAIN).getValue(ReactorBlock.ACTIVE), "ancien active=true pas relu tel quel");
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		helper.runAfterDelay(2, () -> {
			try {
				ReactorBlockEntity reactor = TopologyTests.hosted(helper, ship, MAIN, ReactorBlockEntity.class);
				helper.assertValueEqual(reactor.ingots(), 4, "uranium relu");
				helper.assertValueEqual(reactor.definition(), BlockDefinitions.LARGE_REACTOR, "définition du grand réacteur");
				helper.assertTrue(reactor.ready(), "réacteur relu en marche");
				helper.assertTrue(!ship.getBlockState(MAIN).getValue(ReactorBlock.ACTIVE),
					"ancien active=true figé sur la case principale, non visuelle : " + ship.getBlockState(MAIN));
				assertNeighboursOnBoard(helper, ship, neighbours);
				assertMainMass(helper, ship, neighbours);
			} catch (RuntimeException | AssertionError failure) {
				ship.discard();
				throw failure;
			}
			disassembleAndGrind(helper, ship, block, neighbours, Map.of(uraniumItem(), 4));
		});
	}

	/** Lingots d'uranium raffinés. */
	private static Item uraniumItem() {
		return ModItems.refined(OreType.URANIUM);
	}

	/** {@code ingots} lingots d'uranium dans le premier emplacement du réacteur et {@code fuelMWh} dans son lingot entamé. */
	private static void fuel(ReactorBlockEntity reactor, int ingots, double fuelMWh) {
		reactor.setItem(0, new ItemStack(uraniumItem(), ingots));
		reactor.setFuelMWh(fuelMWh);
	}

	// --- Relecture ----------------------------------------------------------------------------------------------

	/**
	 * Voisins du bloc relu en {@link #MAIN} d'orientation {@code orientation} : une armure sur chaque case où irait une case secondaire
	 * de sa nouvelle empreinte (elle ne doit être ni remplacée ni effacée), et sur chaque face libre de la case principale.
	 */
	private static Map<BlockPos, BlockState> neighbours(Block block, ShapeOrientation orientation) {
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		Map<BlockPos, BlockState> neighbours = new LinkedHashMap<>();
		for (BlockPos cell : Footprints.cells(block, MAIN, orientation)) {
			if (!cell.equals(MAIN)) {
				neighbours.put(cell, armor);
			}
		}
		for (Direction side : Direction.values()) {
			neighbours.putIfAbsent(MAIN.relative(side), armor);
		}
		return neighbours;
	}

	/**
	 * Stockage de vaisseau relu : voisins, puis le bloc en {@link #MAIN} écrit par un état de remplacement ({@code south_up}) et sa
	 * block entity (remplie par {@code fill}) ; l'entrée de palette du bloc est réécrite avec {@code oldProperties} (propriétés de
	 * main). Vérifie la relecture : complète, case principale seule d'orientation {@code expected} au palier complet, voisins intacts.
	 */
	private static ShipBlockStorage reload(GameTestHelper helper, Block block, Map<BlockPos, BlockState> neighbours, Consumer<BlockEntity> fill,
		Map<String, String> oldProperties, ShapeOrientation expected) {
		FootprintEntityBlock footprint = Footprints.block(block);
		ShipBlockStorage source = new ShipBlockStorage();
		neighbours.forEach(source::setBlockState);
		BlockState placeholder = Footprints.mainState(block, ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE);
		source.setBlockState(MAIN, placeholder);
		BlockEntity entity = footprint.newBlockEntity(MAIN, placeholder);
		if (entity == null) {
			throw new IllegalStateException("pas de block entity sur la case principale de " + block);
		}
		fill.accept(entity);
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		source.setBlockEntityData(MAIN, entity.saveWithFullMetadata(registries));
		Tag saved = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
		helper.assertValueEqual(rewritePalette(saved, block, Map.of("orientation", "south_up"), oldProperties), 1,
			"entrée de palette du bloc réécrite");

		ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
		helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
		ShipBlockStorage storage = result.storage();
		BlockState read = read(storage, MAIN);
		helper.assertTrue(read.is(block) && footprint.isMain(read), "état relu : " + read);
		helper.assertValueEqual(FootprintBlock.orientation(read), expected, "orientation relue");
		helper.assertValueEqual(BuildStage.of(read), BuildStage.COMPLETE, "palier relu");
		helper.assertValueEqual(storage.blockCount(), neighbours.size() + 1, "case principale seule (avec les voisins)");
		neighbours.forEach((pos, state) -> helper.assertTrue(read(storage, pos) == state, "voisin relu en " + pos.toShortString() + " : "
			+ read(storage, pos)));
		return storage;
	}

	private static BlockState read(ShipBlockStorage storage, BlockPos pos) {
		return storage.getBlockState(pos.getX(), pos.getY(), pos.getZ());
	}

	/** Voisins intacts à bord (l'état visible n'a rien écrit sur les cases où iraient les cases secondaires). */
	private static void assertNeighboursOnBoard(GameTestHelper helper, ShipEntity ship, Map<BlockPos, BlockState> neighbours) {
		neighbours.forEach((pos, state) -> helper.assertTrue(ship.getBlockState(pos) == state, "voisin à bord en " + pos.toShortString() + " : "
			+ ship.getBlockState(pos)));
	}

	/** Masse du bloc à bord : celle de sa seule case principale ({@link BlockMass} : masse du bloc ÷ nombre de cases). */
	private static void assertMainMass(GameTestHelper helper, ShipEntity ship, Map<BlockPos, BlockState> neighbours) {
		double others = 0.0;
		for (BlockState state : neighbours.values()) {
			others += BlockMass.of(state);
		}
		double mass = ship.physicsMass() - others;
		double expected = BlockMass.of(ship.getBlockState(MAIN));
		helper.assertTrue(Math.abs(mass - expected) < 1.0e-6, "masse du bloc à bord : " + mass + " kg, attendu " + expected + " (case principale)");
	}

	// --- Désassemblage et meulage -------------------------------------------------------------------------------

	/** Blocs de la zone par bloc. */
	private static Map<Block, Integer> census(GameTestHelper helper) {
		Map<Block, Integer> counts = new HashMap<>();
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(pos);
			if (!state.isAir()) {
				counts.merge(state.getBlock(), 1, Integer::sum);
			}
		}
		return counts;
	}

	private static void assertNeighboursInWorld(GameTestHelper helper, Map<Block, Integer> others, String step) {
		Map<Block, Integer> now = census(helper);
		others.forEach((kind, count) -> helper.assertValueEqual(now.getOrDefault(kind, 0), count, step + " : " + BuiltInRegistries.BLOCK.getKey(kind)));
	}

	/**
	 * Désassemblage (pose silencieuse : la case principale seule est posée, aucune case ajoutée), puis meulage de la case principale
	 * dans le monde : la liste de construction du bloc est rendue une fois, avec le contenu {@code contents} ; tous les voisins restent.
	 */
	private static void disassembleAndGrind(GameTestHelper helper, ShipEntity ship, Block block, Map<BlockPos, BlockState> neighbours,
		Map<Item, Integer> contents) {
		FootprintEntityBlock footprint = Footprints.block(block);
		Map<Block, Integer> others = new HashMap<>();
		neighbours.values().forEach(state -> others.merge(state.getBlock(), 1, Integer::sum));
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
		helper.assertValueEqual(census(helper).getOrDefault(block, 0), 1, "cases du bloc posées par le désassemblage");
		assertNeighboursInWorld(helper, others, "après le désassemblage");
		BlockPos main = null;
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(pos);
			if (state.is(block) && footprint.isMain(state)) {
				main = pos.immutable();
				break;
			}
		}
		helper.assertTrue(main != null, "case principale absente après le désassemblage");
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(6, 1, 6));
		try {
			ConstructionTests.grind(ConstructionTests.context(helper, main), helper.absolutePos(main), new PlayerComponentSource(player), player, 20_000);
			helper.assertValueEqual(census(helper).getOrDefault(block, 0), 0, "case du bloc restée après le meulage");
			assertNeighboursInWorld(helper, others, "après le meulage");
			Map<Item, Integer> expected = new HashMap<>(ConstructionTests.listOf(block));
			contents.forEach((item, count) -> expected.merge(item, count, Integer::sum));
			expected.forEach((item, count) -> helper.assertValueEqual(ConstructionTests.count(player, item)
				+ TopologyTests.droppedItems(helper, ThrusterChecks.zone(helper), item), count, "liste et contenu rendus une fois : " + item));
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Palette ------------------------------------------------------------------------------------------------

	/**
	 * Réécrit, dans le NBT d'un stockage, les entrées de palette du bloc {@code block} dont les propriétés contiennent {@code when}
	 * (toutes si vide) : leurs propriétés deviennent {@code properties}, comme les écrivait main. Renvoie le nombre d'entrées réécrites.
	 */
	private static int rewritePalette(Tag tag, Block block, Map<String, String> when, Map<String, String> properties) {
		int rewritten = 0;
		if (tag instanceof CompoundTag compound) {
			if (BuiltInRegistries.BLOCK.getKey(block).toString().equals(compound.getStringOr("Name", ""))
				&& compound.get("Properties") instanceof CompoundTag current && matches(current, when)) {
				CompoundTag replaced = new CompoundTag();
				properties.forEach(replaced::putString);
				compound.put("Properties", replaced);
				return 1;
			}
			for (String key : new ArrayList<>(compound.keySet())) {
				rewritten += rewritePalette(compound.get(key), block, when, properties);
			}
		} else if (tag instanceof ListTag list) {
			for (Tag element : List.copyOf(list)) {
				rewritten += rewritePalette(element, block, when, properties);
			}
		}
		return rewritten;
	}

	private static boolean matches(CompoundTag properties, Map<String, String> when) {
		for (Map.Entry<String, String> entry : when.entrySet()) {
			if (!entry.getValue().equals(properties.getStringOr(entry.getKey(), ""))) {
				return false;
			}
		}
		return true;
	}
}
