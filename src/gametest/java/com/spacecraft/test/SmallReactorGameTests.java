package com.spacecraft.test;

import com.spacecraft.combat.BlastJobs;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Petit réacteur (fiche 06, REFONTE_BLOCS_PLAN D3) : bloc à empreinte de 2×2×2 à 24 orientations, deux ports (dos de (0,0,1), flanc
 * est de (1,0,0) ; jamais la façade), état visible {@code active} (cœur allumé) = en service et alimenté, recopié sur ses huit cases.
 * Pose à l'outil et par l'objet ; bras de tube exacts dans trois orientations dont une basculée (les deux réacteurs) ; uranium tiré
 * par un port et jamais par la façade ; « en marche » indépendant de la demande, éteint à l'arrêt, sans uranium, sous le seuil
 * critique ; bascule sans recalcul de lumière ; conservation (meulage : liste une fois, uranium à l'unité ; aller-retour tourné à
 * bord) ; terminal ; battement de la recopie (palier partiel, épuisement par combustion réelle) ; entonnoirs qui alimentent par
 * n'importe quelle case sans jamais vider ({@code WorldlyContainerHolder}) ; état visible à bord sans reconstruction de grille.
 * Production, combustion et sauvegarde à bord restent couvertes par {@code ReactorGameTests} (petit réacteur alimenté par son port
 * est), comme la casse et le grand réacteur.
 */
