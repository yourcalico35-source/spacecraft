package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Bras des tubes convoyeurs (retour de jeu du 2026-10-22 : « des fois le tube se connecte mal », les ressources passent mais
 * le tube est dessiné déconnecté). Une seule règle est vérifiée partout : un tube montre un bras vers une face <em>si et
 * seulement si</em> le réseau y voit une liaison, c'est-à-dire si les deux blocs ont un accès de convoyeur sur la face commune, vu
 * leur voisin (règle des constructeurs de réseaux de {@code ShipGrid} et {@code StaticGridManager}, réécrite ici par {@link #linked}).
 *
 * <p>Cas couverts : tube posé à côté de chaque bloc du mod à accès de convoyeur (chaque orientation, complet et squelette), le
 * voisin posé après le tube puis retiré, dans le monde et à bord ; soudure et meulage d'un tube ou d'un voisin ; outil de
 * construction à bord (chemin du joueur) ; pose depuis une projection, dans le monde et à bord ; assemblage puis désassemblage
 * droit, tourné de 90° et 180° et basculé, à côté d'un bloc du monde ; fusion droite, d'un quart de tour et basculée ;
 * scission ; relecture d'une sauvegarde aux bras périmés ; passage vers une autre dimension dans un repère tourné ; les 24
 * rotations axiales, les rotations et miroirs vanilla ; enfin, sur un réseau en arbre, « liaison du réseau construit ⇔ bras
 * affiché » (vaisseau et monde).
 */
public class ConveyorArmsGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final Direction[] DIRECTIONS = Direction.values();
	/** Nombre maximal d'écarts recopiés dans le message d'échec. */
	private static final int MAX_REPORTED = 25;

	/**
	 * Source de composants inépuisable qui ne se dit pas créative : la pose donne un squelette et la soudure progresse par
	 * paliers, comme pour un joueur en survie bien fourni.
	 */
	private static final ComponentSource STOCKED = new ComponentSource() {
		@Override
		public boolean tryTake(Item item) {
			return true;
		}

		@Override
		public boolean canAccept(Item item) {
			return true;
		}

		@Override
		public void reserve(Item item) {
		}

		@Override
		public void commit() {
		}

		@Override
		public boolean infinite() {
			return false;
		}

		@Override
		public boolean receivesItems() {
			return false;
		}
	};

	// --- Règle et vérifications ---------------------------------------------------------------------------

	/**
	 * Liaison de réseau entre deux voisins : chacun a un accès de convoyeur sur la face commune, vu le voisin (un bloc à empreinte ne
	 * relie une face interne qu'à la case attendue de son propre bloc, MULTICELL_DESIGN).
	 */
	static boolean linked(BlockState state, Direction side, BlockState neighbour) {
		return connectsTo(state, side, neighbour) && connectsTo(neighbour, side.getOpposite(), state);
	}

	private static boolean connectsTo(BlockState state, Direction side, BlockState neighbour) {
		return state.getBlock() instanceof ConveyorConnectable connectable && connectable.connectsConveyorTo(state, side, neighbour);
	}

	private static BooleanProperty arm(Direction side) {
		return ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(side);
	}

	/** Le tube {@code tube} avec les bras qu'impose la règle, d'après ses voisins. */
	static BlockState expectedTube(BlockState tube, Function<Direction, BlockState> neighbours) {
		BlockState result = tube;
		for (Direction side : DIRECTIONS) {
			result = result.setValue(arm(side), linked(tube, side, neighbours.apply(side)));
		}
		return result;
	}

	/** Écarts « bras affiché ⇔ liaison » des tubes parmi {@code positions}, lus par {@code blocks}. */
	static List<String> mismatches(Function<BlockPos, BlockState> blocks, Iterable<BlockPos> positions) {
		List<String> found = new ArrayList<>();
		for (BlockPos pos : positions) {
			BlockState state = blocks.apply(pos);
			if (!(state.getBlock() instanceof ConveyorTubeBlock)) {
				continue;
			}
			for (Direction side : DIRECTIONS) {
				BlockState neighbour = blocks.apply(pos.relative(side));
				boolean expected = linked(state, side, neighbour);
				if (state.getValue(arm(side)) != expected) {
					found.add("tube " + pos.toShortString() + " (" + BuildStage.of(state).getSerializedName() + ") côté " + side.getSerializedName()
						+ " : bras " + (expected ? "absent" : "affiché") + ", voisin " + describe(neighbour) + (expected ? " relié" : " non relié"));
				}
			}
		}
		return found;
	}

	/** Écarts dans tout un stockage de vaisseau. */
	static List<String> storageMismatches(ShipBlockStorage storage) {
		List<BlockPos> positions = new ArrayList<>();
		storage.forEachBlock((x, y, z, state) -> positions.add(new BlockPos(x, y, z)));
		return mismatches(storage::getBlockState, positions);
	}

	static List<String> shipMismatches(ShipEntity ship) {
		return storageMismatches(ship.getStorage());
	}

	/** Écarts dans toute la zone de test (positions relatives). */
	static List<String> worldMismatches(GameTestHelper helper) {
		List<BlockPos> positions = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 7, 7)) {
			positions.add(pos.immutable());
		}
		return mismatches(helper::getBlockState, positions);
	}

	private static void check(List<String> errors, String step, List<String> found) {
		for (String mismatch : found) {
			errors.add(step + " : " + mismatch);
		}
	}

	private static void assertNone(GameTestHelper helper, List<String> errors) {
		if (!errors.isEmpty()) {
			StringBuilder message = new StringBuilder(errors.size() + " écart(s) entre bras affichés et liaisons du réseau :");
			for (int i = 0; i < Math.min(errors.size(), MAX_REPORTED); i++) {
				message.append("\n  ").append(errors.get(i));
			}
			if (errors.size() > MAX_REPORTED) {
				message.append("\n  …");
			}
			helper.fail(message.toString());
		}
	}

	static String describe(BlockState state) {
		if (state.isAir()) {
			return "air";
		}
		StringBuilder name = new StringBuilder(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath());
		if (state.hasProperty(SEBlock.FACING)) {
			name.append('[').append(state.getValue(SEBlock.FACING).getSerializedName()).append(']');
		}
		if (BuildStage.isConstructible(state) && !BuildStage.isComplete(state)) {
			name.append(" (").append(BuildStage.of(state).getSerializedName()).append(')');
		}
		return name.toString();
	}

	/** Voisins à essayer : chaque bloc du mod à accès de convoyeur, dans chaque orientation, complet et en squelette. */
	static List<BlockState> neighbourVariants() {
		List<BlockState> variants = new ArrayList<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			Identifier key = BuiltInRegistries.BLOCK.getKey(block);
			if (!(block instanceof ConveyorConnectable) || !SpaceCraft.MOD_ID.equals(key.getNamespace())) {
				continue;
			}
			BlockState base = block.defaultBlockState();
			List<BlockState> oriented = new ArrayList<>();
			if (base.hasProperty(SEBlock.FACING)) {
				for (Direction facing : DIRECTIONS) {
					oriented.add(base.setValue(SEBlock.FACING, facing));
				}
			} else {
				oriented.add(base);
			}
			for (BlockState state : oriented) {
				variants.add(state);
				if (BuildStage.isConstructible(state)) {
					variants.add(state.setValue(BuildStage.PROPERTY, BuildStage.FRAME));
				}
			}
		}
		return variants;
	}

	/** État de pose d'un tube complet, comme {@code getStateForPlacement} : bras d'après les voisins lus par {@code blocks}. */
	private static BlockState placedTube(Function<BlockPos, BlockState> blocks, BlockPos pos) {
		return ConveyorTubeBlock.withConnections(ModBlocks.CONVEYOR_TUBE.defaultBlockState(), side -> blocks.apply(pos.relative(side)));
	}

	/** Bras de tous les tubes d'un stockage d'après la règle (plan ou vaisseau « bien formé » construit par un test). */
	private static void connectAll(ShipBlockStorage storage) {
		List<BlockPos> tubes = new ArrayList<>();
		storage.forEachBlock((x, y, z, state) -> {
			if (state.getBlock() instanceof ConveyorTubeBlock) {
				tubes.add(new BlockPos(x, y, z));
			}
		});
		for (BlockPos pos : tubes) {
			storage.setBlockState(pos, expectedTube(storage.getBlockState(pos), side -> storage.getBlockState(pos.relative(side))));
		}
	}

	private static BlockState tube() {
		return ModBlocks.CONVEYOR_TUBE.defaultBlockState();
	}

	private static BlockState facing(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	private static BlockState armor() {
		return ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	}

	private static void weldFully(GridContext context, BlockPos pos) {
		ConstructionTests.weld(context, pos, STOCKED, 4000);
	}

	// --- Monde ---------------------------------------------------------------------------------------------

	/**
	 * Monde : tube posé, puis chaque voisin à accès de convoyeur posé après lui (une face différente à chaque essai, les six
	 * orientations des blocs orientés : port tourné vers le tube ou non), puis retiré ; et le tube posé après le voisin.
	 */
	@GameTest(maxTicks = 20)
	public void worldNeighbourPlacedAfterTube(GameTestHelper helper) {
		List<String> errors = new ArrayList<>();
		List<BlockState> variants = neighbourVariants();
		helper.assertTrue(variants.size() >= 60, "blocs à accès de convoyeur trouvés : " + variants.size());
		BlockPos tube = new BlockPos(3, 3, 3);
		int index = 0;
		for (BlockState variant : variants) {
			Direction side = DIRECTIONS[index++ % DIRECTIONS.length];
			BlockPos other = tube.relative(side);
			String name = describe(variant) + " côté " + side.getSerializedName();
			helper.setBlock(tube, placedTube(helper::getBlockState, tube));
			helper.setBlock(other, variant);
			check(errors, "monde, " + name + " posé après le tube", mismatches(helper::getBlockState, List.of(tube, other)));
			helper.setBlock(other, Blocks.AIR);
			check(errors, "monde, " + name + " retiré", mismatches(helper::getBlockState, List.of(tube)));
			helper.setBlock(tube, Blocks.AIR);
			helper.setBlock(other, variant);
			helper.setBlock(tube, placedTube(helper::getBlockState, tube));
			check(errors, "monde, tube posé après " + name, mismatches(helper::getBlockState, List.of(tube, other)));
			helper.setBlock(other, Blocks.AIR);
			helper.setBlock(tube, Blocks.AIR);
		}
		assertNone(helper, errors);
		helper.succeed();
	}

	/**
	 * Monde : tube posé en squelette par l'outil de construction (forme calculée comme s'il était complet) entre un tube et
	 * un cargo ; soudé jusqu'au bout ; meulé sous complet ; meulé jusqu'au retrait. Même chose avec une jonction en voisin.
	 */
	@GameTest(maxTicks = 20)
	public void worldWeldingAndGrindingUpdateArms(GameTestHelper helper) {
		List<String> errors = new ArrayList<>();
		BlockPos left = new BlockPos(2, 2, 3);
		BlockPos middle = new BlockPos(3, 2, 3);
		BlockPos right = new BlockPos(4, 2, 3);
		helper.setBlock(left, placedTube(helper::getBlockState, left));
		helper.setBlock(right, ModBlocks.SMALL_CARGO_CONTAINER);
		BlockPos abs = helper.absolutePos(middle);
		GridContext context = ConstructionTests.context(helper, middle);
		ConstructionService.PlaceResult placed = ConstructionService.placeFrame(context, abs, placedTube(helper::getBlockState, middle), STOCKED, null,
			ItemStack.EMPTY);
		helper.assertTrue(placed.placed() && BuildStage.of(helper.getBlockState(middle)) == BuildStage.FRAME, "squelette de tube posé");
		check(errors, "monde, tube en squelette", worldMismatches(helper));
		weldFully(context, abs);
		helper.assertTrue(BuildStage.isComplete(helper.getBlockState(middle)), "tube soudé");
		check(errors, "monde, tube soudé", worldMismatches(helper));
		ConstructionDefinition def = ConstructionDefinitions.get(helper.getBlockState(middle));
		ConstructionService.grind(context, abs, STOCKED, def.weldPerTick(ConstructionSettings.grinderSpeed), (Player) null);
		helper.assertTrue(!BuildStage.isOperational(helper.getBlockState(middle)), "tube meulé sous complet : " + helper.getBlockState(middle));
		check(errors, "monde, tube meulé", worldMismatches(helper));
		ConstructionTests.grind(context, abs, STOCKED, null, 4000);
		helper.assertTrue(helper.getBlockState(middle).isAir(), "tube retiré par la meuleuse");
		check(errors, "monde, tube retiré", worldMismatches(helper));

		// Jonction voisine posée en squelette puis soudée : le bras du tube n'apparaît qu'une fois la jonction complète.
		BlockPos junction = new BlockPos(2, 3, 3);
		ConstructionService.placeFrame(ConstructionTests.context(helper, junction), helper.absolutePos(junction),
			ModBlocks.CONVEYOR_JUNCTION.defaultBlockState(), STOCKED, null, ItemStack.EMPTY);
		check(errors, "monde, jonction en squelette", worldMismatches(helper));
		weldFully(ConstructionTests.context(helper, junction), helper.absolutePos(junction));
		check(errors, "monde, jonction soudée", worldMismatches(helper));
		assertNone(helper, errors);
		helper.succeed();
	}

	/** Projecteur du monde orienté, alimenté par une batterie posée au sud, plan chargé. */
	private static ProjectorBlockEntity worldProjector(GameTestHelper helper, BlockPos pos, BlueprintData plan) {
		helper.setBlock(pos.south(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos.south(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(pos, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		return projector;
	}

	private static BlueprintData capture(ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), "Tubes", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
	}

	/**
	 * Monde, projection : plan (projecteur, deux tubes, cargo, tube au-dessus) aux bras bien formés ; chaque case est posée en
	 * squelette depuis la projection puis soudée, dans l'ordre d'appui. Un tube posé avant son voisin ne doit pas montrer le
	 * bras du plan vers une case encore vide.
	 */
	@GameTest(maxTicks = 200)
	public void worldProjectionBuildsConnectedTubes(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), tube());
		storage.setBlockState(new BlockPos(2, 0, 0), tube());
		storage.setBlockState(new BlockPos(3, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 1, 0), tube());
		connectAll(storage);
		BlockPos projectorPos = new BlockPos(1, 2, 2);
		ProjectorBlockEntity projector = worldProjector(helper, projectorPos, capture(storage));
		List<BlockPos> order = List.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0), new BlockPos(2, 1, 0), new BlockPos(3, 0, 0));
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			List<String> errors = new ArrayList<>();
			for (BlockPos planPos : order) {
				BlockPos cell = projectorPos.offset(planPos);
				BlockPos abs = helper.absolutePos(cell);
				GridContext context = ConstructionTests.context(helper, cell);
				ProjectionService.Buildable buildable = ProjectionService.buildableAt(context, abs);
				helper.assertTrue(buildable != null, "case projetée " + cell.toShortString() + " posable");
				helper.assertTrue(ProjectionService.place(context, abs, buildable, STOCKED, null, ItemStack.EMPTY).placed(), "case posée");
				check(errors, "monde, squelette projeté en " + cell.toShortString(), worldMismatches(helper));
				weldFully(context, abs);
				check(errors, "monde, case projetée soudée en " + cell.toShortString(), worldMismatches(helper));
			}
			assertNone(helper, errors);
			helper.succeed();
		});
	}

	// --- Vaisseau : poses, soudure, outil -----------------------------------------------------------------------

	/** Vaisseau « potence » : rangée d'armure (0..2, 0, 0) ; le tube d'essai en (1, 0, 1) n'a que l'armure au nord. */
	private static final BlockPos GALLOWS_TUBE = new BlockPos(1, 0, 1);

	private static ShipEntity gallows(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 0), armor());
		return TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
	}

	/**
	 * À bord : tube posé (état de pose lu dans le vaisseau), puis chaque voisin à accès de convoyeur posé après lui (faces est,
	 * ouest, sud, haut, bas à tour de rôle, chaque orientation, complet et squelette), puis retiré ; et le tube posé après le
	 * voisin. C'est le cas du joueur : à bord, aucune mise à jour de voisinage ne recalculait les bras.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void shipNeighbourPlacedAfterTube(GameTestHelper helper) {
		ShipEntity ship = gallows(helper);
		List<String> errors = new ArrayList<>();
		Direction[] sides = {Direction.EAST, Direction.WEST, Direction.SOUTH, Direction.UP, Direction.DOWN};
		int index = 0;
		try {
			for (BlockState variant : neighbourVariants()) {
				Direction side = sides[index++ % sides.length];
				BlockPos other = GALLOWS_TUBE.relative(side);
				String name = describe(variant) + " côté " + side.getSerializedName();
				ship.setBlockState(GALLOWS_TUBE, placedTube(ship::getBlockState, GALLOWS_TUBE));
				ship.setBlockState(other, variant);
				check(errors, "à bord, " + name + " posé après le tube", shipMismatches(ship));
				ship.setBlockState(other, Blocks.AIR.defaultBlockState());
				check(errors, "à bord, " + name + " retiré", shipMismatches(ship));
				ship.setBlockState(GALLOWS_TUBE, Blocks.AIR.defaultBlockState());
				ship.setBlockState(other, variant);
				ship.setBlockState(GALLOWS_TUBE, placedTube(ship::getBlockState, GALLOWS_TUBE));
				check(errors, "à bord, tube posé après " + name, shipMismatches(ship));
				ship.setBlockState(GALLOWS_TUBE, Blocks.AIR.defaultBlockState());
				ship.setBlockState(other, Blocks.AIR.defaultBlockState());
			}
			assertNone(helper, errors);
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * À bord, par le contexte de grille (outil de construction, soudeuses) : tube en squelette entre un tube et un cargo ; soudé ;
	 * meulé sous complet ; meulé jusqu'au retrait ; jonction voisine en squelette puis soudée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void shipWeldingAndGrindingUpdateArms(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(4, 0, 0), armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 3));
		List<String> errors = new ArrayList<>();
		try {
			GridContext context = ship.gridContext();
			BlockPos left = new BlockPos(1, 1, 0);
			BlockPos middle = new BlockPos(2, 1, 0);
			BlockPos right = new BlockPos(3, 1, 0);
			ship.setBlockState(left, placedTube(ship::getBlockState, left));
			ship.setBlockState(right, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
			ConstructionService.PlaceResult placed = ConstructionService.placeFrame(context, middle, placedTube(ship::getBlockState, middle), STOCKED,
				null, ItemStack.EMPTY);
			helper.assertTrue(placed.placed() && BuildStage.of(ship.getBlockState(middle)) == BuildStage.FRAME, "squelette de tube posé à bord");
			check(errors, "à bord, tube en squelette", shipMismatches(ship));
			weldFully(context, middle);
			helper.assertTrue(BuildStage.isComplete(ship.getBlockState(middle)), "tube soudé à bord");
			check(errors, "à bord, tube soudé", shipMismatches(ship));
			ConstructionDefinition def = ConstructionDefinitions.get(ship.getBlockState(middle));
			ConstructionService.grind(context, middle, STOCKED, def.weldPerTick(ConstructionSettings.grinderSpeed), (Player) null);
			helper.assertTrue(!BuildStage.isOperational(ship.getBlockState(middle)), "tube meulé sous complet : " + ship.getBlockState(middle));
			check(errors, "à bord, tube meulé", shipMismatches(ship));
			ConstructionTests.grind(context, middle, STOCKED, null, 4000);
			helper.assertTrue(ship.getBlockState(middle).isAir(), "tube retiré par la meuleuse");
			check(errors, "à bord, tube retiré", shipMismatches(ship));
			BlockPos junction = left.above();
			ConstructionService.placeFrame(context, junction, ModBlocks.CONVEYOR_JUNCTION.defaultBlockState(), STOCKED, null, ItemStack.EMPTY);
			check(errors, "à bord, jonction en squelette", shipMismatches(ship));
			weldFully(context, junction);
			check(errors, "à bord, jonction soudée", shipMismatches(ship));
			assertNone(helper, errors);
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * À bord, chemin complet du joueur en survie : outil de construction (paquet d'interaction), deux tubes côte à côte posés en
	 * squelette sur le pont puis soudés avec les composants de l'inventaire, puis un cargo posé à côté du second.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void shipConstructionToolPath(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		List<String> errors = new ArrayList<>();
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
			ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(clicked.above().west(2)), -90.0F, 30.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.CONVEYOR_TUBE),
				ConstructionSelectPayload.AUTO);
			ConstructionTests.giveList(player, ModBlocks.CONVEYOR_TUBE);
			ConstructionTests.giveList(player, ModBlocks.CONVEYOR_TUBE);
			PlayerComponentSource source = new PlayerComponentSource(player);
			for (int i = 0; i < 2; i++) {
				BlockPos deck = clicked.east(i);
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, deck, Direction.UP, ShipInteractPayload.Action.PLACE));
				helper.assertTrue(ship.getBlockState(deck.above()).is(ModBlocks.CONVEYOR_TUBE), "tube " + i + " posé à l'outil");
				check(errors, "outil, tube " + i + " en squelette", shipMismatches(ship));
				ConstructionTests.weld(ship.gridContext(), deck.above(), source, 400);
				helper.assertTrue(BuildStage.isComplete(ship.getBlockState(deck.above())), "tube " + i + " soudé : " + ship.getBlockState(deck.above()));
				check(errors, "outil, tube " + i + " soudé", shipMismatches(ship));
			}
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.SMALL_CARGO_CONTAINER),
				ConstructionSelectPayload.AUTO);
			ConstructionTests.giveList(player, ModBlocks.SMALL_CARGO_CONTAINER);
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked.east(2), Direction.UP, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(clicked.east(2).above()).is(ModBlocks.SMALL_CARGO_CONTAINER), "cargo posé à l'outil");
			check(errors, "outil, cargo en squelette posé après le tube", shipMismatches(ship));
			assertNone(helper, errors);
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * À bord, projection : vaisseau (pont, batterie, projecteur, deux tubes, cargo, tube latéral, jonction) capturé ; les blocs
	 * du réseau retirés puis reposés en squelette depuis la projection et soudés, un par un.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void shipProjectionBuildsConnectedTubes(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(4, 0, 2), armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 2), facing(ModBlocks.PROJECTOR, Direction.EAST));
		List<BlockPos> network = List.of(new BlockPos(1, 1, 2), new BlockPos(2, 1, 2), new BlockPos(3, 1, 2), new BlockPos(2, 1, 1),
			new BlockPos(2, 2, 2));
		storage.setBlockState(network.get(0), tube());
		storage.setBlockState(network.get(1), tube());
		storage.setBlockState(network.get(2), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(network.get(3), tube());
		storage.setBlockState(network.get(4), ModBlocks.CONVEYOR_JUNCTION.defaultBlockState());
		connectAll(storage);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProjectorBlockEntity projector = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 2), ProjectorBlockEntity.class);
		projector.setPlan(capture(ship.getStorage()));
		for (BlockPos pos : network) {
			ship.setBlockState(pos, Blocks.AIR.defaultBlockState());
		}
		helper.runAfterDelay(5, () -> {
			List<String> errors = new ArrayList<>();
			try {
				helper.assertTrue(projector.isProjecting(), "projette à bord");
				GridContext context = ship.gridContext();
				for (BlockPos cell : network) {
					ProjectionService.Buildable buildable = ProjectionService.buildableAt(context, cell);
					helper.assertTrue(buildable != null, "case de bord " + cell.toShortString() + " posable");
					helper.assertTrue(ProjectionService.place(context, cell, buildable, STOCKED, null, ItemStack.EMPTY).placed(), "case posée");
					check(errors, "à bord, squelette projeté en " + cell.toShortString(), shipMismatches(ship));
					weldFully(context, cell);
					check(errors, "à bord, case projetée soudée en " + cell.toShortString(), shipMismatches(ship));
				}
				assertNone(helper, errors);
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Assemblage, désassemblage, fusion, scission ----------------------------------------------------------------

	private static BlockPos anyMember(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 7, 7)) {
			if (helper.getBlockState(pos).is(GridMembership.GRID_MEMBER)) {
				return pos.immutable();
			}
		}
		throw helper.assertionException("aucun bloc de grille dans la zone");
	}

	private static ShipEntity assemble(GameTestHelper helper, BlockPos relative) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(relative));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/**
	 * Monde → vaisseau → monde : réseau sur un pont (tubes, cargo, connecteur dont le port regarde un tube, canon gatling qui
	 * lui tourne le dos, jonction) ; assemblé ; un cargo du monde posé contre l'emplacement d'un tube ; désassemblé sur place,
	 * puis réassemblé et désassemblé tourné de 90° et de 180° autour de la verticale, et basculé de 90° autour de X et de Z.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void assemblyAndDisassemblyKeepArms(GameTestHelper helper) {
		List<String> errors = new ArrayList<>();
		for (int x = 3; x <= 5; x++) {
			for (int z = 3; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 3, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		for (BlockPos pos : List.of(new BlockPos(3, 4, 4), new BlockPos(4, 4, 4))) {
			helper.setBlock(pos, placedTube(helper::getBlockState, pos));
		}
		helper.setBlock(new BlockPos(5, 4, 4), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(new BlockPos(4, 4, 3), facing(ModBlocks.CONNECTOR, Direction.SOUTH));
		helper.setBlock(new BlockPos(4, 4, 5), facing(ModBlocks.GATLING_GUN, Direction.SOUTH));
		helper.setBlock(new BlockPos(4, 5, 4), ModBlocks.CONVEYOR_JUNCTION);
		check(errors, "monde avant assemblage", worldMismatches(helper));
		ShipEntity ship = assemble(helper, new BlockPos(4, 3, 4));
		check(errors, "à bord après assemblage", shipMismatches(ship));
		helper.setBlock(new BlockPos(2, 4, 4), ModBlocks.SMALL_CARGO_CONTAINER);
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		check(errors, "monde après désassemblage contre un cargo du monde", worldMismatches(helper));
		Map<String, Quaterniond> rotations = new java.util.LinkedHashMap<>();
		rotations.put("90° autour de Y", new Quaterniond().rotationY(Math.PI / 2.0));
		rotations.put("180° autour de Y", new Quaterniond().rotationY(Math.PI));
		rotations.put("basculé de 90° autour de X", new Quaterniond().rotationX(Math.PI / 2.0));
		rotations.put("basculé de 90° autour de Z", new Quaterniond().rotationZ(-Math.PI / 2.0));
		for (Map.Entry<String, Quaterniond> rotation : rotations.entrySet()) {
			ShipEntity again = assemble(helper, anyMember(helper));
			check(errors, "à bord réassemblé avant « " + rotation.getKey() + " »", shipMismatches(again));
			again.setPose(again.getTransform().position(), rotation.getValue());
			ShipOperationResult turned = ShipDisassembler.disassemble(again);
			helper.assertTrue(turned.success(), "désassemblage " + rotation.getKey() + " refusé : " + turned.message().getString());
			check(errors, "monde après désassemblage " + rotation.getKey(), worldMismatches(helper));
		}
		assertNone(helper, errors);
		helper.succeed();
	}

	/** Pose A pour que son bloc de fusion soit exactement devant celui de S par {@code rotation} (repère de A → repère de S). */
	private static void align(ShipEntity s, BlockPos sBlock, Direction sFacing, ShipEntity a, BlockPos aBlock, AxisRotation rotation) {
		LocalMapping mapping = LocalMapping.merge(rotation, aBlock, sBlock, sFacing);
		Vec3 center = new Vec3(a.getCenterOfMass().x(), a.getCenterOfMass().y(), a.getCenterOfMass().z());
		Vec3 inS = mapping.apply(center);
		Vector3d world = s.getTransform().localToWorld(inS.x, inS.y, inS.z, new Vector3d());
		a.setPose(world, new Quaterniond(s.getTransform().rotation()).mul(rotation.toQuaternion()));
	}

	private static BlockState mergeBlock(Direction facing) {
		return facing(ModBlocks.MERGE_BLOCK, facing);
	}

	/** Fusionne A dans S (bloc de fusion de S tourné vers {@code sFacing}), vérifie que {@code seam} de A arrive en {@code expected}. */
	private static void mergeCase(GameTestHelper helper, List<String> errors, String label, ShipBlockStorage sStorage, BlockPos sBlock, Direction sFacing,
			ShipBlockStorage aStorage, BlockPos aBlock, AxisRotation rotation, BlockPos seam, BlockPos expected) {
		connectAll(sStorage);
		connectAll(aStorage);
		ShipEntity s = TopologyTests.spawn(helper, sStorage, new BlockPos(1, 2, 1));
		ShipEntity a = TopologyTests.spawn(helper, aStorage, new BlockPos(2, 20, 2));
		try {
			check(errors, label + ", S avant fusion", shipMismatches(s));
			check(errors, label + ", A avant fusion", shipMismatches(a));
			helper.assertValueEqual(LocalMapping.merge(rotation, aBlock, sBlock, sFacing).apply(seam), expected, label + " : point de jonction");
			align(s, sBlock, sFacing, a, aBlock, rotation);
			helper.assertValueEqual(MergeService.merge(s, sBlock, a, aBlock), MergeService.Result.MERGED, label + " : fusion");
			check(errors, label + ", après fusion", shipMismatches(s));
		} finally {
			s.discard();
			a.discard();
		}
	}

	/**
	 * Fusion droite, d'un quart de tour et basculée : un cargo de l'absorbé arrive contre un tube du survivant, qui doit
	 * montrer son bras ; les tubes de l'absorbé arrivent tournés.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void mergeLinksTubesAcrossTheSeam(GameTestHelper helper) {
		List<String> errors = new ArrayList<>();
		BlockState cargo = ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState();
		BlockPos sBlock = new BlockPos(4, 0, 1);

		ShipBlockStorage s = new ShipBlockStorage();
		TopologyTests.box(s, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), armor());
		s.setBlockState(sBlock, mergeBlock(Direction.EAST));
		s.setBlockState(new BlockPos(2, 1, 1), cargo);
		s.setBlockState(new BlockPos(3, 1, 1), tube());
		s.setBlockState(new BlockPos(4, 1, 1), tube());
		ShipBlockStorage a = new ShipBlockStorage();
		a.setBlockState(BlockPos.ZERO, mergeBlock(Direction.WEST));
		a.setBlockState(new BlockPos(0, 1, 0), cargo);
		a.setBlockState(new BlockPos(1, 0, 0), armor());
		a.setBlockState(new BlockPos(1, 1, 0), tube());
		mergeCase(helper, errors, "fusion droite", s, sBlock, Direction.EAST, a, BlockPos.ZERO, AxisRotation.IDENTITY, new BlockPos(0, 1, 0),
			new BlockPos(5, 1, 1));

		AxisRotation quarter = AxisRotation.nearest(new Quaterniond().rotateY(Math.PI / 2.0));
		ShipBlockStorage s2 = new ShipBlockStorage();
		TopologyTests.box(s2, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), armor());
		s2.setBlockState(sBlock, mergeBlock(Direction.EAST));
		s2.setBlockState(new BlockPos(3, 1, 1), tube());
		s2.setBlockState(new BlockPos(4, 1, 1), tube());
		ShipBlockStorage a2 = new ShipBlockStorage();
		a2.setBlockState(BlockPos.ZERO, mergeBlock(Direction.NORTH));
		a2.setBlockState(new BlockPos(0, 1, 0), cargo);
		a2.setBlockState(new BlockPos(0, 0, 1), armor());
		a2.setBlockState(new BlockPos(0, 1, 1), tube());
		a2.setBlockState(new BlockPos(1, 1, 1), tube());
		mergeCase(helper, errors, "fusion d'un quart de tour", s2, sBlock, Direction.EAST, a2, BlockPos.ZERO, quarter, new BlockPos(0, 1, 0),
			new BlockPos(5, 1, 1));

		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotateZ(-Math.PI / 2.0));
		BlockPos up = new BlockPos(1, 1, 1);
		ShipBlockStorage s3 = new ShipBlockStorage();
		TopologyTests.box(s3, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), armor());
		s3.setBlockState(up, mergeBlock(Direction.UP));
		s3.setBlockState(new BlockPos(1, 1, 2), tube());
		s3.setBlockState(new BlockPos(0, 1, 2), cargo);
		ShipBlockStorage a3 = new ShipBlockStorage();
		a3.setBlockState(BlockPos.ZERO, mergeBlock(Direction.EAST));
		a3.setBlockState(new BlockPos(0, 0, 1), cargo);
		a3.setBlockState(new BlockPos(0, 0, 2), tube());
		a3.setBlockState(new BlockPos(-1, 0, 2), tube());
		mergeCase(helper, errors, "fusion basculée", s3, up, Direction.UP, a3, BlockPos.ZERO, tilt, new BlockPos(0, 0, 1), new BlockPos(1, 2, 2));
		assertNone(helper, errors);
		helper.succeed();
	}

	/**
	 * Scission : ligne armure, tube, tube, tube, cargo ; le tube du milieu retiré coupe le vaisseau en deux. Les tubes de part et
	 * d'autre de la coupe, dans le reste comme dans le morceau, perdent leur bras vers la case vidée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void splitRetractsArmsAtTheCut(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), armor());
		storage.setBlockState(new BlockPos(1, 0, 0), tube());
		storage.setBlockState(new BlockPos(2, 0, 0), tube());
		storage.setBlockState(new BlockPos(3, 0, 0), tube());
		storage.setBlockState(new BlockPos(4, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		connectAll(storage);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 3));
		List<String> errors = new ArrayList<>();
		ShipEntity piece = null;
		try {
			TopologyTests.removeAndSplit(ship, new BlockPos(2, 0, 0));
			piece = TopologyTests.onlyChild(helper, ship);
			check(errors, "reste après scission", shipMismatches(ship));
			check(errors, "morceau détaché", shipMismatches(piece));
			assertNone(helper, errors);
		} finally {
			ship.discard();
			if (piece != null) {
				piece.discard();
			}
		}
		helper.succeed();
	}

	// --- Relecture, passage de dimension ----------------------------------------------------------------------------

	/** Stockage aux bras périmés, comme dans les sauvegardes d'avant le correctif. */
	private static ShipBlockStorage staleStorage() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 0), armor());
		BlockState allArms = tube();
		for (Direction side : DIRECTIONS) {
			allArms = allArms.setValue(arm(side), true);
		}
		// Bras vers le vide et vers l'armure, aucun vers le tube voisin.
		storage.setBlockState(new BlockPos(1, 1, 0), allArms);
		// Aucun bras alors qu'un tube et un cargo le touchent.
		storage.setBlockState(new BlockPos(2, 1, 0), tube());
		storage.setBlockState(new BlockPos(3, 1, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		// Squelette qui montre des bras (forme d'avant le correctif).
		storage.setBlockState(new BlockPos(2, 2, 0), allArms.setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		return storage;
	}

	/**
	 * Relecture d'une sauvegarde de vaisseau aux bras périmés (migration douce) : les bras sont recalculés au chargement, le
	 * reste du stockage est inchangé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void reloadRecomputesStaleArms(GameTestHelper helper) {
		ShipBlockStorage good = new ShipBlockStorage();
		TopologyTests.box(good, new BlockPos(0, 0, 0), new BlockPos(3, 0, 0), armor());
		ShipEntity ship = TopologyTests.spawn(helper, good, new BlockPos(1, 3, 3));
		CompoundTag saved = TopologyTests.save(helper, ship);
		ship.discard();
		ShipBlockStorage stale = staleStorage();
		helper.assertTrue(!storageMismatches(stale).isEmpty(), "le stockage d'essai devrait être incohérent");
		saved.put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, stale).getOrThrow());
		ShipEntity reloaded = TopologyTests.read(helper, saved);
		List<String> errors = new ArrayList<>();
		check(errors, "vaisseau relu", shipMismatches(reloaded));
		helper.assertValueEqual(reloaded.getStorage().blockCount(), stale.blockCount(), "blocs relus");
		assertNone(helper, errors);
		helper.succeed();
	}

	/**
	 * Passage vers une autre dimension dans un repère tourné (comme une frontière de tranche ou la Terre-cube) d'un vaisseau aux
	 * bras périmés en mémoire : le vaisseau recréé à l'arrivée a des bras cohérents (la pose seule tourne, pas les états).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void transitWithRotatedFrameKeepsArms(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipBlockStorage good = new ShipBlockStorage();
		TopologyTests.box(good, new BlockPos(0, 0, 0), new BlockPos(3, 0, 0), armor());
		ShipEntity ship = TopologyTests.spawn(helper, good, new BlockPos(1, 3, 3));
		// Écriture brute dans le stockage (contourne ShipEntity#setBlockState) : état d'un vaisseau d'avant le correctif.
		staleStorage().forEachBlock((x, y, z, state) -> ship.getStorage().setBlockState(x, y, z, state));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		helper.startSequence()
			.thenExecute(() -> OrbitGameTests.forceNether(nether, destination, true))
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				ShipEntity moved = ShipTransfer.transfer(ship, nether, destination, new Quaterniond().rotationX(Math.PI / 2.0), null);
				try {
					helper.assertTrue(moved != null && moved.level() == nether, "transfert refusé");
					List<String> errors = new ArrayList<>();
					check(errors, "vaisseau arrivé dans un repère tourné", shipMismatches(moved));
					assertNone(helper, errors);
				} finally {
					if (moved != null) {
						moved.discard();
					}
					ship.discard();
					OrbitGameTests.forceNether(nether, destination, false);
				}
			})
			.thenSucceed();
	}

	// --- Rotations et miroirs -----------------------------------------------------------------------------------------

	/** Petit réseau en croix, aux bras bien formés, avec des blocs orientés (ports vers le tube ou non) et un squelette. */
	private static ShipBlockStorage crossNetwork() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, tube());
		for (Direction side : DIRECTIONS) {
			storage.setBlockState(BlockPos.ZERO.relative(side), tube());
		}
		storage.setBlockState(new BlockPos(2, 0, 0), ModBlocks.CONVEYOR_JUNCTION.defaultBlockState());
		storage.setBlockState(new BlockPos(-2, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 2, 0), facing(ModBlocks.CONNECTOR, Direction.DOWN));
		// Propulseur à hydrogène de 1×1×2, tuyère en bas : dos (port du dessus) sous le tube, avant en (0, -3, 0).
		FootprintThrusters.put(storage, ModBlocks.HYDROGEN_THRUSTER, new BlockPos(0, -2, 0), Direction.DOWN);
		storage.setBlockState(new BlockPos(0, 0, 2), facing(ModBlocks.GATLING_GUN, Direction.SOUTH));
		storage.setBlockState(new BlockPos(0, 0, -2), tube().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		storage.setBlockState(new BlockPos(1, 1, 0), facing(ModBlocks.AIR_VENT, Direction.WEST));
		storage.setBlockState(new BlockPos(1, 0, 1), facing(ModBlocks.SHIP_WELDER, Direction.EAST));
		storage.setBlockState(new BlockPos(-1, 0, -1), facing(ModBlocks.ROTOR, Direction.NORTH));
		connectAll(storage);
		return storage;
	}

	@FunctionalInterface
	private interface StateTransform {
		BlockState apply(BlockState state);
	}

	private static ShipBlockStorage transformed(ShipBlockStorage source, Function<BlockPos, BlockPos> positions, StateTransform states,
			List<String> errors, String label) {
		ShipBlockStorage result = new ShipBlockStorage();
		source.forEachBlock((x, y, z, state) -> {
			BlockState turned = states.apply(state);
			if (turned == null) {
				errors.add(label + " : " + describe(state) + " non tournable");
				return;
			}
			result.setBlockState(positions.apply(new BlockPos(x, y, z)), turned);
		});
		return result;
	}

	/**
	 * Les 24 rotations axiales (plans, désassemblage, fusion), les rotations et les miroirs vanilla (structures) gardent la
	 * règle : un réseau bien formé reste bien formé une fois tourné.
	 */
	@GameTest(maxTicks = 20)
	public void rotationsAndMirrorsKeepArmsConsistent(GameTestHelper helper) {
		ShipBlockStorage network = crossNetwork();
		List<String> errors = new ArrayList<>();
		check(errors, "réseau d'origine", storageMismatches(network));
		for (AxisRotation rotation : AxisRotation.ALL) {
			Function<BlockPos, BlockPos> move = pos -> rotation.apply(pos.getX(), pos.getY(), pos.getZ());
			String label = "rotation axiale " + rotation;
			check(errors, label + " (plan)", storageMismatches(transformed(network, move, state -> BlueprintData.rotate(state, rotation), errors, label)));
			check(errors, label + " (désassemblage)",
				storageMismatches(transformed(network, move, state -> ShipDisassembler.rotate(state, rotation), errors, label)));
		}
		for (Rotation rotation : Rotation.values()) {
			String label = "rotation vanilla " + rotation;
			check(errors, label, storageMismatches(transformed(network, pos -> pos.rotate(rotation), state -> state.rotate(rotation), errors, label)));
		}
		for (Mirror mirror : Mirror.values()) {
			String label = "miroir vanilla " + mirror;
			Function<BlockPos, BlockPos> move = switch (mirror) {
				case LEFT_RIGHT -> pos -> new BlockPos(pos.getX(), pos.getY(), -pos.getZ());
				case FRONT_BACK -> pos -> new BlockPos(-pos.getX(), pos.getY(), pos.getZ());
				default -> pos -> pos;
			};
			check(errors, label, storageMismatches(transformed(network, move, state -> state.mirror(mirror), errors, label)));
		}
		assertNone(helper, errors);
		helper.succeed();
	}

	// --- Réseau construit ⇔ bras affiché ------------------------------------------------------------------------------

	/**
	 * Réseau en arbre (aucune boucle : deux voisins sont dans le même réseau si et seulement s'ils sont directement reliés) :
	 * cargo, tubes, réacteur, connecteur port contre un tube, canon dos à un tube, jonction et tube en squelette, propulseur
	 * à hydrogène tuyère contre un tube, kit de survie couché, un port de flanc sur un tube. Pour chaque tube et chaque voisin à accès de convoyeur : bras affiché ⇔ même réseau
	 * construit par la grille.
	 */
	private static ShipBlockStorage treeNetwork() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(6, 0, 4), armor());
		storage.setBlockState(new BlockPos(0, 1, 2), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		for (int x = 1; x <= 5; x++) {
			storage.setBlockState(new BlockPos(x, 1, 2), tube());
		}
		// Petit réacteur 2×2×2 (case principale (7, 1, 2), est en haut) : son port du dos, case (0,0,1) en (6, 1, 2), regarde l'ouest,
		// contre le tube (5, 1, 2) ; l'autre port (case (1,0,0), en (7, 1, 3)) donne au sud, sur rien.
		Footprints.put(storage, ModBlocks.SMALL_REACTOR, new BlockPos(7, 1, 2), ShapeOrientation.EAST_UP);
		storage.setBlockState(new BlockPos(1, 1, 1), facing(ModBlocks.CONNECTOR, Direction.SOUTH));
		storage.setBlockState(new BlockPos(1, 1, 3), facing(ModBlocks.GATLING_GUN, Direction.SOUTH));
		storage.setBlockState(new BlockPos(3, 1, 1), ModBlocks.CONVEYOR_JUNCTION.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		storage.setBlockState(new BlockPos(3, 1, 3), tube().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		storage.setBlockState(new BlockPos(3, 1, 4), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		// Propulseur à hydrogène de 1×1×2, tuyère au sud contre le tube (5, 1, 2) : dos en (5, 1, 0), avant en (5, 1, 1).
		FootprintThrusters.put(storage, ModBlocks.HYDROGEN_THRUSTER, new BlockPos(5, 1, 0), Direction.SOUTH);
		storage.setBlockState(new BlockPos(5, 1, 3), ModBlocks.HYDROGEN_TANK.defaultBlockState());
		// Kit de survie couché (NORTH_EAST : dessus du modèle à l'est) : son port du flanc est regarde le bas, contre le tube (4, 1, 2) ;
		// celui du flanc ouest regarde le haut, sur rien.
		storage.setBlockState(new BlockPos(4, 2, 2), Footprints.mainState(ModBlocks.SURVIVAL_KIT, ShapeOrientation.NORTH_EAST, BuildStage.COMPLETE));
		return storage;
	}

	/** Écarts « bras affiché ⇔ même réseau construit » (arbre : la connexité équivaut à la liaison directe). */
	private static List<String> networkMismatches(Function<BlockPos, BlockState> blocks, Function<BlockPos, ConveyorNetwork> networks,
			Iterable<BlockPos> positions) {
		List<String> found = new ArrayList<>();
		for (BlockPos pos : positions) {
			BlockState state = blocks.apply(pos);
			if (!(state.getBlock() instanceof ConveyorTubeBlock)) {
				continue;
			}
			for (Direction side : DIRECTIONS) {
				BlockPos other = pos.relative(side);
				BlockState neighbour = blocks.apply(other);
				if (!(neighbour.getBlock() instanceof ConveyorConnectable)) {
					continue;
				}
				ConveyorNetwork own = networks.apply(pos);
				boolean sameNetwork = own != null && own == networks.apply(other);
				boolean shown = state.getValue(arm(side));
				if (shown != sameNetwork) {
					found.add("tube " + pos.toShortString() + " côté " + side.getSerializedName() + " (" + describe(neighbour) + ") : bras "
						+ (shown ? "affiché" : "absent") + ", réseau " + (sameNetwork ? "relié" : "non relié"));
				}
			}
		}
		return found;
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void networkLinkMatchesShownArm(GameTestHelper helper) {
		ShipBlockStorage storage = treeNetwork();
		// Bras volontairement absents : la pose et les mises à jour doivent les produire.
		ShipBlockStorage deck = new ShipBlockStorage();
		TopologyTests.box(deck, new BlockPos(0, 0, 0), new BlockPos(6, 0, 4), armor());
		ShipEntity ship = TopologyTests.spawn(helper, deck, new BlockPos(0, 5, 1));
		storage.forEachBlock((x, y, z, state) -> {
			BlockPos pos = new BlockPos(x, y, z);
			if (y > 0) {
				ship.setBlockState(pos, state.getBlock() instanceof ConveyorTubeBlock ? placedTube(ship::getBlockState, pos).setValue(BuildStage.PROPERTY,
					BuildStage.of(state)) : state);
			}
		});
		// Même réseau dans le monde, posé bloc par bloc.
		BlockPos worldOrigin = new BlockPos(0, 1, 1);
		storage.forEachBlock((x, y, z, state) -> {
			BlockPos rel = worldOrigin.offset(x, y, z);
			if (y == 0) {
				helper.setBlock(rel, state);
			}
		});
		storage.forEachBlock((x, y, z, state) -> {
			BlockPos rel = worldOrigin.offset(x, y, z);
			if (y > 0) {
				helper.setBlock(rel, state.getBlock() instanceof ConveyorTubeBlock
					? placedTube(helper::getBlockState, rel).setValue(BuildStage.PROPERTY, BuildStage.of(state)) : state);
			}
		});
		helper.runAfterDelay(15, () -> {
			List<String> errors = new ArrayList<>();
			try {
				check(errors, "à bord, règle", shipMismatches(ship));
				BlockGrid grid = ship.gridContext().grid();
				List<BlockPos> positions = new ArrayList<>();
				ship.getStorage().forEachBlock((x, y, z, state) -> positions.add(new BlockPos(x, y, z)));
				check(errors, "à bord, réseau construit", networkMismatches(ship::getBlockState, grid::ownConveyorNetwork, positions));
				check(errors, "monde, règle", worldMismatches(helper));
				StaticGridManager manager = StaticGridManager.get(helper.getLevel());
				List<BlockPos> worldPositions = new ArrayList<>();
				for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 7, 7)) {
					worldPositions.add(pos.immutable());
				}
				check(errors, "monde, réseau construit", networkMismatches(helper::getBlockState, rel -> {
					StaticGrid worldGrid = manager.gridAt(helper.absolutePos(rel));
					return worldGrid == null ? null : worldGrid.ownConveyorNetwork(helper.absolutePos(rel));
				}, worldPositions));
				assertNone(helper, errors);
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}
}
