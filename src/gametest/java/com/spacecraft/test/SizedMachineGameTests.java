package com.spacecraft.test;

import com.spacecraft.combat.WeaponHolder;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.power.SolarPanel;
import com.spacecraft.content.block.power.SolarPanelBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.menu.SEMenu;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.pressure.Airtightness;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.CarrySweep;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.survival.SuitStation;
import com.spacecraft.survival.respawn.RespawnLink;
import com.spacecraft.survival.respawn.RespawnService;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Machines passées à leur vraie taille (BLOCS_GRANDE_TAILLE_DESIGN, lots 1 à 6) : générateur O2/H2, moteur à hydrogène, balise,
 * antenne, salle médicale, panneaux solaires, grand conteneur, outils de vaisseau, lance-missiles, train d'atterrissage, piston et tourelles.
 * Ports, clic sur chaque case, pose et démontage avec l'objet, GPS, réapparition, bloc fonctionnel compté une fois. La production des
 * panneaux : {@link SizedSolarPanelGameTests} ; le train : {@link SizedGearGameTests} ; le piston : {@link SizedPistonGameTests} ; les
 * tourelles : {@link SizedTurretGameTests}.
 */
public class SizedMachineGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	/** Chunks déchargés ({@link ChunkPos#pack}), notés par un écouteur posé une seule fois. */
	private static final Set<Long> UNLOADED = ConcurrentHashMap.newKeySet();
	private static boolean listening;

	/** Port attendu : case du modèle et face du modèle, écrits ici à la main (fiches), jamais relus de la définition testée. */
	private record Port(int x, int y, int z, Direction face) {
	}

	private static List<Block> machines() {
		return List.of(ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1, ModBlocks.HYDROGEN_ENGINE_1X1X2, ModBlocks.BEACON_1X2X1, ModBlocks.ANTENNA_1X6X2,
			ModBlocks.MEDICAL_ROOM_2X1X2, ModBlocks.SOLAR_PANEL_4X2X1, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3,
			ModBlocks.SHIP_DRILL_1X1X3, ModBlocks.SHIP_WELDER_1X1X2, ModBlocks.SHIP_GRINDER_1X1X2, ModBlocks.MISSILE_LAUNCHER_1X1X2,
			ModBlocks.LANDING_GEAR_1X3X2, ModBlocks.PISTON_1X1X2, ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET_3X3X3);
	}

	/** Outils, armes, train et piston : leur dos se pose contre la face cliquée, l'avant en sort. */
	private static boolean faceOut(Block block) {
		return ((FootprintEntityBlock) block).spec().autoOrientation() == AutoOrientation.FACE_OUT;
	}

	static String name(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).getPath();
	}

	// --- Ports ----------------------------------------------------------------------------------------------

	@GameTest(structure = WIDE, maxTicks = 100)
	public void sizedGasGeneratorConnectsAtItsPortsOnly(GameTestHelper helper) {
		assertPorts(helper, ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1,
			List.of(new Port(0, 0, 0, Direction.SOUTH), new Port(0, 0, 0, Direction.DOWN), new Port(0, 1, 0, Direction.SOUTH)));
	}

	@GameTest(structure = WIDE, maxTicks = 100)
	public void sizedTurretsConnectAtTheirPortsOnly(GameTestHelper helper) {
		for (Block block : List.of(ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET_3X3X3)) {
			assertPorts(helper, block, List.of(new Port(1, 0, 1, Direction.DOWN), new Port(2, 0, 1, Direction.EAST), new Port(0, 0, 1, Direction.WEST),
				new Port(1, 0, 2, Direction.SOUTH)));
		}
	}

	@GameTest(structure = WIDE, maxTicks = 100)
	public void sizedHydrogenEngineConnectsAtItsPortsOnly(GameTestHelper helper) {
		assertPorts(helper, ModBlocks.HYDROGEN_ENGINE_1X1X2, List.of(new Port(0, 0, 0, Direction.EAST), new Port(0, 0, 0, Direction.WEST),
			new Port(0, 0, 0, Direction.DOWN), new Port(0, 0, 1, Direction.SOUTH)));
	}

	@GameTest(structure = WIDE, maxTicks = 100)
	public void sizedMedicalRoomConnectsAtItsPortsOnly(GameTestHelper helper) {
		assertPorts(helper, ModBlocks.MEDICAL_ROOM_2X1X2, List.of(new Port(0, 0, 1, Direction.SOUTH), new Port(1, 0, 1, Direction.SOUTH)));
	}

	@GameTest(structure = WIDE, maxTicks = 100)
	public void sizedLargeCargoConnectsAtItsPortsOnly(GameTestHelper helper) {
		assertPorts(helper, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, List.of(new Port(2, 1, 1, Direction.EAST), new Port(0, 1, 1, Direction.WEST),
			new Port(1, 1, 2, Direction.SOUTH), new Port(1, 2, 1, Direction.UP), new Port(1, 0, 1, Direction.DOWN)));
	}

	/** Outils et lance-missiles : les cinq faces libres de la case du fond, et rien sur les autres. */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void sizedToolsConnectAtTheirRearCellOnly(GameTestHelper helper) {
		for (Block block : List.of(ModBlocks.SHIP_DRILL_1X1X3, ModBlocks.SHIP_WELDER_1X1X2, ModBlocks.SHIP_GRINDER_1X1X2, ModBlocks.MISSILE_LAUNCHER_1X1X2)) {
			int rear = block == ModBlocks.SHIP_DRILL_1X1X3 ? 2 : 1;
			assertPorts(helper, block, List.of(new Port(0, 0, rear, Direction.SOUTH), new Port(0, 0, rear, Direction.EAST), new Port(0, 0, rear, Direction.WEST),
				new Port(0, 0, rear, Direction.UP), new Port(0, 0, rear, Direction.DOWN)));
		}
	}

	@GameTest(structure = WIDE, maxTicks = 100)
	public void sizedPistonConnectsAtItsBackOnly(GameTestHelper helper) {
		assertPorts(helper, ModBlocks.PISTON_1X1X2, List.of(new Port(0, 0, 1, Direction.SOUTH)));
	}

	@GameTest(structure = WIDE, maxTicks = 100)
	public void sizedBeaconAntennaAndPanelsHaveNoPort(GameTestHelper helper) {
		assertPorts(helper, ModBlocks.LANDING_GEAR_1X3X2, List.of());
		assertPorts(helper, ModBlocks.BEACON_1X2X1, List.of());
		assertPorts(helper, ModBlocks.ANTENNA_1X6X2, List.of());
		assertPorts(helper, ModBlocks.SOLAR_PANEL_4X2X1, List.of());
		assertPorts(helper, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1, List.of());
	}

	/**
	 * Un tube contre chaque face de l'enveloppe : seuls ceux des ports tendent un bras vers le bloc. Debout tourné vers l'ouest, puis
	 * couché (haut du modèle vers l'est). Les bras se décident à la pose des tubes.
	 */
	private static void assertPorts(GameTestHelper helper, Block block, List<Port> ports) {
		for (ShapeOrientation orientation : List.of(ShapeOrientation.WEST_UP, ShapeOrientation.UP_EAST)) {
			BlockPos main = Footprints.mainAt(block, new BlockPos(3, 1, 3), orientation);
			Footprints.place(helper, block, main, orientation);
			List<BlockPos> cells = Footprints.cells(block, main, orientation);
			Set<BlockPos> expected = new HashSet<>();
			for (Port port : ports) {
				expected.add(Footprints.outside(block, main, orientation, port.x(), port.y(), port.z(), port.face()));
			}
			helper.assertValueEqual(expected.size(), ports.size(), "ports distincts");
			Set<BlockPos> tubes = new HashSet<>();
			for (BlockPos cell : cells) {
				for (Direction face : Direction.values()) {
					BlockPos tube = cell.relative(face);
					if (!cells.contains(tube) && tubes.add(tube)) {
						helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE);
					}
				}
			}
			for (BlockPos tube : tubes) {
				boolean arm = false;
				for (Direction direction : Direction.values()) {
					arm |= cells.contains(tube.relative(direction)) && helper.getBlockState(tube).getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(direction));
				}
				helper.assertValueEqual(arm, expected.contains(tube), name(block) + " " + orientation.getSerializedName() + " : bras depuis " + tube.toShortString());
			}
			tubes.forEach(tube -> helper.setBlock(tube, Blocks.AIR));
			helper.setBlock(main, Blocks.AIR);
		}
		helper.succeed();
	}

	// --- Étanchéité -----------------------------------------------------------------------------------------

	/** Antenne et tourelles : étanches par-dessous seulement (pied et dalle du socle) ; chaque autre côté laisse passer l'air par une case au moins. */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void antennaAndTurretsSealFromBelowOnly(GameTestHelper helper) {
		BlockPos corner = new BlockPos(5, 1, 5);
		for (Block block : List.of(ModBlocks.ANTENNA_1X6X2, ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET_3X3X3)) {
			BlockPos main = Footprints.mainAt(block, corner, ShapeOrientation.NORTH_UP);
			Footprints.place(helper, block, main, ShapeOrientation.NORTH_UP);
			List<BlockPos> cells = Footprints.cells(block, main, ShapeOrientation.NORTH_UP);
			for (Direction side : Direction.values()) {
				boolean closed = cells.stream().filter(cell -> !cells.contains(cell.relative(side)))
					.allMatch(cell -> Airtightness.profile(helper.getBlockState(cell)).sealed(side));
				helper.assertValueEqual(closed, side == Direction.DOWN, name(block) + " : côté " + side + " étanche");
			}
			helper.setBlock(main, Blocks.AIR);
		}
		helper.succeed();
	}

	// --- Clic -----------------------------------------------------------------------------------------------

	/**
	 * Clic sur chaque case, dans le monde et à bord : même réponse que l'ancien bloc, au nom de la case principale. Écran du bloc pour le
	 * générateur, la balise, l'antenne et la salle médicale ; accroupi, écran de réglages de tous.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 60)
	public void everyCellAnswersAClick(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		BlockPos corner = new BlockPos(5, 2, 5);
		for (Block block : machines()) {
			BlockPos main = Footprints.mainAt(block, corner, ShapeOrientation.SOUTH_UP);
			Footprints.place(helper, block, main, ShapeOrientation.SOUTH_UP);
			assertClicks(helper, player, ConstructionTests.context(helper, main), block, helper.absolutePos(main), "monde");
			ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(main));
			helper.assertTrue(assembled.success(), name(block) + " : assemblage refusé, " + assembled.message().getString());
			ShipEntity ship = assembled.ship();
			try {
				BlockPos local = GasGameTests.local(helper, ship, main);
				assertClicks(helper, player, ship.gridContext(), block, local, "à bord");
			} finally {
				ship.discard();
			}
		}
		helper.succeed();
	}

	private static void assertClicks(GameTestHelper helper, ServerPlayer player, GridContext context, Block block, BlockPos main, String where) {
		boolean ownScreen = !List.of(ModBlocks.HYDROGEN_ENGINE_1X1X2, ModBlocks.SOLAR_PANEL_4X2X1, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1).contains(block) && !faceOut(block) && !(block instanceof WeaponHolder);
		for (BlockPos cell : FootprintBlock.cells(context.getBlockState(main), main)) {
			String label = name(block) + ", " + where + ", case " + cell.subtract(main).toShortString();
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(cell), Direction.UP, cell, false);
			for (boolean sneaking : List.of(false, true)) {
				player.closeContainer();
				player.setShiftKeyDown(sneaking);
				InteractionResult result = ((FootprintEntityBlock) block).useInGrid(context, context.getBlockState(cell), cell, player, hit);
				if (block == ModBlocks.LANDING_GEAR_1X3X2) {
					helper.assertTrue(result == InteractionResult.PASS, label + " : sans écran ni action, comme l'ancien, " + result);
					continue;
				}
				helper.assertTrue(result.consumesAction(), label + (sneaking ? ", accroupi" : "") + " : clic sans effet, " + result);
				if (sneaking || ownScreen) {
					helper.assertTrue(player.containerMenu instanceof SEMenu menu && menu.blockEntity() == context.getBlockEntity(main) && menu.blockEntity() != null,
						label + (sneaking ? ", accroupi" : "") + " : écran " + player.containerMenu);
				}
			}
			player.setShiftKeyDown(false);
			player.closeContainer();
		}
	}

	// --- Pose et démontage ----------------------------------------------------------------------------------

	/** Clic droit avec l'objet en main sur la face {@code face} du bloc {@code support} (relatif). */
	private static void use(GameTestHelper helper, ServerPlayer player, BlockPos support, Direction face) {
		BlockPos absolute = helper.absolutePos(support);
		Vec3 hit = Vec3.atCenterOf(absolute).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, absolute, false), 1));
	}

	/** Le démontage du bloc dont une case est en {@code pos} rend exactement sa liste, une fois, et ne laisse aucune case. */
	private static void assertOneRecipeBack(GameTestHelper helper, ServerPlayer player, GridContext context, Block block, BlockPos pos, String where) {
		List<BlockPos> cells = FootprintBlock.cells(context.getBlockState(pos), pos);
		player.getInventory().clearContent();
		ConstructionTests.grind(context, cells.getLast(), new PlayerComponentSource(player), player, 5_000);
		for (BlockPos cell : cells) {
			helper.assertTrue(context.getBlockState(cell).isAir(), name(block) + " " + where + " : case restée en " + cell.toShortString());
		}
		Map<Item, Integer> given = new HashMap<>();
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (!stack.isEmpty()) {
				given.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		helper.assertValueEqual(given, ConstructionTests.listOf(block), name(block) + " " + where + " : composants rendus par un objet posé");
	}

	/**
	 * Un objet posé au sol en regardant vers le bas : le bloc entier, complet, debout et l'avant vers le joueur ; un panneau, cellules vers le
	 * ciel. Meulé, il rend exactement une recette.
	 */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void oneItemOnTheGroundGivesOneRecipeBack(GameTestHelper helper) {
		BlockPos ground = new BlockPos(7, 1, 6);
		helper.setBlock(ground, ModBlocks.LIGHT_ARMOR_BLOCK);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 9));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		player.snapTo(player.getX(), player.getY(), player.getZ(), 180.0F, 40.0F);
		for (Block block : machines()) {
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block, 1));
			use(helper, player, ground, Direction.UP);
			BlockPos placed = ground.above();
			BlockState state = helper.getBlockState(placed);
			helper.assertTrue(state.is(block), name(block) + " : bloc posé, " + state);
			ShapeOrientation orientation = FootprintBlock.orientation(state);
			if (state.getBlock() instanceof SolarPanel panel) {
				helper.assertValueEqual(panel.cellFace(state), Direction.UP, name(block) + " : cellules vers le ciel");
			} else if (faceOut(block)) {
				helper.assertValueEqual(FootprintBlock.front(state), Direction.UP, name(block) + " : dos au sol, avant vers le haut");
			} else if (block instanceof WeaponHolder) {
				helper.assertValueEqual(orientation, ShapeOrientation.NORTH_UP, name(block) + " : debout, canon au repos dans le sens du regard");
			} else {
				helper.assertValueEqual(orientation, ShapeOrientation.SOUTH_UP, name(block) + " : debout, avant vers le joueur");
			}
			BlockPos main = ((FootprintBlock) block).mainCell(state, placed);
			Footprints.assertWhole(helper, block, main, orientation, BuildStage.COMPLETE);
			for (BlockPos cell : Footprints.cells(block, main, orientation)) {
				helper.assertTrue(cell.getY() >= placed.getY(), name(block) + " : case sous le sol visé, " + cell.toShortString());
			}
			helper.assertTrue(player.getMainHandItem().isEmpty(), name(block) + " : un objet pour un bloc");
			assertOneRecipeBack(helper, player, ConstructionTests.context(helper, placed), block, helper.absolutePos(placed), "au sol");
		}
		helper.succeed();
	}

	/**
	 * Tourelle posée contre les six faces d'un bloc, puis d'une dalle dont aucune face de côté n'est pleine : son socle touche la face
	 * cliquée, et le canon au repos suit le regard au sol et au plafond, ou monte le long d'un mur.
	 */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void turretsMountOnTheClickedFace(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 11));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		BlockPos support = new BlockPos(7, 4, 7);
		for (Block block : List.of(ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET_3X3X3)) {
			for (Block base : List.of(ModBlocks.LIGHT_ARMOR_BLOCK, Blocks.STONE_SLAB)) {
				for (Direction face : Direction.values()) {
					helper.setBlock(support, base);
					player.snapTo(player.getX(), player.getY(), player.getZ(), 180.0F, -10.0F);
					player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block, 1));
					use(helper, player, support, face);
					BlockPos placed = support.relative(face);
					BlockState state = helper.getBlockState(placed);
					String where = name(block) + " contre la face " + face + " de " + name(base);
					helper.assertTrue(state.is(block), where + " : " + state);
					ShapeOrientation orientation = FootprintBlock.orientation(state);
					helper.assertValueEqual(orientation.up(), face, where + " : monture");
					helper.assertValueEqual(orientation.north(), face.getAxis().isVertical() ? Direction.NORTH : Direction.UP, where + " : canon au repos");
					helper.assertValueEqual(((FootprintBlock) block).mainCell(state, placed), placed, where + " : le milieu du socle touche la face cliquée");
					helper.setBlock(placed, Blocks.AIR);
					helper.setBlock(support, Blocks.AIR);
				}
			}
		}
		helper.succeed();
	}

	/**
	 * Panneau posé contre un mur : dos au mur, cellules vers l'extérieur, sur deux cases de haut ; contre un plafond : cellules vers le bas. À
	 * côté d'un panneau déjà posé à plat, accroupi et en regardant vers le bas : à plat aussi.
	 */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void panelsTurnTheirBackToTheirSupport(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 9));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		BlockPos wall = new BlockPos(7, 3, 6);
		for (Block block : List.of(ModBlocks.SOLAR_PANEL_4X2X1, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1)) {
			for (Direction face : List.of(Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN)) {
				helper.setBlock(wall, ModBlocks.LIGHT_ARMOR_BLOCK);
				player.snapTo(player.getX(), player.getY(), player.getZ(), 180.0F, -10.0F);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block, 1));
				use(helper, player, wall, face);
				BlockPos placed = wall.relative(face);
				BlockState state = helper.getBlockState(placed);
				helper.assertTrue(state.is(block), name(block) + " contre la face " + face + " : " + state);
				helper.assertValueEqual(FootprintBlock.front(state), face, name(block) + " : cellules à l'opposé du support");
				List<BlockPos> cells = FootprintBlock.cells(state, placed);
				for (BlockPos cell : cells) {
					helper.assertTrue(helper.getBlockState(cell).is(block), name(block) + " : case manquante en " + cell.toShortString());
					helper.assertValueEqual(cell.get(face.getAxis()), placed.get(face.getAxis()), name(block) + " : une seule épaisseur contre " + face);
				}
				if (face.getAxis().isHorizontal()) {
					helper.assertValueEqual(cells.stream().mapToInt(BlockPos::getY).distinct().count(), 2L, name(block) + " : deux cases de haut");
				}
				helper.setBlock(placed, Blocks.AIR);
				helper.setBlock(wall, Blocks.AIR);
				helper.assertTrue(cells.stream().allMatch(cell -> helper.getBlockState(cell).isAir()), name(block) + " : retiré en entier");
			}
			BlockPos ground = new BlockPos(7, 1, 6);
			helper.setBlock(ground, ModBlocks.LIGHT_ARMOR_BLOCK);
			player.snapTo(player.getX(), player.getY(), player.getZ(), 180.0F, 55.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block, 2));
			use(helper, player, ground, Direction.UP);
			BlockState first = helper.getBlockState(ground.above());
			List<BlockPos> cells = FootprintBlock.cells(first, ground.above());
			BlockPos edge = cells.stream().max((a, b) -> Integer.compare(a.getZ(), b.getZ())).orElseThrow();
			// Accroupi : sans cela, le clic lit la production du panneau, comme sur l'ancien.
			player.setShiftKeyDown(true);
			use(helper, player, edge, Direction.SOUTH);
			player.setShiftKeyDown(false);
			BlockState second = helper.getBlockState(edge.south());
			helper.assertTrue(second.is(block) && FootprintBlock.front(second) == Direction.UP, name(block) + " à côté d'un autre, à plat : " + second);
			helper.setBlock(edge.south(), Blocks.AIR);
			helper.setBlock(ground.above(), Blocks.AIR);
		}
		helper.succeed();
	}

	/** Même chose à bord : un objet posé sur le pont, bloc entier, un seul bloc rendu par le démontage ; panneau cellules vers le haut du vaisseau. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void oneItemOnBoardGivesOneRecipeBack(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 8, null, null);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		TestCleanups.always(helper, () -> {
			ConstructionTests.remove(helper, player);
			ship.discard();
		});
		var bounds = ship.getStorage().bounds();
		ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(new BlockPos(bounds.minX(), bounds.minY() + 1, bounds.minZ() + 1)),
			-90.0F, 50.0F);
		int blocks = ship.getStorage().blockCount();
		BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
		for (Block block : machines()) {
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block, 1));
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
			BlockState state = ship.getBlockState(clicked.above());
			helper.assertTrue(state.is(block), name(block) + " : bloc posé à bord, " + state);
			ShapeOrientation orientation = FootprintBlock.orientation(state);
			if (state.getBlock() instanceof SolarPanel panel) {
				helper.assertValueEqual(panel.cellFace(state), Direction.UP, name(block) + " : cellules vers le haut du vaisseau");
			} else if (faceOut(block)) {
				helper.assertValueEqual(FootprintBlock.front(state), Direction.UP, name(block) + " : dos au pont, avant vers le haut");
			} else if (block instanceof WeaponHolder) {
				helper.assertValueEqual(orientation, ShapeOrientation.EAST_UP, name(block) + " : debout, canon au repos dans le sens du regard");
			} else {
				helper.assertValueEqual(orientation, ShapeOrientation.WEST_UP, name(block) + " : debout, avant vers le joueur");
			}
			int parts = Footprints.footprint(block).parts();
			helper.assertValueEqual(ship.getStorage().blockCount(), blocks + parts, name(block) + " : cases ajoutées à bord");
			helper.assertTrue(player.getMainHandItem().isEmpty(), name(block) + " : un objet pour un bloc à bord");
			assertOneRecipeBack(helper, player, ship.gridContext(), block, clicked.above(), "à bord");
			helper.assertValueEqual(ship.getStorage().blockCount(), blocks, name(block) + " : retiré en entier du vaisseau");
		}
		helper.succeed();
	}

	/**
	 * Objet qui porte les propriétés d'un ancien bloc ({@code block_state}, copie créative) : {@code orientation} de l'ancien panneau (sens de
	 * son dessus) n'est pas prise pour celle du nouveau (sens de son avant) ; la pose est automatique, le palier écrit est gardé. Celles du
	 * nouveau bloc restent imposées. L'objet qui reste garde ce qu'il portait.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void itemCopiedFromAnOldPanelIsPlacedNormally(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 8, null, null);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 12));
		TestCleanups.always(helper, () -> {
			ConstructionTests.remove(helper, player);
			ship.discard();
		});
		player.snapTo(player.getX(), player.getY(), player.getZ(), 180.0F, 40.0F);
		BlockPos ground = new BlockPos(7, 1, 9);
		helper.setBlock(ground, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (Block legacy : List.of(ModBlocks.SOLAR_PANEL, ModBlocks.ADVANCED_SOLAR_PANEL)) {
			Block successor = BlockSuccessors.successor(legacy);
			BlockItemStateProperties old = BlockItemStateProperties.EMPTY.with(SolarPanelBlock.ORIENTATION, ShapeOrientation.NORTH_UP)
				.with(BuildStage.PROPERTY, BuildStage.DAMAGED);
			ItemStack stack = new ItemStack(legacy, 2);
			stack.set(DataComponents.BLOCK_STATE, old);
			player.setItemInHand(InteractionHand.MAIN_HAND, stack);
			use(helper, player, ground, Direction.UP);
			BlockState placed = helper.getBlockState(ground.above());
			helper.assertTrue(placed.is(successor) && FootprintBlock.front(placed) == Direction.UP, name(successor) + " : posé au sol par un vieil objet, " + placed);
			Footprints.assertWhole(helper, successor, ((FootprintBlock) successor).mainCell(placed, ground.above()), FootprintBlock.orientation(placed),
				BuildStage.DAMAGED);
			helper.assertValueEqual(player.getMainHandItem().getCount(), 1, name(successor) + " : un objet pris");
			helper.assertValueEqual(player.getMainHandItem().get(DataComponents.BLOCK_STATE), old, name(successor) + " : objet restant inchangé");
			helper.setBlock(ground.above(), Blocks.AIR);

			// Copie du nouveau bloc : son orientation et sa case restent imposées.
			ItemStack copy = new ItemStack(successor, 1);
			BlockState wanted = Footprints.mainState(successor, ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE);
			copy.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(FootprintBlock.ORIENTATION, wanted)
				.with(((FootprintBlock) successor).partProperty(), wanted));
			player.setItemInHand(InteractionHand.MAIN_HAND, copy);
			use(helper, player, ground, Direction.UP);
			helper.assertValueEqual(helper.getBlockState(ground.above()), wanted, name(successor) + " : copie du nouveau bloc");
			helper.setBlock(ground.above(), Blocks.AIR);
		}
		// À bord : même règle.
		var bounds = ship.getStorage().bounds();
		ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(new BlockPos(bounds.minX(), bounds.minY() + 1, bounds.minZ() + 1)),
			-90.0F, 50.0F);
		ItemStack stack = new ItemStack(ModBlocks.SOLAR_PANEL, 1);
		stack.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(SolarPanelBlock.ORIENTATION, ShapeOrientation.NORTH_UP));
		player.setItemInHand(InteractionHand.MAIN_HAND, stack);
		BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
		ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
		BlockState aboard = ship.getBlockState(clicked.above());
		helper.assertTrue(aboard.is(ModBlocks.SOLAR_PANEL_4X2X1) && FootprintBlock.front(aboard) == Direction.UP, "posé à bord par un vieil objet : " + aboard);
		helper.succeed();
	}

	// --- GPS ------------------------------------------------------------------------------------------------

	private static void battery(ServerLevel level, BlockPos absolute) {
		level.setBlock(absolute, ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
		BatteryBlockEntity battery = (BatteryBlockEntity) level.getBlockEntity(absolute);
		battery.setStored(battery.capacity());
	}

	/** Entrées du registre qui désignent une case de ce bloc du monde : une seule, la case principale. */
	private static GpsEntry onlyEntry(GameTestHelper helper, ServerLevel level, Block block, BlockPos main, String when) {
		Set<BlockPos> cells = new HashSet<>(FootprintBlock.cells(Footprints.mainState(block, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE), main));
		List<GpsEntry> found = GpsRegistry.get(level.getServer()).entries().stream()
			.filter(entry -> !entry.onShip() && entry.dimension() == level.dimension() && cells.contains(entry.pos())).toList();
		helper.assertValueEqual(found.size(), 1, name(block) + ", " + when + " : entrées du registre");
		helper.assertValueEqual(found.getFirst().pos(), main, name(block) + ", " + when + " : case inscrite");
		return found.getFirst();
	}

	/**
	 * Balise et antenne alimentées, nommées et réglées, dans un chunk vraiment déchargé puis rechargé : le point GPS reste au registre
	 * pendant l'absence, puis redevient actif au même nom, à la même portée et à la même case, une seule fois.
	 */
	@GameTest(maxTicks = 2400)
	public void gpsPointSurvivesAReload(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		if (!listening) {
			listening = true;
			ServerChunkEvents.CHUNK_UNLOAD.register((unloaded, chunk) -> UNLOADED.add(chunk.getPos().pack()));
		}
		ChunkPos home = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
		ChunkPos far = new ChunkPos(home.x() + 170, home.z() + 60);
		UNLOADED.remove(far.pack());
		level.setChunkForced(far.x(), far.z(), true);
		level.getChunk(far.x(), far.z());
		int ground = level.getHeight(Heightmap.Types.WORLD_SURFACE, far.getBlockX(8), far.getBlockZ(8));
		Map<Block, BlockPos> places = Map.of(ModBlocks.BEACON_1X2X1, far.getBlockAt(4, ground, 4), ModBlocks.ANTENNA_1X6X2, far.getBlockAt(10, ground, 10));
		places.forEach((block, main) -> {
			level.setBlock(main, Footprints.mainState(block, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE), Block.UPDATE_ALL);
			battery(level, main.east());
			((TransmitterBlockEntity) level.getBlockEntity(main)).configure(null, "Relais " + name(block), 850, true);
		});
		Map<Block, Long> seen = new HashMap<>();
		helper.startSequence()
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				places.forEach((block, main) -> helper.assertTrue(onlyEntry(helper, level, block, main, "posé").active(), name(block) + " : inactif"));
			})
			.thenExecute(() -> level.setChunkForced(far.x(), far.z(), false))
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				helper.assertTrue(UNLOADED.contains(far.pack()), "chunk lointain encore chargé");
			})
			// Plus que le délai de purge des entrées orphelines.
			.thenExecuteAfter(120, () -> {
				places.forEach((block, main) -> {
					GpsEntry entry = onlyEntry(helper, level, block, main, "déchargé");
					helper.assertValueEqual(entry.label(), "Relais " + name(block), "nom, déchargé");
					seen.put(block, entry.updated());
				});
				level.setChunkForced(far.x(), far.z(), true);
				level.getChunk(far.x(), far.z());
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				places.forEach((block, main) -> {
					GpsEntry entry = onlyEntry(helper, level, block, main, "rechargé");
					helper.assertTrue(entry.updated() > seen.get(block) && entry.active(), name(block) + " : pas réinscrit après le rechargement, " + entry);
					helper.assertValueEqual(entry.label(), "Relais " + name(block), "nom, rechargé");
					helper.assertValueEqual(entry.range(), 850, "portée, rechargée");
				});
			})
			.thenExecute(() -> {
				places.forEach((block, main) -> {
					level.setBlock(main, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
					level.setBlock(main.east(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
					helper.assertTrue(GpsRegistry.get(level.getServer()).get(GpsEntry.Key.world(level.dimension(), main)) == null, name(block) + " : cassé, encore inscrit");
				});
				level.setChunkForced(far.x(), far.z(), false);
			})
			.thenSucceed();
	}

	/**
	 * Balise et antenne assemblées puis désassemblées, tournées d'un quart de tour : l'entrée suit le bloc (monde, bord, monde), sans
	 * doublon ni entrée fantôme, avec son réglage.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 200)
	public void gpsPointFollowsAssemblyAndLanding(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		GpsRegistry registry = GpsRegistry.get(level.getServer());
		for (int x = 6; x <= 9; x++) {
			for (int z = 6; z <= 9; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		Map<Block, BlockPos> places = Map.of(ModBlocks.BEACON_1X2X1, new BlockPos(6, 2, 6), ModBlocks.ANTENNA_1X6X2, new BlockPos(9, 2, 8));
		places.forEach((block, main) -> {
			Footprints.place(helper, block, main, ShapeOrientation.NORTH_UP);
			helper.getBlockEntity(main, TransmitterBlockEntity.class).configure(null, "Pylone " + name(block), 700, true);
		});
		battery(level, helper.absolutePos(new BlockPos(7, 2, 7)));
		ShipEntity[] ship = new ShipEntity[1];
		Map<Block, BlockPos> locals = new HashMap<>();
		helper.startSequence()
			.thenWaitUntil(() -> places.forEach((block, main) -> helper.assertTrue(onlyEntry(helper, level, block, helper.absolutePos(main), "monde").active(),
				name(block) + " : inactif au sol")))
			.thenExecute(() -> {
				ShipOperationResult result = ShipAssembler.assemble(level, helper.absolutePos(new BlockPos(6, 1, 6)));
				helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
				ship[0] = result.ship();
				places.forEach((block, main) -> {
					locals.put(block, GasGameTests.local(helper, ship[0], main));
					helper.assertTrue(registry.get(GpsEntry.Key.world(level.dimension(), helper.absolutePos(main))) == null, name(block) + " : entrée du monde gardée");
				});
			})
			.thenWaitUntil(() -> places.keySet().forEach(block -> {
				GpsEntry entry = registry.find(ship[0].getUUID(), locals.get(block)).orElse(null);
				helper.assertTrue(entry != null && entry.active() && entry.range() == 700, name(block) + " : entrée à bord, " + entry);
			}))
			.thenExecute(() -> {
				helper.assertValueEqual(registry.entries().stream().filter(entry -> entry.ship().equals(Optional.of(ship[0].getUUID()))).count(), 2L,
					"entrées à bord");
				ship[0].setPose(ship[0].getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
				ShipOperationResult landed = ShipDisassembler.disassemble(ship[0]);
				helper.assertTrue(landed.success(), "désassemblage refusé : " + landed.message().getString());
				helper.assertTrue(registry.entries().stream().noneMatch(entry -> entry.ship().equals(Optional.of(ship[0].getUUID()))), "entrée à bord gardée");
			})
			.thenWaitUntil(() -> {
				Map<Block, Integer> found = new HashMap<>();
				for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 0, 0), new BlockPos(15, 8, 15))) {
					GpsEntry entry = registry.get(GpsEntry.Key.world(level.dimension(), helper.absolutePos(pos)));
					if (entry != null) {
						BlockState state = helper.getBlockState(pos);
						helper.assertTrue(level.getBlockEntity(helper.absolutePos(pos)) instanceof TransmitterBlockEntity, "entrée sans émetteur en " + pos.toShortString());
						helper.assertTrue(entry.active() && entry.range() == 700, name(state.getBlock()) + " : reposé, " + entry);
						found.merge(state.getBlock(), 1, Integer::sum);
					}
				}
				helper.assertValueEqual(found, Map.of(ModBlocks.BEACON_1X2X1, 1, ModBlocks.ANTENNA_1X6X2, 1), "entrées du monde après le désassemblage");
			})
			.thenSucceed();
	}

	// --- Réapparition ---------------------------------------------------------------------------------------

	/**
	 * Case d'arrivée de la salle médicale dans ses 24 orientations : devant sa case principale, sinon au-dessus, jamais l'une de ses cases
	 * (la fosse du soigné est ouverte, et une salle couchée a ses cases au-dessus d'elle) ; de même l'avant bouché.
	 */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void medicalRoomArrivalIsNeverInsideTheRoom(GameTestHelper helper) {
		Block room = ModBlocks.MEDICAL_ROOM_2X1X2;
		BlockPos main = new BlockPos(7, 3, 7);
		ServerLevel level = helper.getLevel();
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Footprints.place(helper, room, main, orientation);
			List<BlockPos> cells = Footprints.cells(room, main, orientation);
			BlockState state = helper.getBlockState(main);
			BlockPos front = main.relative(orientation.north());
			for (boolean blocked : List.of(false, true)) {
				if (blocked) {
					helper.setBlock(front, ModBlocks.LIGHT_ARMOR_BLOCK);
				}
				BlockPos arrival = SuitStation.arrivalCell(level, helper.absolutePos(main), state);
				String label = orientation.getSerializedName() + (blocked ? ", avant bouché" : "");
				helper.assertTrue(arrival != null || blocked && orientation.north() == Direction.UP, label + " : aucune place");
				if (arrival != null) {
					BlockPos relative = arrival.subtract(helper.absolutePos(BlockPos.ZERO));
					helper.assertFalse(cells.contains(relative) || cells.contains(relative.above()), label + " : arrivée dans la salle, " + relative.toShortString());
					helper.assertTrue(helper.getBlockState(relative).isAir() && helper.getBlockState(relative.above()).isAir(), label + " : arrivée dans un bloc");
					if (!blocked && orientation.north().getAxis().isHorizontal()) {
						helper.assertValueEqual(relative, front, label + " : devant la case principale");
					}
				}
			}
			helper.setBlock(front, Blocks.AIR);
			helper.setBlock(main, Blocks.AIR);
		}
		helper.succeed();
	}

	/**
	 * À bord, la case d'arrivée bouchée depuis le choix du point : repli contre n'importe quelle case de la salle, jamais dedans. Seule la case
	 * devant la fosse reste libre, puis plus aucune : refus.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 60)
	public void medicalRoomFallbackStaysOutsideTheRoom(GameTestHelper helper) {
		Block room = ModBlocks.MEDICAL_ROOM_2X1X2;
		BlockPos main = new BlockPos(6, 2, 6);
		for (int x = 3; x <= 10; x++) {
			for (int z = 3; z <= 10; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		Footprints.place(helper, room, main, ShapeOrientation.NORTH_UP);
		battery(helper.getLevel(), helper.absolutePos(new BlockPos(10, 2, 10)));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(main));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		TestCleanups.always(helper, () -> {
			ConstructionTests.remove(helper, player);
			ship.discard();
		});
		BlockPos local = GasGameTests.local(helper, ship, main);
		List<BlockPos> cells = Footprints.cells(room, local, ShapeOrientation.NORTH_UP);
		helper.runAfterDelay(3, () -> {
			RespawnService.link(player, (MedicalRoomBlockEntity) ship.blockEntityHost().get(local));
			RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
			helper.assertTrue(link != null && link.arrival().equals(local.north()), "lien vers la salle : " + link);
			ServerShipAttachments.RestorePlace first = RespawnService.stationPlace(player, ship, link, true);
			helper.assertTrue(first.verdict() == CarrySweep.Restore.SAFE && BlockPos.containing(first.feet()).equals(local.north()), "devant la salle : " + first);
			// Tout le tour et le dessus, sauf la case devant la fosse.
			BlockPos free = local.north().east();
			for (BlockPos cell : cells) {
				for (Direction direction : Direction.values()) {
					BlockPos around = cell.relative(direction);
					if (direction != Direction.DOWN && !cells.contains(around) && !around.equals(free)) {
						ship.setBlockState(around, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					}
				}
			}
			ServerShipAttachments.RestorePlace fallback = RespawnService.stationPlace(player, ship, link, true);
			helper.assertTrue(fallback.verdict() == CarrySweep.Restore.SAFE && BlockPos.containing(fallback.feet()).equals(free), "repli devant la fosse : " + fallback);
			ship.setBlockState(free, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			ServerShipAttachments.RestorePlace none = RespawnService.stationPlace(player, ship, link, true);
			helper.assertTrue(none.verdict() == CarrySweep.Restore.UNSAFE, "aucune place, mais pas dans la salle : " + none);
			helper.succeed();
		});
	}

	/** Portée du soin : 3 blocs de la case la plus proche ; derrière la salle, contre sa case du fond, on est soigné. */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void medicalRoomReachesFromEveryCell(GameTestHelper helper) {
		BlockPos main = new BlockPos(6, 1, 6);
		Footprints.place(helper, ModBlocks.MEDICAL_ROOM_2X1X2, main, ShapeOrientation.NORTH_UP);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		GridContext context = ConstructionTests.context(helper, main);
		// Contre le coin du fond : à plus de 3 blocs de la case principale, à moins de 3 de la case arrière droite.
		Vec3 behind = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(8, 1, 8)));
		player.snapTo(behind.x + 0.3, behind.y, behind.z + 0.3, 0.0F, 0.0F);
		helper.assertTrue(player.getEyePosition().distanceTo(Vec3.atCenterOf(helper.absolutePos(main))) > SuitStation.RANGE, "loin de la case principale");
		helper.assertTrue(SuitStation.inRange(player, context, helper.absolutePos(main)), "à portée de la case du fond");
		Vec3 far = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(11, 1, 11)));
		player.snapTo(far.x, far.y, far.z, 0.0F, 0.0F);
		helper.assertFalse(SuitStation.inRange(player, context, helper.absolutePos(main)), "hors de portée de toutes les cases");
		helper.succeed();
	}

	// --- Bloc fonctionnel ------------------------------------------------------------------------------------

	/**
	 * Bloc fonctionnel (limite de vaisseaux et de bases) : vrai exactement pour les états qui ont une block entity, sans la créer. Aucun bloc
	 * à empreinte ne compte plus d'une fois ; le nouveau train d'atterrissage, sans block entity, jamais.
	 */
	@GameTest(maxTicks = 40)
	public void functionalMeansARealBlockEntity(GameTestHelper helper) {
		int blocks = 0;
		int states = 0;
		for (Block block : BuiltInRegistries.BLOCK) {
			if (!(block instanceof SEEntityBlock entityBlock)) {
				helper.assertFalse(SEEntityBlock.isFunctional(block.defaultBlockState()), "bloc sans famille : " + block);
				continue;
			}
			blocks++;
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				states++;
				boolean real = entityBlock.newBlockEntity(BlockPos.ZERO, state) != null;
				if (SEEntityBlock.isFunctional(state) != real) {
					throw helper.assertionException("fonctionnel " + !real + ", block entity " + real + " : " + state);
				}
			}
			if (block instanceof FootprintEntityBlock) {
				BlockState main = Footprints.mainState(block, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE);
				int functional = 0;
				for (int part = 0; part < Footprints.footprint(block).parts(); part++) {
					functional += SEEntityBlock.isFunctional(((FootprintBlock) block).cellState(main, part)) ? 1 : 0;
				}
				helper.assertValueEqual(functional, block == ModBlocks.LANDING_GEAR_1X3X2 ? 0 : 1, name(block) + " : cases fonctionnelles");
			}
		}
		helper.assertTrue(blocks > 50 && states > 10_000, "états parcourus : " + blocks + " blocs, " + states + " états");
		helper.succeed();
	}
}
