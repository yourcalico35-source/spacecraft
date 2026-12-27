package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.block.ship.CockpitBlock;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Poste de pilotage de 6 cases (COCKPIT_L_DESIGN, lot 3) : boîte pleine de 1 × 2 × 3, siège (case principale) au milieu en bas,
 * verrière au-dessus, nez devant le siège et pare-brise au-dessus du nez, masse arrière derrière le siège sur deux cases de haut.
 * Pose et 24 orientations, retrait d'une case, ports de convoyeur, masse, place du pilote (œil dans la verrière, au sol et sur un
 * vaisseau incliné), clic sur chaque case, sorties et sondes de pièce dans le repère du poste, soutien de la combinaison, pièce
 * devant le pare-brise, plafond au-dessus de la verrière, assemblage et désassemblage incliné, plan tourné, découpe du vaisseau,
 * commandes dans le repère du poste.
 *
 * <p>Repère : R est la rotation du poste (modèle vers grille), S le siège ; le modèle regarde vers −z (avant), haut +y, droite +x.
 */
public class CockpitGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Overworld irrespirable comme l'espace : seule la pièce fait respirer. */
	private static final String UNBREATHABLE = "spacecraft-test:unbreathable_air";

	private static CockpitBlock cockpit() {
		return (CockpitBlock) ModBlocks.COCKPIT;
	}

	private static Footprint footprint() {
		return Footprints.footprint(ModBlocks.COCKPIT);
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	/** Case S + R(x, y, z) d'un poste d'orientation {@code orientation} de siège {@code seat}. */
	private static BlockPos at(BlockPos seat, ShapeOrientation orientation, int x, int y, int z) {
		return seat.offset(orientation.rotation().apply(x, y, z));
	}

	/** Le joueur clique la case {@code relative} du monde (chemin du clic droit vanilla : {@code useInGrid}, contexte statique). */
	private static InteractionResult use(GameTestHelper helper, ServerPlayer player, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		BlockState state = helper.getLevel().getBlockState(pos);
		GridContext context = ConstructionTests.context(helper, relative);
		return ((SEBlock) state.getBlock()).useInGrid(context, state, pos, player, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
	}

	/** Œil attendu (monde) de l'occupant du poste de siège {@code relative}. */
	private static Vec3 expectedEye(GameTestHelper helper, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		Vector3d eye = SeatFrame.eyeLocal(pos, helper.getLevel().getBlockState(pos), new Vector3d());
		return new Vec3(eye.x, eye.y, eye.z);
	}

	/** Descend le joueur de sa monture du monde et retire la monture sans attendre (une monture par poste). */
	private static void leaveWorldSeat(ServerPlayer player) {
		if (player.getVehicle() instanceof WorldSeatEntity mount) {
			player.stopRiding();
			mount.discard();
		}
	}

	/** Siège (case principale du poste) trouvé dans la boîte relative [{@code from}, {@code to}], ou null. */
	private static BlockPos findSeat(GameTestHelper helper, BlockPos from, BlockPos to) {
		for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
			BlockState state = helper.getBlockState(pos);
			if (state.is(ModBlocks.COCKPIT) && cockpit().isMain(state)) {
				return pos.immutable();
			}
		}
		return null;
	}

	private static void assertGone(GameTestHelper helper, BlockPos seat, ShapeOrientation orientation, String what) {
		for (BlockPos cell : Footprints.cells(ModBlocks.COCKPIT, seat, orientation)) {
			helper.assertTrue(helper.getBlockState(cell).isAir(), what + " : case restée en " + cell.toShortString() + " : " + helper.getBlockState(cell));
		}
	}

	private static int groundItems(GameTestHelper helper) {
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		int total = 0;
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
			total += entity.getItem().getCount();
		}
		return total;
	}

	/** Pont d'armure légère [min, max] dans un stockage. */
	private static ShipBlockStorage deck(BlockPos min, BlockPos max) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, min, max, TopologyTests.armor());
		return storage;
	}

	// --- Pose et cases ---------------------------------------------------------------------------------------

	/**
	 * Pose de l'objet dans le monde, dans les 4 directions du regard : orientation {@code of(regard, UP)} (le pilote regarde comme le
	 * poseur) ; les 6 cases S, S + avant, S + arrière et les trois au-dessus ; indices nez 0, pare-brise 1, siège 2 (case principale),
	 * verrière 3, arrière bas 4, arrière haut 5 ; retirer le siège retire tout.
	 */
	@GameTest(maxTicks = 40)
	public void placementLooksLikeThePlacerAndFillsSixCells(GameTestHelper helper) {
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 8; z++) {
				helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
			}
		}
		BlockPos clicked = new BlockPos(3, 1, 3);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 2, 7), uniqueName("builder"));
		try {
			for (Direction look : Direction.Plane.HORIZONTAL) {
				player.setYRot(look.toYRot());
				player.setXRot(30.0F);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.COCKPIT));
				BlockPos absolute = helper.absolutePos(clicked);
				player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
					new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false)));
				BlockPos seat = findSeat(helper, new BlockPos(0, 2, 0), new BlockPos(7, 4, 7));
				helper.assertTrue(seat != null, "rien posé en regardant " + look);
				ShapeOrientation expected = AutoOrientation.of(look, Direction.UP);
				helper.assertValueEqual(FootprintBlock.orientation(helper.getBlockState(seat)), expected, "orientation en regardant " + look);
				Footprints.assertWhole(helper, ModBlocks.COCKPIT, seat, expected, BuildStage.COMPLETE);
				BlockPos nose = seat.relative(look);
				BlockPos back = seat.relative(look.getOpposite());
				helper.assertValueEqual(new HashSet<>(Footprints.cells(ModBlocks.COCKPIT, seat, expected)),
					Set.of(seat, nose, back, seat.above(), nose.above(), back.above()), "cases du poste regardant " + look);
				helper.assertValueEqual(Footprints.cells(ModBlocks.COCKPIT, seat, expected), List.of(nose, nose.above(), seat, seat.above(), back,
					back.above()), "indices : nez, pare-brise, siège, verrière, arrière bas, arrière haut");
				helper.assertValueEqual(footprint().mainPart(), 2, "case principale : le siège");
				helper.setBlock(seat, Blocks.AIR);
				assertGone(helper, seat, expected, "retrait par le siège (" + look + ")");
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.assertValueEqual(groundItems(helper), 0, "objets lâchés");
		helper.succeed();
	}

	/**
	 * Les 24 orientations par la case principale : poste entier, nez en S + R(0,0,−1), pare-brise en S + R(0,1,−1), verrière en
	 * S + R(0,1,0), masse arrière en S + R(0,0,1) et S + R(0,1,1) ; block entity (barre d'outils) sur le seul siège ; retirer une case
	 * secondaire retire les 6, sans objet.
	 */
	@GameTest(maxTicks = 40)
	public void allTwentyFourOrientationsPlaceTheWholeCockpit(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 3, 3);
		ServerLevel level = helper.getLevel();
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Footprints.place(helper, ModBlocks.COCKPIT, seat, orientation);
			String name = orientation.getSerializedName();
			helper.assertValueEqual(Footprints.cell(ModBlocks.COCKPIT, seat, orientation, 0, 0, 0), at(seat, orientation, 0, 0, -1), name + " : nez");
			helper.assertValueEqual(Footprints.cell(ModBlocks.COCKPIT, seat, orientation, 0, 1, 0), at(seat, orientation, 0, 1, -1), name + " : pare-brise");
			helper.assertValueEqual(Footprints.cell(ModBlocks.COCKPIT, seat, orientation, 0, 1, 1), at(seat, orientation, 0, 1, 0), name + " : verrière");
			helper.assertValueEqual(Footprints.cell(ModBlocks.COCKPIT, seat, orientation, 0, 0, 2), at(seat, orientation, 0, 0, 1), name + " : arrière bas");
			helper.assertValueEqual(Footprints.cell(ModBlocks.COCKPIT, seat, orientation, 0, 1, 2), at(seat, orientation, 0, 1, 1), name + " : arrière haut");
			for (BlockPos cell : Footprints.cells(ModBlocks.COCKPIT, seat, orientation)) {
				BlockEntity entity = level.getBlockEntity(helper.absolutePos(cell));
				helper.assertValueEqual(entity instanceof CockpitBlockEntity, cell.equals(seat), name + " : barre d'outils en " + cell.toShortString());
			}
			helper.setBlock(at(seat, orientation, 0, 1, -1), Blocks.AIR);
			assertGone(helper, seat, orientation, name + " : retrait par le pare-brise");
		}
		helper.assertValueEqual(groundItems(helper), 0, "objets lâchés");
		helper.succeed();
	}

	/**
	 * Meulage par n'importe laquelle des 6 cases : le poste disparaît entier, l'entrée de construction (sur le siège) aussi, et la
	 * liste de composants est rendue une fois ; la soudure par n'importe quelle case fait monter le palier des 6 ensemble.
	 */
	@GameTest(maxTicks = 40)
	public void weldAndGrindAnyCellCountOnce(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.EAST_UP;
		BlockPos seat = new BlockPos(3, 2, 3);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 7));
		try {
			Map<Item, Integer> list = ConstructionTests.listOf(ModBlocks.COCKPIT);
			GridContext context = ConstructionTests.context(helper, seat);
			PlayerComponentSource source = new PlayerComponentSource(player);
			ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.COCKPIT);
			List<BlockPos> cells = Footprints.cells(ModBlocks.COCKPIT, seat, orientation);
			for (int part = 0; part < cells.size(); part++) {
				ConstructionTests.giveList(player, ModBlocks.COCKPIT);
				helper.assertTrue(ConstructionService.placeFrame(context, helper.absolutePos(seat), cockpit().mainState(orientation), source, player,
					ItemStack.EMPTY).placed(), "squelette refusé");
				Footprints.assertWhole(helper, ModBlocks.COCKPIT, seat, orientation, BuildStage.FRAME);
				for (int tick = 0; tick < 4000 && !BuildStage.isComplete(helper.getBlockState(seat)); tick++) {
					ConstructionService.weld(context, helper.absolutePos(cells.get(tick % cells.size())), source, def.weldPerTick(1.0));
					BuildStage stage = BuildStage.of(helper.getBlockState(seat));
					for (BlockPos cell : cells) {
						helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell)), stage, "palier de " + cell.toShortString() + " au tick " + tick);
					}
				}
				Footprints.assertWhole(helper, ModBlocks.COCKPIT, seat, orientation, BuildStage.COMPLETE);
				for (Map.Entry<Item, Integer> entry : list.entrySet()) {
					helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), 0, "consommé une fois : " + entry.getKey());
				}
				ConstructionTests.grind(context, helper.absolutePos(cells.get(part)), source, player, 20_000);
				assertGone(helper, seat, orientation, "meulé par la case " + part);
				helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(seat)) == null, "entrée restée (case " + part + ")");
				for (Map.Entry<Item, Integer> entry : list.entrySet()) {
					helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), entry.getValue(), "rendu une fois (case " + part + ") : "
						+ entry.getKey());
				}
				player.getInventory().clearContent();
			}
			helper.assertValueEqual(groundItems(helper), 0, "objets au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Monde, créatif : casser n'importe laquelle des 6 cases retire tout le poste, sans lâcher son objet. */
	@GameTest(maxTicks = 40)
	public void creativeBreakOfAnyCellRemovesTheWholeCockpit(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.WEST_UP;
		BlockPos seat = new BlockPos(3, 2, 3);
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 2, 5), uniqueName("breaker"));
		try {
			ServerLevel level = helper.getLevel();
			List<BlockPos> cells = Footprints.cells(ModBlocks.COCKPIT, seat, orientation);
			for (int part = 0; part < cells.size(); part++) {
				Footprints.place(helper, ModBlocks.COCKPIT, seat, orientation);
				creative.gameMode.handleBlockBreakAction(helper.absolutePos(cells.get(part)), ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
					Direction.UP, level.getMaxY(), part + 1);
				assertGone(helper, seat, orientation, "casse de la case " + part);
				helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(seat)).inflate(6.0), ModBlocks.COCKPIT.asItem()), 0,
					"objet du poste lâché (case " + part + ")");
			}
		} finally {
			ConstructionTests.remove(helper, creative);
		}
		helper.succeed();
	}

	/**
	 * Ports (décision D2) : pour les 24 orientations, une face extérieure ne se relie aux convoyeurs que sous le siège et au dos de la
	 * case arrière du bas. Dans le monde, un tube contre chaque face de l'enveloppe (22 faces) : seuls les deux tubes des ports
	 * prennent un bras vers le poste, et ils sont dans le réseau du siège.
	 */
	@GameTest(maxTicks = 100)
	public void conveyorsOnlyUnderTheSeatAndBehindTheBack(GameTestHelper helper) {
		MultiCellSpec spec = cockpit().spec();
		int seatPart = footprint().mainPart();
		int backPart = footprint().part(0, 0, 2);
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			BlockState main = cockpit().mainState(orientation);
			Direction down = orientation.rotation().apply(Direction.DOWN);
			Direction back = orientation.rotation().apply(Direction.SOUTH);
			for (int part = 0; part < footprint().parts(); part++) {
				BlockState state = cockpit().cellState(main, part);
				for (Direction modelFace : Direction.values()) {
					if (!footprint().onEnvelope(part, modelFace)) {
						continue;
					}
					Direction gridFace = orientation.rotation().apply(modelFace);
					boolean port = part == seatPart && gridFace == down || part == backPart && gridFace == back;
					helper.assertValueEqual(cockpit().connectsConveyor(state, gridFace), port, orientation.getSerializedName() + " : case " + part
						+ ", face " + gridFace);
					helper.assertValueEqual(spec.hasPort(part, modelFace), port, "port déclaré : case " + part + ", face du modèle " + modelFace);
				}
			}
		}
		ShapeOrientation orientation = ShapeOrientation.WEST_UP;
		BlockPos seat = new BlockPos(3, 3, 3);
		Footprints.place(helper, ModBlocks.COCKPIT, seat, orientation);
		List<BlockPos> portTubes = new ArrayList<>();
		List<BlockPos> otherTubes = new ArrayList<>();
		for (int part = 0; part < footprint().parts(); part++) {
			BlockPos cell = footprint().cell(seat, orientation, part);
			for (Direction modelFace : Direction.values()) {
				if (footprint().onEnvelope(part, modelFace)) {
					BlockPos tube = cell.relative(orientation.rotation().apply(modelFace));
					(spec.hasPort(part, modelFace) ? portTubes : otherTubes).add(tube);
				}
			}
		}
		helper.assertValueEqual(portTubes.size(), 2, "tubes devant les ports");
		helper.assertValueEqual(otherTubes.size(), 20, "tubes devant les autres faces de l'enveloppe");
		otherTubes.forEach(tube -> helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE));
		portTubes.forEach(tube -> helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE));
		List<BlockPos> cells = Footprints.cells(ModBlocks.COCKPIT, seat, orientation);
		helper.succeedWhen(() -> {
			for (BlockPos tube : portTubes) {
				helper.assertTrue(armTowardCockpit(helper, tube, cells), "pas de bras vers le port en " + tube.toShortString());
			}
			for (BlockPos tube : otherTubes) {
				helper.assertFalse(armTowardCockpit(helper, tube, cells), "bras vers une face sans port en " + tube.toShortString());
			}
			StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(seat));
			helper.assertTrue(grid != null, "pas de grille");
			ConveyorNetwork network = grid.conveyorNetwork(helper.absolutePos(seat));
			helper.assertTrue(network != null, "siège hors réseau");
			for (BlockPos tube : portTubes) {
				helper.assertTrue(grid.conveyorNetwork(helper.absolutePos(tube)) == network, "port hors du réseau du siège : " + tube.toShortString());
			}
		});
	}

	private static boolean armTowardCockpit(GameTestHelper helper, BlockPos tube, List<BlockPos> cells) {
		BlockState state = helper.getBlockState(tube);
		for (Direction direction : Direction.values()) {
			if (cells.contains(tube.relative(direction)) && state.getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(direction))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Masse (décision D1) : 1 200 kg au total, 200 kg par case ; centre de masse du poste au centre du siège décalé de R(0, +1/2, 0)
	 * (moyenne des 6 cases : le nez et l'arrière s'équilibrent), pour les 24 orientations ; à bord, la masse du vaisseau et son
	 * centre de masse.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void massAndCenterOfMass(GameTestHelper helper) {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			BlockState main = cockpit().mainState(orientation);
			double mass = 0.0;
			Vector3d moment = new Vector3d();
			for (int part = 0; part < footprint().parts(); part++) {
				BlockPos cell = footprint().cell(BlockPos.ZERO, orientation, part);
				double cellMass = BlockMass.of(cockpit().cellState(main, part));
				helper.assertTrue(Math.abs(cellMass - BlockDefinitions.COCKPIT_MASS_KG / 6.0) < 1.0e-9, "masse de la case " + part + " : " + cellMass);
				mass += cellMass;
				moment.add((cell.getX() + 0.5) * cellMass, (cell.getY() + 0.5) * cellMass, (cell.getZ() + 0.5) * cellMass);
			}
			helper.assertTrue(Math.abs(mass - BlockDefinitions.COCKPIT_MASS_KG) < 1.0e-9, orientation + " : masse " + mass);
			BlockPos shift = orientation.rotation().apply(0, 1, 0);
			Vector3d expected = new Vector3d(0.5 + 0.5 * shift.getX(), 0.5 + 0.5 * shift.getY(), 0.5 + 0.5 * shift.getZ());
			Vector3d center = moment.div(mass);
			helper.assertTrue(center.distance(expected) < 1.0e-9, orientation + " : centre de masse " + center + " au lieu de " + expected);
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos seat = new BlockPos(1, 1, 1);
		Cockpits.put(storage, seat, Direction.NORTH);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
		try {
			helper.assertTrue(Math.abs(ship.getMass() - BlockDefinitions.COCKPIT_MASS_KG) < 1.0e-6, "masse du vaisseau : " + ship.getMass());
			Vector3d center = new Vector3d(ship.getCenterOfMass());
			helper.assertTrue(center.distance(new Vector3d(1.5, 2.0, 1.5)) < 1.0e-9, "centre de masse à bord : " + center);
			helper.assertTrue(ship.seats().isCockpit(seat), "siège compté comme poste");
			for (BlockPos cell : Cockpits.cells(seat, Direction.NORTH)) {
				if (!cell.equals(seat)) {
					helper.assertTrue(!ship.seats().isCockpit(cell), "case secondaire comptée comme poste : " + cell.toShortString());
				}
			}
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	// --- Place du pilote --------------------------------------------------------------------------------------

	/**
	 * Au sol, pour les 24 orientations (à l'envers compris, {@code up() == DOWN}) : on s'assoit, l'œil est à l'œil du poste
	 * ({@code SeatFrame.eyeLocal}) et dans la verrière.
	 */
	@GameTest(maxTicks = 40)
	public void worldEyeIsInTheCanopyInAllOrientations(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 3, 3);
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Footprints.place(helper, ModBlocks.COCKPIT, seat, orientation);
			ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 2, 6), uniqueName("eye"));
			try {
				String name = orientation.getSerializedName();
				helper.assertValueEqual(use(helper, player, seat), InteractionResult.SUCCESS, name + " : assis");
				helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity mount && mount.seatPos().equals(helper.absolutePos(seat)),
					name + " : monture du siège");
				Vec3 eye = player.getEyePosition();
				helper.assertTrue(eye.distanceTo(expectedEye(helper, seat)) < 1.0e-3, name + " : œil " + eye + " au lieu de " + expectedEye(helper, seat));
				helper.assertValueEqual(BlockPos.containing(eye), helper.absolutePos(at(seat, orientation, 0, 1, 0)), name + " : œil dans la verrière");
				leaveWorldSeat(player);
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.setBlock(seat, Blocks.AIR);
		}
		helper.succeed();
	}

	/**
	 * Sur un vaisseau incliné (tangage 30°, roulis 20°), pour les 24 orientations : l'œil du pilote est à l'œil du poste transporté
	 * par le vaisseau, et dans la verrière (repère local).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void tiltedShipEyeIsInTheCanopyInAllOrientations(GameTestHelper helper) {
		Quaterniond tilt = new Quaterniond().rotationX(Math.toRadians(30.0)).rotateZ(Math.toRadians(20.0));
		BlockPos seat = new BlockPos(1, 1, 1);
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			ShipBlockStorage storage = new ShipBlockStorage();
			Footprints.put(storage, ModBlocks.COCKPIT, seat, orientation);
			ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
			ship.setPose(ship.getTransform().position(), tilt);
			ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), uniqueName("tilted"));
			try {
				String name = orientation.getSerializedName();
				helper.assertValueEqual(ship.trySeat(pilot, seat), InteractionResult.SUCCESS, name + " : assis");
				Vector3d local = SeatFrame.eyeLocal(seat, ship.getBlockState(seat), new Vector3d());
				helper.assertValueEqual(BlockPos.containing(local.x, local.y, local.z), at(seat, orientation, 0, 1, 0), name + " : œil local dans la verrière");
				Vector3d world = ship.getTransform().localToWorld(local, new Vector3d());
				Vec3 eye = pilot.getEyePosition();
				helper.assertTrue(eye.distanceTo(new Vec3(world.x, world.y, world.z)) < 1.0e-3, name + " : œil " + eye + " au lieu de " + world);
				pilot.stopRiding();
			} finally {
				ConstructionTests.remove(helper, pilot);
				ship.discard();
			}
		}
		helper.succeed();
	}

	/** Un clic sur n'importe laquelle des 6 cases fait asseoir au siège : au sol (monture du siège) et à bord (poste du siège). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void clickOnAnyCellSeats(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 2, 3);
		Cockpits.place(helper, seat, Direction.NORTH);
		for (BlockPos cell : Cockpits.cells(seat, Direction.NORTH)) {
			ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 6), uniqueName("click"));
			try {
				helper.assertValueEqual(use(helper, player, cell), InteractionResult.SUCCESS, "clic sur " + cell.toShortString());
				helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity mount && mount.seatPos().equals(helper.absolutePos(seat)),
					"assis au siège depuis " + cell.toShortString());
				leaveWorldSeat(player);
			} finally {
				ConstructionTests.remove(helper, player);
			}
		}
		helper.setBlock(seat, Blocks.AIR);
		ShipBlockStorage storage = deck(new BlockPos(0, 0, 0), new BlockPos(2, 0, 3));
		BlockPos shipSeat = new BlockPos(1, 1, 2);
		Cockpits.put(storage, shipSeat, Direction.NORTH);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 1, 2));
		try {
			for (BlockPos cell : Cockpits.cells(shipSeat, Direction.NORTH)) {
				ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 2, 4), uniqueName("aboard"));
				try {
					ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, cell, Direction.UP, ShipInteractPayload.Action.USE));
					helper.assertTrue(player.getVehicle() == ship && shipSeat.equals(ship.seats().seatOf(player.getId())),
						"à bord, assis au siège depuis " + cell.toShortString() + " : " + ship.seats().seatOf(player.getId()));
					player.stopRiding();
				} finally {
					ConstructionTests.remove(helper, player);
				}
			}
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	// --- Sorties, pièce, plafond ------------------------------------------------------------------------------

	/**
	 * Cases autour du poste dans son repère, pour les 24 orientations : sorties (droite, gauche, derrière la masse arrière, devant le
	 * nez), colonne au-dessus du toit, sondes de pièce (devant le pare-brise, au-dessus du toit, à droite et à gauche de la verrière,
	 * derrière la masse arrière), dessus au sol (toit de la verrière, de l'arrière, du pare-brise), boîte de l'occupant (les 6 cases) ;
	 * aucune n'est une case du poste. Le poste n'exige pas de place pour la tête
	 * et seul son siège est un poste opérationnel.
	 */
	@GameTest(maxTicks = 20)
	public void seatFrameCellsFollowTheOrientation(GameTestHelper helper) {
		CockpitBlock cockpit = cockpit();
		BlockPos seat = new BlockPos(-7, 64, 13);
		helper.assertTrue(!cockpit.needsHeadroom(), "l'œil est dans la verrière : pas de place à exiger au-dessus");
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			String name = orientation.getSerializedName();
			BlockState state = cockpit.mainState(orientation);
			helper.assertTrue(ControlSeat.of(state) == cockpit && ControlSeat.isOperationalSeat(state), name + " : siège opérationnel");
			for (int part = 0; part < footprint().parts(); part++) {
				if (part != footprint().mainPart()) {
					helper.assertTrue(!ControlSeat.isOperationalSeat(cockpit.cellState(state, part)), name + " : case " + part + " prise pour le siège");
				}
			}
			helper.assertValueEqual(cockpit.seatOrientation(state), orientation, name + " : repère du poste");
			List<BlockPos> exits = List.of(at(seat, orientation, 1, 0, 0), at(seat, orientation, -1, 0, 0), at(seat, orientation, 0, 0, 2),
				at(seat, orientation, 0, 0, -2));
			helper.assertValueEqual(cockpit.exitCandidates(seat, state), exits, name + " : sorties à bord");
			helper.assertValueEqual(cockpit.worldExitCandidates(seat, state), exits, name + " : sorties au sol");
			helper.assertValueEqual(cockpit.exitColumn(seat, state), at(seat, orientation, 0, 2, 0), name + " : colonne au-dessus du toit");
			helper.assertValueEqual(cockpit.roomProbes(seat, state), List.of(at(seat, orientation, 0, 1, -2), at(seat, orientation, 0, 2, 0),
				at(seat, orientation, 1, 1, 0), at(seat, orientation, -1, 1, 0), at(seat, orientation, 0, 1, 2)), name + " : sondes de pièce");
			List<BlockPos> tops = List.of(at(seat, orientation, 0, 2, 0), at(seat, orientation, 0, 2, 1), at(seat, orientation, 0, 2, -1));
			helper.assertValueEqual(cockpit.worldTopExits(seat, state), tops, name + " : dessus au sol");
			List<BlockPos> cells = Footprints.cells(ModBlocks.COCKPIT, seat, orientation);
			List<BlockPos> around = new ArrayList<>(exits);
			around.addAll(cockpit.roomProbes(seat, state));
			around.add(cockpit.exitColumn(seat, state));
			around.addAll(tops);
			for (BlockPos pos : around) {
				helper.assertTrue(!cells.contains(pos), name + " : " + pos.toShortString() + " est une case du poste");
			}
			AABB box = cockpit.occupantBox(seat, state);
			helper.assertTrue(Math.abs(box.getXsize() * box.getYsize() * box.getZsize() - 6.0) < 1.0e-9, name + " : boîte de l'occupant " + box);
			for (BlockPos cell : cells) {
				helper.assertTrue(box.contains(Vec3.atCenterOf(cell)), name + " : case " + cell.toShortString() + " hors de la boîte " + box);
			}
			Vector3d eye = SeatFrame.eyeLocal(seat, state, new Vector3d());
			helper.assertValueEqual(BlockPos.containing(eye.x, eye.y, eye.z), at(seat, orientation, 0, 1, 0), name + " : œil dans la verrière");
		}
		helper.succeed();
	}

	/**
	 * À bord : le pilote qui se lève sort à droite du siège ; la case bouchée, à gauche ; puis derrière la masse arrière ; puis devant
	 * le nez ; tout bouché, sur le toit (colonne au-dessus de la verrière).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void shipExitsInOrderThenTheColumn(GameTestHelper helper) {
		BlockPos seat = new BlockPos(1, 1, 2);
		List<BlockPos> blockers = List.of(seat.east(), seat.west(), seat.south(2), seat.north(2));
		List<BlockPos> expected = List.of(seat.east(), seat.west(), seat.south(2), seat.north(2), seat.above(2));
		List<String> names = List.of("à droite", "à gauche", "derrière", "devant le nez", "sur le toit");
		for (int blocked = 0; blocked <= blockers.size(); blocked++) {
			ShipBlockStorage storage = deck(new BlockPos(0, 0, 0), new BlockPos(2, 0, 4));
			Cockpits.put(storage, seat, Direction.NORTH);
			for (BlockPos blocker : blockers.subList(0, blocked)) {
				storage.setBlockState(blocker, TopologyTests.armor());
			}
			ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
			ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), uniqueName("exit"));
			try {
				helper.assertValueEqual(ship.trySeat(pilot, seat), InteractionResult.SUCCESS, "assis (" + blocked + " sortie(s) bouchée(s))");
				pilot.stopRiding();
				BlockPos exit = expected.get(blocked);
				Vec3 feet = ship.getTransform().toWorld(Vec3.atBottomCenterOf(exit));
				helper.assertTrue(pilot.position().distanceTo(feet) < 0.2, "sortie " + names.get(blocked) + " : " + pilot.position() + " au lieu de " + feet);
			} finally {
				ConstructionTests.remove(helper, pilot);
				ship.discard();
			}
		}
		helper.succeed();
	}

	/**
	 * Un bloc posé au-dessus de la verrière (le toit du poste) ne gêne pas : on s'assoit quand même, au sol comme à bord (l'œil est
	 * dans le poste).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void blockAboveTheCanopyDoesNotPreventSitting(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 2, 3);
		Cockpits.place(helper, seat, Direction.NORTH);
		helper.setBlock(seat.above(2), ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipBlockStorage storage = deck(new BlockPos(0, 0, 0), new BlockPos(2, 0, 3));
		BlockPos shipSeat = new BlockPos(1, 1, 2);
		Cockpits.put(storage, shipSeat, Direction.NORTH);
		storage.setBlockState(shipSeat.above(2), ModBlocks.WINDOW_BLOCK.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 5, 1));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 6), uniqueName("roof"));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 2, 6), uniqueName("roof-pilot"));
		try {
			helper.assertValueEqual(use(helper, player, seat), InteractionResult.SUCCESS, "au sol, bloc sur le toit : assis");
			helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity, "monture du poste");
			leaveWorldSeat(player);
			helper.assertValueEqual(ship.trySeat(pilot, shipSeat), InteractionResult.SUCCESS, "à bord, fenêtre sur le toit : assis");
			pilot.stopRiding();
		} finally {
			ConstructionTests.remove(helper, player);
			ConstructionTests.remove(helper, pilot);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Pièce étanche pressurisée dans un environnement irrespirable, dont la seule case d'air à portée du pilote est devant le
	 * pare-brise (S + R(0,1,−2), première sonde de pièce) : la coque ferme le toit et les côtés de la verrière, et l'arrière du poste. Assis, casque ouvert, le
	 * joueur respire l'air de la pièce.
	 */
	@GameTest(environment = UNBREATHABLE, maxTicks = 40)
	public void roomInFrontOfTheWindshieldIsBreathed(GameTestHelper helper) {
		BlockPos seat = new BlockPos(3, 2, 3);
		PressureTests.shell(helper, new BlockPos(2, 1, 0), new BlockPos(4, 4, 5), ModBlocks.LIGHT_ARMOR_BLOCK);
		Cockpits.place(helper, seat, Direction.NORTH);
		BlockPos front = seat.north(2).above();
		helper.assertValueEqual(cockpit().roomProbes(helper.absolutePos(seat), helper.getBlockState(seat)).getFirst(), helper.absolutePos(front),
			"première sonde : devant le pare-brise");
		Room room = PressureTests.compute(helper, front);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce étanche devant le pare-brise : " + room);
		PressureTests.fill(helper, PressureTests.world(helper), room);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		SuitService.runtime(player).setOxygen(50.0);
		SuitService.runtime(player).set(SuitState.HELMET_CLOSED, false);
		// L'œil dans la pièce : à travers la coque, le poste ne se prend pas (ShipReachGameTests#stationSeatsNeedALineOfSightToo).
		Vec3 eye = Vec3.atCenterOf(helper.absolutePos(front));
		player.snapTo(eye.x, eye.y - player.getEyeHeight(), eye.z, 0.0F, 0.0F);
		helper.assertValueEqual(use(helper, player, seat), InteractionResult.SUCCESS, "assis");
		helper.runAfterDelay(15, () -> {
			try {
				int status = SuitService.runtime(player).status();
				helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity, "toujours assis");
				helper.assertTrue((status & SuitState.BREATHABLE) != 0, "air de la pièce respirable assis : statut " + status);
				helper.assertTrue((status & SuitState.ASPHYXIA) == 0 && !SuitService.runtime(player).has(SuitState.HELMET_CLOSED),
					"ni asphyxie ni casque refermé");
				helper.assertTrue(PressureService.locate(player) != null && PressureService.locate(player).room().isSealed(), "pièce trouvée");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Soutien de la combinaison par le port du dessous : assis au poste d'un vaisseau alimenté, un réservoir d'O2 sous le siège, la
	 * respiration (casque fermé) puise l'oxygène du vaisseau et l'énergie remonte de 5 %/s. Le port du dos : {@code StationGameTests}.
	 */
	@SuppressWarnings("removal")
	@GameTest(maxTicks = 160, environment = NO_GRAVITY)
	public void suitSupportThroughTheBottomPort(GameTestHelper helper) {
		BlockPos seat = new BlockPos(2, 2, 2);
		Cockpits.place(helper, seat, Direction.NORTH);
		helper.setBlock(seat.east(), ModBlocks.BATTERY);
		helper.getBlockEntity(seat.east(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		BlockPos tankPos = seat.below();
		helper.setBlock(tankPos, ModBlocks.OXYGEN_TANK);
		helper.getBlockEntity(tankPos, GasTankBlockEntity.class).setGasAmount(GasType.OXYGEN, 1_000);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(seat));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos seatLocal = GasGameTests.local(helper, ship, seat);
		BlockPos tankLocal = GasGameTests.local(helper, ship, tankPos);
		ServerPlayer pilot = helper.makeMockServerPlayerInLevel();
		pilot.setGameMode(GameType.SURVIVAL);
		SuitRuntime suit = SuitService.runtime(pilot);
		suit.setEnergy(0.5);
		suit.setOxygen(SuitSettings.oxygenCapacity);
		suit.set(SuitState.HELMET_CLOSED, true);
		helper.assertTrue(ship.trySeat(pilot, seatLocal) == InteractionResult.SUCCESS, "le joueur doit s'asseoir");
		helper.runAfterDelay(101, () -> {
			try {
				helper.assertTrue((suit.status() & SuitState.IN_COCKPIT) != 0, "assis au poste");
				double energy = suit.energy();
				helper.assertTrue(energy > 0.5 + 0.24 && energy <= 0.75 + 1.0e-6, String.format(Locale.ROOT, "énergie en 5 s : %.4f", energy));
				helper.assertValueEqual(suit.oxygen(), SuitSettings.oxygenCapacity, "la combinaison ne respire pas sa réserve");
				double tank = ((GasTankBlockEntity) ship.blockEntityHost().get(tankLocal)).litres();
				helper.assertTrue(tank < 1_000 - 90 * SuitSettings.breathPerTick, "oxygène du vaisseau respiré par le port du dessous : " + tank);
			} finally {
				pilot.stopRiding();
				helper.getLevel().getServer().getPlayerList().remove(pilot);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Vaisseaux, plans -------------------------------------------------------------------------------------

	/**
	 * Assemblage, puis désassemblage après un lacet et un basculement de 90° : le poste revient entier, orientation composée par la
	 * rotation, entrée de construction sur le siège ; à bord, masse de 1 200 kg et un seul poste (le siège).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void assemblyAndTiltedDisassemblyKeepTheCockpitWhole(GameTestHelper helper) {
		// Pont surélevé de 3 × 3 : basculé sur le flanc, le vaisseau doit trouver sa place sans toucher le sol ni les murs de la zone.
		for (int x = 2; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 3, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos seat = new BlockPos(3, 4, 3);
		Footprints.place(helper, ModBlocks.COCKPIT, seat, orientation);
		GridContext world = ConstructionTests.context(helper, seat);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.COCKPIT);
		int last = def.unitCount() - 1;
		ConstructionState partial = new ConstructionState(last, def.cumulative(last));
		ConstructionService.set(world, helper.absolutePos(seat), partial);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 3, 2)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos localSeat = PressureTests.local(helper, ship, seat);
		helper.assertValueEqual(ship.getConstructionState(localSeat), partial, "entrée de bord sur le siège");
		double mass = 0.0;
		for (BlockPos cell : Footprints.cells(ModBlocks.COCKPIT, localSeat, orientation)) {
			BlockState state = ship.getBlockState(cell);
			helper.assertTrue(state.is(ModBlocks.COCKPIT), "case du poste à bord en " + cell.toShortString() + " : " + state);
			mass += BlockMass.of(state);
		}
		helper.assertTrue(Math.abs(mass - BlockDefinitions.COCKPIT_MASS_KG) < 1.0e-6, "masse du poste à bord : " + mass);
		helper.assertTrue(ship.seats().firstCockpit() == null, "poste incomplet (partiel) : pas un poste");
		Quaterniond turn = new Quaterniond().rotationY(Math.PI / 2.0).rotateX(Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), turn);
		AxisRotation rotation = AxisRotation.nearest(turn);
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage incliné refusé : " + back.message().getString());
		BlockPos found = findSeat(helper, BlockPos.ZERO, new BlockPos(7, 7, 7));
		helper.assertTrue(found != null, "poste absent après le désassemblage");
		ShapeOrientation turned = orientation.then(rotation);
		helper.assertValueEqual(FootprintBlock.orientation(helper.getBlockState(found)), turned, "orientation composée");
		helper.assertValueEqual(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(found)), partial, "entrée revenue sur le siège");
		Footprints.assertWhole(helper, ModBlocks.COCKPIT, found, turned, BuildStage.PARTIAL);
		helper.succeed();
	}

	/**
	 * Plan : le poste tourne dans un plan (lacet et basculement : orientation composée, siège gardé) ; capturé à côté d'un projecteur
	 * puis projeté tourné d'un quart de tour, il se pose depuis son siège (appuyé par son nez contre le projecteur), en squelette pour
	 * une unité, et se soude entier.
	 */
	@GameTest(maxTicks = 40)
	public void blueprintRotatedProjectedAndWelded(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockState mainState = cockpit().mainState(orientation);
		AxisRotation yaw = AxisRotation.nearest(new Quaterniond().rotationY(Math.PI / 2.0));
		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotationX(Math.PI / 2.0));
		BlockState turned = BlueprintData.rotate(mainState, yaw.compose(tilt));
		helper.assertTrue(turned != null && FootprintBlock.orientation(turned) == orientation.then(yaw.compose(tilt)) && cockpit().isMain(turned),
			"poste tourné dans un plan : " + turned);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		BlockPos planSeat = Footprints.mainAt(ModBlocks.COCKPIT, new BlockPos(1, 0, 0), orientation);
		Footprints.put(storage, ModBlocks.COCKPIT, planSeat, orientation);
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Poste", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
		helper.assertValueEqual(plan.blockCount(), 7, "le projecteur (ancre) et les 6 cases du poste dans le plan");
		BlockPos projectorPos = new BlockPos(3, 1, 3);
		helper.setBlock(projectorPos.west(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(projectorPos.west(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		projector.setRotationIndex(yaw.index());
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			ProjectedPlan projection = projector.projection();
			helper.assertTrue(projection != null, "plan placé");
			BlockPos[] seatPos = new BlockPos[1];
			BlockState[] seatState = new BlockState[1];
			projection.forEachCell((gridPos, cell) -> {
				if (cell.projected() != null && cell.projected().is(ModBlocks.COCKPIT) && cockpit().isMain(cell.projected())) {
					seatPos[0] = gridPos.immutable();
					seatState[0] = cell.projected();
				}
			});
			helper.assertTrue(seatPos[0] != null, "siège projeté introuvable");
			ShapeOrientation projected = FootprintBlock.orientation(seatState[0]);
			helper.assertValueEqual(projected, orientation.then(yaw), "orientation projetée");
			BlockPos seat = seatPos[0].subtract(helper.absolutePos(BlockPos.ZERO));
			GridContext context = ConstructionTests.context(helper, projectorPos);
			for (BlockPos cell : Footprints.cells(ModBlocks.COCKPIT, seat, projected)) {
				helper.assertValueEqual(ProjectionService.placementCell(context, helper.absolutePos(cell)), helper.absolutePos(seat),
					"soudeuse pointée sur " + cell.toShortString() + " : case à poser");
			}
			ProjectionService.Buildable buildable = ProjectionService.buildableAt(context, helper.absolutePos(seat));
			helper.assertTrue(buildable != null, "siège projeté non constructible");
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 7));
			try {
				ConstructionTests.giveList(player, ModBlocks.COCKPIT);
				PlayerComponentSource source = new PlayerComponentSource(player);
				ConstructionService.PlaceResult placed = ProjectionService.place(context, helper.absolutePos(seat), buildable, source, player,
					ItemStack.EMPTY);
				helper.assertTrue(placed.placed(), "pose de la projection refusée");
				Footprints.assertWhole(helper, ModBlocks.COCKPIT, seat, projected, BuildStage.FRAME);
				ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.COCKPIT);
				List<BlockPos> cells = Footprints.cells(ModBlocks.COCKPIT, seat, projected);
				for (int tick = 0; tick < 4000 && !BuildStage.isComplete(helper.getBlockState(seat)); tick++) {
					ConstructionService.weld(context, helper.absolutePos(cells.get(tick % cells.size())), source, def.weldPerTick(1.0));
				}
				Footprints.assertWhole(helper, ModBlocks.COCKPIT, seat, projected, BuildStage.COMPLETE);
			} finally {
				ConstructionTests.remove(helper, player);
				projector.setPlan(null);
			}
			helper.succeed();
		});
	}

	/**
	 * Lot 4 (D4) : un plan d'avant le poste de 6 cases, dont le NBT porte l'ancien état {@code spacecraft:cockpit[facing=east]}, se
	 * relit sans exception par le codec des fichiers de plan ; le poste, relu comme un siège seul, en est retiré et le reste du plan
	 * est gardé. La garde elle-même : un poste entier est gardé, un siège seul (1 bloc incomplet) et une case de verrière sans siège
	 * (débris) sont retirés, rien d'autre.
	 */
	@GameTest(maxTicks = 20)
	public void oldCockpitIsDroppedFromAReloadedBlueprint(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), Blocks.GOLD_BLOCK.defaultBlockState());
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Ancien", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> false);
		Tag saved = BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, plan).getOrThrow();
		// Fichier d'avant : l'entrée de palette du marqueur devient l'ancien poste d'une case, orienté par « facing ».
		int replaced = replacePaletteEntry(saved, "minecraft:gold_block", "spacecraft:cockpit", "facing", "east");
		helper.assertValueEqual(replaced, 1, "entrées de palette remplacées");
		BlueprintData reloaded = BlueprintData.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
		helper.assertValueEqual(reloaded.blockCount(), 1, "blocs du plan relu (l'armure seule)");
		helper.assertTrue(reloaded.getBlockState(BlockPos.ZERO).is(ModBlocks.LIGHT_ARMOR_BLOCK), "armure gardée");
		reloaded.forEachBlock((x, y, z, state) -> helper.assertFalse(state.is(ModBlocks.COCKPIT), "poste resté en " + x + " " + y + " " + z));

		ShipBlockStorage mixed = new ShipBlockStorage();
		BlockPos whole = new BlockPos(0, 0, 1);
		Cockpits.put(mixed, whole, Direction.NORTH);
		BlockPos lone = new BlockPos(4, 0, 1);
		mixed.setBlockState(lone, Cockpits.state(Direction.NORTH));
		Map<BlockPos, BlockState> elsewhere = Cockpits.states(new BlockPos(8, 0, 1), Direction.NORTH);
		BlockPos canopy = new BlockPos(8, 1, 1);
		helper.assertTrue(elsewhere.containsKey(canopy) && !cockpit().isMain(elsewhere.get(canopy)), "verrière du poste en (8, 0, 1)");
		mixed.setBlockState(canopy, elsewhere.get(canopy));
		mixed.setBlockState(new BlockPos(0, 3, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		int[] cells = {0};
		int incomplete = BlueprintData.dropIncompleteFootprints(mixed, cells);
		helper.assertValueEqual(incomplete, 1, "blocs incomplets retirés");
		helper.assertValueEqual(cells[0], 2, "cases retirées (siège seul, verrière sans siège)");
		helper.assertValueEqual(mixed.blockCount(), 7, "poste entier (6 cases) et armure gardés");
		for (BlockPos cell : Cockpits.cells(whole, Direction.NORTH)) {
			helper.assertTrue(mixed.getBlockState(cell).is(ModBlocks.COCKPIT), "case du poste entier retirée : " + cell.toShortString());
		}
		helper.assertTrue(mixed.getBlockState(lone).isAir() && mixed.getBlockState(canopy).isAir(), "siège seul et verrière seule retirés");
		helper.succeed();
	}

	/**
	 * Relecture (relecture de la branche, point 4) : un plan qui contient des blocs à empreinte entiers (petit réacteur 2 × 2 × 2,
	 * raffinerie, gros propulseur à hydrogène, poste de pilotage), chacun dans 4 orientations tirées au hasard parmi les 24, fait
	 * l'aller-retour par {@link BlueprintData#CODEC} sans perdre une case : la garde des blocs incomplets ne retire rien à tort.
	 */
	@GameTest(maxTicks = 20)
	public void wholeFootprintsSurviveABlueprintRoundTrip(GameTestHelper helper) {
		List<net.minecraft.world.level.block.Block> blocks = List.of(ModBlocks.SMALL_REACTOR, ModBlocks.REFINERY, ModBlocks.LARGE_HYDROGEN_THRUSTER,
			ModBlocks.COCKPIT);
		ShapeOrientation[] all = ShapeOrientation.values();
		java.util.Random random = new java.util.Random(20261113L);
		ShipBlockStorage storage = new ShipBlockStorage();
		int expected = 0;
		List<String> placed = new ArrayList<>();
		for (int b = 0; b < blocks.size(); b++) {
			for (int k = 0; k < 4; k++) {
				ShapeOrientation orientation = all[random.nextInt(all.length)];
				BlockPos main = new BlockPos(10 * k + 4, 4, 10 * b + 4);
				Footprints.put(storage, blocks.get(b), main, orientation);
				expected += Footprints.footprint(blocks.get(b)).parts();
				placed.add(blocks.get(b) + " " + orientation.getSerializedName());
			}
		}
		helper.assertValueEqual(storage.blockCount(), expected, "cases posées");
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Empreintes", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> false);
		helper.assertValueEqual(plan.blockCount(), expected, "cases capturées (" + placed + ")");
		Tag saved = BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, plan).getOrThrow();
		BlueprintData reloaded = BlueprintData.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
		helper.assertValueEqual(reloaded.blockCount(), expected, "cases du plan relu (" + placed + ")");
		plan.forEachBlock((x, y, z, state) -> helper.assertValueEqual(reloaded.getBlockState(x, y, z), state, "case " + x + " " + y + " " + z));
		ShipBlockStorage copy = new ShipBlockStorage();
		reloaded.forEachBlock(copy::setBlockState);
		int[] cells = {0};
		helper.assertValueEqual(BlueprintData.dropIncompleteFootprints(copy, cells), 0, "blocs incomplets dans le plan relu");
		helper.assertValueEqual(cells[0], 0, "cases retirées du plan relu");
		helper.succeed();
	}

	/**
	 * Remplace dans le NBT {@code tag} (récursivement) chaque entrée de palette {@code {Name: from}} par {@code {Name: to, Properties:
	 * {key: value}}} ; renvoie le nombre d'entrées remplacées.
	 */
	private static int replacePaletteEntry(Tag tag, String from, String to, String key, String value) {
		int count = 0;
		if (tag instanceof CompoundTag compound) {
			if (from.equals(compound.getStringOr("Name", ""))) {
				compound.putString("Name", to);
				CompoundTag properties = new CompoundTag();
				properties.putString(key, value);
				compound.put("Properties", properties);
				return 1;
			}
			for (String name : compound.keySet()) {
				count += replacePaletteEntry(compound.get(name), from, to, key, value);
			}
		} else if (tag instanceof ListTag list) {
			for (Tag element : list) {
				count += replacePaletteEntry(element, from, to, key, value);
			}
		}
		return count;
	}

	/**
	 * Découpe du vaisseau : le pont qui relie le morceau (plateau et poste tourné vers l'est) au reste est retiré ; les 6 cases du
	 * poste partent ensemble dans le morceau (même repère local), le pilote avec elles, et rien ne reste dans l'ancien vaisseau.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void shipSplitKeepsTheSixCellsTogether(GameTestHelper helper) {
		ShipBlockStorage storage = deck(new BlockPos(0, 0, 0), new BlockPos(3, 0, 3));
		storage.setBlockState(new BlockPos(4, 0, 1), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(5, 0, 0), new BlockPos(6, 0, 1), TopologyTests.armor());
		BlockPos seat = new BlockPos(5, 1, 0);
		Cockpits.put(storage, seat, Direction.EAST);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 0));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(5, 4, 0), uniqueName("split"));
		ShipEntity child = null;
		try {
			helper.assertValueEqual(ship.trySeat(pilot, seat), InteractionResult.SUCCESS, "pilote assis");
			TopologyTests.removeAndSplit(ship, new BlockPos(4, 0, 1));
			child = TopologyTests.onlyChild(helper, ship);
			ShapeOrientation orientation = Cockpits.orientation(Direction.EAST);
			for (int part = 0; part < footprint().parts(); part++) {
				BlockPos cell = footprint().cell(seat, orientation, part);
				helper.assertTrue(cockpit().isCell(child.getBlockState(cell), orientation, part), "case " + part + " dans le morceau : "
					+ child.getBlockState(cell));
				helper.assertTrue(ship.getBlockState(cell).isAir(), "case " + part + " restée dans l'ancien vaisseau");
			}
			helper.assertTrue(child.seats().isCockpit(seat), "poste du morceau");
			helper.assertTrue(pilot.getVehicle() == child && seat.equals(child.seats().seatOf(pilot.getId())), "pilote rassis dans le morceau");
			pilot.stopRiding();
		} finally {
			ConstructionTests.remove(helper, pilot);
			if (child != null) {
				child.discard();
			}
			ship.discard();
		}
		helper.succeed();
	}

	/** Commandes : poste debout au nord, la poussée « avant » pousse le vaisseau vers le nord. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void forwardThrustFollowsTheNoseNorthUp(GameTestHelper helper) {
		forwardThrustFollowsTheNose(helper, ShapeOrientation.NORTH_UP);
	}

	/** Commandes : poste couché, nez à l'est et toit vers le bas ; la poussée « avant » pousse vers l'est. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void forwardThrustFollowsTheNoseEastDown(GameTestHelper helper) {
		forwardThrustFollowsTheNose(helper, ShapeOrientation.EAST_DOWN);
	}

	/**
	 * Croix de pilotage autour du poste d'orientation {@code orientation} (un propulseur atmosphérique par direction, après le nez, la
	 * masse arrière et la verrière ; gyroscope et batterie en diagonale, à droite de la verrière et à gauche sous le siège) : la
	 * commande « avant » du pilote pousse le vaisseau vers l'avant du poste ({@code north()}), sans dérive latérale.
	 */
	private static void forwardThrustFollowsTheNose(GameTestHelper helper, ShapeOrientation orientation) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos seat = BlockPos.ZERO;
		Footprints.put(storage, ModBlocks.COCKPIT, seat, orientation);
		for (Direction direction : Direction.values()) {
			AtmoThrusters.put(storage, Cockpits.outside(seat, orientation, direction), direction);
		}
		BlockPos gyroscope = at(seat, orientation, 1, 1, 0);
		BlockPos battery = at(seat, orientation, -1, -1, 0);
		for (BlockPos pos : List.of(gyroscope, battery)) {
			helper.assertTrue(storage.getBlockState(pos).isAir(), orientation + " : case prise en " + pos.toShortString());
		}
		storage.setBlockState(gyroscope, ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		// Croix de 2 × (longueur + 1) + 1 blocs : posée au-dessus des murs et du plafond de barrières de la zone (y = 8).
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 14, 3));
		TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(1.0);
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 1), uniqueName("forward"));
		helper.assertValueEqual(ship.trySeat(pilot, seat), InteractionResult.SUCCESS, orientation + " : le pilote s'assoit");
		helper.assertValueEqual(ship.seats().controllerId(), pilot.getId(), "pilote aux commandes");
		PilotInput forward = new PilotInput(0, 0, 0.3F, 0, 0, 0);
		for (int tick = 1; tick <= 4; tick++) {
			helper.runAfterDelay(tick, () -> ship.applyPilotInput(forward, false));
		}
		helper.runAfterDelay(5, () -> ship.applyPilotInput(PilotInput.ZERO, false));
		helper.runAfterDelay(8, () -> {
			try {
				Direction front = orientation.north();
				Vector3d velocity = new Vector3d(ship.getVelocity());
				double along = velocity.x * front.getStepX() + velocity.y * front.getStepY() + velocity.z * front.getStepZ();
				Vector3d lateral = new Vector3d(velocity).sub(along * front.getStepX(), along * front.getStepY(), along * front.getStepZ());
				helper.assertTrue(along > 0.05, orientation + " : le vaisseau avance vers l'avant du poste (" + front + ") : " + velocity);
				helper.assertTrue(lateral.length() < 0.2 * along, orientation + " : sans dérive latérale : " + velocity);
				pilot.stopRiding();
			} finally {
				ConstructionTests.remove(helper, pilot);
				ship.discard();
			}
			helper.succeed();
		});
	}
}
