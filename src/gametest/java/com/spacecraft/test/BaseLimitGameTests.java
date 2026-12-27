package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.WorldJointLink;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.limit.BaseRegistry;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.limit.ShipLimitRules;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.ShipLimitGameTests.Scene;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolStatus;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Les bases comptent dans la limite de vaisseaux et de bases ({@link ShipLimits}, {@link BaseRegistry} ; lot {@code ship_limits},
 * avec {@link ShipLimitGameTests}) : une base est une grille statique du monde, des blocs du mod qui se touchent avec au moins un
 * bloc fonctionnel et plus d'un bloc en tout, comptée pour le joueur qui y a posé le plus de blocs fonctionnels. À la limite, un
 * bloc fonctionnel qui commencerait une base séparée est refusé avant toute consommation (objet de bloc, outil de construction) ;
 * agrandir, relier, scinder ne le sont jamais. Chaque test a ses joueurs (UUID uniques) ; les blocs fonctionnels sont des
 * batteries (une case).
 */
public class BaseLimitGameTests {
	private static final String LIMITS = "spacecraft-test:ship_limits";
	private static final String REACHED_BASE = "message.spacecraft.ship.limit.reached_base";
	private static final String REACHED_DISASSEMBLE_BASE = "message.spacecraft.ship.limit.reached_disassemble_base";
	private static final String REACHED_DETACH = "message.spacecraft.ship.limit.reached_detach";
	private static final String REACHED_GROW = "message.spacecraft.ship.limit.reached_grow";
	private static final String STATUS = "message.spacecraft.ship.limit.status";
	private static final String LIST_BASE = "message.spacecraft.ship.limit.list_base";
	private static final String BASES_ONE = "message.spacecraft.ship.limit.bases_one";
	private static final String SHIPS_MANY = "message.spacecraft.ship.limit.ships_many";
	/** Chunks du Nether vus déchargés pour de vrai (événements de Fabric), pour {@link #realUnloadKeepsTheBase}. */
	private static final Set<Long> UNLOADED_CHUNKS = ConcurrentHashMap.newKeySet();
	private static final Set<Long> UNLOADED_BLOCK_ENTITY_CHUNKS = ConcurrentHashMap.newKeySet();
	private static final Set<Long> INACCESSIBLE_CHUNKS = ConcurrentHashMap.newKeySet();
	private static boolean unloadListeners;
	/** Assez pour une reconstruction (délai entre deux reconstructions d'une grille), avec de la marge. */
	private static final int SETTLE_TICKS = 2 * StaticGridManager.REBUILD_COOLDOWN + 5;

	// --- Outils ------------------------------------------------------------------------------------------------------

	/** Méta de limite du joueur, notée (comme à un contrôle en ligne) : le suivi des bases démarre. */
	private static void limited(Scene scene, Probe player, String meta) {
		scene.meta(player.getUUID(), meta);
		ShipLimits.status(player);
		scene.helper.assertTrue(StaticGridBases.ensureActive(scene.server), "suivi des bases démarré");
	}

	/** Bloc posé par commande, puis son poseur (comme après une pose par le joueur). */
	private static void placedBy(GameTestHelper helper, BlockPos relative, Block block, Probe owner) {
		helper.setBlock(relative, block);
		helper.getBlockEntity(relative, SEBlockEntity.class).setPlacer(owner.getUUID(), owner.getScoreboardName());
	}

