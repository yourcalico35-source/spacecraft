package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.ship.FootprintThrusterBlock;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.FlightModel;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Anciennes sauvegardes des propulseurs (le monde de test est jetable : aucune conversion, fiche 07 § A.5, fiches 08 et 09). Par le
 * vrai chemin de chargement, comme {@code RefineryMultiCellGameTests#oldRefinerySaveLoadsWithoutCrash} : le stockage d'un vaisseau
 * (propulseur, block entity et voisins) est encodé, sa palette réécrite comme l'écrivait main, puis relu par
 * {@link ShipBlockStorage#decode} (aucun {@code onPlace}). Le vaisseau apparaît, puis est désassemblé (pose silencieuse, sans
 * {@code onPlace} non plus) et le propulseur meulé dans le monde. Chaque test fige le comportement documenté et vérifie surtout
 * qu'aucune étape ne plante ni n'efface un bloc voisin.
 * <ul>
 *   <li>Atmosphérique de main, 1×1×3, platine (0, 0, 2) : la case 0 se relit en case avant, la case 1 (milieu) devient la case
 *       principale du 1×1×2 et la case 2 (ancienne platine, indice invalide) prend l'indice par défaut, celui de la case principale.
 *       Deux cases principales, donc deux block entities : poussée doublée, masse × 1,5 (trois cases à la moitié de la masse du
 *       bloc), liste de construction rendue deux fois au meulage.</li>
 *   <li>Ionique et hydrogène de main, d'une case ({@code facing}) : l'orientation manque et prend la valeur par défaut
 *       {@code north_up} (tuyère au nord, quel que soit l'ancien {@code facing}) ; case principale seule (la case avant n'est pas
 *       inventée) : poussée entière, masse moitié, liste rendue une fois.</li>
 * </ul>
 * Non couvert : un ancien propulseur posé dans le monde, relu depuis la palette d'un chunk (même codec des états ; accepté, monde
 * de test jetable).
 */
