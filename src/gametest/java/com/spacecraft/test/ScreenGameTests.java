package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintCapture;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logic.TextScreenBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.logic.screen.ScreenIndex;
import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.logic.screen.TextScreenBlockEntity;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.script.ScreenPage;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Écrans des programmes (SCREENS_DESIGN) : pose sur les six faces, soudage, meulage, assemblage, désassemblage et plan des trois tailles ;
 * page écrite par un programme, dernière écriture gagnante, bandeau de l'arrêt et de l'erreur, « Réinitialiser » ; page gardée par la
 * sauvegarde, absente des plans et des copies ; droits revus à chaque publication. L'envoi aux joueurs est vérifié par
 * {@link ScreenSyncGameTests}.
 */
public class ScreenGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String WIDE = TopologyTests.WIDE;
	static final List<Block> SCREENS = List.of(ModBlocks.SCREEN_1X1, ModBlocks.SCREEN_2X1, ModBlocks.SCREEN_3X2);

	/** « Mod de protection » de test : ce qui se passe quand on l'interroge sur cette position du monde, avant qu'il réponde oui. */
	private static final Map<BlockPos, Runnable> ON_CLAIM = new ConcurrentHashMap<>();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			Runnable effect = ON_CLAIM.get(hit.getBlockPos());
			if (effect != null) {
				effect.run();
			}
			return InteractionResult.PASS;
		});
	}

	/** Exemple du README : stock de minerais, les huit lignes d'un écran 1×1. */
	static final String EXAMPLE_ORES = """
		# Stock de minerais sur tous les écrans
		var ecran = blocks("screen")
		var coffres = blocks("cargo_container")
		size(ecran, 2)
		write(ecran, "Minerais")
		size(ecran, 1)
		write(ecran, "Fer :", count(coffres, "raw_iron"))
		write(ecran, "Cuivre :", count(coffres, "raw_copper"))
		write(ecran, "Or :", count(coffres, "raw_gold"))
		write(ecran, "Nickel :", count(coffres, "raw_nickel"))
		write(ecran, "Cobalt :", count(coffres, "raw_cobalt"))
		write(ecran, "Silicium :", count(coffres, "raw_silicon"))
		""";
	/** Exemple du README : charge des batteries sur un écran nommé. */
	static final String EXAMPLE_CHARGE = """
		# Charge des batteries sur l'écran « Énergie »
		var ecran = block("Énergie")
		if ecran == nil then
		  echo("Aucun bloc nommé Énergie")
		  return
		end
		var total = 0
		var n = 0
		for b in blocks("battery") do
		  total = total + get(b, "charge")
		  n = n + 1
		end
		write(ecran, "Batteries :", n)
		if n > 0 then
		  var charge = total / n
		  if charge < 0.25 then
		    color(ecran, "red")
		  else
		    color(ecran, "green")
		  end
		  bar(ecran, charge)
		  write(ecran, round(charge * 100), "%")
		end
		""";

	// --- Aides --------------------------------------------------------------------------------------------------

	/** Page de lignes de texte en taille 1, en blanc. */
	static ScreenPage page(String... lines) {
		return new ScreenPage(Stream.of(lines).<ScreenPage.Line>map(ScreenGameTests::line).toList());
	}

	private static ScreenPage.Line line(String text) {
		return new ScreenPage.Text(text, 1, ScreenPage.Color.WHITE);
	}

	/** Écran posé, avant vers {@code orientation}. */
	static TextScreenBlockEntity screen(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation) {
		Footprints.place(helper, block, main, orientation);
		return helper.getBlockEntity(main, TextScreenBlockEntity.class);
	}

	private static TextScreenBlockEntity screen(GameTestHelper helper, BlockPos main) {
		return screen(helper, ModBlocks.SCREEN_1X1, main, ShapeOrientation.NORTH_UP);
	}

	/** Toutes les cases de l'écran sont allumées, ou toutes éteintes. */
	private static boolean allLit(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, boolean lit) {
		return Footprints.cells(block, main, orientation).stream().allMatch(cell -> TextScreenBlock.isLit(helper.getBlockState(cell)) == lit);
	}

	private static List<String> texts(ScreenPage page) {
		return page == null ? List.of() : page.lines().stream().map(line -> line instanceof ScreenPage.Text text ? text.text() : "[barre]").toList();
	}

	private static void run(GameTestHelper helper, ProgrammableBlockEntity program) {
		helper.assertTrue(program.requestRun(""), "lancement refusé : " + program.state());
	}

	private static BlockPos findMain(GameTestHelper helper, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(pos);
			if (state.getBlock() == block && ((FootprintBlock) block).isMain(state)) {
				return pos.immutable();
			}
		}
		throw helper.assertionException("aucun bloc " + block);
	}

	// --- Bloc ---------------------------------------------------------------------------------------------------

	/**
	 * Outil de construction sur les six faces d'un bloc, pour les trois tailles : le dos contre la face visée, donc l'écran tourné vers le
	 * joueur ; toutes les cases là, éteintes, sans lumière émise.
	 */
	@GameTest(maxTicks = 40)
	public void screensPlaceAgainstTheSixFaces(GameTestHelper helper) {
		BlockPos wall = new BlockPos(3, 4, 3);
		helper.setBlock(wall, Blocks.STONE);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
		for (Block block : SCREENS) {
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block),
				ConstructionSelectPayload.AUTO), "sélection refusée : " + block);
			for (Direction face : Direction.values()) {
				BlockPos clicked = helper.absolutePos(wall);
				Vec3 hit = Vec3.atCenterOf(clicked).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
				player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, clicked, false)));
				BlockPos main = findMain(helper, block);
				BlockState state = helper.getBlockState(main);
				ShapeOrientation orientation = FootprintBlock.orientation(state);
				String label = block + " sur la face " + face;
				helper.assertValueEqual(orientation.north(), face, label + " : avant");
				Footprints.assertWhole(helper, block, main, orientation, BuildStage.COMPLETE);
				List<BlockPos> cells = Footprints.cells(block, main, orientation);
				helper.assertTrue(cells.contains(wall.relative(face)), label + " : case visée hors de l'écran");
				for (BlockPos cell : cells) {
					BlockState cellState = helper.getBlockState(cell);
					helper.assertTrue(!TextScreenBlock.isLit(cellState) && cellState.getLightEmission() == 0, label + " : éteint à la pose");
					// Panneau de 4 px : son dos touche la face visée, le reste de la case est libre.
					var box = cellState.getShape(helper.getLevel(), helper.absolutePos(cell)).bounds();
					double thickness = switch (face.getAxis()) {
						case X -> box.getXsize();
						case Y -> box.getYsize();
						case Z -> box.getZsize();
					};
					helper.assertTrue(Math.abs(thickness - 0.25) < 1.0e-6, label + " : épaisseur " + thickness);
				}
				helper.setBlock(main, Blocks.AIR);
				helper.assertTrue(cells.stream().allMatch(cell -> helper.getBlockState(cell).isAir()), label + " : retiré en entier");
			}
		}
		helper.succeed();
	}

	/** Squelette, soudage puis meulage des trois tailles : liste consommée puis rendue une fois ; éteint tant qu'il n'est pas fonctionnel. */
	@GameTest(maxTicks = 40)
	public void screensWeldAndGrind(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 7));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = new BlockPos(3, 2, 3);
		double[] masses = {100.0, 200.0, 600.0};
		for (int size = 0; size < SCREENS.size(); size++) {
			Block block = SCREENS.get(size);
			ConstructionDefinition def = ConstructionDefinitions.get(block);
			helper.assertTrue(def != null && ConstructionDefinitions.isDeclared(block), block + " : liste déclarée");
			ConstructionTests.giveList(player, block);
			var list = ConstructionTests.listOf(block);
			GridContext context = ConstructionTests.context(helper, main);
			PlayerComponentSource source = new PlayerComponentSource(player);
			BlockPos absolute = helper.absolutePos(main);
			helper.assertTrue(ConstructionService.placeFrame(context, absolute, Footprints.block(block).mainState(orientation), source, player,
				ItemStack.EMPTY).placed(), block + " : squelette refusé");
			Footprints.assertWhole(helper, block, main, orientation, BuildStage.FRAME);
			ConstructionTests.weld(context, absolute, source, 20_000);
			Footprints.assertWhole(helper, block, main, orientation, BuildStage.COMPLETE);
			for (var entry : list.entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), 0, block + " : consommé " + entry.getKey());
			}
			List<BlockPos> cells = Footprints.cells(block, main, orientation);
			double mass = cells.stream().mapToDouble(cell -> BlockMass.of(helper.getBlockState(cell))).sum();
			helper.assertTrue(Math.abs(mass - masses[size]) < 1.0e-6, block + " : masse " + mass);
			ConstructionTests.grind(context, helper.absolutePos(cells.getLast()), source, player, 20_000);
			helper.assertTrue(cells.stream().allMatch(cell -> helper.getBlockState(cell).isAir()), block + " : meulé");
			for (var entry : list.entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), entry.getValue(), block + " : rendu " + entry.getKey());
				player.getInventory().clearOrCountMatchingItems(stack -> stack.is(entry.getKey()), -1, player.inventoryMenu.getCraftSlots());
			}
		}
		helper.succeed();
	}

	/**
	 * Assemblage, puis désassemblage d'un vaisseau couché, avec un écran allumé de chaque taille : blocs entiers, tournés, page gardée et
	 * sans bandeau, à bord comme de retour dans le monde.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 200)
	public void screensSurviveAssemblyAndTurnedDisassembly(GameTestHelper helper) {
		for (int x = 3; x <= 11; x++) {
			for (int z = 5; z <= 9; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		List<BlockPos> mains = List.of(new BlockPos(3, 2, 6), new BlockPos(5, 2, 6), new BlockPos(9, 2, 6));
		for (int i = 0; i < 3; i++) {
			screen(helper, SCREENS.get(i), mains.get(i), orientation);
		}
		ProgramGameTests.battery(helper, new BlockPos(3, 2, 9));
		ProgrammableBlockEntity program = ProgramGameTests.program(helper, new BlockPos(5, 2, 9), "write(blocks(\"screen\"), \"à bord\")");
		ShipEntity[] ship = new ShipEntity[1];
		TestCleanups.always(helper, () -> {
			if (ship[0] != null) {
				ship[0].discard();
			}
		});
		List<TextScreenBlockEntity> aboard = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> run(helper, program))
			.thenWaitUntil(() -> {
				for (int i = 0; i < 3; i++) {
					helper.assertValueEqual(texts(helper.getBlockEntity(mains.get(i), TextScreenBlockEntity.class).page()), List.of("à bord"), "page " + i);
					helper.assertTrue(allLit(helper, SCREENS.get(i), mains.get(i), orientation, true), SCREENS.get(i) + " : toutes ses cases allumées");
				}
			})
			.thenExecute(() -> {
				ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 1, 5)));
				helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
				ship[0] = result.ship();
				for (int i = 0; i < 3; i++) {
					BlockPos local = GasGameTests.local(helper, ship[0], mains.get(i));
					for (BlockPos cell : Footprints.cells(SCREENS.get(i), local, orientation)) {
						helper.assertTrue(ship[0].getBlockState(cell).is(SCREENS.get(i)), "case à bord " + cell.toShortString());
					}
					aboard.add(TopologyTests.hosted(helper, ship[0], local, TextScreenBlockEntity.class));
				}
			})
			// Plus long que le délai du bandeau « Programme arrêté » : l'assemblage n'en montre pas.
			.thenExecuteFor(50, () -> {
				for (TextScreenBlockEntity screen : aboard) {
					helper.assertValueEqual(texts(screen.page()), List.of("à bord"), "page à bord");
					helper.assertValueEqual(screen.notice(), ScreenNotice.NONE, "aucun faux bandeau après l'assemblage");
				}
			})
			.thenExecute(() -> {
				helper.assertTrue(aboard.stream().allMatch(TextScreenBlockEntity::lit), "allumés à bord");
				Quaterniond turn = new Quaterniond().rotationX(Math.PI / 2.0);
				// Couché, il est haut de cinq blocs : à deux blocs plus haut, il ne touche pas le sol.
				ship[0].setPose(new Vector3d(ship[0].getTransform().position()).add(0.0, 2.0, 0.0), turn);
				ShipOperationResult back = ShipDisassembler.disassemble(ship[0]);
				helper.assertTrue(back.success(), "désassemblage couché refusé : " + back.message().getString());
				ShapeOrientation turned = orientation.then(AxisRotation.nearest(turn));
				for (Block block : SCREENS) {
					TextScreenBlockEntity found = null;
					for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(15, 7, 15))) {
						if (helper.getBlockState(pos).is(block) && helper.getLevel().getBlockEntity(helper.absolutePos(pos)) instanceof TextScreenBlockEntity screen) {
							Footprints.assertWhole(helper, block, pos.immutable(), turned, BuildStage.COMPLETE);
							found = screen;
						}
					}
					helper.assertTrue(found != null && texts(found.page()).equals(List.of("à bord")), block + " : page gardée dans le monde");
				}
			})
			.thenSucceed();
	}

	/**
	 * Plan : l'écran y est entier et éteint, sans sa page ; le plan enregistré n'en contient aucun mot. Copie créative (Ctrl + molette) :
	 * réglages, sans la page ni son programme.
	 */
	@GameTest(maxTicks = 40)
	public void plansAndCopiesCarryNoPage(GameTestHelper helper) {
		TextScreenBlockEntity screen = screen(helper, ModBlocks.SCREEN_3X2, new BlockPos(3, 2, 3), ShapeOrientation.NORTH_UP);
		screen.show(page("SECRET-DU-JOUEUR"), 42L, "Programme-secret");
		var registries = helper.getLevel().registryAccess();
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
		screen.saveCustomOnly(output);
		helper.assertTrue(screen.saveCustomOnly(registries).toString().contains("SECRET-DU-JOUEUR"), "la sauvegarde garde la page");
		screen.removeComponentsFromTag(output);
		String copy = output.buildResult().toString();
		helper.assertTrue(!copy.contains("SECRET") && !copy.contains("secret") && !copy.contains(TextScreenBlockEntity.PAGE_KEY), "copie sans page : " + copy);
		for (Block block : SCREENS) {
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			BlockState lit = Footprints.mainState(block, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE).setValue(TextScreenBlock.LIT, true);
			BlockPos main = new BlockPos(1, 1, 0);
			storage.setBlockState(main, lit);
			Footprints.block(block).secondaryCells(lit, main).forEach(cell -> storage.setBlockState(cell.pos(), cell.state()));
			BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Écran", UUID.randomUUID(), "Testeur", 0L, storage, state -> false);
			int[] cells = new int[1];
			plan.forEachBlock((x, y, z, state) -> {
				if (state.is(block)) {
					helper.assertFalse(TextScreenBlock.isLit(state), block + " : éteint dans le plan");
					cells[0]++;
				}
			});
			helper.assertValueEqual(cells[0], Footprints.footprint(block).parts(), block + " : cases du plan");
		}
		helper.succeed();
	}

	/**
	 * Plan d'un vaisseau dont le stockage contient vraiment la page (comme après une sauvegarde), par le chemin de la capture : ni le
	 * fichier du plan ni ses octets réseau n'en ont un mot.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void shipPlanCarriesNoPage(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		BlockPos local = new BlockPos(0, 1, 0);
		Footprints.put(storage, ModBlocks.SCREEN_1X1, local, ShapeOrientation.NORTH_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), "ecran-plan");
		TestCleanups.always(helper, () -> {
			ConstructionTests.remove(helper, player);
			ship.discard();
		});
		TopologyTests.hosted(helper, ship, local, TextScreenBlockEntity.class).show(page("SECRET-DU-JOUEUR"), 42L, "Programme-secret");
		ship.getBlockEntityData(local);
		CompoundTag stored = ship.getStorage().getBlockEntityData(local);
		helper.assertTrue(stored != null && stored.toString().contains("SECRET-DU-JOUEUR") && stored.toString().contains("Programme-secret"),
			"page absente du stockage capturé : " + stored);
		BlueprintCapture.Prepared prepared = BlueprintCapture.prepare(player, ship, "Écran");
		helper.assertTrue(prepared.data() != null, "capture refusée : " + prepared.refusal());
		String file = BlueprintData.CODEC.encodeStart(helper.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE), prepared.data())
			.getOrThrow().toString();
		String network = new String(prepared.data().networkBytes(), StandardCharsets.UTF_8);
		helper.assertTrue(file.contains("screen_1x1"), "écran absent du plan : " + file);
		for (String secret : List.of("SECRET-DU-JOUEUR", "Programme-secret", TextScreenBlockEntity.WRITER_KEY)) {
			helper.assertFalse(file.contains(secret), "fichier du plan : « " + secret + " » dans " + file);
			helper.assertFalse(network.contains(secret), "octets réseau du plan : « " + secret + " »");
		}
		helper.succeed();
	}

	/** Sans courant ou à l'arrêt : dalle éteinte, page gardée, puis de retour. L'état du terminal le dit. */
	@GameTest(maxTicks = 200)
	public void screenGoesDarkAndKeepsItsPage(GameTestHelper helper) {
		BlockPos main = new BlockPos(3, 2, 3);
		TextScreenBlockEntity screen = screen(helper, ModBlocks.SCREEN_2X1, main, ShapeOrientation.NORTH_UP);
		helper.assertValueEqual(screen.statusDetail().key(), "gui.spacecraft.screen.status.no_power", "sans énergie");
		BatteryBlockEntity battery = ProgramGameTests.battery(helper, main.south());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(allLit(helper, ModBlocks.SCREEN_2X1, main, ShapeOrientation.NORTH_UP, true), "allumé"))
			.thenExecute(() -> {
				helper.assertValueEqual(screen.statusDetail().key(), "gui.spacecraft.screen.status.empty", "aucune page");
				helper.assertTrue(Math.abs(screen.demand() - 0.0002) < 1.0e-9, "0,2 kW : " + screen.demand());
				screen.show(page("Bonjour"), 7L, "");
				helper.assertValueEqual(screen.statusDetail().argument(), ModBlocks.PROGRAMMABLE_BLOCK.getDescriptionId(), "programme sans nom");
				screen.show(page("Bonjour"), 7L, "Stock");
				helper.assertValueEqual(screen.statusDetail().argument(), "Stock", "nom du programme");
				screen.setEnabled(false);
			})
			.thenWaitUntil(() -> helper.assertTrue(allLit(helper, ModBlocks.SCREEN_2X1, main, ShapeOrientation.NORTH_UP, false), "à l'arrêt : éteint"))
			.thenExecute(() -> {
				helper.assertValueEqual(texts(screen.page()), List.of("Bonjour"), "page gardée");
				screen.setEnabled(true);
			})
			.thenWaitUntil(() -> helper.assertTrue(allLit(helper, ModBlocks.SCREEN_2X1, main, ShapeOrientation.NORTH_UP, true), "rallumé"))
			.thenExecute(() -> battery.setStored(0.0))
			.thenWaitUntil(() -> helper.assertTrue(allLit(helper, ModBlocks.SCREEN_2X1, main, ShapeOrientation.NORTH_UP, false), "sans courant : éteint"))
			.thenExecute(() -> helper.assertValueEqual(texts(screen.page()), List.of("Bonjour"), "page gardée sans courant"))
			.thenSucceed();
	}

	// --- Programmes ---------------------------------------------------------------------------------------------

	/** Exemples du README, tels quels, avec de vrais conteneurs, sur les trois tailles ; un écran éteint reçoit aussi sa page. */
	@GameTest(structure = WIDE, maxTicks = 200)
	public void readmeScreenExamplesWork(GameTestHelper helper) {
		BlockPos base = new BlockPos(3, 2, 6);
		TextScreenBlockEntity small = screen(helper, ModBlocks.SCREEN_1X1, base, ShapeOrientation.NORTH_UP);
		TextScreenBlockEntity wide = screen(helper, ModBlocks.SCREEN_2X1, base.east(), ShapeOrientation.NORTH_UP);
		TextScreenBlockEntity large = screen(helper, ModBlocks.SCREEN_3X2, base.offset(4, 0, 0), ShapeOrientation.NORTH_UP);
		BatteryBlockEntity battery = ProgramGameTests.battery(helper, base.south());
		battery.setStored(battery.capacity() * 0.2);
		BlockPos cargo = base.offset(1, 0, 1);
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		BlockPos second = base.offset(2, 0, 1);
		helper.setBlock(second, ModBlocks.SMALL_CARGO_CONTAINER);
		Container first = (Container) helper.getBlockEntity(cargo, SEBlockEntity.class);
		Container other = (Container) helper.getBlockEntity(second, SEBlockEntity.class);
		first.setItem(0, new ItemStack(net.minecraft.world.item.Items.RAW_IRON, 64));
		other.setItem(0, new ItemStack(net.minecraft.world.item.Items.RAW_IRON, 36));
		other.setItem(1, new ItemStack(net.minecraft.world.item.Items.RAW_GOLD, 5));
		ProgrammableBlockEntity ores = ProgramGameTests.program(helper, base.offset(3, 0, 1), EXAMPLE_ORES);
		ProgrammableBlockEntity charge = ProgramGameTests.program(helper, base.offset(4, 0, 1), EXAMPLE_CHARGE);
		large.setEnabled(false);
		List<String> expected = List.of("Minerais", "Fer : 100", "Cuivre : 0", "Or : 5", "Nickel : 0", "Cobalt : 0", "Silicium : 0");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ores.canRun() && charge.canRun(), "alimentés"))
			.thenExecute(() -> run(helper, ores))
			.thenWaitUntil(() -> helper.assertValueEqual(ores.runs(), 1, "lancé"))
			.thenExecute(() -> {
				helper.assertTrue(ores.error() == null, "erreur : " + ores.error());
				for (TextScreenBlockEntity screen : List.of(small, wide, large)) {
					helper.assertValueEqual(texts(screen.page()), expected, "stock de minerais");
					helper.assertValueEqual(screen.page().lines().getFirst().size(), 2, "titre en taille 2");
					helper.assertValueEqual(screen.writer(), ores.blockId(), "auteur de la page");
				}
				wide.setCustomName("Énergie");
				run(helper, charge);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(charge.runs(), 1, "lancé"))
			.thenExecute(() -> {
				helper.assertTrue(charge.error() == null, "erreur : " + charge.error());
				helper.assertValueEqual(texts(wide.page()), List.of("Batteries : 1", "[barre]", "20 %"), "charge");
				ScreenPage.Bar bar = (ScreenPage.Bar) wide.page().lines().get(1);
				helper.assertTrue(bar.color() == ScreenPage.Color.RED && bar.level() >= 190 && bar.level() <= 200, "barre rouge à 20 % : " + bar);
				helper.assertValueEqual(texts(small.page()), expected, "les autres écrans gardent leur page");
			})
			.thenSucceed();
	}

	/**
	 * Un groupe de lampes et d'écrans : seuls les écrans prennent la page. Capacité selon la taille. Deux programmes sur un écran : la
	 * page du dernier, entière. Une page identique ne marque rien à sauvegarder.
	 */
	@GameTest(maxTicks = 200)
	public void lastRunReplacesTheWholePage(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 2, 2);
		TextScreenBlockEntity small = screen(helper, base);
		TextScreenBlockEntity large = screen(helper, ModBlocks.SCREEN_3X2, base.offset(3, 0, 1), ShapeOrientation.NORTH_UP);
		helper.setBlock(base.west(), ModBlocks.INTERIOR_LIGHT);
		InteriorLightBlockEntity light = helper.getBlockEntity(base.west(), InteriorLightBlockEntity.class);
		for (SEBlockEntity block : List.of(small, large, light)) {
			block.addGroup("Pont");
		}
		ProgramGameTests.battery(helper, base.south());
		helper.setBlock(base.offset(1, 0, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		ProgrammableBlockEntity first = ProgramGameTests.program(helper, base.above(),
			"var n = 0\nfor i = 1, 20 do if write(group(\"Pont\"), \"ligne\", i) then n = n + 1 end end\necho(n)");
		ProgrammableBlockEntity second = ProgramGameTests.program(helper, base.below(), "write(blocks(\"screen_1x1\"), \"un seul\")");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(first.canRun() && second.canRun(), "alimentés"))
			.thenExecute(() -> run(helper, first))
			.thenWaitUntil(() -> helper.assertValueEqual(first.runs(), 1, "premier"))
			.thenExecute(() -> {
				helper.assertValueEqual(first.output(), List.of("18"), "lignes prises par au moins un écran : " + first.error());
				helper.assertValueEqual(small.page().lines().size(), 8, "8 lignes sur le 1×1");
				helper.assertValueEqual(large.page().lines().size(), 18, "18 lignes sur le 3×2");
				run(helper, second);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(second.runs(), 1, "second"))
			.thenExecute(() -> {
				helper.assertValueEqual(texts(small.page()), List.of("un seul"), "aucun mélange : " + second.error());
				helper.assertValueEqual(small.writer(), second.blockId(), "écran repris");
				helper.assertValueEqual(large.page().lines().size(), 18, "l'autre écran garde sa page");
				helper.assertFalse(small.show(page("un seul"), small.writer(), ""), "page identique : rien ne change");
				// L'écran repris ignore désormais son ancien programme.
				helper.assertTrue(first.setSource("write(") != null, "source fausse");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(large.notice(), ScreenNotice.ERROR, "bandeau d'erreur"))
			.thenExecute(() -> helper.assertValueEqual(small.notice(), ScreenNotice.NONE, "écran repris : aucun bandeau de l'ancien programme"))
			.thenSucceed();
	}

	/**
	 * Bandeau : erreur, puis de nouveau prêt ; bloc coupé (après un court délai), rallumé ; source vidée ; « Réinitialiser » vide les
	 * écrans ; programme détruit. La page reste jusqu'à « Réinitialiser ».
	 */
	@GameTest(maxTicks = 400)
	public void noticeFollowsTheProgram(GameTestHelper helper) {
		BlockPos base = new BlockPos(3, 2, 3);
		TextScreenBlockEntity screen = screen(helper, base);
		ProgramGameTests.battery(helper, base.south());
		String good = "write(blocks(\"screen\"), \"ok\")\nif arg() == \"faux\" then echo(1 / 0) end";
		BlockPos programPos = base.above();
		helper.setBlock(base.above().south(), ModBlocks.LIGHT_ARMOR_BLOCK);
		ProgrammableBlockEntity program = ProgramGameTests.program(helper, programPos, good);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> run(helper, program))
			.thenWaitUntil(() -> helper.assertValueEqual(texts(screen.page()), List.of("ok"), "page"))
			.thenExecute(() -> helper.assertTrue(program.requestRun("faux"), "lancement faux"))
			.thenWaitUntil(() -> helper.assertValueEqual(screen.notice(), ScreenNotice.ERROR, "bandeau d'erreur"))
			.thenExecute(() -> {
				helper.assertValueEqual(texts(screen.page()), List.of("ok"), "dernière page gardée");
				helper.assertValueEqual(screen.statusDetail().key(), "gui.spacecraft.screen.notice.error", "terminal");
				program.setSource(good);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(screen.notice(), ScreenNotice.NONE, "programme de nouveau prêt"))
			.thenExecute(() -> program.setEnabled(false))
			.thenExecuteFor(10, () -> helper.assertValueEqual(screen.notice(), ScreenNotice.NONE, "coupure courte : pas encore de bandeau"))
			.thenWaitUntil(() -> helper.assertValueEqual(screen.notice(), ScreenNotice.STOPPED, "programme arrêté"))
			.thenExecute(() -> {
				helper.assertValueEqual(texts(screen.page()), List.of("ok"), "page gardée à l'arrêt");
				program.setEnabled(true);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(screen.notice(), ScreenNotice.NONE, "rallumé"))
			.thenExecute(() -> program.setSource(""))
			.thenWaitUntil(() -> helper.assertValueEqual(screen.notice(), ScreenNotice.STOPPED, "source vidée"))
			.thenExecute(() -> {
				program.setSource(good);
				program.reset();
				helper.assertTrue(screen.page() == null && screen.writer() == 0L, "« Réinitialiser » vide l'écran");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.canRun() && program.requestRun(""), "relancé"))
			.thenWaitUntil(() -> helper.assertValueEqual(texts(screen.page()), List.of("ok"), "page revenue"))
			.thenExecute(() -> helper.setBlock(programPos, Blocks.AIR))
			.thenExecute(() -> {
				helper.assertValueEqual(screen.notice(), ScreenNotice.STOPPED, "programme détruit");
				helper.assertValueEqual(texts(screen.page()), List.of("ok"), "page gardée");
			})
			.thenSucceed();
	}

	/**
	 * Scission : l'écran parti avec le morceau détaché garde sa page, sans bandeau, et n'est plus écrit ; celui qui reste l'est toujours.
	 * L'arrêt du programme marque les deux : l'écran détaché montre bien la page de ce programme.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void splitKeepsThePageWithoutNotice(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(6, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		BlockPos programPos = new BlockPos(1, 1, 0);
		storage.setBlockState(programPos, ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		BlockPos near = new BlockPos(2, 1, 0);
		BlockPos far = new BlockPos(6, 1, 0);
		Footprints.put(storage, ModBlocks.SCREEN_1X1, near, ShapeOrientation.NORTH_UP);
		Footprints.put(storage, ModBlocks.SCREEN_1X1, far, ShapeOrientation.NORTH_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 3, 3));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProgrammableBlockEntity program = TopologyTests.hosted(helper, ship, programPos, ProgrammableBlockEntity.class);
		program.setSource("persist var n = 0\nn = n + 1\nwrite(blocks(\"screen\"), n)");
		TextScreenBlockEntity[] screens = new TextScreenBlockEntity[2];
		TestCleanups.always(helper, () -> {
			TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
			ship.discard();
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> run(helper, program))
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 1, "lancé"))
			.thenExecute(() -> {
				TopologyTests.removeAndSplit(ship, new BlockPos(4, 0, 0));
				ShipEntity child = TopologyTests.onlyChild(helper, ship);
				screens[0] = TopologyTests.hosted(helper, ship, near, TextScreenBlockEntity.class);
				screens[1] = TopologyTests.hosted(helper, child, far, TextScreenBlockEntity.class);
			})
			.thenExecuteFor(50, () -> {
				for (TextScreenBlockEntity screen : screens) {
					helper.assertValueEqual(texts(screen.page()), List.of("1"), "page gardée");
					helper.assertValueEqual(screen.notice(), ScreenNotice.NONE, "aucun faux bandeau après la scission");
				}
			})
			.thenExecute(() -> run(helper, program))
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 2, "relancé"))
			.thenExecute(() -> {
				helper.assertValueEqual(texts(screens[0].page()), List.of("2"), "écran du vaisseau");
				helper.assertValueEqual(texts(screens[1].page()), List.of("1"), "écran détaché : hors de la construction");
				program.setSource("");
			})
			.thenWaitUntil(() -> helper.assertTrue(screens[0].notice() == ScreenNotice.STOPPED && screens[1].notice() == ScreenNotice.STOPPED,
				"les deux pages ne sont plus tenues à jour"))
			.thenSucceed();
	}

	// --- Sauvegarde ----------------------------------------------------------------------------------------------

	/** Armures, batterie chargée, bloc programmable et écran 1×1, dans cet ordre le long du vaisseau. */
	private static final BlockPos ABOARD_PROGRAM = new BlockPos(1, 1, 0);
	private static final BlockPos ABOARD_SCREEN = new BlockPos(2, 1, 0);

	private static ShipEntity programShip(GameTestHelper helper, String source) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(ABOARD_PROGRAM, ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		Footprints.put(storage, ModBlocks.SCREEN_1X1, ABOARD_SCREEN, ShapeOrientation.NORTH_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 3));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		TopologyTests.hosted(helper, ship, ABOARD_PROGRAM, ProgrammableBlockEntity.class).setSource(source);
		return ship;
	}

	/** Page, auteur et bandeau relus à l'identique, dans le monde ; à bord, page gardée sans faux bandeau. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void pageSurvivesSaveAndReload(GameTestHelper helper) {
		TextScreenBlockEntity screen = screen(helper, new BlockPos(6, 1, 6));
		ScreenPage rich = new ScreenPage(List.of(new ScreenPage.Text("Énergie : 漢字 🚀 — 100 %", 2, ScreenPage.Color.CYAN),
			new ScreenPage.Bar(437, 1, ScreenPage.Color.RED), new ScreenPage.Text("", 1, ScreenPage.Color.GRAY)));
		screen.show(rich, 0x1234_5678_9ABCL, "Stock");
		var registries = helper.getLevel().registryAccess();
		CompoundTag saved = screen.saveCustomOnly(registries);
		TextScreenBlockEntity back = new TextScreenBlockEntity(BlockPos.ZERO, screen.getBlockState());
		back.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, saved));
		helper.assertValueEqual(back.page(), rich, "page relue");
		helper.assertValueEqual(back.writer(), 0x1234_5678_9ABCL, "auteur relu");
		helper.assertValueEqual(back.saveCustomOnly(registries), saved, "même sauvegarde");
		for (ScreenNotice notice : List.of(ScreenNotice.STOPPED, ScreenNotice.ERROR)) {
			ScreenIndex.mark(helper.getLevel(), 0x1234_5678_9ABCL, notice);
			helper.assertValueEqual(screen.notice(), notice, "bandeau posé");
			back.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, screen.saveCustomOnly(registries)));
			helper.assertValueEqual(back.notice(), notice, "bandeau relu");
			helper.assertValueEqual(back.page(), rich, "page relue sous le bandeau");
		}
		screen.show(new ScreenPage(List.of()), 5L, "");
		back.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, screen.saveCustomOnly(registries)));
		helper.assertTrue(back.page() != null && back.page().lines().isEmpty(), "page vide (clear) : une page quand même");

		ShipEntity ship = programShip(helper, "write(blocks(\"screen\"), \"gardé\")");
		ProgrammableBlockEntity program = TopologyTests.hosted(helper, ship, ABOARD_PROGRAM, ProgrammableBlockEntity.class);
		ShipEntity[] reloaded = new ShipEntity[1];
		TestCleanups.always(helper, () -> {
			ship.discard();
			if (reloaded[0] != null) {
				reloaded[0].discard();
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> run(helper, program))
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 1, "lancé"))
			.thenExecute(() -> {
				CompoundTag tag = TopologyTests.save(helper, ship);
				ship.discard();
				reloaded[0] = TopologyTests.read(helper, tag);
				helper.getLevel().addFreshEntity(reloaded[0]);
			})
			.thenExecuteFor(50, () -> {
				TextScreenBlockEntity again = TopologyTests.hosted(helper, reloaded[0], ABOARD_SCREEN, TextScreenBlockEntity.class);
				helper.assertValueEqual(texts(again.page()), List.of("gardé"), "page à bord après rechargement");
				helper.assertValueEqual(again.notice(), ScreenNotice.NONE, "aucun faux bandeau après rechargement");
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau sauvegardé avec un bandeau, son programme rallumé dans le même tick : relu, l'écran a encore son bandeau. Le programme relu,
	 * lui, croit n'en avoir posé aucun : c'est son rappel périodique qui le lève.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 400)
	public void savedNoticeIsLiftedOnceTheProgramIsReady(GameTestHelper helper) {
		ShipEntity ship = programShip(helper, "write(blocks(\"screen\"), \"gardé\")");
		ProgrammableBlockEntity program = TopologyTests.hosted(helper, ship, ABOARD_PROGRAM, ProgrammableBlockEntity.class);
		TextScreenBlockEntity screen = TopologyTests.hosted(helper, ship, ABOARD_SCREEN, TextScreenBlockEntity.class);
		ShipEntity[] reloaded = new ShipEntity[1];
		TextScreenBlockEntity[] again = new TextScreenBlockEntity[1];
		TestCleanups.always(helper, () -> {
			ship.discard();
			if (reloaded[0] != null) {
				reloaded[0].discard();
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> run(helper, program))
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 1, "lancé"))
			.thenExecute(() -> program.setEnabled(false))
			.thenWaitUntil(() -> helper.assertValueEqual(screen.notice(), ScreenNotice.STOPPED, "bandeau posé"))
			.thenExecute(() -> {
				program.setEnabled(true);
				CompoundTag tag = TopologyTests.save(helper, ship);
				ship.discard();
				reloaded[0] = TopologyTests.read(helper, tag);
				helper.getLevel().addFreshEntity(reloaded[0]);
				again[0] = TopologyTests.hosted(helper, reloaded[0], ABOARD_SCREEN, TextScreenBlockEntity.class);
				helper.assertValueEqual(again[0].notice(), ScreenNotice.STOPPED, "bandeau relu à bord");
				helper.assertValueEqual(texts(again[0].page()), List.of("gardé"), "page relue à bord");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(again[0].notice(), ScreenNotice.NONE, "programme de nouveau prêt : bandeau levé"))
			.thenExecute(() -> helper.assertValueEqual(texts(again[0].page()), List.of("gardé"), "page gardée"))
			.thenSucceed();
	}

	/** Sauvegarde trafiquée : texte refiltré et coupé ; ligne inconnue, page trop haute ou trop lourde : aucune page, le bloc reste. */
	@GameTest(maxTicks = 20)
	public void forgedSavesAreBounded(GameTestHelper helper) {
		TextScreenBlockEntity screen = screen(helper, new BlockPos(3, 1, 3));
		screen.setCustomName("Pont");
		var registries = helper.getLevel().registryAccess();
		screen.show(page("x"), 9L, "Stock");
		CompoundTag saved = screen.saveCustomOnly(registries);
		TextScreenBlockEntity back = new TextScreenBlockEntity(BlockPos.ZERO, screen.getBlockState());

		load(helper, back, saved, line("§kcaché\u202e\u0000" + "y".repeat(300), 1, "white"));
		String clean = texts(back.page()).getFirst();
		helper.assertTrue(clean.startsWith("kcachéy") && clean.length() == 64 && clean.endsWith("…"), "filtrée et coupée : " + clean);
		CompoundTag[] nineteen = new CompoundTag[19];
		java.util.Arrays.setAll(nineteen, i -> line("a", 1, "white"));
		CompoundTag[] heavy = new CompoundTag[9];
		java.util.Arrays.setAll(heavy, i -> line("🚀".repeat(64), 1, "white"));
		CompoundTag[] tall = new CompoundTag[7];
		java.util.Arrays.setAll(tall, i -> line("a", 3, "white"));
		CompoundTag both = line("a", 1, "white");
		both.putInt("bar", 3);
		for (CompoundTag[] forged : List.of(nineteen, heavy, tall, new CompoundTag[] {both}, new CompoundTag[] {new CompoundTag()},
			new CompoundTag[] {line("a", 4, "white")}, new CompoundTag[] {line("a", 0, "white")}, new CompoundTag[] {line("a", 1, "pink")})) {
			load(helper, back, saved, forged);
			helper.assertTrue(back.page() == null && back.writer() == 0L, "page refusée : " + List.of(forged));
			helper.assertValueEqual(back.customName(), "Pont", "le reste du bloc est relu");
		}
		helper.succeed();
	}

	private static CompoundTag line(String text, int size, String color) {
		CompoundTag line = new CompoundTag();
		line.putString("text", text);
		line.putInt("size", size);
		line.putString("color", color);
		return line;
	}

	private static void load(GameTestHelper helper, TextScreenBlockEntity screen, CompoundTag saved, CompoundTag... lines) {
		CompoundTag tag = saved.copy();
		ListTag page = new ListTag();
		page.addAll(List.of(lines));
		tag.put(TextScreenBlockEntity.PAGE_KEY, page);
		screen.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), tag));
	}

	// --- Droits --------------------------------------------------------------------------------------------------

	/**
	 * Protection active, deux vaisseaux amarrés : l'écran d'un autre joueur est invisible au programme et garde sa page ; même
	 * propriétaire, il est écrit ; le droit retiré, il ne l'est plus, même par une référence gardée.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void screenRightsAcrossGrids(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		storageA.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storageA.setBlockState(new BlockPos(0, 2, 0), ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ShipBlockStorage storageB = DockingTests.simpleB();
		BlockPos screenPos = new BlockPos(1, 1, 0);
		Footprints.put(storageB, ModBlocks.SCREEN_1X1, screenPos, ShapeOrientation.NORTH_UP);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), storageA, storageB, new Vector3d(0.1, 0.0, 0.0), 0.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		UUID owner = UUID.randomUUID();
		UUID stranger = UUID.randomUUID();
		a.setOwner(owner, "proprietaire");
		b.setOwner(stranger, "inconnu");
		BatteryBlockEntity battery = TopologyTests.hosted(helper, a, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		TextScreenBlockEntity screen = TopologyTests.hosted(helper, b, screenPos, TextScreenBlockEntity.class);
		screen.setCustomName("Pont");
		screen.show(page("à moi"), 99L, "");
		ProgrammableBlockEntity program = TopologyTests.hosted(helper, a, new BlockPos(0, 2, 0), ProgrammableBlockEntity.class);
		program.setSource("""
			persist var garde = nil
			persist var n = 0
			n = n + 1
			if block("Pont") then garde = block("Pont") end
			echo(len(blocks("screen")), garde != nil and write(garde, "écrit", n))
			""");
		boolean[] locked = new boolean[1];
		helper.onEachTick(() -> {
			if (!locked[0] && DockingTests.docking(helper).isReady(a, DockingTests.CONNECTOR_A)) {
				locked[0] = DockingTests.docking(helper).lockForTests(a, DockingTests.CONNECTOR_A, b, DockingTests.CONNECTOR_B)
					== DockingService.LockResult.LOCKED;
			}
		});
		TestCleanups.always(helper, () -> {
			a.discard();
			b.discard();
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(locked[0] && program.canRun(), "amarrés, programme prêt"))
			.thenExecute(() -> run(helper, program))
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 1, "premier lancement"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("0 false"), "écran d'un autre joueur invisible : " + program.error());
				helper.assertValueEqual(texts(screen.page()), List.of("à moi"), "page intacte");
				b.setOwner(owner, "proprietaire");
				run(helper, program);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 2, "deuxième lancement"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("1 true"), "même propriétaire : " + program.error());
				helper.assertValueEqual(texts(screen.page()), List.of("écrit 2"), "page écrite");
				b.setOwner(stranger, "inconnu");
				run(helper, program);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 3, "troisième lancement"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("0 false"), "droit retiré : " + program.error());
				helper.assertValueEqual(texts(screen.page()), List.of("écrit 2"), "plus d'écriture");
			})
			.thenSucceed();
	}

	/**
	 * Droit retiré pendant le lancement, après que {@code write} a accepté la page : la publication le relit et n'écrit pas. Ici, l'écran
	 * change de propriétaire quand le programme cherche un autre bloc, au moment où les protections du monde sont interrogées pour lui.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void rightsAreReadAgainWhenPublishing(GameTestHelper helper) {
		UUID owner = UUID.randomUUID();
		BlockPos base = new BlockPos(3, 2, 3);
		TextScreenBlockEntity screen = screen(helper, base);
		BatteryBlockEntity battery = ProgramGameTests.battery(helper, base.south());
		battery.setPlacer(owner, "proprietaire");
		battery.setCustomName("Témoin");
		helper.setBlock(base.above().south(), ModBlocks.LIGHT_ARMOR_BLOCK);
		ProgrammableBlockEntity program = ProgramGameTests.program(helper, base.above(), "echo(write(blocks(\"screen\"), arg()), block(\"Témoin\") != nil)");
		program.setPlacer(owner, "proprietaire");
		screen.setPlacer(owner, "proprietaire");
		BlockPos witness = helper.absolutePos(base.south());
		TestCleanups.always(helper, () -> ON_CLAIM.remove(witness));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> {
				ON_CLAIM.put(witness, () -> screen.setPlacer(UUID.randomUUID(), "inconnu"));
				helper.assertTrue(program.requestRun("retiré"), "premier lancement");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 1, "lancé"))
			.thenExecute(() -> {
				helper.assertTrue(!owner.equals(screen.placer()), "écran repris pendant le lancement");
				helper.assertValueEqual(program.output(), List.of("true true"), "page acceptée pendant le lancement : " + program.error());
				helper.assertTrue(screen.page() == null, "page publiée sans le droit : " + texts(screen.page()));
				ON_CLAIM.remove(witness);
				screen.setPlacer(owner, "proprietaire");
				helper.assertTrue(program.requestRun("rendu"), "second lancement");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 2, "relancé"))
			.thenExecute(() -> helper.assertValueEqual(texts(screen.page()), List.of("rendu"), "droit rendu : page publiée"))
			.thenSucceed();
	}

	/** Ce qu'écrit un programme passe par le filtre : ni « § », ni caractère invisible, 64 caractères au plus par ligne. */
	@GameTest(maxTicks = 100)
	public void writtenTextIsFiltered(GameTestHelper helper) {
		BlockPos base = new BlockPos(3, 2, 3);
		TextScreenBlockEntity screen = screen(helper, base);
		ProgramGameTests.battery(helper, base.south());
		String hidden = "\u202e\u200b\u0007";
		ProgrammableBlockEntity program = ProgramGameTests.program(helper, base.above(), "write(blocks(\"screen\"), \"§4Alerte" + hidden + "\")\n"
			+ "write(blocks(\"screen\"), \"" + "z".repeat(256) + "\")");
		helper.setBlock(base.above().south(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> run(helper, program))
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 1, "lancé"))
			.thenExecute(() -> helper.assertValueEqual(texts(screen.page()), List.of("4Alerte", "z".repeat(63) + "…"), "filtrée : " + program.error()))
			.thenSucceed();
	}
}