public class SmallReactorGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	/** Délai de recopie au tick suivant une demande, avec marge. */
	private static final int NEXT_TICK = 2;
	/** Les deux réacteurs (même classe {@link ReactorBlock}). */
	static final Block[] REACTORS = {ModBlocks.SMALL_REACTOR, ModBlocks.LARGE_REACTOR};

	static ReactorBlock block() {
		return (ReactorBlock) ModBlocks.SMALL_REACTOR;
	}

	static ItemStack uranium(int count) {
		return new ItemStack(ModItems.refined(OreType.URANIUM), count);
	}

	/** Cœur allumé, lu sur la case principale (case visuelle du petit réacteur). */
	private static boolean active(GameTestHelper helper, BlockPos pos) {
		return helper.getBlockState(pos).getValue(ReactorBlock.ACTIVE);
	}

	/**
	 * Toutes les cases du réacteur {@code block} de case principale {@code main} sont là ; ses cases visuelles montrent
	 * {@code expected}, les autres le repos (éteint : {@code writeCells} les y ramène).
	 */
	static void assertActive(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, boolean expected, String what) {
		MultiCellSpec spec = Footprints.block(block).spec();
		List<BlockPos> cells = Footprints.cells(block, main, orientation);
		for (int part = 0; part < cells.size(); part++) {
			BlockState state = helper.getBlockState(cells.get(part));
			helper.assertTrue(Footprints.block(block).isCell(state, orientation, part), what + " : case " + part + " en "
				+ cells.get(part).toShortString() + " = " + state);
			boolean wanted = expected && spec.visualCell(part);
			helper.assertValueEqual(state.getValue(ReactorBlock.ACTIVE), wanted, what + " : cœur de la case " + part + " en "
				+ cells.get(part).toShortString());
		}
	}

	/** Ports dessinés d'un réacteur : (case du modèle, face du modèle), D3 et D4. */
	static List<Object[]> ports(Block block) {
		return block == ModBlocks.SMALL_REACTOR
			? List.of(new Object[] {0, 0, 1, Direction.SOUTH}, new Object[] {1, 0, 0, Direction.EAST})
			: List.of(new Object[] {1, 0, 2, Direction.SOUTH}, new Object[] {2, 0, 1, Direction.EAST});
	}

	/** Case voisine du port {@code port} ({@link #ports}) d'un réacteur posé. */
	static BlockPos portOutside(Block block, BlockPos main, ShapeOrientation orientation, Object[] port) {
		return Footprints.outside(block, main, orientation, (int) port[0], (int) port[1], (int) port[2], (Direction) port[3]);
	}

	static void floor(GameTestHelper helper) {
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
	}

	static void useOn(ServerPlayer player, BlockPos absolute, Direction face) {
		Vec3 hit = Vec3.atCenterOf(absolute).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, absolute, false)));
	}

	static AABB zone(GameTestHelper helper) {
		return new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(7, 7, 7)))).inflate(3.0);
	}

	// --- Pose ---------------------------------------------------------------------------------------------

	/**
	 * Outil, survie : joueur au sud qui regarde le nord, le réacteur se pose debout, façade vers lui ({@code SOUTH_UP}), en squelette,
	 * pour une unité, au repos (cœur éteint), ses huit cases posées ; en créatif, les 24 orientations imposées ; l'objet de bloc le pose
	 * complet.
	 */
	@GameTest(maxTicks = 40)
	public void toolPlacesAllTwentyFourOrientations(GameTestHelper helper) {
		floor(helper);
		helper.assertTrue(block().partProperty() != null && block().partProperty().getPossibleValues().size() == 8, "huit cases");
		helper.assertTrue(!block().defaultBlockState().getValue(ReactorBlock.ACTIVE), "repos : cœur éteint");
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 6));
		try {
			player.setYRot(180.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block()), ConstructionSelectPayload.AUTO);
			Item first = ConstructionDefinitions.get(block()).unit(0);
			ConstructionTests.give(player, first, 1);
			BlockPos clicked = new BlockPos(3, 0, 3);
			BlockPos pos = clicked.above();
			useOn(player, helper.absolutePos(clicked), Direction.UP);
			BlockState placed = helper.getBlockState(pos);
			helper.assertTrue(placed.is(block()) && FootprintBlock.orientation(placed) == ShapeOrientation.SOUTH_UP, "pose automatique : " + placed);
			helper.assertValueEqual(BuildStage.of(placed), BuildStage.FRAME, "palier posé");
			BlockPos main = block().mainCell(placed, pos);
			Footprints.assertWhole(helper, block(), main, ShapeOrientation.SOUTH_UP, BuildStage.FRAME);
			helper.assertValueEqual(ConstructionTests.count(player, first), 0, "une unité");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main)) != null, "entrée de construction");
			player.setGameMode(GameType.CREATIVE);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				helper.setBlock(pos, Blocks.AIR);
				helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block()),
					ConstructionSelectPayload.AUTO, (byte) orientation.ordinal()), "orientation refusée : " + orientation);
				useOn(player, helper.absolutePos(clicked), Direction.UP);
				BlockState imposed = helper.getBlockState(pos);
				helper.assertTrue(imposed.is(block()) && FootprintBlock.orientation(imposed) == orientation, orientation + " : " + imposed);
				Footprints.assertWhole(helper, block(), block().mainCell(imposed, pos), orientation, BuildStage.of(imposed));
			}
			helper.setBlock(pos, Blocks.AIR);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block().asItem()));
			useOn(player, helper.absolutePos(clicked), Direction.UP);
			BlockState item = helper.getBlockState(pos);
			helper.assertTrue(item.is(block()) && FootprintBlock.orientation(item) == ShapeOrientation.SOUTH_UP, "objet de bloc : " + item);
			helper.assertValueEqual(BuildStage.of(item), BuildStage.COMPLETE, "palier de l'objet de bloc");
			Footprints.assertWhole(helper, block(), block().mainCell(item, pos), ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE);
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Ports ----------------------------------------------------------------------------------------------

	/**
	 * Ports dessinés seulement, pour les deux réacteurs : un tube contre chaque face extérieure de chaque case (24 pour le petit, 54
	 * pour le grand), dans trois orientations dont une basculée ; exactement deux bras, vers les deux ports (dos et flanc est du bas).
	 */
	@GameTest(maxTicks = 40)
	public void onlyTheDrawnPortsConnect(GameTestHelper helper) {
		BlockPos main = new BlockPos(3, 3, 3);
		for (Block reactor : REACTORS) {
			ReactorBlock block = (ReactorBlock) reactor;
			for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.UP_SOUTH}) {
				Footprints.place(helper, block, main, orientation);
				List<BlockPos> cells = Footprints.cells(block, main, orientation);
				Set<BlockPos> ports = new HashSet<>();
				for (Object[] port : ports(block)) {
					ports.add(portOutside(block, main, orientation, port));
				}
				List<BlockPos> tubes = new ArrayList<>();
				for (BlockPos cell : cells) {
					for (Direction side : Direction.values()) {
						if (!cells.contains(cell.relative(side))) {
							helper.setBlock(cell.relative(side), ModBlocks.CONVEYOR_TUBE);
							tubes.add(cell.relative(side));
						}
					}
				}
				int arms = 0;
				for (BlockPos cell : cells) {
					for (Direction side : Direction.values()) {
						BlockPos outside = cell.relative(side);
						if (cells.contains(outside)) {
							continue;
						}
						boolean port = ports.contains(outside);
						boolean arm = helper.getBlockState(outside).getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(side.getOpposite()));
						helper.assertValueEqual(arm, port, reactor + " " + orientation + " : bras du tube en " + outside.toShortString());
						helper.assertValueEqual(block.connectsConveyor(helper.getBlockState(cell), side), port,
							reactor + " " + orientation + " : port sur " + side + " de la case " + cell.toShortString());
						arms += arm ? 1 : 0;
					}
				}
				helper.assertValueEqual(arms, 2, reactor + " " + orientation + " : bras vers les ports");
				for (BlockPos tube : tubes) {
					helper.setBlock(tube, Blocks.AIR);
				}
				helper.setBlock(main, Blocks.AIR);
			}
		}
		helper.succeed();
	}

	/**
	 * Uranium tiré par les ports seulement : un cargo et un tube devant la façade (réacteur face au nord) ne donnent rien ; déplacés au
	 * port du dos, l'uranium passe dans le réacteur.
	 */
	@GameTest(maxTicks = 200)
	public void uraniumComesThroughAPortNeverTheFront(GameTestHelper helper) {
		BlockPos reactor = new BlockPos(3, 1, 3);
		Footprints.place(helper, block(), reactor, ShapeOrientation.NORTH_UP);
		helper.setBlock(reactor.north(), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(reactor.north(2), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(reactor.north(2), CargoContainerBlockEntity.class).setItem(0, uranium(4));
		ReactorBlockEntity entity = helper.getBlockEntity(reactor, ReactorBlockEntity.class);
		BlockPos back = portOutside(block(), reactor, ShapeOrientation.NORTH_UP, ports(block()).get(0));
		helper.startSequence()
			.thenExecuteAfter(60, () -> {
				helper.assertValueEqual(entity.ingots(), 0, "uranium tiré par la façade");
				helper.setBlock(reactor.north(), Blocks.AIR);
				helper.setBlock(reactor.north(2), Blocks.AIR);
				helper.setBlock(back, ModBlocks.CONVEYOR_TUBE);
				helper.setBlock(back.south(), ModBlocks.SMALL_CARGO_CONTAINER);
				helper.getBlockEntity(back.south(), CargoContainerBlockEntity.class).setItem(0, uranium(4));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(entity.ingots(), 4, "uranium du cargo du dos"))
			.thenSucceed();
	}

	// --- État visible : en marche ------------------------------------------------------------------------------

	/**
	 * « En marche » (cœur allumé, sur les huit cases) = en service et alimenté, sans demande : un réacteur seul avec de l'uranium
	 * s'allume au tick suivant (il ne produit rien, faute de consommateur) ; coupé, il s'éteint ; remis en marche, il se rallume ; vidé
	 * de son uranium (aucun lingot entamé), il s'éteint. Orientation et palier inchangés.
	 */
	@GameTest(maxTicks = 60)
	public void activeMeansWorkingAndFuelledNotProducing(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 2, 2);
		ShapeOrientation orientation = ShapeOrientation.UP_SOUTH;
		Footprints.place(helper, block(), pos, orientation);
		ReactorBlockEntity reactor = helper.getBlockEntity(pos, ReactorBlockEntity.class);
		helper.startSequence()
			.thenExecuteAfter(NEXT_TICK, () -> {
				assertActive(helper, block(), pos, orientation, false, "sans uranium : éteint");
				reactor.setItem(0, uranium(2));
			})
			.thenExecuteAfter(NEXT_TICK, () -> {
				assertActive(helper, block(), pos, orientation, true, "alimenté et en service : allumé");
				helper.assertValueEqual(reactor.output(), 0.0, "aucun consommateur : il ne produit rien");
				reactor.setEnabled(false);
			})
			.thenExecuteAfter(NEXT_TICK, () -> {
				assertActive(helper, block(), pos, orientation, false, "coupé : éteint");
				reactor.setEnabled(true);
			})
			.thenExecuteAfter(NEXT_TICK, () -> {
				assertActive(helper, block(), pos, orientation, true, "remis en marche : allumé");
				reactor.removeItem(0, 2);
				reactor.setFuelMWh(0.0);
			})
			.thenExecuteAfter(NEXT_TICK, () -> {
				assertActive(helper, block(), pos, orientation, false, "sans uranium ni lingot entamé : éteint");
				Footprints.assertWhole(helper, block(), pos, orientation, BuildStage.COMPLETE);
			})
			.thenSucceed();
	}

	/**
	 * Battement de la recopie (aucune demande) : un réacteur allumé dont la case principale passe au palier partiel par un simple
	 * changement d'état s'éteint, sur toutes ses cases, en 11 ticks au plus (seuil critique relu, battement de 10 ticks).
	 */
	@GameTest(maxTicks = 60)
	public void heartbeatTurnsAPartialReactorOff(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 2, 2);
		Footprints.place(helper, block(), pos, ShapeOrientation.NORTH_UP);
		helper.getBlockEntity(pos, ReactorBlockEntity.class).setItem(0, uranium(2));
		long[] demoted = new long[1];
		helper.startSequence()
			.thenExecuteAfter(NEXT_TICK, () -> {
				assertActive(helper, block(), pos, ShapeOrientation.NORTH_UP, true, "allumé avant");
				helper.setBlock(pos, helper.getBlockState(pos).setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
				demoted[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> assertActive(helper, block(), pos, ShapeOrientation.NORTH_UP, false, "toujours allumé au palier partiel"))
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - demoted[0];
				helper.assertTrue(elapsed <= 11, "éteint après " + elapsed + " ticks (battement de 10)");
			})
			.thenSucceed();
	}

	/**
	 * Épuisement par combustion réelle : un réacteur sans lingot, avec un lingot entamé presque vide, alimente une batterie vide ; le
	 * lingot brûle jusqu'à zéro et le cœur s'éteint en 11 ticks au plus (aucun changement d'inventaire : c'est le battement).
	 */
	@GameTest(maxTicks = 200)
	public void burningTheLastFuelTurnsTheCoreOff(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		Footprints.place(helper, block(), pos, ShapeOrientation.NORTH_UP);
		helper.setBlock(pos.west(), ModBlocks.BATTERY);
		ReactorBlockEntity reactor = helper.getBlockEntity(pos, ReactorBlockEntity.class);
		reactor.setFuelMWh(5.0e-5);
		long[] empty = new long[1];
		helper.startSequence()
			.thenExecuteAfter(NEXT_TICK, () -> assertActive(helper, block(), pos, ShapeOrientation.NORTH_UP, true, "lingot entamé : allumé"))
			.thenWaitUntil(() -> {
				helper.assertTrue(reactor.fuelMWh() <= 0.0 && reactor.ingots() == 0, "lingot entamé pas encore brûlé : " + reactor.fuelMWh());
				empty[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(!active(helper, pos), "toujours allumé, combustible épuisé"))
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - empty[0];
				helper.assertTrue(elapsed <= 11, "éteint après " + elapsed + " ticks (battement de 10)");
				assertActive(helper, block(), pos, ShapeOrientation.NORTH_UP, false, "combustible épuisé");
				helper.assertTrue(helper.getBlockEntity(pos.west(), com.spacecraft.content.blockentity.BatteryBlockEntity.class).stored() > 0.0,
					"la batterie a reçu l'énergie du lingot");
			})
			.thenSucceed();
	}

	/**
	 * Entonnoirs contre des cases secondaires (jamais la case principale) : celui du dessus et celui d'un flanc déposent leur uranium
	 * dans le réacteur ({@code WorldlyContainerHolder}) ; celui du dessous n'en reprend rien (le réacteur refuse l'extraction, comme le
	 * réseau de convoyeurs).
	 */
	@GameTest(maxTicks = 80)
	public void hoppersFeedButNeverDrainTheReactor(GameTestHelper helper) {
		hoppersFeedButNeverDrain(helper, block(), new BlockPos(2, 2, 2), new int[] {1, 1, 1}, new int[] {0, 1, 1}, new int[] {1, 0, 1});
	}

	/**
	 * Réacteur {@code block} posé {@code NORTH_UP} en {@code main} : entonnoir au-dessus de la case {@code top}, entonnoir tourné vers
	 * le flanc ouest de la case {@code side}, entonnoir sous la case {@code bottom} (cases du modèle, aucune n'est la case
	 * principale) ; 3 lingots dans le réacteur, 2 dans chacun des deux premiers entonnoirs : 7 dans le réacteur, rien dans le dernier.
	 */
	static void hoppersFeedButNeverDrain(GameTestHelper helper, Block block, BlockPos main, int[] top, int[] side, int[] bottom) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		Footprints.place(helper, block, main, orientation);
		BlockPos above = Footprints.outside(block, main, orientation, top[0], top[1], top[2], Direction.UP);
		BlockPos flank = Footprints.outside(block, main, orientation, side[0], side[1], side[2], Direction.WEST);
		BlockPos below = Footprints.outside(block, main, orientation, bottom[0], bottom[1], bottom[2], Direction.DOWN);
		for (int[] cell : new int[][] {top, side, bottom}) {
			helper.assertTrue(!Footprints.cell(block, main, orientation, cell[0], cell[1], cell[2]).equals(main), "entonnoir contre la case principale");
		}
		helper.setBlock(above, Blocks.HOPPER);
		helper.setBlock(flank, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.EAST));
		helper.setBlock(below, Blocks.HOPPER);
		ReactorBlockEntity reactor = helper.getBlockEntity(main, ReactorBlockEntity.class);
		reactor.setItem(0, uranium(3));
		helper.getBlockEntity(above, HopperBlockEntity.class).setItem(0, uranium(2));
		helper.getBlockEntity(flank, HopperBlockEntity.class).setItem(0, uranium(2));
		helper.runAfterDelay(60, () -> {
			helper.assertValueEqual(reactor.ingots(), 7, block + " : uranium déposé par les entonnoirs du dessus et du flanc, rien de repris");
			helper.assertTrue(helper.getBlockEntity(above, HopperBlockEntity.class).isEmpty(), block + " : entonnoir du dessus pas vidé");
			helper.assertTrue(helper.getBlockEntity(flank, HopperBlockEntity.class).isEmpty(), block + " : entonnoir du flanc pas vidé");
			helper.assertTrue(helper.getBlockEntity(below, HopperBlockEntity.class).isEmpty(), block + " : l'entonnoir du dessous a vidé le réacteur");
			helper.succeed();
		});
	}

	/**
	 * À bord : coupure du réacteur (cœur éteint) et changement de jauge d'une batterie ne reconstruisent pas la grille du vaisseau
	 * (faces reliées égales : {@code ConveyorConnectable#keepsConnections}) ; un tube posé contre un port la reconstruit toujours.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void visibleStatesOnBoardDoNotRebuildTheGrid(GameTestHelper helper) {
		for (int x = 1; x <= 4; x++) {
			helper.setBlock(new BlockPos(x, 2, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		BlockPos reactorPos = new BlockPos(2, 3, 2);
		BlockPos batteryPos = new BlockPos(1, 3, 2);
		Footprints.place(helper, block(), reactorPos, ShapeOrientation.NORTH_UP);
		// Tube au port est dès l'assemblage ; le port du dos reste libre pour la fin.
		helper.setBlock(portOutside(block(), reactorPos, ShapeOrientation.NORTH_UP, ports(block()).get(1)), ModBlocks.CONVEYOR_TUBE);
		BlockPos back = portOutside(block(), reactorPos, ShapeOrientation.NORTH_UP, ports(block()).get(0));
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		helper.getBlockEntity(reactorPos, ReactorBlockEntity.class).setItem(0, uranium(2));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 2, 2)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos reactorLocal = PressureTests.local(helper, ship, reactorPos);
		BlockPos batteryLocal = PressureTests.local(helper, ship, batteryPos);
		List<BlockPos> cellsLocal = Footprints.cells(block(), reactorPos, ShapeOrientation.NORTH_UP).stream()
			.map(cell -> PressureTests.local(helper, ship, cell)).toList();
		long[] before = new long[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				for (BlockPos cell : cellsLocal) {
					helper.assertTrue(ship.getStorage().getBlockState(cell).getValue(ReactorBlock.ACTIVE), "réacteur allumé à bord en " + cell.toShortString());
				}
				before[0] = ship.blockEntityHost().gridRebuilds();
				((ReactorBlockEntity) ship.blockEntityHost().get(reactorLocal)).setEnabled(false);
				com.spacecraft.content.blockentity.BatteryBlockEntity battery =
					(com.spacecraft.content.blockentity.BatteryBlockEntity) ship.blockEntityHost().get(batteryLocal);
				battery.setEnabled(false);
				battery.setStored(battery.capacity());
			})
			.thenExecuteAfter(3, () -> {
				for (BlockPos cell : cellsLocal) {
					helper.assertTrue(!ship.getStorage().getBlockState(cell).getValue(ReactorBlock.ACTIVE), "réacteur éteint à bord en " + cell.toShortString());
				}
				helper.assertValueEqual(ship.getStorage().getBlockState(batteryLocal).getValue(com.spacecraft.content.block.power.BatteryBlock.CHARGE), 3,
					"jauge pleine à bord");
				helper.assertValueEqual(ship.blockEntityHost().gridRebuilds(), before[0], "grille reconstruite par un état visible");
				ship.setBlockState(PressureTests.local(helper, ship, back), ModBlocks.CONVEYOR_TUBE.defaultBlockState());
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ship.blockEntityHost().gridRebuilds() > before[0], "un tube posé contre un port doit reconstruire la grille");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Paliers : endommagé (encore fonctionnel), le réacteur alimenté reste allumé ; partiel (sous le seuil critique), il est éteint
	 * malgré son uranium (le modèle partiel montre aussi le repos).
	 */
	@GameTest(maxTicks = 40)
	public void partialReactorIsDarkDamagedOneStillLit(GameTestHelper helper) {
		BlockPos damaged = new BlockPos(2, 2, 2);
		BlockPos partial = new BlockPos(5, 2, 2);
		Footprints.place(helper, block(), damaged, ShapeOrientation.WEST_UP, BuildStage.DAMAGED);
		Footprints.place(helper, block(), partial, ShapeOrientation.EAST_UP, BuildStage.PARTIAL);
		helper.getBlockEntity(damaged, ReactorBlockEntity.class).setItem(0, uranium(1));
		helper.getBlockEntity(partial, ReactorBlockEntity.class).setItem(0, uranium(1));
		helper.runAfterDelay(12, () -> {
			assertActive(helper, block(), damaged, ShapeOrientation.WEST_UP, true, "endommagé et alimenté : allumé");
			assertActive(helper, block(), partial, ShapeOrientation.EAST_UP, false, "partiel : éteint malgré l'uranium");
			Footprints.assertWhole(helper, block(), partial, ShapeOrientation.EAST_UP, BuildStage.PARTIAL);
			helper.succeed();
		});
	}

	/**
	 * L'émission 15 du cœur est celle du rendu (élément émissif du modèle), pas une lumière de bloc : pour chaque réacteur et chaque
	 * case, les deux états ont la même émission (nulle), la même atténuation et pas d'occlusion par la forme, donc une bascule ne
	 * déclenche aucun recalcul de lumière ({@code LightEngine#hasDifferentLightProperties}, la garde de {@code LevelChunk#setBlockState}).
	 */
	@GameTest
	public void switchingTheCoreNeverRecomputesLight(GameTestHelper helper) {
		for (Block reactor : REACTORS) {
			ReactorBlock block = (ReactorBlock) reactor;
			for (BuildStage stage : BuildStage.values()) {
				BlockState main = block.mainState(ShapeOrientation.NORTH_UP).setValue(BuildStage.PROPERTY, stage);
				for (int part = 0; part < block.spec().parts(); part++) {
					BlockState off = block.cellState(main, part);
					BlockState on = off.setValue(ReactorBlock.ACTIVE, true);
					helper.assertTrue(!LightEngine.hasDifferentLightProperties(off, on), reactor + " " + stage + ", case " + part
						+ " : la bascule change les propriétés de lumière");
					helper.assertValueEqual(on.getLightEmission(), 0, reactor + " " + stage + " : lumière de bloc du cœur allumé");
				}
			}
		}
		helper.succeed();
	}

	// --- Conservation -------------------------------------------------------------------------------------

	/**
	 * Lot par défaut : explosions des réacteurs coupées (valeur du harnais, {@code SpaceCraftTestMod}). Un réacteur chargé et allumé
	 * meulé exploserait sinon ({@code CrashBlasts#reactorArmed}) et son uranium serait perdu : la conservation ne se mesure que sans
	 * elles (revue du build de la 0.3.0 : règle laissée vraie par le lot {@code autopilot_target}).
	 */
	static void assertNoReactorExplosions(GameTestHelper helper) {
		helper.assertTrue(!helper.getLevel().getGameRules().get(BlastJobs.REACTOR_EXPLOSIONS),
			"règle spacecraft:reactor_explosions restée vraie après un lot précédent");
	}

	/**
	 * Meulage (survie) d'un réacteur chargé : ses huit cases partent, la liste est rendue une fois, l'uranium retrouvé à l'unité, aucun
	 * objet de réacteur.
	 */
	@GameTest(maxTicks = 40)
	public void grindingReturnsTheListOnceAndTheUranium(GameTestHelper helper) {
		assertNoReactorExplosions(helper);
		BlockPos pos = new BlockPos(3, 1, 3);
		Footprints.place(helper, block(), pos, ShapeOrientation.WEST_UP);
		ReactorBlockEntity reactor = helper.getBlockEntity(pos, ReactorBlockEntity.class);
		reactor.setItem(0, uranium(7));
		reactor.setItem(2, uranium(3));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			GridContext context = ConstructionTests.context(helper, pos);
			ConstructionTests.grind(context, helper.absolutePos(pos), new PlayerComponentSource(player), player, 20_000);
			for (BlockPos cell : Footprints.cells(block(), pos, ShapeOrientation.WEST_UP)) {
				helper.assertTrue(helper.getBlockState(cell).isAir(), "réacteur meulé : case restée en " + cell.toShortString());
			}
			for (Map.Entry<Item, Integer> entry : ConstructionTests.listOf(block()).entrySet()) {
				int returned = ConstructionTests.count(player, entry.getKey()) + TopologyTests.droppedItems(helper, zone(helper), entry.getKey());
				helper.assertValueEqual(returned, entry.getValue(), "rendu une fois : " + entry.getKey());
			}
			Item ingot = ModItems.refined(OreType.URANIUM);
			helper.assertValueEqual(ConstructionTests.count(player, ingot) + TopologyTests.droppedItems(helper, zone(helper), ingot), 10,
				"uranium retrouvé à l'unité");
			helper.assertValueEqual(ConstructionTests.count(player, block().asItem()) + TopologyTests.droppedItems(helper, zone(helper), block().asItem()),
				0, "objet du réacteur");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * À bord, puis désassemblage tourné (lacet et basculement) : huit cases à l'orientation composée, uranium et lingot entamé gardés,
	 * cœur rallumé sur toutes les cases (block entity relue : demande de recopie) ; rien au sol.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void turnedShipRoundTripKeepsTheFuel(GameTestHelper helper) {
		for (int x = 2; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 3, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos pos = new BlockPos(3, 4, 3);
		Footprints.place(helper, block(), pos, ShapeOrientation.NORTH_UP);
		ReactorBlockEntity placed = helper.getBlockEntity(pos, ReactorBlockEntity.class);
		placed.setItem(1, uranium(5));
		placed.setFuelMWh(0.25);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 3, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		Quaterniond turn = new Quaterniond().rotationY(-Math.PI / 2.0).rotateZ(Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), turn);
		AxisRotation rotation = AxisRotation.nearest(turn);
		ShapeOrientation composed = ShapeOrientation.NORTH_UP.then(rotation);
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
		BlockPos found = null;
		int cells = 0;
		for (BlockPos candidate : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(candidate);
			if (state.is(block())) {
				cells++;
				helper.assertValueEqual(FootprintBlock.orientation(state), composed, "orientation composée en " + candidate.toShortString());
				if (block().isMain(state)) {
					found = candidate.immutable();
				}
			}
		}
		helper.assertValueEqual(cells, 8, "cases du réacteur après le désassemblage");
		helper.assertTrue(found != null, "case principale absente après le désassemblage");
		BlockPos at = found;
		ReactorBlockEntity reactor = helper.getBlockEntity(at, ReactorBlockEntity.class);
		helper.assertValueEqual(reactor.ingots(), 5, "uranium gardé");
		helper.assertTrue(reactor.fuelMWh() > 0.0 && reactor.fuelMWh() <= 0.25, "lingot entamé gardé : " + reactor.fuelMWh());
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, zone(helper))) {
			helper.assertTrue(false, "objet au sol après le désassemblage : " + item.getItem());
		}
		helper.runAfterDelay(NEXT_TICK, () -> {
			assertActive(helper, block(), at, composed, true, "cœur rallumé après le désassemblage");
			helper.succeed();
		});
	}

	// --- Terminal ------------------------------------------------------------------------------------------

	/** Terminal ouvert sur le réacteur : il le liste (marche/arrêt, fonctionnel) et le coupe ; coupé, le cœur s'éteint. */
	@GameTest(maxTicks = 40)
	public void terminalListsAndSwitchesTheReactor(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		Footprints.place(helper, block(), pos, ShapeOrientation.EAST_UP);
		ReactorBlockEntity reactor = helper.getBlockEntity(pos, ReactorBlockEntity.class);
		reactor.setItem(0, uranium(1));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), "rea-" + UUID.randomUUID().toString().substring(0, 6));
		helper.runAfterDelay(NEXT_TICK, () -> {
			try {
				assertActive(helper, block(), pos, ShapeOrientation.EAST_UP, true, "allumé avant la coupure");
				RateLimits.forget(player);
				BlockPos absolute = helper.absolutePos(pos);
				helper.assertTrue(TerminalService.open(player, new ToolTarget.World(absolute, Direction.UP, Vec3.atCenterOf(absolute))), "terminal ouvert");
				helper.assertTrue(player.containerMenu instanceof GridTerminalMenu, "menu du terminal");
				GridTerminalMenu menu = (GridTerminalMenu) player.containerMenu;
				ConstructView.Snapshot snapshot = ConstructView.snapshot(menu.source(), null,
					new TargetRights(new Agent.PlayerAgent(player), helper.getLevel()));
				TerminalEntry entry = snapshot.entries().stream().filter(e -> e.blockId() == reactor.blockId()).findFirst().orElse(null);
				helper.assertTrue(entry != null && entry.block() == ModBlocks.SMALL_REACTOR, "réacteur listé : " + entry);
				helper.assertTrue(entry.has(TerminalEntry.ON_OFF) && entry.has(TerminalEntry.FUNCTIONAL), "marche/arrêt, fonctionnel : " + entry);
				helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(player.containerMenu.containerId, reactor.blockId(),
					TerminalEditPayload.TOGGLE, "")), TerminalService.Outcome.CHANGED, "coupure par le terminal");
				helper.assertTrue(!reactor.isEnabled() && reactor.availableOutput() == 0.0, "coupé : aucune sortie");
				player.closeContainer();
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.runAfterDelay(NEXT_TICK, () -> {
				assertActive(helper, block(), pos, ShapeOrientation.EAST_UP, false, "coupé par le terminal : éteint");
				helper.succeed();
			});
		});
	}
}