public class OldThrusterSaveGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	/** Origine du vaisseau dans la zone : il tient entre x = 2 et 4, y = 3 et 5, z = 2 et 6, loin des barrières. */
	private static final BlockPos ORIGIN = new BlockPos(3, 3, 3);

	/** Atmosphérique de main 1×1×3, relu en 1×1×2 avec deux cases principales. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldThreeCellAtmosphericLoadsWithoutCrash(GameTestHelper helper) {
		Block block = ModBlocks.ATMOSPHERIC_THRUSTER;
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		// Ancien 1×1×3 tuyère au nord : case 0 (avant) en z = 0, case 1 en z = 1, platine (case 2) en z = 2.
		BlockPos front = new BlockPos(0, 1, 0);
		BlockPos middle = new BlockPos(0, 1, 1);
		BlockPos oldMain = new BlockPos(0, 1, 2);
		Map<BlockPos, BlockState> neighbours = new LinkedHashMap<>();
		for (int z = 0; z <= 2; z++) {
			for (BlockPos pos : new BlockPos[] {new BlockPos(-1, 1, z), new BlockPos(1, 1, z), new BlockPos(0, 0, z), new BlockPos(0, 2, z)}) {
				neighbours.put(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		neighbours.put(front.north(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlockPos battery = oldMain.south();
		neighbours.put(battery, ModBlocks.BATTERY.defaultBlockState());
		// Poste de 6 cases tourné vers l'est, sa masse arrière contre la batterie : aucune de ses cases ne prend la place d'un voisin.
		neighbours.putAll(Cockpits.states(new BlockPos(2, 1, 3), Direction.EAST));

		ShipBlockStorage source = new ShipBlockStorage();
		neighbours.forEach(source::setBlockState);
		// Les cases 0 et 1 s'écrivaient comme aujourd'hui ; l'ancienne platine (indice 2) passe par un état de remplacement réécrit.
		source.setBlockState(front, thruster.cellState(thruster.mainState(ShapeOrientation.NORTH_UP), 0));
		source.setBlockState(middle, thruster.mainState(ShapeOrientation.NORTH_UP));
		BlockState placeholder = thruster.mainState(ShapeOrientation.SOUTH_UP);
		source.setBlockState(oldMain, placeholder);
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		source.setBlockEntityData(oldMain, new ThrusterBlockEntity(oldMain, placeholder).saveWithFullMetadata(registries));
		Tag saved = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
		helper.assertValueEqual(rewritePalette(saved, block, Map.of("orientation", "south_up"),
			Map.of("orientation", "north_up", "part", "2", "build_stage", "complete")), 1, "entrée de palette de l'ancienne platine réécrite");

		ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
		helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
		ShipBlockStorage storage = result.storage();
		helper.assertValueEqual(storage.blockCount(), neighbours.size() + 3, "blocs relus");
		helper.assertTrue(thruster.isCell(read(storage, front), ShapeOrientation.NORTH_UP, 0), "case 0 relue en case avant : " + read(storage, front));
		helper.assertTrue(thruster.isMain(read(storage, middle)), "case 1 relue en case principale : " + read(storage, middle));
		BlockState back = read(storage, oldMain);
		helper.assertTrue(back.is(block) && thruster.isMain(back), "indice 2 invalide relu en case principale : " + back);
		helper.assertValueEqual(FootprintBlock.orientation(back), ShapeOrientation.NORTH_UP, "orientation de l'ancienne platine");
		helper.assertValueEqual(BuildStage.of(back), BuildStage.COMPLETE, "palier de l'ancienne platine");
		assertNeighbours(helper, storage, neighbours);

		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.runAfterDelay(2, () -> {
			try {
				helper.assertTrue(TopologyTests.hosted(helper, ship, middle, ThrusterBlockEntity.class).nozzle() == Direction.NORTH, "tuyère (milieu)");
				helper.assertTrue(TopologyTests.hosted(helper, ship, oldMain, ThrusterBlockEntity.class).nozzle() == Direction.NORTH,
					"tuyère (ancienne platine)");
				helper.assertTrue(ship.blockEntityHost().get(front) == null, "block entity sur la case avant");
				assertThrusterMass(helper, ship, neighbours, block, 1.5);
				assertThrust(helper, ship, block, Direction.SOUTH, 2.0);
			} catch (RuntimeException | AssertionError failure) {
				ship.discard();
				throw failure;
			}
			disassembleAndGrind(helper, ship, block, neighbours, 2);
		});
	}

	/** Ionique de main, d'une case ({@code facing} est), relu en case principale seule {@code north_up}. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldSingleCellIonLoadsWithoutCrash(GameTestHelper helper) {
		oldSingleCellLoads(helper, ModBlocks.ION_THRUSTER);
	}

	/** Hydrogène de main, d'une case ({@code facing} est), relu en case principale seule {@code north_up}, alimentée par son dos. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldSingleCellHydrogenLoadsWithoutCrash(GameTestHelper helper) {
		oldSingleCellLoads(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	/**
	 * Propulseur d'une case de main ({@code facing} est, {@code build_stage}) entouré de voisins : la case où irait la case avant
	 * manquante (au nord) est une armure, qui doit rester ; au dos, un réservoir d'H2 (hydrogène) ou une armure ; batterie et poste
	 * sur les côtés.
	 */
	private static void oldSingleCellLoads(GameTestHelper helper, Block block) {
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		boolean hydrogen = thruster.type().usesHydrogen();
		BlockPos main = new BlockPos(0, 1, 0);
		Map<BlockPos, BlockState> neighbours = new LinkedHashMap<>();
		for (BlockPos pos : new BlockPos[] {main.east(), main.west(), main.below(), main.above(), main.north()}) {
			neighbours.put(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		neighbours.put(main.south(), hydrogen ? ModBlocks.HYDROGEN_TANK.defaultBlockState() : ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlockPos battery = main.east().south();
		neighbours.put(battery, ModBlocks.BATTERY.defaultBlockState());
		// Poste de 6 cases tourné vers le sud, sa masse arrière derrière l'armure ouest : aucune de ses cases ne prend la place d'un
		// voisin.
		neighbours.putAll(Cockpits.states(main.west().south(2), Direction.SOUTH));

		ShipBlockStorage source = new ShipBlockStorage();
		neighbours.forEach(source::setBlockState);
		BlockState placeholder = thruster.mainState(ShapeOrientation.SOUTH_UP);
		source.setBlockState(main, placeholder);
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		source.setBlockEntityData(main, new ThrusterBlockEntity(main, placeholder).saveWithFullMetadata(registries));
		Tag saved = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
		helper.assertValueEqual(rewritePalette(saved, block, Map.of(), Map.of("facing", "east", "build_stage", "complete")), 1,
			"entrée de palette du propulseur réécrite");

		ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
		helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
		ShipBlockStorage storage = result.storage();
		BlockState read = read(storage, main);
		helper.assertTrue(read.is(block) && thruster.isMain(read), "état relu : " + read);
		helper.assertValueEqual(FootprintBlock.orientation(read), ShapeOrientation.NORTH_UP, "orientation par défaut (facing perdu)");
		helper.assertValueEqual(BuildStage.of(read), BuildStage.COMPLETE, "palier relu");
		helper.assertValueEqual(storage.blockCount(), neighbours.size() + 1, "case principale seule (avec les voisins)");
		assertNeighbours(helper, storage, neighbours);

		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		if (hydrogen) {
			TopologyTests.hosted(helper, ship, main.south(), GasTankBlockEntity.class).setGasAmount(GasType.HYDROGEN, 1_000.0);
		}
		helper.runAfterDelay(2, () -> {
			try {
				helper.assertTrue(TopologyTests.hosted(helper, ship, main, ThrusterBlockEntity.class).nozzle() == Direction.NORTH,
					"tuyère au nord (l'ancien facing est est perdu)");
				assertThrusterMass(helper, ship, neighbours, block, 0.5);
				assertThrust(helper, ship, block, Direction.SOUTH, 1.0);
			} catch (RuntimeException | AssertionError failure) {
				ship.discard();
				throw failure;
			}
			disassembleAndGrind(helper, ship, block, neighbours, 1);
		});
	}

	// --- Contrôles ----------------------------------------------------------------------------------------------

	private static BlockState read(ShipBlockStorage storage, BlockPos pos) {
		return storage.getBlockState(pos.getX(), pos.getY(), pos.getZ());
	}

	private static void assertNeighbours(GameTestHelper helper, ShipBlockStorage storage, Map<BlockPos, BlockState> neighbours) {
		neighbours.forEach((pos, state) -> helper.assertTrue(read(storage, pos) == state, "voisin relu en " + pos.toShortString() + " : "
			+ read(storage, pos)));
	}

	/** Masse des cases du propulseur à bord : {@code factor} × masse de la définition du bloc (chaque case en porte 1 / cases). */
	private static void assertThrusterMass(GameTestHelper helper, ShipEntity ship, Map<BlockPos, BlockState> neighbours, Block block, double factor) {
		double others = 0.0;
		for (BlockState state : neighbours.values()) {
			others += BlockMass.of(state);
		}
		double thrusterMass = ship.physicsMass() - others;
		double expected = factor * FootprintThrusters.block(block).definition().massKg();
		helper.assertTrue(Math.abs(thrusterMass - expected) < 1.0e-6, "masse du propulseur à bord : " + thrusterMass + " kg, attendu " + expected);
	}

	/**
	 * Poussée disponible : seulement vers {@code direction}, {@code count} × poussée d'un propulseur (poussée maximale × efficacité
	 * dans l'air × énergie, ou × 1 pour l'hydrogène alimenté).
	 */
	private static void assertThrust(GameTestHelper helper, ShipEntity ship, Block block, Direction direction, double count) {
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		ThrusterType type = thruster.type();
		double max = thruster.definition().maxThrustN();
		double one = type.usesHydrogen() ? max
			: max * type.efficiency(AtmosphereModel.density(helper.getLevel(), ship.getY()))
				* ShipController.powerFactor(ship.blockEntityHost().grid().power().lastReport());
		helper.assertTrue(one > 0.0, "poussée d'un propulseur nulle");
		FlightModel model = ShipController.flightModel(ship);
		for (Direction side : Direction.values()) {
			double thrust = model.maxThrust()[side.ordinal()];
			double wanted = side == direction ? count * one : 0.0;
			helper.assertTrue(Math.abs(thrust - wanted) <= 1.0e-6 * count * one, "poussée disponible vers " + side + " : " + thrust + ", attendu "
				+ wanted);
		}
	}

	/** Blocs de la zone par bloc (les voisins doivent s'y retrouver tous, à chaque étape dans le monde). */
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

	private static Map<Block, Integer> expectedNeighbours(Map<BlockPos, BlockState> neighbours) {
		Map<Block, Integer> counts = new HashMap<>();
		neighbours.values().forEach(state -> counts.merge(state.getBlock(), 1, Integer::sum));
		return counts;
	}

	/**
	 * Désassemblage (pose silencieuse : aucune case ajoutée ni retirée), puis meulage dans le monde de chaque case principale de
	 * propulseur restante, jusqu'à la dernière : {@code mains} meulages, chacun rend la liste de construction du bloc une fois ;
	 * après chaque étape, tous les voisins sont là.
	 */
	private static void disassembleAndGrind(GameTestHelper helper, ShipEntity ship, Block block, Map<BlockPos, BlockState> neighbours, int mains) {
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		Map<Block, Integer> others = expectedNeighbours(neighbours);
		int cellsOnBoard = 0;
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-2, -2, -2), new BlockPos(2, 3, 4))) {
			cellsOnBoard += ship.getBlockState(pos).is(block) ? 1 : 0;
		}
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
		Map<Block, Integer> placed = census(helper);
		helper.assertValueEqual(placed.getOrDefault(block, 0), cellsOnBoard, "cases du propulseur posées par le désassemblage");
		others.forEach((kind, count) -> helper.assertValueEqual(placed.getOrDefault(kind, 0), count,
			"après le désassemblage : " + BuiltInRegistries.BLOCK.getKey(kind)));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(6, 1, 6));
		try {
			int ground = 0;
			while (true) {
				BlockPos main = null;
				for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
					BlockState state = helper.getBlockState(pos);
					if (state.is(block) && thruster.isMain(state)) {
						main = pos.immutable();
						break;
					}
				}
				if (main == null) {
					break;
				}
				helper.assertTrue(++ground <= mains, "plus de " + mains + " cases principales à meuler");
				SEBlockEntity entity = helper.getBlockEntity(main, ThrusterBlockEntity.class);
				helper.assertTrue(entity != null, "block entity de la case principale en " + main.toShortString());
				ConstructionTests.grind(ConstructionTests.context(helper, main), helper.absolutePos(main), new PlayerComponentSource(player), player,
					20_000);
				Map<Block, Integer> now = census(helper);
				int step = ground;
				others.forEach((kind, count) -> helper.assertValueEqual(now.getOrDefault(kind, 0), count,
					"après le meulage " + step + " : " + BuiltInRegistries.BLOCK.getKey(kind)));
			}
			helper.assertValueEqual(ground, mains, "cases principales meulées");
			helper.assertValueEqual(census(helper).getOrDefault(block, 0), 0, "case de propulseur restée (débris compris)");
			for (Map.Entry<Item, Integer> entry : ConstructionTests.listOf(block).entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey())
					+ TopologyTests.droppedItems(helper, ThrusterChecks.zone(helper), entry.getKey()), mains * entry.getValue(),
					"liste rendue " + mains + " fois : " + entry.getKey());
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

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