	/** Base du joueur : une batterie et une armure posée dessus (une base d'un seul bloc ne compte pas). */
	private static void baseOf(GameTestHelper helper, BlockPos relative, Probe owner) {
		placedBy(helper, relative, ModBlocks.BATTERY, owner);
		helper.setBlock(relative.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
	}

	/**
	 * Pose par un vrai objet de bloc (survie) : clic sur le dessus d'une pierre posée sous la case ; le reste de la pile est
	 * rendu dans {@code stack}.
	 */
	static InteractionResult useItem(GameTestHelper helper, Probe player, BlockPos relative, ItemStack stack) {
		BlockPos support = helper.absolutePos(relative.below());
		helper.setBlock(relative.below(), Blocks.STONE);
		player.setItemInHand(InteractionHand.MAIN_HAND, stack);
		return player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(support).add(0.0, 0.5, 0.0), Direction.UP, support, false)));
	}

	/** Batterie posée par l'objet de bloc : posée, une unité consommée. */
	static void placedItem(GameTestHelper helper, Probe player, BlockPos relative, String what) {
		ItemStack stack = new ItemStack(ModBlocks.BATTERY.asItem(), 2);
		InteractionResult result = useItem(helper, player, relative, stack);
		helper.assertTrue(result.consumesAction(), what + " : pose refusée (" + result + ") " + player.overlays);
		helper.assertBlockPresent(ModBlocks.BATTERY, relative);
		helper.assertValueEqual(player.getMainHandItem().getCount(), 1, what + " : une batterie consommée");
	}

	/** Batterie refusée par l'objet de bloc : rien posé ni consommé, message {@code reached_base} total/limite. */
	private static void refusedItem(GameTestHelper helper, Probe player, BlockPos relative, int total, int limit, String what) {
		ItemStack stack = new ItemStack(ModBlocks.BATTERY.asItem(), 2);
		InteractionResult result = useItem(helper, player, relative, stack);
		helper.assertValueEqual(result, InteractionResult.FAIL, what + " : résultat");
		helper.assertBlockNotPresent(ModBlocks.BATTERY, relative);
		helper.assertValueEqual(player.getMainHandItem().getCount(), 2, what + " : rien consommé");
		ShipLimitGameTests.assertRefusal(helper, ShipLimitGameTests.lastComponent(helper, player.overlays, REACHED_BASE), REACHED_BASE,
			total, limit, what);
	}

	private static ShipLimits.Count count(Scene scene, Probe player) {
		return ShipLimits.count(scene.server, player.getUUID());
	}

	private static StaticGridManager grids(GameTestHelper helper) {
		return StaticGridManager.get(helper.getLevel());
	}

	/** Les deux positions sont-elles dans la même grille (reconstruite après un ajout contre elle) ? */
	private static boolean sameGrid(GameTestHelper helper, BlockPos a, BlockPos b) {
		StaticGrid grid = grids(helper).gridAt(helper.absolutePos(a));
		return grid != null && grid == grids(helper).gridAt(helper.absolutePos(b));
	}

	// --- 1 : une base compte ----------------------------------------------------------------------------------------

	/**
	 * Une batterie posée par le joueur, puis une armure dessus : une base, listée par {@code /spacecraft ship limit} avec son
	 * ancre, détail « 1 base ».
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void baseCounts(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("basecount", false);
			limited(scene, player, "3");
			BlockPos battery = new BlockPos(1, 1, 1);
			placedItem(helper, player, battery, "première base");
			helper.setBlock(battery.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
			ShipLimits.Count count = count(scene, player);
			helper.assertValueEqual(count.tally().bases(), 1, "bases comptées");
			helper.assertValueEqual(count.total(), 1, "total");
			helper.assertValueEqual(ShipLimitGameTests.run(scene.server, player.createCommandSourceStack(), "spacecraft ship limit"), 1,
				"commande");
			Component status = ShipLimitGameTests.lastComponent(helper, player.messages, STATUS);
			TranslatableContents line = ShipLimitGameTests.find(status, LIST_BASE);
			helper.assertTrue(line != null, "ligne de la base : " + status.getString());
			BlockPos anchor = helper.absolutePos(battery);
			Object[] args = line.getArgs();
			helper.assertValueEqual(List.of(args[1], args[2], args[3]), List.<Object>of(anchor.getX(), anchor.getY(), anchor.getZ()), "ancre");
			helper.assertValueEqual(args[4], 1, "blocs fonctionnels");
			helper.assertTrue(ShipLimitGameTests.find(status, BASES_ONE) != null && ShipLimitGameTests.find(status, SHIPS_MANY) != null,
				"détail « 0 vaisseaux, 1 base » : " + status.getString());
		});
	}

	// --- 2 : nouvelle base refusée sans rien consommer ----------------------------------------------------------------

	/**
	 * Méta « 1 », une base : une batterie posée à l'écart par l'objet de bloc est refusée ({@code FAIL}, rien posé, pile intacte,
	 * 1/1) ; par l'outil de construction aussi, sans prélever sa première unité.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void newSeparateBaseRefusedWithoutConsuming(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("baserefused", false);
			limited(scene, player, "1");
			baseOf(helper, new BlockPos(1, 1, 1), player);
			helper.assertValueEqual(count(scene, player).total(), 1, "à sa limite");
			refusedItem(helper, player, new BlockPos(5, 1, 5), 1, 1, "objet de bloc");

			BlockPos target = new BlockPos(5, 1, 3);
			BlockPos support = helper.absolutePos(target.below());
			helper.setBlock(target.below(), Blocks.STONE);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.BATTERY),
				ConstructionSelectPayload.AUTO), "sélection de l'outil");
			Item unit = ConstructionDefinitions.get(ModBlocks.BATTERY.defaultBlockState()).unit(0);
			player.getInventory().add(new ItemStack(unit, 3));
			int before = player.getInventory().countItem(unit);
			player.overlays.clear();
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(support).add(0.0, 0.5, 0.0), Direction.UP, support, false)));
			helper.assertBlockNotPresent(ModBlocks.BATTERY, target);
			helper.assertValueEqual(player.getInventory().countItem(unit), before, "outil : unité non prélevée");
			ShipLimitGameTests.assertRefusal(helper, ShipLimitGameTests.lastComponent(helper, player.overlays, REACHED_BASE), REACHED_BASE,
				1, 1, "outil de construction");
			helper.assertValueEqual(count(scene, player).total(), 1, "compte inchangé");
		});
	}

	// --- 3 : agrandir passe toujours ----------------------------------------------------------------------------------

	/**
	 * Méta « 1 », une base : une batterie au bout d'une chaîne de trois blocs d'armure partie de la base est posée ; un tube de
	 * convoyeur posé contre la base, puis une batterie contre lui dans le même tick (tube pas encore indexé), aussi. Une base.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void extendingIsAlwaysAllowedThroughArmor(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("baseextend", false);
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				baseOf(helper, new BlockPos(1, 1, 1), player);
				helper.assertValueEqual(count(scene, player).total(), 1, "à sa limite");
				for (int x = 2; x <= 4; x++) {
					helper.setBlock(new BlockPos(x, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
				}
				placedItem(helper, player, new BlockPos(5, 1, 1), "au bout de l'armure");
				helper.setBlock(new BlockPos(1, 1, 2), ModBlocks.CONVEYOR_TUBE);
				placedItem(helper, player, new BlockPos(1, 1, 3), "contre un tube pas encore indexé");
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, new BlockPos(1, 1, 1), new BlockPos(5, 1, 1))
				&& sameGrid(helper, new BlockPos(1, 1, 1), new BlockPos(1, 1, 3)), "une seule grille"))
			.thenExecute(scene.last(() -> helper.assertValueEqual(count(scene, player).tally().bases(), 1, "toujours une base")))
			.thenSucceed();
	}

	// --- 4 : fusion -------------------------------------------------------------------------------------------------

	/** Méta « 2 », deux bases reliées par de l'armure : une seule après reconstruction ; une nouvelle base séparée passe. */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void mergingBasesLowersTheCount(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("basemerge", false);
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "2");
				baseOf(helper, new BlockPos(1, 1, 1), player);
				baseOf(helper, new BlockPos(3, 1, 1), player);
				helper.assertValueEqual(count(scene, player).tally().bases(), 2, "deux bases");
				helper.setBlock(new BlockPos(2, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, new BlockPos(1, 1, 1), new BlockPos(3, 1, 1)), "grilles fusionnées"))
			.thenExecute(scene.last(() -> {
				helper.assertValueEqual(count(scene, player).tally().bases(), 1, "fusion : une base");
				placedItem(helper, player, new BlockPos(5, 1, 5), "nouvelle base sous la limite");
				helper.setBlock(new BlockPos(5, 2, 5), ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.assertValueEqual(count(scene, player).tally().bases(), 2, "deux bases");
			}))
			.thenSucceed();
	}

	// --- 5 : scission -------------------------------------------------------------------------------------------------

	/**
	 * Deux batteries surmontées d'armure et reliées par une autre (une base), méta « 1 » : ce lien retiré, deux bases, rien de
	 * supprimé ; une troisième refusée.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void splitRaisesTheCountWithoutRefusal(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("basesplit", false);
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				baseOf(helper, new BlockPos(1, 1, 1), player);
				helper.setBlock(new BlockPos(2, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
				baseOf(helper, new BlockPos(3, 1, 1), player);
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, new BlockPos(1, 1, 1), new BlockPos(3, 1, 1)), "une grille"))
			.thenExecute(scene.guard(() -> {
				helper.assertValueEqual(count(scene, player).tally().bases(), 1, "une base");
				helper.setBlock(new BlockPos(2, 1, 1), Blocks.AIR);
			}))
			.thenWaitUntil(() -> helper.assertValueEqual(count(scene, player).tally().bases(), 2, "scission : deux bases"))
			.thenExecute(scene.last(() -> {
				helper.assertBlockPresent(ModBlocks.BATTERY, new BlockPos(1, 1, 1));
				helper.assertBlockPresent(ModBlocks.BATTERY, new BlockPos(3, 1, 1));
				refusedItem(helper, player, new BlockPos(5, 1, 5), 2, 1, "au-dessus de la limite");
			}))
			.thenSucceed();
	}

	// --- 5 bis : bases d'un seul bloc -----------------------------------------------------------------------------------

	/** Bloc d'armure posé par l'objet de bloc, sur une pierre ; {@code allowed} : posé, sinon refusé (rien consommé). */
	private static void armorItem(GameTestHelper helper, Probe player, BlockPos relative, boolean allowed, String what) {
		player.overlays.clear();
		InteractionResult result = useItem(helper, player, relative, new ItemStack(ModBlocks.LIGHT_ARMOR_BLOCK.asItem(), 2));
		helper.assertValueEqual(result.consumesAction(), allowed, what + " : " + result + " " + player.overlays);
		helper.assertValueEqual(helper.getBlockState(relative).is(ModBlocks.LIGHT_ARMOR_BLOCK), allowed, what + " : bloc");
		helper.assertValueEqual(player.getMainHandItem().getCount(), allowed ? 1 : 2, what + " : pile");
	}

	/**
	 * Bases d'un seul bloc (2026-12-23), méta « 1 » : deux batteries isolées ne comptent pas ; une armure contre la première la fait
	 * compter ; à la limite, une armure ou une batterie contre la seconde est refusée (rien consommé), mais pas pour un autre joueur,
	 * ni un bloc qui la relie à la première. Un petit réacteur seul (8 cases) ne compte pas non plus. La première réduite à sa
	 * batterie ne compte plus : la seconde peut grandir aussitôt.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void singleBlockBasesDoNotCount(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("basesingle", false);
		Probe other = scene.player("baseother", false);
		BlockPos first = new BlockPos(1, 1, 1);
		BlockPos second = new BlockPos(4, 1, 1);
		BlockPos third = new BlockPos(1, 1, 6);
		BlockPos reactor = new BlockPos(5, 1, 5);
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				limited(scene, other, "5");
				placedItem(helper, player, first, "première batterie");
				placedItem(helper, player, second, "seconde batterie, la première ne comptant pas");
				placedItem(helper, player, third, "troisième");
				helper.assertTrue(ConstructionService.placeFrame(ConstructionTests.context(helper, reactor), helper.absolutePos(reactor),
					ModBlocks.SMALL_REACTOR.defaultBlockState(), ShipSizeGameTests.STOCKED, player, ItemStack.EMPTY).placed(), "réacteur posé");
				helper.assertValueEqual(count(scene, player).total(), 0, "quatre bases d'un seul bloc : aucune ne compte");
				helper.assertValueEqual(BaseRegistry.get(scene.server).ownedBy(player.getUUID()).size(), 4, "toutes suivies");

				armorItem(helper, player, first.west(), true, "deuxième bloc sous la limite");
				helper.assertValueEqual(count(scene, player).total(), 1, "deux blocs : elle compte");
				armorItem(helper, player, second.north(), false, "deuxième bloc à la limite");
				ShipLimitGameTests.assertRefusal(helper, ShipLimitGameTests.lastComponent(helper, player.overlays, REACHED_GROW), REACHED_GROW, 1, 1,
					"armure");
				InteractionResult battery = useItem(helper, player, second.north(), new ItemStack(ModBlocks.BATTERY.asItem(), 2));
				helper.assertValueEqual(battery, InteractionResult.FAIL, "batterie contre la seconde");
				helper.assertValueEqual(player.getMainHandItem().getCount(), 2, "batterie non consommée");
				armorItem(helper, player, first.north(), true, "agrandir la première");
				armorItem(helper, other, third.west(), true, "un autre joueur n'est pas concerné");
				helper.assertValueEqual(count(scene, player).total(), 2, "la troisième compte, agrandie par un autre");
				helper.setBlock(third.west(), Blocks.AIR);
				helper.assertValueEqual(count(scene, player).total(), 1, "la troisième réduite à un bloc");

				// La première réduite à sa batterie : le compte baisse, le refus mémorisé est oublié.
				armorItem(helper, player, second.north(), false, "toujours à la limite");
				helper.setBlock(first.west(), Blocks.AIR);
				helper.setBlock(first.north(), Blocks.AIR);
				helper.assertValueEqual(count(scene, player).total(), 0, "la première réduite à un bloc");
				armorItem(helper, player, second.north(), true, "la seconde peut grandir");
				helper.assertValueEqual(count(scene, player).total(), 1, "la seconde compte");
				// Un bloc qui relie la première à la seconde (qui compte) : jamais refusé.
				armorItem(helper, player, new BlockPos(3, 1, 1), true, "contre la seconde");
				armorItem(helper, player, new BlockPos(2, 1, 1), true, "relie la première");
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, first, second), "une seule grille"))
			.thenExecute(scene.last(() -> {
				helper.assertValueEqual(count(scene, player).total(), 1, "bases reliées : une");
				// Base d'un seul bloc à la limite : l'assembler ferait un vaisseau de plus à agrandir.
				ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(third), player);
				helper.assertFalse(assembled.success(), "assemblage d'une base d'un seul bloc à la limite");
				scene.meta(player.getUUID(), "2");
				assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(third), player);
				helper.assertTrue(assembled.success(), "sous la limite : " + assembled.message().getString());
				ShipEntity ship = scene.keep(assembled.ship());
				helper.assertValueEqual(count(scene, player).total(), 1, "vaisseau d'un seul bloc : ne compte pas");
				scene.meta(player.getUUID(), "1");
				ShipOperationResult disassembled = ShipDisassembler.disassemble(ship, player);
				helper.assertTrue(disassembled.success(), "désassemblé à la limite : " + disassembled.message().getString());
			}))
			.thenSucceed();
	}

	/**
	 * Une batterie posée contre une batterie toute neuve (grille pas encore refaite, {@link StaticGridManager#REBUILD_COOLDOWN}) : la
	 * base compte tout de suite, une autre paire est refusée dans le même tick.
	 */
	@GameTest(environment = LIMITS, maxTicks = 60)
	public void secondFunctionalBlockCountsAtOnce(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("baseatonce", false);
		BlockPos first = new BlockPos(1, 1, 1);
		BlockPos second = new BlockPos(5, 1, 1);
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				placedItem(helper, player, first, "première");
				placedItem(helper, player, second, "seconde");
				helper.assertValueEqual(count(scene, player).total(), 0, "deux batteries isolées");
				placedItem(helper, player, first.east(), "contre la première");
				helper.assertFalse(sameGrid(helper, first, first.east()), "grille pas encore refaite");
				helper.assertValueEqual(count(scene, player).total(), 1, "la première compte déjà");
				InteractionResult refused = useItem(helper, player, second.east(), new ItemStack(ModBlocks.BATTERY.asItem(), 2));
				helper.assertValueEqual(refused, InteractionResult.FAIL, "contre la seconde, dans le même tick");
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, first, first.east()), "grille refaite"))
			.thenExecute(scene.last(() -> helper.assertValueEqual(count(scene, player).total(), 1, "toujours une")))
			.thenSucceed();
	}

	/**
	 * Rotor seul posé dans le monde (un seul bloc, non compté) : à la limite, sa première tête est refusée (rien de prélevé) ; sous la
	 * limite, le groupe compte pour un, quoi qu'on construise sur la tête. Détacher la tête, la rattacher ou assembler le rotor ne
	 * change pas le compte : permis à la limite.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void singleRotorBaseCountsOnceItCarriesAHead(GameTestHelper helper) {
		singleBaseCountsOnceItCarriesAHead(helper, ModBlocks.ROTOR, JointKind.ROTOR, "baserotor");
	}

	/** Même règle pour le piston à sa vraie taille : ses deux cases font un seul bloc, la base et sa tête une seule grille. */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void singleSizedPistonCountsOnceItCarriesAHead(GameTestHelper helper) {
		singleBaseCountsOnceItCarriesAHead(helper, ModBlocks.PISTON_1X1X2, JointKind.PISTON, "basepiston");
	}

	private static void singleBaseCountsOnceItCarriesAHead(GameTestHelper helper, Block block, JointKind kind, String name) {
		Scene scene = new Scene(helper);
		Probe player = scene.player(name, false);
		BlockPos pos = new BlockPos(3, 1, 3);
		JointTests.placeBase(helper, pos, block, Direction.UP);
		JointBaseBlockEntity base = helper.getBlockEntity(pos, JointBaseBlockEntity.class);
		base.setAutoHead(false);
		base.setPlacer(player.getUUID(), player.getScoreboardName());
		Item unit = ConstructionDefinitions.get(ModBlocks.jointHead(kind)).unit(0);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(base.gridContext() != null && base.isFunctional(), "grille de la base"))
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				scene.assembled(player, 0, "vaisseau du joueur");
				helper.assertValueEqual(count(scene, player).total(), 1, "rotor seul : non compté");
				player.getInventory().add(new ItemStack(unit, 3));
				helper.assertValueEqual(JointHeads.attachOrAdd(base, base.gridContext(), player), JointHeads.Result.SHIP_LIMIT, "tête à la limite");
				ShipLimitGameTests.assertRefusal(helper, ShipLimitGameTests.lastComponent(helper, player.overlays, REACHED_GROW), REACHED_GROW, 1, 1,
					"tête à la limite");
				helper.assertValueEqual(JointHeads.autoHead(base, base.gridContext()), JointHeads.Result.SHIP_LIMIT, "automatique");
				helper.assertValueEqual(player.getInventory().countItem(unit), 3, "rien pris dans l'inventaire");
				helper.assertFalse(base.hasHead(), "aucune tête créée");

				scene.meta(player.getUUID(), "2");
				helper.assertValueEqual(JointHeads.attachOrAdd(base, base.gridContext(), player), JointHeads.Result.SPAWNED, "sous la limite");
				head[0] = scene.keep(JointTests.requireHead(helper, base));
				helper.assertValueEqual(count(scene, player).total(), 2, "le groupe compte aussitôt");
				head[0].setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertValueEqual(count(scene, player).total(), 2, "toujours pour un");
			}))
			.thenWaitUntil(() -> helper.assertTrue(JointTests.clusterJoint(head[0]) != null, "groupe formé"))
			.thenExecute(scene.guard(() -> {
				helper.assertValueEqual(count(scene, player).total(), 2, "après les passages suivants");
				helper.assertTrue(base.configure(player, JointBaseBlockEntity.FIELD_ATTACHED, new ConfigValue.Bool(false)),
					"détachement à la limite : la tête prend la place du rotor, " + player.overlays);
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				helper.assertValueEqual(count(scene, player).tally().bases(), 0, "rotor de nouveau seul");
				helper.assertValueEqual(count(scene, player).total(), 2, "la tête compte à sa place");
				helper.assertTrue(JointHeads.attachAligned(base, base.gridContext()), "rattachée à la limite");
				helper.assertValueEqual(count(scene, player).total(), 2, "de nouveau un groupe");
				ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(pos), player);
				helper.assertTrue(assembled.success(), "assemblé à la limite : " + assembled.message().getString());
				scene.keep(assembled.ship());
			}))
			// La grille d'un bloc tout juste posé quitte le registre après StaticGridManager.REBUILD_COOLDOWN.
			.thenWaitUntil(() -> helper.assertValueEqual(count(scene, player).tally().bases(), 0, "le rotor n'est plus une base"))
			.thenExecute(scene.last(() -> helper.assertValueEqual(count(scene, player).total(), 2, "compte inchangé")))
			.thenSucceed();
	}

	/**
	 * Vaisseau d'un seul bloc (non compté) désassemblé contre une base d'un seul bloc (non comptée) : la réunion compterait. Refusé à la
	 * limite, avec ou sans bloc fonctionnel à bord ; permis sous la limite, où le compte monte de un.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void disassemblingAgainstASingleBlockBaseIsRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("basejoin", false);
		BlockPos battery = new BlockPos(5, 1, 5);
		placedBy(helper, battery, ModBlocks.BATTERY, player);
		ShipEntity[] functional = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(grids(helper).gridAt(helper.absolutePos(battery)) != null, "grille de la batterie"))
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				scene.assembled(player, 0, "vaisseau du joueur");
				ShipEntity armor = singleBlockShip(scene, player, battery.south(), ModBlocks.LIGHT_ARMOR_BLOCK);
				functional[0] = singleBlockShip(scene, player, battery.north(), ModBlocks.BATTERY);
				helper.assertValueEqual(count(scene, player).total(), 1, "ni la batterie ni les vaisseaux d'un seul bloc");
				for (ShipEntity ship : List.of(armor, functional[0])) {
					ShipOperationResult refused = ShipDisassembler.disassemble(ship, player);
					helper.assertFalse(refused.success(), "désassemblé à la limite contre une batterie seule");
					ShipLimitGameTests.assertRefusal(helper, refused.message(), REACHED_DISASSEMBLE_BASE, 2, 1, "désassemblage");
					helper.assertFalse(ship.isRemoved(), "vaisseau intact");
				}
				scene.meta(player.getUUID(), "2");
				ShipOperationResult joined = ShipDisassembler.disassemble(armor, player);
				helper.assertTrue(joined.success(), "sous la limite : " + joined.message().getString());
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, battery, battery.south()), "une seule grille"))
			.thenExecute(scene.guard(() -> {
				helper.assertValueEqual(count(scene, player).total(), 2, "la réunion compte");
				ShipOperationResult grown = ShipDisassembler.disassemble(functional[0], player);
				helper.assertTrue(grown.success(), "agrandir une base qui compte, à la limite : " + grown.message().getString());
			}))
			.thenExecute(scene.last(() -> helper.assertValueEqual(count(scene, player).total(), 2, "toujours une base")))
			.thenSucceed();
	}

	/**
	 * Un bloc de plusieurs cases compte pour un bloc fonctionnel, sur sa case principale, et seulement s'il a une block entity. Un moteur de
	 * deux cases désassemblé contre la batterie seule d'un autre joueur est à égalité avec elle : la base reste à l'autre, rien n'est refusé
	 * au premier, à sa limite (compté deux fois, il l'aurait prise). À la pose, le train d'atterrissage de six cases, sans block entity, ne
	 * commence pas de base ; la balise en commence une, qu'on la pose par sa case principale ou par l'autre.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void sizedBlocksCountAsOneFunctionalBlock(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("sizedlimit", false);
		Probe other = scene.player("sizedother", false);
		BlockPos battery = new BlockPos(5, 1, 5);
		placedBy(helper, battery, ModBlocks.BATTERY, other);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(grids(helper).gridAt(helper.absolutePos(battery)) != null, "grille de la batterie"))
			.thenExecute(scene.last(() -> {
				limited(scene, player, "1");
				scene.assembled(player, 0, "vaisseau du joueur");
				BlockPos alone = helper.absolutePos(new BlockPos(2, 5, 2));
				for (int part = 0; part < 6; part++) {
					BlockState gear = Footprints.block(ModBlocks.LANDING_GEAR_1X3X2).cellState(
						Footprints.mainState(ModBlocks.LANDING_GEAR_1X3X2, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE), part);
					helper.assertTrue(ShipLimits.baseRefusal(helper.getLevel(), alone, gear, player) == null, "train d'atterrissage refusé, case " + part);
				}
				for (int part = 0; part < 2; part++) {
					BlockState beacon = Footprints.block(ModBlocks.BEACON_1X2X1).cellState(
						Footprints.mainState(ModBlocks.BEACON_1X2X1, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE), part);
					ShipLimitGameTests.assertRefusal(helper, ShipLimits.baseRefusal(helper.getLevel(), alone.above(part), beacon, player), REACHED_BASE, 1, 1,
						"balise, case " + part);
				}
				ShipBlockStorage storage = new ShipBlockStorage();
				Footprints.put(storage, ModBlocks.HYDROGEN_ENGINE_1X1X2, BlockPos.ZERO, ShapeOrientation.NORTH_UP);
				ShipEntity engine = scene.keep(TopologyTests.spawn(helper, storage, battery.north(2)));
				engine.setOwner(player.getUUID(), player.getScoreboardName());
				ShipOperationResult landed = ShipDisassembler.disassemble(engine, player);
				helper.assertTrue(landed.success(), "un seul bloc fonctionnel, à égalité avec la batterie : " + landed.message().getString());
			}))
			.thenSucceed();
	}

	/** Vaisseau d'un seul bloc du joueur, à l'arrêt en {@code relative}. */
	private static ShipEntity singleBlockShip(Scene scene, Probe player, BlockPos relative, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, block.defaultBlockState());
		ShipEntity ship = scene.keep(TopologyTests.spawn(scene.helper, storage, relative));
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		return ship;
	}

	/**
	 * Base à trois têtes (rotor, charnière, piston), à la limite : assemblée puis désassemblée, elle compte toujours pour un, et ses
	 * têtes, qui portent chacune un bloc, restent des sous-grilles.
	 */
	@GameTest(environment = LIMITS, maxTicks = 300)
	public void articulatedBaseConvertsBothWaysAtTheLimit(GameTestHelper helper) {
		articulatedBaseConvertsBothWays(helper, ModBlocks.PISTON, "basejoints");
	}

	/** Même base, avec un piston à sa vraie taille qui traverse le pont. */
	@GameTest(environment = LIMITS, maxTicks = 300)
	public void articulatedBaseWithASizedPistonConvertsBothWaysAtTheLimit(GameTestHelper helper) {
		articulatedBaseConvertsBothWays(helper, ModBlocks.PISTON_1X1X2, "basesizedjoints");
	}

	private static void articulatedBaseConvertsBothWays(GameTestHelper helper, Block piston, String name) {
		Scene scene = new Scene(helper);
		Probe player = scene.player(name, false);
		for (int x = 1; x < 6; x++) {
			helper.setBlock(new BlockPos(x, 1, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		List<JointBaseBlockEntity> bases = List.of(loneBase(helper, new BlockPos(1, 2, 3), ModBlocks.ROTOR, player),
			loneBase(helper, new BlockPos(3, 2, 3), ModBlocks.HINGE, player), loneBase(helper, new BlockPos(5, 2, 3), piston, player));
		List<ShipEntity> heads = new ArrayList<>();
		ShipEntity[] ship = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(bases.stream().allMatch(base -> base.gridContext() != null && base.isFunctional())
				&& sameGrid(helper, new BlockPos(1, 2, 3), new BlockPos(5, 2, 3)), "une seule grille"))
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				for (JointBaseBlockEntity base : bases) {
					helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête " + base.gridPos());
					ShipEntity head = scene.keep(JointTests.requireHead(helper, base));
					head.setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
					heads.add(head);
				}
			}))
			.thenWaitUntil(() -> helper.assertTrue(heads.stream().allMatch(head -> JointTests.clusterJoint(head) != null), "groupe formé"))
			.thenExecute(scene.guard(() -> {
				helper.assertValueEqual(count(scene, player).total(), 1, "à sa limite");
				ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 1, 3)), player);
				helper.assertTrue(assembled.success(), "assemblée à la limite : " + assembled.message().getString());
				ship[0] = scene.keep(assembled.ship());
			}))
			.thenWaitUntil(() -> {
				ShipLimits.Count count = count(scene, player);
				helper.assertTrue(count.tally().world() == 1 && count.tally().bases() == 0, "un seul vaisseau : " + count.tally());
			})
			.thenExecuteAfter(SETTLE_TICKS, scene.guard(() -> {
				helper.assertValueEqual(count(scene, player).total(), 1, "un vaisseau et ses trois têtes");
				helper.assertTrue(heads.stream().allMatch(head -> !head.isRemoved() && head.dock().isSubgrid()), "têtes du vaisseau");
				ShipOperationResult disassembled = ShipDisassembler.disassemble(ship[0], player);
				helper.assertTrue(disassembled.success(), "désassemblé à la limite : " + disassembled.message().getString());
			}))
			.thenWaitUntil(() -> {
				ShipLimits.Count count = count(scene, player);
				helper.assertTrue(count.tally().world() == 0 && count.tally().bases() == 1, "une seule base : " + count.tally());
			})
			.thenExecuteAfter(SETTLE_TICKS, scene.last(() -> {
				helper.assertValueEqual(count(scene, player).total(), 1, "une base et ses trois têtes");
				helper.assertTrue(heads.stream().allMatch(head -> !head.isRemoved() && head.dock().isSubgrid()), "têtes de la base");
			}))
			.thenSucceed();
	}

	/** Base d'articulation seule de sa grille, du joueur, sans tête automatique. */
	private static JointBaseBlockEntity loneBase(GameTestHelper helper, BlockPos relative, Block block, Probe owner) {
		JointTests.placeBase(helper, relative, block, Direction.UP);
		JointBaseBlockEntity base = helper.getBlockEntity(relative, JointBaseBlockEntity.class);
		base.setAutoHead(false);
		base.setPlacer(owner.getUUID(), owner.getScoreboardName());
		return base;
	}

	/**
	 * Rotor seul d'un joueur, tête d'un autre : le rotor qui cesse de compter ne compense pas la tête libérée, chacun a son compte.
	 * Refusé à la limite du propriétaire de la tête, quelle que soit celle du poseur du rotor.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void detachingSomeoneElsesHeadChecksItsOwner(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe poser = scene.player("rotorposer", false);
		Probe headOwner = scene.player("headowner", false);
		JointBaseBlockEntity base = loneBase(helper, new BlockPos(3, 1, 3), ModBlocks.ROTOR, poser);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(base.gridContext() != null && base.isFunctional(), "grille du rotor"))
			.thenExecute(scene.last(() -> {
				limited(scene, poser, "1");
				limited(scene, headOwner, "1");
				helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête");
				ShipEntity head = scene.keep(JointTests.requireHead(helper, base));
				head.setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertTrue(JointHeads.detachRefusal(base, base.gridContext()) == null, "même propriétaire : le compte ne change pas");
				head.setOwner(headOwner.getUUID(), headOwner.getScoreboardName());
				helper.assertTrue(JointHeads.detachRefusal(base, base.gridContext()) == null, "propriétaire de la tête sous sa limite");
				scene.assembled(headOwner, 0, "vaisseau du propriétaire de la tête");
				ShipLimitGameTests.assertRefusal(helper, JointHeads.detachRefusal(base, base.gridContext()), REACHED_DETACH, 1, 1,
					"propriétaire de la tête à sa limite");
			}))
			.thenSucceed();
	}

	/**
	 * Tête déchargée : son propriétaire et sa taille viennent du registre. Une tête d'un seul bloc ne compterait pas ; le lien périmé
	 * d'un vaisseau qui n'est plus cette tête (déjà libre, déjà compté) n'est jamais refusé.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void detachingAnUnloadedHeadReadsTheRegistry(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("unloadedhead", false);
		BlockPos pos = new BlockPos(3, 1, 3);
		JointBaseBlockEntity base = loneBase(helper, pos, ModBlocks.ROTOR, player);
		helper.setBlock(pos.west(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, pos, pos.west()) && base.isFunctional(), "grille du rotor"))
			.thenExecute(scene.last(() -> {
				limited(scene, player, "1");
				helper.assertValueEqual(count(scene, player).total(), 1, "la base, à la limite");
				ShipEntity unloaded = scene.unloaded(helper.getLevel(), player.getUUID(), player.getScoreboardName(),
					new Endpoint.WorldEndpoint(helper.getLevel().dimension(), base.gridPos()));
				base.setWorldLink(link(base, unloaded.getUUID()));
				ShipLimitGameTests.assertRefusal(helper, JointHeads.detachRefusal(base, base.gridContext()), REACHED_DETACH, 1, 1, "tête déchargée");
				unloaded.setBlockState(BlockPos.ZERO.above(), Blocks.AIR.defaultBlockState());
				ShipRegistry.get(scene.server).update(unloaded);
				helper.assertTrue(JointHeads.detachRefusal(base, base.gridContext()) == null, "tête nue déchargée");

				scene.meta(player.getUUID(), "3");
				ShipEntity free = scene.assembled(player, 0, "vaisseau libre");
				scene.meta(player.getUUID(), "1");
				base.setWorldLink(link(base, free.getUUID()));
				helper.assertTrue(JointHeads.detachRefusal(base, base.gridContext()) == null, "lien périmé vers un vaisseau déjà libre");
				base.setWorldLink(null);
			}))
			.thenSucceed();
	}

	private static WorldJointLink link(JointBaseBlockEntity base, UUID ship) {
		return new WorldJointLink(ship, BlockPos.ZERO, JointAxis.spawn(JointKind.ROTOR, base.gridPos(), Direction.UP), LocalTransform.IDENTITY);
	}

	// --- 6 : base déchargée -------------------------------------------------------------------------------------------

	/** Une base du joueur notée au registre, loin dans le Nether (chunk jamais chargé) : elle compte et refuse ; retirée, la pose passe. */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void unloadedBaseCounts(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("baseunloaded", false);
		long[] id = new long[1];
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				BlockPos far = new BlockPos(-29_000, 64, 29_000);
				helper.assertTrue(scene.server.getLevel(Level.NETHER).getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null,
					"chunk non chargé");
				BaseRegistry registry = BaseRegistry.get(scene.server);
				id[0] = registry.create(Level.NETHER, far, new LongOpenHashSet(new long[] {ChunkPos.pack(far.getX() >> 4, far.getZ() >> 4)}),
					Optional.of(player.getUUID()), 1, false);
				scene.onClose(() -> registry.remove(id[0]));
				helper.assertValueEqual(count(scene, player).tally().bases(), 1, "base déchargée comptée");
				refusedItem(helper, player, new BlockPos(5, 1, 5), 1, 1, "base déchargée");
			}))
			// Refus mémorisé un instant par propriétaire (soudeuse bloquée) : la pose suivante attend qu'il expire.
			.thenExecuteAfter(ShipLimits.BASE_REFUSAL_MEMO_TICKS + 1, scene.last(() -> {
				BaseRegistry.get(scene.server).remove(id[0]);
				helper.assertValueEqual(count(scene, player).total(), 0, "base retirée");
				placedItem(helper, player, new BlockPos(5, 1, 5), "sans la base déchargée");
			}))
			.thenSucceed();
	}

	// --- 7 : base à cheval sur des chunks chargés et non chargés ------------------------------------------------------

	/**
	 * Base à cheval sur deux chunks forcés du Nether (loin de tout autre test), cachés puis montrés aux grilles par la couture
	 * {@link TestHooks#setChunkHidden} : B caché, A caché, A montré, B montré. Le compte reste à 1 à chaque tick, jamais 0 ni 2 ;
	 * l'identifiant de la base ne change pas, et son emprise couvre les deux chunks à la fin.
	 */
	@GameTest(environment = LIMITS, maxTicks = 800)
	public void partiallyLoadedBaseCountsOnce(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("basepartial", false);
		ServerLevel nether = scene.server.getLevel(Level.NETHER);
		helper.assertTrue(nether != null, "Nether absent");
		// Bord entre les chunks A (300, 300) et B (301, 300), propres à ce test.
		BlockPos inA = new BlockPos(4815, 100, 4808);
		BlockPos inB = inA.east();
		long chunkA = ChunkPos.pack(inA.getX() >> 4, inA.getZ() >> 4);
		long chunkB = ChunkPos.pack(inB.getX() >> 4, inB.getZ() >> 4);
		long[] id = new long[1];
		scene.onClose(() -> {
			TestHooks.setChunkHidden(Level.NETHER, chunkA, false);
			TestHooks.setChunkHidden(Level.NETHER, chunkB, false);
			nether.setBlock(inA, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			nether.setBlock(inB, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			if (id[0] != 0L) {
				BaseRegistry.get(scene.server).remove(id[0]);
			}
			ChunkPos center = ChunkPos.containing(inB);
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					nether.setChunkForced(center.x() + dx, center.z() + dz, false);
				}
			}
		});
		Runnable once = () -> {
			List<BaseRegistry.Base> bases = BaseRegistry.get(scene.server).ownedBy(player.getUUID());
			helper.assertValueEqual(count(scene, player).tally().bases(), 1, "une seule base, à chaque tick");
			helper.assertValueEqual(bases.getFirst().id(), id[0], "même identifiant");
		};
		StaticGridManager manager = StaticGridManager.get(nether);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, Vec3.atCenterOf(inB)), "chunks du Nether prêts"))
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "5");
				for (BlockPos pos : List.of(inA, inB)) {
					nether.setBlock(pos, ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
					((SEBlockEntity) nether.getBlockEntity(pos)).setPlacer(player.getUUID(), player.getScoreboardName());
				}
				helper.assertValueEqual(count(scene, player).tally().bases(), 1, "une base à cheval");
				BaseRegistry.Base base = BaseRegistry.get(scene.server).ownedBy(player.getUUID()).getFirst();
				id[0] = base.id();
				helper.assertValueEqual(Set.copyOf(base.chunks()), Set.of(chunkA, chunkB), "emprise");
				TestHooks.setChunkHidden(Level.NETHER, chunkB, true);
				manager.simulateChunkAccessibility(chunkB, false);
			}))
			.thenExecuteFor(SETTLE_TICKS, scene.guard(once))
			.thenExecute(scene.guard(() -> {
				helper.assertTrue(manager.gridAt(inA) != null && manager.gridAt(inB) == null, "B caché : grille partielle sur A");
				TestHooks.setChunkHidden(Level.NETHER, chunkA, true);
				manager.simulateChunkAccessibility(chunkA, false);
			}))
			.thenExecuteFor(SETTLE_TICKS, scene.guard(once))
			.thenExecute(scene.guard(() -> {
				helper.assertTrue(manager.gridAt(inA) == null, "A et B cachés : plus de grille");
				TestHooks.setChunkHidden(Level.NETHER, chunkA, false);
				manager.simulateChunkAccessibility(chunkA, true);
			}))
			.thenExecuteFor(SETTLE_TICKS, scene.guard(once))
			.thenExecute(scene.guard(() -> {
				TestHooks.setChunkHidden(Level.NETHER, chunkB, false);
				manager.simulateChunkAccessibility(chunkB, true);
			}))
			.thenExecuteFor(SETTLE_TICKS, scene.guard(once))
			.thenExecute(scene.last(() -> {
				StaticGrid grid = manager.gridAt(inA);
				helper.assertTrue(grid != null && grid == manager.gridAt(inB), "B montré : une grille complète");
				helper.assertValueEqual(Set.copyOf(BaseRegistry.get(scene.server).get(id[0]).chunks()), Set.of(chunkA, chunkB),
					"emprise sur les deux chunks");
			}))
			.thenSucceed();
	}

	// --- 8 : propriétaire majoritaire ---------------------------------------------------------------------------------

	/**
	 * A pose deux batteries, B une contre elles (B à sa limite : un agrandissement passe toujours) : la base est à A. Égalité : à
	 * A. Une de plus pour B : à B, les comptes suivent. Un poseur changé (comme {@code /spacecraft owner transfer}) bascule aussi
	 * la majorité, sans reconstruire la grille.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void majorityOwnerAndTie(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe a = scene.player("majoritya", false);
		Probe b = scene.player("majorityb", false);
		BlockPos first = new BlockPos(1, 1, 1);
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, a, "5");
				limited(scene, b, "1");
				placedBy(helper, first, ModBlocks.BATTERY, a);
				placedBy(helper, new BlockPos(2, 1, 1), ModBlocks.BATTERY, a);
				baseOf(helper, new BlockPos(1, 1, 5), b);
				helper.assertValueEqual(count(scene, b).total(), 1, "B à sa limite");
				placedItem(helper, b, new BlockPos(3, 1, 1), "B agrandit la base de A");
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, first, new BlockPos(3, 1, 1)), "batterie de B dans la grille"))
			.thenExecute(scene.guard(() -> {
				helper.assertValueEqual(StaticGridBases.ownerOfBaseAt(helper.getLevel(), helper.absolutePos(first)), Optional.of(a.getUUID()),
					"2 contre 1 : à A");
				helper.assertValueEqual(count(scene, a).tally().bases(), 1, "A");
				helper.assertValueEqual(count(scene, b).tally().bases(), 1, "B");
				placedItem(helper, b, new BlockPos(4, 1, 1), "égalité");
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, first, new BlockPos(4, 1, 1)), "deuxième batterie de B dans la grille"))
			.thenExecute(scene.guard(() -> {
				helper.assertValueEqual(StaticGridBases.ownerOfBaseAt(helper.getLevel(), helper.absolutePos(first)), Optional.of(a.getUUID()),
					"égalité : toujours à A");
				placedItem(helper, b, new BlockPos(5, 1, 1), "B passe devant");
			}))
			.thenWaitUntil(() -> helper.assertTrue(sameGrid(helper, first, new BlockPos(5, 1, 1)), "troisième batterie de B dans la grille"))
			.thenExecute(scene.last(() -> {
				helper.assertValueEqual(StaticGridBases.ownerOfBaseAt(helper.getLevel(), helper.absolutePos(first)), Optional.of(b.getUUID()),
					"3 contre 2 : à B");
				helper.assertValueEqual(count(scene, a).tally().bases(), 0, "A n'a plus de base");
				helper.assertValueEqual(count(scene, b).tally().bases(), 2, "B : deux bases, au-dessus de sa limite, rien de refusé");

				StaticGrid grid = grids(helper).gridAt(helper.absolutePos(first));
				helper.getBlockEntity(new BlockPos(5, 1, 1), SEBlockEntity.class).setPlacer(a.getUUID(), a.getScoreboardName());
				helper.assertValueEqual(StaticGridBases.ownerOfBaseAt(helper.getLevel(), helper.absolutePos(first)), Optional.of(a.getUUID()),
					"poseur changé : de nouveau à A");
				helper.assertTrue(grids(helper).gridAt(helper.absolutePos(first)) == grid, "sans reconstruction");
				helper.assertValueEqual(count(scene, a).tally().bases(), 1, "A");
				helper.assertValueEqual(count(scene, b).tally().bases(), 1, "B");
			}))
			.thenSucceed();
	}

	// --- 7 bis : déchargement réel -----------------------------------------------------------------------------------

	/** Écoute, une fois pour toutes, les déchargements du Nether (chunks, block entities, chunks devenus inaccessibles). */
	private static void listenToNetherUnloads() {
		if (unloadListeners) {
			return;
		}
		unloadListeners = true;
		ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
			if (level.dimension() == Level.NETHER) {
				UNLOADED_CHUNKS.add(chunk.getPos().pack());
			}
		});
		ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((blockEntity, level) -> {
			if (level.dimension() == Level.NETHER) {
				UNLOADED_BLOCK_ENTITY_CHUNKS.add(ChunkPos.pack(blockEntity.getBlockPos().getX() >> 4, blockEntity.getBlockPos().getZ() >> 4));
			}
		});
		ServerChunkEvents.FULL_CHUNK_STATUS_CHANGE.register((level, chunk, oldStatus, newStatus) -> {
			if (level.dimension() == Level.NETHER && !newStatus.isOrAfter(FullChunkStatus.FULL)) {
				INACCESSIBLE_CHUNKS.add(chunk.getPos().pack());
			}
		});
	}

	/**
	 * Revue 3, m2 : une base dans un chunk du Nether loin de tout, forcé puis libéré pour de vrai (sans la couture
	 * {@link TestHooks#setChunkHidden}) : le serveur le rend inaccessible ({@code FULL_CHUNK_STATUS_CHANGE}), décharge ses block
	 * entities ({@code BLOCK_ENTITY_UNLOAD}) puis le chunk ({@code CHUNK_UNLOAD}). La base reste comptée, une seule fois, à chaque
	 * tick ; forcé de nouveau, le chunk recharge sa grille et la base garde son identifiant et son emprise.
	 */
	@GameTest(environment = LIMITS, maxTicks = 2400)
	public void realUnloadKeepsTheBase(GameTestHelper helper) {
		listenToNetherUnloads();
		Scene scene = new Scene(helper);
		Probe player = scene.player("baseunload", false);
		ServerLevel nether = scene.server.getLevel(Level.NETHER);
		helper.assertTrue(nether != null, "Nether absent");
		// Chunk (600, 600), loin des autres tests du Nether ; un seul chunk forcé (ses voisins ne le gardent pas chargé).
		BlockPos first = new BlockPos(9604, 100, 9604);
		BlockPos second = first.east();
		ChunkPos chunk = ChunkPos.containing(first);
		long key = chunk.pack();
		long[] id = new long[1];
		boolean[] miscounted = new boolean[1];
		UNLOADED_CHUNKS.remove(key);
		UNLOADED_BLOCK_ENTITY_CHUNKS.remove(key);
		INACCESSIBLE_CHUNKS.remove(key);
		scene.onClose(() -> {
			nether.setChunkForced(chunk.x(), chunk.z(), true);
			nether.setBlock(first, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			nether.setBlock(second, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			nether.setChunkForced(chunk.x(), chunk.z(), false);
			if (id[0] != 0L) {
				BaseRegistry.get(scene.server).remove(id[0]);
			}
		});
		Runnable countedOnce = () -> {
			List<BaseRegistry.Base> bases = BaseRegistry.get(scene.server).ownedBy(player.getUUID());
			if (bases.size() != 1 || bases.getFirst().id() != id[0]) {
				miscounted[0] = true;
			}
		};
		helper.startSequence()
			.thenWaitUntil(() -> {
				nether.setChunkForced(chunk.x(), chunk.z(), true);
				if (nether.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(nether.getChunkSource().getChunkNow(chunk.x(), chunk.z()) != null, "chunk du Nether chargé");
			})
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "5");
				for (BlockPos pos : List.of(first, second)) {
					nether.setBlock(pos, ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
					((SEBlockEntity) nether.getBlockEntity(pos)).setPlacer(player.getUUID(), player.getScoreboardName());
				}
				helper.assertValueEqual(count(scene, player).tally().bases(), 1, "une base");
				id[0] = BaseRegistry.get(scene.server).ownedBy(player.getUUID()).getFirst().id();
				nether.setChunkForced(chunk.x(), chunk.z(), false);
			}))
			.thenWaitUntil(() -> {
				countedOnce.run();
				if (!UNLOADED_CHUNKS.contains(key)) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(UNLOADED_CHUNKS.contains(key), "chunk pas encore déchargé");
			})
			.thenExecute(scene.guard(() -> {
				helper.assertTrue(INACCESSIBLE_CHUNKS.contains(key), "FULL_CHUNK_STATUS_CHANGE vers inaccessible");
				helper.assertTrue(UNLOADED_BLOCK_ENTITY_CHUNKS.contains(key), "BLOCK_ENTITY_UNLOAD");
				helper.assertTrue(nether.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null, "déchargé");
				helper.assertFalse(miscounted[0], "compte différent de 1 pendant le déchargement");
				helper.assertValueEqual(count(scene, player).tally().bases(), 1, "base déchargée comptée");
			}))
			.thenExecuteFor(SETTLE_TICKS, scene.guard(countedOnce))
			.thenWaitUntil(() -> {
				countedOnce.run();
				nether.setChunkForced(chunk.x(), chunk.z(), true);
				StaticGrid grid = StaticGridManager.get(nether).gridAt(first);
				if (grid == null) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(grid != null && grid == StaticGridManager.get(nether).gridAt(second), "grille rechargée");
			})
			.thenExecuteFor(SETTLE_TICKS, scene.guard(countedOnce))
			.thenExecute(scene.last(() -> {
				helper.assertFalse(miscounted[0], "compte différent de 1 au rechargement");
				BaseRegistry.Base base = BaseRegistry.get(scene.server).get(id[0]);
				helper.assertTrue(base != null && base.chunks().equals(new LongOpenHashSet(new long[] {key})), "même base, même emprise : " + base);
			}))
			.thenSucceed();
	}

	/**
	 * Rotor seul avec sa tête, déchargé puis rechargé pour de vrai : il compte à chaque tick (sa tête est lue sur son lien enregistré,
	 * que le vaisseau soit chargé ou non), et la tête jamais.
	 */
	@GameTest(environment = LIMITS, maxTicks = 2400)
	public void realUnloadKeepsALoneRotorCounted(GameTestHelper helper) {
		listenToNetherUnloads();
		Scene scene = new Scene(helper);
		Probe player = scene.player("rotorunload", false);
		ServerLevel nether = scene.server.getLevel(Level.NETHER);
		helper.assertTrue(nether != null, "Nether absent");
		// Chunk (604, 600), à l'écart de realUnloadKeepsTheBase.
		BlockPos pos = new BlockPos(9672, 100, 9608);
		ChunkPos chunk = ChunkPos.containing(pos);
		long key = chunk.pack();
		UUID[] head = new UUID[1];
		String[] miscounted = new String[1];
		UNLOADED_CHUNKS.remove(key);
		scene.onClose(() -> {
			nether.setChunkForced(chunk.x(), chunk.z(), true);
			nether.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			if (head[0] != null) {
				if (nether.getEntity(head[0]) instanceof ShipEntity ship) {
					ship.discard();
				}
				ShipRegistry.get(scene.server).remove(head[0]);
			}
			nether.setChunkForced(chunk.x(), chunk.z(), false);
			for (BaseRegistry.Base base : List.copyOf(BaseRegistry.get(scene.server).ownedBy(player.getUUID()))) {
				BaseRegistry.get(scene.server).remove(base.id());
			}
		});
		Runnable countedOnce = () -> {
			ShipLimitRules.Tally tally = count(scene, player).tally();
			if (miscounted[0] == null && (tally.bases() != 1 || count(scene, player).total() != 1)) {
				miscounted[0] = tally.toString();
			}
		};
		helper.startSequence()
			.thenWaitUntil(() -> {
				nether.setChunkForced(chunk.x(), chunk.z(), true);
				if (nether.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(nether.getChunkSource().getChunkNow(chunk.x(), chunk.z()) != null, "chunk du Nether chargé");
				if (nether.getBlockEntity(pos) == null) {
					for (BlockPos around : BlockPos.betweenClosed(pos.offset(-1, -1, -1), pos.offset(1, 3, 1))) {
						nether.setBlock(around, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
					}
					nether.setBlock(pos, JointTests.base(ModBlocks.ROTOR, Direction.UP), Block.UPDATE_ALL);
					JointBaseBlockEntity placed = (JointBaseBlockEntity) nether.getBlockEntity(pos);
					placed.setAutoHead(false);
					placed.setPlacer(player.getUUID(), player.getScoreboardName());
				}
				JointBaseBlockEntity base = (JointBaseBlockEntity) nether.getBlockEntity(pos);
				if (!nether.isPositionEntityTicking(pos)) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(base.gridContext() != null && base.isFunctional() && nether.isPositionEntityTicking(pos), "grille du rotor");
			})
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "5");
				JointBaseBlockEntity base = (JointBaseBlockEntity) nether.getBlockEntity(pos);
				helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête");
				head[0] = JointHeads.headShip(base);
				helper.assertTrue(nether.getEntity(head[0]) instanceof ShipEntity, "tête visible");
				((ShipEntity) nether.getEntity(head[0])).setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertValueEqual(count(scene, player).total(), 1, "le groupe compte pour un");
			}))
			.thenExecuteAfter(5, scene.guard(() -> nether.setChunkForced(chunk.x(), chunk.z(), false)))
			.thenWaitUntil(() -> {
				countedOnce.run();
				if (!UNLOADED_CHUNKS.contains(key)) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(UNLOADED_CHUNKS.contains(key), "chunk pas encore déchargé");
			})
			.thenExecuteFor(SETTLE_TICKS, scene.guard(countedOnce))
			.thenWaitUntil(() -> {
				countedOnce.run();
				nether.setChunkForced(chunk.x(), chunk.z(), true);
				if (StaticGridManager.get(nether).gridAt(pos) == null || nether.getEntity(head[0]) == null) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(StaticGridManager.get(nether).gridAt(pos) != null, "grille rechargée");
				helper.assertTrue(nether.getEntity(head[0]) instanceof ShipEntity, "tête rechargée");
			})
			.thenExecuteFor(SETTLE_TICKS, scene.guard(countedOnce))
			.thenExecute(scene.last(() -> {
				helper.assertTrue(miscounted[0] == null, "compte différent de 1 : " + miscounted[0]);
				helper.assertTrue(((JointBaseBlockEntity) nether.getBlockEntity(pos)).hasHead(), "tête toujours reliée");
			}))
			.thenSucceed();
	}

	// --- 7 ter : base fantôme oubliée par un administrateur ----------------------------------------------------------

	/**
	 * Revue 3, m9 : une base fantôme (notée au registre, son chunk jamais chargé) compte. Le joueur en voit l'identifiant,
	 * cliquable ; un opérateur (niveau 2) le voit aussi, sans pouvoir oublier la base ; un administrateur (niveau 3) l'oublie avec
	 * {@code /spacecraft ship limit forget_base <id>}, puis l'identifiant est inconnu.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void ghostBaseIsForgottenByAnAdministrator(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("ghost", false);
			Probe operator = scene.player("ghostop", true);
			limited(scene, player, "1");
			BlockPos far = new BlockPos(-29_000, 64, 27_000);
			BaseRegistry registry = BaseRegistry.get(scene.server);
			long id = registry.create(Level.NETHER, far, new LongOpenHashSet(new long[] {ChunkPos.containing(far).pack()}),
				Optional.of(player.getUUID()), 1, false);
			scene.onClose(() -> registry.remove(id));
			helper.assertValueEqual(count(scene, player).total(), 1, "base fantôme comptée");

			ShipLimitGameTests.run(scene.server, player.createCommandSourceStack(), "spacecraft ship limit");
			Component own = ShipLimitGameTests.lastComponent(helper, player.messages, STATUS);
			TranslatableContents mine = ShipLimitGameTests.find(own, LIST_BASE);
			helper.assertTrue(mine != null && mine.getArgs()[5] instanceof Component shown && shown.getString().equals(Long.toString(id)),
				"joueur : identifiant de sa base : " + own.getString());

			ShipLimitGameTests.run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + player.getScoreboardName());
			TranslatableContents line = ShipLimitGameTests.find(ShipLimitGameTests.lastComponent(helper, operator.messages, STATUS), LIST_BASE);
			helper.assertTrue(line != null && Long.valueOf(id).equals(line.getArgs()[5]), "opérateur : identifiant listé");

			String forget = "spacecraft ship limit forget_base " + id;
			helper.assertTrue(ShipLimitGameTests.run(scene.server, operator.createCommandSourceStack(), forget) != 1, "niveau 2 : refusé");
			helper.assertTrue(registry.get(id) != null, "toujours notée");
			CommandSourceStack administrator = operator.createCommandSourceStack().withPermission(LevelBasedPermissionSet.ADMIN);
			helper.assertValueEqual(ShipLimitGameTests.run(scene.server, administrator, forget), 1, "niveau 3 : oubliée");
			helper.assertTrue(registry.get(id) == null, "retirée du registre");
			helper.assertValueEqual(count(scene, player).total(), 0, "plus comptée");
			helper.assertValueEqual(ShipLimitGameTests.run(scene.server, administrator, forget), 0, "identifiant inconnu");
		});
	}

	// --- 9 : base sans poseur -----------------------------------------------------------------------------------------

	/** Batteries posées par commande, sans poseur : une base au registre qui ne compte pour personne ni n'est listée. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void baseWithoutPlacerCountsForNobody(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("basenobody", false);
			limited(scene, player, "1");
			helper.setBlock(new BlockPos(1, 1, 1), ModBlocks.BATTERY);
			helper.setBlock(new BlockPos(2, 1, 1), ModBlocks.BATTERY);
			ShipLimits.Count count = count(scene, player);
			helper.assertValueEqual(count.tally().bases(), 0, "ne compte pas pour le joueur");
			helper.assertTrue(count.bases().isEmpty(), "pas listée");
			BlockPos anchor = helper.absolutePos(new BlockPos(1, 1, 1));
			helper.assertTrue(BaseRegistry.get(scene.server).bases().stream()
				.anyMatch(base -> base.anchor().equals(anchor) && base.owner().isEmpty()), "base notée, sans propriétaire");
			helper.assertValueEqual(StaticGridBases.ownerOfBaseAt(helper.getLevel(), anchor), Optional.<UUID>empty(), "propriétaire");
		});
	}

	// --- 10 : assembler et désassembler sa base à la limite -----------------------------------------------------------

	/**
	 * Méta « 1 », une base (batterie et armure) : l'assembler est permis (une base devient un vaisseau), puis le désassembler aussi
	 * (le vaisseau redevient une base) ; une nouvelle base séparée reste refusée.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void ownBaseAssemblesAndDisassemblesAtTheLimit(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("baseassemble", false);
		ShipEntity[] ship = new ShipEntity[1];
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				placedBy(helper, new BlockPos(1, 1, 1), ModBlocks.BATTERY, player);
				helper.setBlock(new BlockPos(2, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.assertValueEqual(count(scene, player).tally().bases(), 1, "une base, à sa limite");
				ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 1, 1)), player);
				helper.assertTrue(assembled.success(), "assembler sa base : " + assembled.message().getString());
				ship[0] = scene.keep(assembled.ship());
			}))
			.thenWaitUntil(() -> {
				ShipLimits.Count count = count(scene, player);
				helper.assertTrue(count.tally().world() == 1 && count.tally().bases() == 0, "un vaisseau, plus de base : " + count.tally());
			})
			.thenExecute(scene.guard(() -> {
				ShipOperationResult disassembled = ShipDisassembler.disassemble(ship[0], player);
				helper.assertTrue(disassembled.success(), "désassembler son vaisseau : " + disassembled.message().getString());
			}))
			.thenWaitUntil(() -> {
				ShipLimits.Count count = count(scene, player);
				helper.assertTrue(count.tally().world() == 0 && count.tally().bases() == 1, "plus de vaisseau, une base : " + count.tally());
			})
			.thenExecute(scene.last(() -> refusedItem(helper, player, new BlockPos(5, 1, 5), 1, 1, "nouvelle base séparée")))
			.thenSucceed();
	}

	// --- 11 : sans limite, rien ne change -----------------------------------------------------------------------------

	/** Joueur sans méta, réglage à 0 : trois bases séparées posées, aucun refus, aucun contrôle « nouvelle base » fait. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void zeroLimitHasNoEffect(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("basezero", false);
			StaticGridManager manager = grids(helper);
			int probes = manager.placementProbes();
			placedItem(helper, player, new BlockPos(1, 1, 1), "première");
			placedItem(helper, player, new BlockPos(3, 1, 1), "deuxième");
			placedItem(helper, player, new BlockPos(5, 1, 1), "troisième");
			BlockState battery = ModBlocks.BATTERY.defaultBlockState();
			helper.assertTrue(ShipLimits.baseRefusal(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 5)), battery, player) == null,
				"aucun refus");
			helper.assertValueEqual(manager.placementProbes(), probes, "aucun parcours");
		});
	}

	// --- 12 : soudeuse de vaisseau à la limite ----------------------------------------------------------------------

	/**
	 * Méta « 1 », une base : batterie, cargo de plaques et soudeuse du monde vers l'est, plus un chemin d'armure qui mène à un
	 * squelette d'armure de la base, à 1,5 bloc de la face avant de la soudeuse. Un projecteur sans propriétaire prévoit quatre
	 * batteries plus proches (1,1 bloc), chacune séparée de tout (appuyée sur de la pierre) : chacune ouvrirait une nouvelle base.
	 * Les quatre refus ne comptent pas parmi les cibles du tick ({@code ShipToolSettings#maxTargets} : 4) : le squelette est soudé
	 * avec les plaques du cargo, aucune batterie n'est posée, puis l'état passe à « limite de vaisseaux et de bases ».
	 */
	@GameTest(environment = LIMITS, maxTicks = 300)
	public void shipWelderWeldsPastRefusedNewBases(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("basewelder", false);
		BlockPos welderPos = new BlockPos(2, 2, 2);
		// Face avant de la soudeuse en (3 ; 2,5 ; 2,5) : ces cases touchent la case devant elle, laissée vide, mais aucun bloc membre.
		List<BlockPos> separate = List.of(new BlockPos(3, 3, 2), new BlockPos(3, 1, 2), new BlockPos(3, 2, 3), new BlockPos(3, 2, 1));
		List<BlockPos> supports = List.of(new BlockPos(3, 4, 2), new BlockPos(3, 0, 2), new BlockPos(3, 2, 4), new BlockPos(3, 2, 0));
		// Du cargo au squelette par l'arrière, sans toucher aucune des quatre cases.
		List<BlockPos> path = List.of(new BlockPos(1, 2, 3), new BlockPos(1, 2, 4), new BlockPos(1, 2, 5), new BlockPos(2, 2, 5),
			new BlockPos(3, 2, 5), new BlockPos(4, 2, 5), new BlockPos(5, 2, 5), new BlockPos(5, 2, 4), new BlockPos(5, 2, 3), new BlockPos(5, 2, 2));
		BlockPos frame = new BlockPos(4, 2, 2);
		BlockPos projectorPos = new BlockPos(6, 1, 6);
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				limited(scene, player, "1");
				placedBy(helper, new BlockPos(0, 2, 2), ModBlocks.BATTERY, player);
				BatteryBlockEntity battery = helper.getBlockEntity(new BlockPos(0, 2, 2), BatteryBlockEntity.class);
				battery.setStored(battery.capacity());
				placedBy(helper, new BlockPos(1, 2, 2), ModBlocks.SMALL_CARGO_CONTAINER, player);
				helper.getBlockEntity(new BlockPos(1, 2, 2), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 16));
				helper.setBlock(welderPos, ModBlocks.SHIP_WELDER.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
				helper.getBlockEntity(welderPos, ShipToolBlockEntity.class).setPlacer(player.getUUID(), player.getScoreboardName());
				for (BlockPos cell : path) {
					helper.setBlock(cell, ModBlocks.LIGHT_ARMOR_BLOCK);
				}
				helper.assertTrue(ConstructionService.placeFrame(ConstructionTests.context(helper, frame), helper.absolutePos(frame),
					ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), ShipSizeGameTests.STOCKED, null, ItemStack.EMPTY).placed(), "squelette posé");
				for (BlockPos support : supports) {
					helper.setBlock(support, Blocks.STONE);
				}
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
				separate.forEach(cell -> storage.setBlockState(cell, ModBlocks.BATTERY.defaultBlockState()));
				helper.setBlock(projectorPos.east(), ModBlocks.BATTERY);
				BatteryBlockEntity projectorBattery = helper.getBlockEntity(projectorPos.east(), BatteryBlockEntity.class);
				projectorBattery.setStored(projectorBattery.capacity());
				helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
				helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class).setPlan(BlueprintData.capture(UUID.randomUUID(), "Bases",
					UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage, state -> state.is(ModBlocks.PROJECTOR)));
				helper.assertValueEqual(count(scene, player).total(), 1, "à sa limite");
			}))
			.thenExecuteAfter(5, scene.guard(() -> {
				helper.assertTrue(helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class).isProjecting(), "projette");
				for (BlockPos cell : separate) {
					BlockPos pos = helper.absolutePos(cell);
					helper.assertTrue(ProjectionService.buildableAt(ConstructionTests.context(helper, cell), pos) != null, "case non constructible : " + cell);
					helper.assertTrue(ShipLimits.baseRefusal(helper.getLevel(), pos, ModBlocks.BATTERY.defaultBlockState(), player) != null,
						"case qui n'ouvrirait pas de nouvelle base : " + cell);
				}
				helper.getBlockEntity(welderPos, ShipToolBlockEntity.class).setContinuous(true);
			}))
			.thenWaitUntil(() -> helper.assertTrue(BuildStage.isComplete(helper.getBlockState(frame)), "squelette pas soudé derrière les "
				+ "nouvelles bases refusées : " + helper.getBlockState(frame) + ", état " + helper.getBlockEntity(welderPos, ShipToolBlockEntity.class).status()))
			.thenWaitUntil(() -> helper.assertValueEqual(helper.getBlockEntity(welderPos, ShipToolBlockEntity.class).status(), ShipToolStatus.SHIP_LIMIT,
				"état une fois le squelette soudé"))
			.thenExecute(scene.last(() -> {
				for (BlockPos cell : separate) {
					helper.assertBlockNotPresent(ModBlocks.BATTERY, cell);
				}
				helper.assertValueEqual(count(scene, player).total(), 1, "toujours une base");
				helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class).setPlan(null);
			}))
			.thenSucceed();
	}
}
