package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Réacteurs (P6B_DESIGN §5, étape 10 ; REFONTE_BLOCS_PLAN D3 et D4 : petit 2×2×2, grand 3×3×3) : uranium tiré par les convoyeurs,
 * combustion, casse, à bord et sauvegarde ; empreinte du grand (case principale (1,0,1), case centrale vide, ceinture visuelle),
 * entonnoirs contre n'importe quelle case du grand, uranium tiré par son port est ; grand réacteur cassé ou meulé par une case de
 * coin (uranium et liste rendus une fois), aller-retour tourné à bord avec sa case intérieure, pose par l'objet (case principale
 * (1,0,1) sur la case visée).
 */
public class ReactorGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	private static ItemStack uranium(int count) {
		return new ItemStack(ModItems.refined(OreType.URANIUM), count);
	}

	/**
	 * Cargo d'uranium — tube — port est du petit réacteur (2×2×2, {@code north_up}), avec une batterie vide et un générateur de gravité
	 * sur la grille : le réacteur tire l'uranium du cargo, alimente le générateur et recharge la batterie avec le surplus, et brûle son
	 * lingot.
	 */
	@GameTest(maxTicks = 200)
	public void reactorPullsUraniumAndPowersItsGrid(GameTestHelper helper) {
		// Réacteur de (1, 1, 1) à (2, 2, 2) ; port est de la case (1,0,0) : tube en (3, 1, 1), cargo en (4, 1, 1).
		BlockPos cargo = new BlockPos(4, 1, 1);
		BlockPos reactor = new BlockPos(1, 1, 1);
		BlockPos battery = new BlockPos(1, 1, 3);
		BlockPos generator = new BlockPos(1, 3, 1);
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(new BlockPos(3, 1, 1), ModBlocks.CONVEYOR_TUBE);
		Footprints.place(helper, ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.setBlock(generator, ModBlocks.GRAVITY_GENERATOR);
		helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).setItem(0, uranium(4));
		helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).setItem(1, new ItemStack(Items.IRON_INGOT, 8));
		helper.succeedWhen(() -> {
			ReactorBlockEntity entity = helper.getBlockEntity(reactor, ReactorBlockEntity.class);
			CargoContainerBlockEntity container = helper.getBlockEntity(cargo, CargoContainerBlockEntity.class);
			helper.assertTrue(container.getItem(0).isEmpty(), "uranium resté dans le cargo : " + container.getItem(0));
			helper.assertValueEqual(container.getItem(1).getCount(), 8, "le fer ne doit pas être tiré");
			helper.assertTrue(entity.ingots() == 3 && entity.fuelMWh() < BlockDefinitions.URANIUM_INGOT_MWH, "un lingot entamé : "
				+ entity.ingots() + " lingots, " + entity.fuelMWh() + " MWh");
			helper.assertTrue(entity.output() > 0.0, "sortie nulle");
			helper.assertTrue(helper.getBlockEntity(battery, BatteryBlockEntity.class).stored() > 0.0, "batterie non rechargée par le surplus");
			helper.assertTrue(helper.getBlockEntity(generator, GravityGeneratorBlockEntity.class).isActive(), "générateur non alimenté");
			StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(reactor));
			PowerReport report = grid.power().lastReport();
			helper.assertTrue(report.fuelUsed() > 0.0, "aucune énergie de carburant utilisée");
			SpaceCraft.LOGGER.info("[ReactorTest] sortie {} MW, {} lingots, lingot entamé {} MWh", String.format(Locale.ROOT, "%.3f", entity.output()),
				entity.ingots(), String.format(Locale.ROOT, "%.6f", entity.fuelMWh()));
		});
	}

	/**
	 * Réacteur cassé (explosion, commande) par sa case principale, le grand (3×3×3) comme le petit (2×2×2) : toutes ses cases partent,
	 * ses lingots sont répandus, exactement, et le bloc ne lâche rien d'autre.
	 */
	@GameTest
	public void brokenReactorSpillsItsUranium(GameTestHelper helper) {
		BlockPos large = new BlockPos(1, 1, 2);
		BlockPos small = new BlockPos(5, 1, 2);
		Footprints.place(helper, ModBlocks.LARGE_REACTOR, large, ShapeOrientation.NORTH_UP);
		Footprints.place(helper, ModBlocks.SMALL_REACTOR, small, ShapeOrientation.NORTH_UP);
		ReactorBlockEntity largeEntity = helper.getBlockEntity(large, ReactorBlockEntity.class);
		largeEntity.setItem(0, uranium(5));
		largeEntity.setItem(8, uranium(3));
		largeEntity.setFuelMWh(0.3);
		ReactorBlockEntity smallEntity = helper.getBlockEntity(small, ReactorBlockEntity.class);
		smallEntity.setItem(0, uranium(4));
		smallEntity.setItem(2, uranium(2));
		smallEntity.setFuelMWh(0.2);
		helper.getLevel().destroyBlock(helper.absolutePos(large), true);
		helper.getLevel().destroyBlock(helper.absolutePos(small), true);
		for (BlockPos cell : Footprints.cells(ModBlocks.LARGE_REACTOR, large, ShapeOrientation.NORTH_UP)) {
			helper.assertBlockPresent(Blocks.AIR, cell);
		}
		for (BlockPos cell : Footprints.cells(ModBlocks.SMALL_REACTOR, small, ShapeOrientation.NORTH_UP)) {
			helper.assertBlockPresent(Blocks.AIR, cell);
		}
		helper.runAfterDelay(2, () -> {
			for (BlockPos reactor : new BlockPos[] {large, small}) {
				int uranium = 0;
				int others = 0;
				Vec3 center = Vec3.atCenterOf(helper.absolutePos(reactor));
				for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(center, center).inflate(1.5))) {
					if (item.getItem().is(ModItems.refined(OreType.URANIUM))) {
						uranium += item.getItem().getCount();
					} else {
						others += item.getItem().getCount();
					}
					item.discard();
				}
				helper.assertValueEqual(uranium, reactor == large ? 8 : 6, (reactor == large ? "grand" : "petit") + " : lingots répandus");
				helper.assertValueEqual(others, 0, (reactor == large ? "grand" : "petit") + " : autres objets lâchés");
			}
			helper.succeed();
		});
	}

	/**
	 * Grand réacteur (même block entity) : alimenté et en service, sans aucune demande, il est « en marche » (cœur allumé sur les huit
	 * cases de la ceinture du milieu, les autres cases au repos, case principale comprise) ; coupé, il s'éteint.
	 */
	@GameTest(maxTicks = 40)
	public void largeReactorIsLitWhenReadyAndDarkWhenOff(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		ShapeOrientation orientation = ShapeOrientation.EAST_UP;
		Footprints.place(helper, ModBlocks.LARGE_REACTOR, pos, orientation);
		ReactorBlockEntity reactor = helper.getBlockEntity(pos, ReactorBlockEntity.class);
		reactor.setItem(0, uranium(2));
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				SmallReactorGameTests.assertActive(helper, ModBlocks.LARGE_REACTOR, pos, orientation, true, "grand réacteur prêt : cœur allumé");
				helper.assertTrue(!helper.getBlockState(pos).getValue(ReactorBlock.ACTIVE), "case principale hors des cases visuelles");
				helper.assertValueEqual(reactor.output(), 0.0, "sans demande : aucune production");
				reactor.setEnabled(false);
			})
			.thenExecuteAfter(2, () -> SmallReactorGameTests.assertActive(helper, ModBlocks.LARGE_REACTOR, pos, orientation, false,
				"coupé : cœur éteint"))
			.thenSucceed();
	}

	/**
	 * Empreinte du grand réacteur (D4) : 27 cases, état par défaut = case principale (1,0,1) {@code north_up} (indice 10, celui que
	 * relit un ancien grand réacteur d'une case), case centrale (1,1,1) intérieure (aucune face sur l'enveloppe : modèle vide), cases
	 * visuelles = les huit cases de l'enveloppe en y = 1, toutes laissent passer la lumière, collision pleine ; petit réacteur : 8
	 * cases, toutes visuelles, case principale (0,0,0).
	 */
	@GameTest
	public void reactorFootprintsFollowThePlayerDecisions(GameTestHelper helper) {
		ReactorBlock large = (ReactorBlock) ModBlocks.LARGE_REACTOR;
		Footprint footprint = large.spec().footprint();
		helper.assertValueEqual(footprint.parts(), 27, "grand : cases");
		helper.assertValueEqual(footprint.mainPart(), footprint.part(1, 0, 1), "grand : case principale (1,0,1)");
		helper.assertValueEqual(footprint.mainPart(), 10, "grand : indice de la case principale");
		helper.assertValueEqual(large.defaultBlockState().getValue(large.partProperty()), 10, "grand : part de l'état par défaut");
		helper.assertValueEqual(FootprintBlock.orientation(large.defaultBlockState()), ShapeOrientation.NORTH_UP, "grand : orientation par défaut");
		helper.assertTrue(!large.defaultBlockState().getValue(ReactorBlock.ACTIVE), "grand : repos éteint");
		for (int part = 0; part < footprint.parts(); part++) {
			boolean belt = footprint.y(part) == 1 && part != footprint.part(1, 1, 1);
			helper.assertValueEqual(footprint.interior(part), part == footprint.part(1, 1, 1), "grand : case intérieure " + part);
			helper.assertValueEqual(large.spec().visualCell(part), belt, "grand : case visuelle " + part);
			helper.assertTrue(large.spec().lightPassing(part), "grand : lumière par la case " + part);
			helper.assertTrue(!large.spec().reducedCollision(part), "grand : collision pleine de la case " + part);
		}
		ReactorBlock small = (ReactorBlock) ModBlocks.SMALL_REACTOR;
		helper.assertValueEqual(small.spec().footprint().parts(), 8, "petit : cases");
		helper.assertValueEqual(small.spec().footprint().mainPart(), 0, "petit : case principale (0,0,0)");
		for (int part = 0; part < 8; part++) {
			helper.assertTrue(small.spec().visualCell(part) && small.spec().lightPassing(part), "petit : case " + part);
		}
		helper.succeed();
	}

	/** Entonnoirs contre trois cases secondaires du grand réacteur (dessus, flanc, dessous) : remplissage, jamais de vidage. */
	@GameTest(maxTicks = 80)
	public void hoppersFeedTheLargeReactorFromAnyCell(GameTestHelper helper) {
		SmallReactorGameTests.hoppersFeedButNeverDrain(helper, ModBlocks.LARGE_REACTOR, new BlockPos(3, 2, 3), new int[] {0, 2, 0},
			new int[] {0, 1, 2}, new int[] {2, 0, 2});
	}

	/**
	 * Uranium tiré par le port est du grand réacteur (case (2,0,1)) : cargo et tube contre une autre case du flanc est ((2,0,0)) ne
	 * donnent rien ; déplacés contre le port, l'uranium passe.
	 */
	@GameTest(maxTicks = 200)
	public void largeReactorPullsThroughItsEastPortOnly(GameTestHelper helper) {
		BlockPos main = new BlockPos(2, 1, 3);
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		Footprints.place(helper, ModBlocks.LARGE_REACTOR, main, orientation);
		ReactorBlockEntity reactor = helper.getBlockEntity(main, ReactorBlockEntity.class);
		BlockPos wrong = Footprints.outside(ModBlocks.LARGE_REACTOR, main, orientation, 2, 0, 0, Direction.EAST);
		BlockPos port = Footprints.outside(ModBlocks.LARGE_REACTOR, main, orientation, 2, 0, 1, Direction.EAST);
		helper.setBlock(wrong, ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(wrong.east(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(wrong.east(), CargoContainerBlockEntity.class).setItem(0, uranium(4));
		helper.startSequence()
			.thenExecuteAfter(60, () -> {
				helper.assertValueEqual(reactor.ingots(), 0, "uranium tiré par une face sans port");
				helper.setBlock(wrong, Blocks.AIR);
				helper.setBlock(wrong.east(), Blocks.AIR);
				helper.setBlock(port, ModBlocks.CONVEYOR_TUBE);
				helper.setBlock(port.east(), ModBlocks.SMALL_CARGO_CONTAINER);
				helper.getBlockEntity(port.east(), CargoContainerBlockEntity.class).setItem(0, uranium(4));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(reactor.ingots(), 4, "uranium du cargo du port est"))
			.thenSucceed();
	}

	// --- Grand réacteur : conservation et pose ------------------------------------------------------------------------------

	/** Case de coin du haut du grand réacteur, dans le repère du modèle (ni case principale ni case visuelle). */
	private static final int[] CORNER = {0, 2, 0};

	private static Block large() {
		return ModBlocks.LARGE_REACTOR;
	}

	/** Grand réacteur complet {@code north_up} de case principale {@code main}, chargé de 6 + 3 lingots et d'un lingot entamé. */
	private static ReactorBlockEntity loadedLarge(GameTestHelper helper, BlockPos main) {
		Footprints.place(helper, large(), main, ShapeOrientation.NORTH_UP);
		ReactorBlockEntity reactor = helper.getBlockEntity(main, ReactorBlockEntity.class);
		reactor.setItem(0, uranium(6));
		reactor.setItem(4, uranium(3));
		reactor.setFuelMWh(0.4);
		return reactor;
	}

	private static BlockPos corner(BlockPos main) {
		return Footprints.cell(large(), main, ShapeOrientation.NORTH_UP, CORNER[0], CORNER[1], CORNER[2]);
	}

	/** Objets {@code item} au sol dans la zone du test, ramassés (retirés) ; {@code item} nul : tous les objets autres que l'uranium. */
	private static int pickUp(GameTestHelper helper, Item item) {
		int count = 0;
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, SmallReactorGameTests.zone(helper))) {
			if (item == null ? !entity.getItem().is(ModItems.refined(OreType.URANIUM)) : entity.getItem().is(item)) {
				count += entity.getItem().getCount();
				entity.discard();
			}
		}
		return count;
	}

	/**
	 * Grand réacteur chargé (9 lingots) cassé par sa case de coin (0,2,0) : ses 27 cases partent, les 9 lingots sont répandus une seule
	 * fois (rien de plus deux ticks après), le bloc ne lâche rien d'autre.
	 */
	@GameTest(maxTicks = 40)
	public void largeReactorBrokenByACornerSpillsItsUraniumOnce(GameTestHelper helper) {
		BlockPos main = new BlockPos(3, 1, 3);
		loadedLarge(helper, main);
		BlockPos corner = corner(main);
		helper.assertTrue(!corner.equals(main) && !Footprints.block(large()).spec().visualCell(Footprints.footprint(large())
			.part(CORNER[0], CORNER[1], CORNER[2])), "coin : ni case principale ni case visuelle");
		helper.assertTrue(helper.getLevel().destroyBlock(helper.absolutePos(corner), true), "coin non cassé");
		for (BlockPos cell : Footprints.cells(large(), main, ShapeOrientation.NORTH_UP)) {
			helper.assertBlockPresent(Blocks.AIR, cell);
		}
		int[] spilled = new int[2];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				spilled[0] = pickUp(helper, ModItems.refined(OreType.URANIUM));
				spilled[1] = pickUp(helper, null);
				helper.assertValueEqual(spilled[0], 9, "lingots répandus par la casse d'un coin");
				helper.assertValueEqual(spilled[1], 0, "autres objets lâchés par la casse d'un coin");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(pickUp(helper, ModItems.refined(OreType.URANIUM)), 0, "lingots répandus une seconde fois");
				helper.assertValueEqual(pickUp(helper, null), 0, "objets lâchés une seconde fois");
			})
			.thenSucceed();
	}

	/**
	 * Meulage (survie) du grand réacteur chargé par sa case de coin (0,2,0) : ses 27 cases partent, la liste est rendue une fois,
	 * les 9 lingots retrouvés à l'unité (inventaire et sol), aucun objet de réacteur ; rien de plus deux ticks après.
	 */
	@GameTest(maxTicks = 40)
	public void grindingALargeReactorCornerReturnsTheListAndUraniumOnce(GameTestHelper helper) {
		SmallReactorGameTests.assertNoReactorExplosions(helper);
		BlockPos main = new BlockPos(3, 1, 3);
		loadedLarge(helper, main);
		BlockPos corner = corner(main);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(0, 1, 0));
		Item ingot = ModItems.refined(OreType.URANIUM);
		Map<Item, Integer> list = ConstructionTests.listOf(large());
		Runnable assertReturnedOnce = () -> {
			for (BlockPos cell : Footprints.cells(large(), main, ShapeOrientation.NORTH_UP)) {
				helper.assertTrue(helper.getBlockState(cell).isAir(), "réacteur meulé par un coin : case restée en " + cell.toShortString());
			}
			for (Map.Entry<Item, Integer> entry : list.entrySet()) {
				int returned = ConstructionTests.count(player, entry.getKey())
					+ TopologyTests.droppedItems(helper, SmallReactorGameTests.zone(helper), entry.getKey());
				helper.assertValueEqual(returned, entry.getValue() + (entry.getKey() == ingot ? 9 : 0), "rendu une fois : " + entry.getKey());
			}
			if (!list.containsKey(ingot)) {
				helper.assertValueEqual(ConstructionTests.count(player, ingot) + TopologyTests.droppedItems(helper, SmallReactorGameTests.zone(helper), ingot),
					9, "uranium retrouvé à l'unité");
			}
			helper.assertValueEqual(ConstructionTests.count(player, large().asItem())
				+ TopologyTests.droppedItems(helper, SmallReactorGameTests.zone(helper), large().asItem()), 0, "objet du réacteur");
		};
		try {
			GridContext context = ConstructionTests.context(helper, corner);
			ConstructionTests.grind(context, helper.absolutePos(corner), new PlayerComponentSource(player), player, 20_000);
			assertReturnedOnce.run();
		} catch (RuntimeException | AssertionError failure) {
			ConstructionTests.remove(helper, player);
			throw failure;
		}
		helper.runAfterDelay(2, () -> {
			try {
				assertReturnedOnce.run();
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Grand réacteur à bord puis désassemblé après un quart de tour en lacet : les 27 cases sont assemblées, case intérieure (1,1,1)
	 * comprise, et reposées à l'orientation composée autour de la case principale ; uranium et lingot entamé gardés, ceinture
	 * rallumée (block entity relue), rien au sol.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void largeReactorShipRoundTripKeepsItsInteriorCell(GameTestHelper helper) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 2, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos main = new BlockPos(3, 3, 3);
		Footprints.place(helper, large(), main, ShapeOrientation.NORTH_UP);
		ReactorBlockEntity placed = helper.getBlockEntity(main, ReactorBlockEntity.class);
		placed.setItem(2, uranium(4));
		placed.setFuelMWh(0.25);
		Footprint footprint = Footprints.footprint(large());
		int interior = footprint.part(1, 1, 1);
		helper.assertTrue(footprint.interior(interior), "case (1,1,1) intérieure");
		List<BlockPos> cells = Footprints.cells(large(), main, ShapeOrientation.NORTH_UP);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 2, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		try {
			for (int part = 0; part < cells.size(); part++) {
				BlockState onBoard = ship.getBlockState(PressureTests.local(helper, ship, cells.get(part)));
				helper.assertTrue(Footprints.block(large()).isCell(onBoard, ShapeOrientation.NORTH_UP, part),
					"case " + part + (part == interior ? " (intérieure)" : "") + " à bord : " + onBoard);
			}
		} catch (RuntimeException | AssertionError failure) {
			ship.discard();
			throw failure;
		}
		Quaterniond turn = new Quaterniond().rotationY(-Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), turn);
		ShapeOrientation composed = ShapeOrientation.NORTH_UP.then(AxisRotation.nearest(turn));
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
		BlockPos found = null;
		int count = 0;
		for (BlockPos candidate : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(candidate);
			if (state.is(large())) {
				count++;
				helper.assertValueEqual(FootprintBlock.orientation(state), composed, "orientation composée en " + candidate.toShortString());
				if (Footprints.block(large()).isMain(state)) {
					found = candidate.immutable();
				}
			}
		}
		helper.assertValueEqual(count, 27, "cases du grand réacteur après le désassemblage");
		helper.assertTrue(found != null, "case principale absente après le désassemblage");
		BlockPos at = found;
		Footprints.assertWhole(helper, large(), at, composed, BuildStage.COMPLETE);
		BlockState inside = helper.getBlockState(footprint.cell(at, composed, interior));
		helper.assertTrue(Footprints.block(large()).isCell(inside, composed, interior), "case intérieure reposée : " + inside);
		ReactorBlockEntity reactor = helper.getBlockEntity(at, ReactorBlockEntity.class);
		helper.assertValueEqual(reactor.ingots(), 4, "uranium gardé");
		helper.assertTrue(reactor.fuelMWh() > 0.0 && reactor.fuelMWh() <= 0.25, "lingot entamé gardé : " + reactor.fuelMWh());
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, SmallReactorGameTests.zone(helper))) {
			helper.assertTrue(false, "objet au sol après le désassemblage : " + item.getItem());
		}
		helper.runAfterDelay(2, () -> {
			SmallReactorGameTests.assertActive(helper, large(), at, composed, true, "ceinture rallumée après le désassemblage");
			helper.succeed();
		});
	}

	/**
	 * Objet de bloc (survie), joueur au sud qui regarde le nord, clic sur le dessus du sol : le grand réacteur se pose complet, debout,
	 * façade vers le joueur ({@code south_up}), sa case principale (1,0,1) sur la case visée (centre du bas), ses 27 cases autour ;
	 * l'objet est consommé, la block entity est sur la case principale.
	 */
	@GameTest(maxTicks = 40)
	public void largeReactorItemPutsItsMainCellOnTheTarget(GameTestHelper helper) {
		SmallReactorGameTests.floor(helper);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 6));
		try {
			player.setYRot(180.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(large().asItem()));
			BlockPos clicked = new BlockPos(3, 0, 3);
			BlockPos target = clicked.above();
			SmallReactorGameTests.useOn(player, helper.absolutePos(clicked), Direction.UP);
			BlockState placed = helper.getBlockState(target);
			helper.assertTrue(placed.is(large()) && FootprintBlock.orientation(placed) == ShapeOrientation.SOUTH_UP, "objet de bloc : " + placed);
			helper.assertTrue(Footprints.block(large()).isMain(placed), "case visée : pas la case principale, " + placed);
			helper.assertValueEqual(Footprints.block(large()).part(placed), Footprints.footprint(large()).part(1, 0, 1), "case visée : (1,0,1)");
			Footprints.assertWhole(helper, large(), target, ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE);
			int[] box = Footprints.footprint(large()).bounds(ShapeOrientation.SOUTH_UP);
			helper.assertTrue(box[0] == -1 && box[1] == 0 && box[2] == -1 && box[3] == 1 && box[4] == 2 && box[5] == 1,
				"empreinte centrée sur la case visée, posée sur le sol : " + Arrays.toString(box));
			helper.assertTrue(player.getMainHandItem().isEmpty(), "objet non consommé : " + player.getMainHandItem());
			helper.getBlockEntity(target, ReactorBlockEntity.class);
			for (BlockPos cell : Footprints.cells(large(), target, ShapeOrientation.SOUTH_UP)) {
				if (!cell.equals(target)) {
					helper.assertTrue(helper.getLevel().getBlockEntity(helper.absolutePos(cell)) == null, "block entity sur la case " + cell.toShortString());
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * À bord : le réacteur alimente la grille du vaisseau (recharge sa batterie), et son combustible (lingots et lingot
	 * entamé) survit à la sauvegarde puis à la relecture du vaisseau.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void reactorOnBoardKeepsItsFuelAcrossSave(GameTestHelper helper) {
		for (int x = 1; x <= 3; x++) {
			helper.setBlock(new BlockPos(x, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		// Petit réacteur de (1, 2, 1) à (2, 3, 2), batterie à côté sur le pont.
		Footprints.place(helper, ModBlocks.SMALL_REACTOR, new BlockPos(1, 2, 1), ShapeOrientation.NORTH_UP);
		helper.setBlock(new BlockPos(3, 2, 1), ModBlocks.BATTERY);
		ReactorBlockEntity placed = helper.getBlockEntity(new BlockPos(1, 2, 1), ReactorBlockEntity.class);
		placed.setItem(0, uranium(2));
		placed.setFuelMWh(0.25);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)))));
		helper.runAfterDelay(30, () -> {
			ReactorBlockEntity onBoard = (ReactorBlockEntity) ship.blockEntityHost().get(local);
			helper.assertTrue(onBoard != null, "réacteur absent à bord");
			helper.assertTrue(onBoard.fuelMWh() < 0.25, "pas de combustion à bord : " + onBoard.fuelMWh());
			helper.assertTrue(ship.blockEntityHost().grid().power().lastReport().fuelUsed() > 0.0, "grille du vaisseau non alimentée");
			double fuel = onBoard.fuelMWh();
			int ingots = onBoard.ingots();
			CompoundTag saved;
			try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
				TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
				ship.saveWithoutId(output);
				saved = output.buildResult();
			}
			ShipEntity loaded = new ShipEntity(ModEntities.SHIP, helper.getLevel());
			try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
				loaded.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
			}
			ReactorBlockEntity reloaded = (ReactorBlockEntity) loaded.blockEntityHost().get(local);
			helper.assertTrue(reloaded != null, "réacteur relu absent");
			helper.assertTrue(Math.abs(reloaded.fuelMWh() - fuel) < 1.0e-12, "lingot entamé relu : " + reloaded.fuelMWh() + " ≠ " + fuel);
			helper.assertValueEqual(reloaded.ingots(), ingots, "lingots relus");
			ship.discard();
			helper.succeed();
		});
	}
}
