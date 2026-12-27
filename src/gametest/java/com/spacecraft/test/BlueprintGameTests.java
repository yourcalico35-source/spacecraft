package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintCapture;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.GridCells;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlock;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProjectorIndex;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Projecteur de plans (P9_DESIGN §9, §18 « Lot 5 ») : capture d'un vaisseau (objet, bibliothèque, quota, droits, taille),
 * fichier atomique et relecture, copie gardée par le projecteur (sauvegarde, plan supprimé), projection dans le monde et à
 * bord (d'un vaisseau en mouvement), soudeuse à main qui pose le squelette d'une case projetée puis le soude, case sans appui
 * et bloc vanilla refusés, mods de protection, soudeuse de vaisseau qui construit une projection de 50 blocs depuis le cargo
 * (objets conservés) et un vaisseau qui se répare lui-même, blocs en trop et mauvais blocs signalés.
 */
public class BlueprintGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	/** « Mod de protection » de test : positions monde où {@code UseBlockCallback} refuse. */
	private static final Set<BlockPos> DENIED_USE = ConcurrentHashMap.newKeySet();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENIED_USE.contains(hit.getBlockPos()) ? InteractionResult.FAIL
			: InteractionResult.PASS);
	}

	// --- Aides -----------------------------------------------------------------------------------------------

	private static BlockState facing(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	private static BlockState armor() {
		return ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	}

	/** Plan des blocs de {@code storage} (le projecteur, s'il y en a un, en est l'ancre), auteur tiré au hasard. */
	private static BlueprintData plan(ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), "Essai", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
	}

	private static BatteryBlockEntity battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return battery;
	}

	/** Projecteur du monde en {@code pos}, orienté, alimenté par une batterie posée en {@code batteryPos}, plan chargé. */
	private static ProjectorBlockEntity projector(GameTestHelper helper, BlockPos pos, Direction direction, BlockPos batteryPos, BlueprintData plan) {
		battery(helper, batteryPos);
		helper.setBlock(pos, facing(ModBlocks.PROJECTOR, direction));
		ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		return projector;
	}

	/** Plan « ligne » : projecteur (vers le nord) en (0, 0, 0), puis les états donnés vers l'est. */
	private static BlueprintData linePlan(BlockState... states) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		for (int i = 0; i < states.length; i++) {
			storage.setBlockState(new BlockPos(i + 1, 0, 0), states[i]);
		}
		return plan(storage);
	}

	/** Un tick d'utilisation de l'outil tenu (même chemin que {@code LivingEntity#updatingUsingItem}). */
	private static void useTick(ServerPlayer player, int elapsed) {
		ItemStack stack = player.getMainHandItem();
		stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - elapsed);
	}

	/** Cible du monde : face sud de la case relative {@code relative}. */
	private static ToolTarget.World worldTarget(GameTestHelper helper, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		return new ToolTarget.World(pos, Direction.SOUTH, Vec3.atCenterOf(pos).add(0.0, 0.0, 0.5));
	}

	/** {@code ticks} ticks de soudeuse sur la case relative, cible annoncée à chaque tick. */
	private static void weld(GameTestHelper helper, ServerPlayer player, BlockPos relative, int from, int ticks) {
		for (int tick = from; tick < from + ticks; tick++) {
			ToolTargets.set(player, worldTarget(helper, relative));
			useTick(player, tick);
		}
	}

	private static int groundItems(GameTestHelper helper) {
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		int total = 0;
		for (var entity : helper.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area)) {
			total += entity.getItem().getCount();
		}
		return total;
	}

	private static BlueprintLibrary library(GameTestHelper helper) {
		return BlueprintLibrary.get(helper.getLevel().getServer());
	}

	// --- L5.1 : plans, bibliothèque, objet, capture --------------------------------------------------------------

	/**
	 * Capture à l'objet : un plan vierge (pile de 3) en visant la coque d'un vaisseau (mur d'armure, projecteur, batterie) écrit
	 * un objet de la pile ; référence (identifiant, nom, blocs), fichier de la bibliothèque, ancre sur le projecteur et son
	 * orientation ; deux plans vierges restent en main.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void captureShipBlueprint(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(0, 2, 2), armor());
		storage.setBlockState(new BlockPos(0, 1, 2), facing(ModBlocks.PROJECTOR, Direction.WEST));
		storage.setBlockState(new BlockPos(1, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 1, 1));
		// Rayon lancé deux ticks après l'apparition (index spatial des vaisseaux à jour).
		helper.runAfterDelay(2, () -> captureAimedShip(helper, ship, storage));
	}

	private static void captureAimedShip(GameTestHelper helper, ShipEntity ship, ShipBlockStorage storage) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 2));
		// Hôte d'une partie solo : le serveur écrit dans son dossier (un joueur distant reçoit le plan sur son PC, BlueprintTransferGameTests).
		TestHooks.setBlueprintHost(player.getUUID(), true);
		try {
			player.lookAt(EntityAnchorArgument.Anchor.EYES, ship.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(0, 1, 1))));
			ItemStack blanks = new ItemStack(ModItems.BLUEPRINT, 3);
			player.setItemInHand(InteractionHand.MAIN_HAND, blanks);
			InteractionResult result = blanks.getItem().use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
			helper.assertTrue(result.consumesAction(), "capture : " + result + " ; œil " + player.getEyePosition() + ", regard "
				+ player.getViewVector(1.0F) + ", vaisseau " + ship.getWorldBounds());
			helper.assertValueEqual(player.getMainHandItem().getCount(), 2, "plans vierges restants en main");
			helper.assertTrue(BlueprintItem.ref(player.getMainHandItem()) == null, "la pile en main reste vierge");
			ItemStack written = null;
			for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
				if (stack.has(ModDataComponents.BLUEPRINT)) {
					written = stack;
				}
			}
			helper.assertTrue(written != null, "objet écrit rangé");
			BlueprintRef ref = BlueprintItem.ref(written);
			helper.assertValueEqual(ref.blocks(), storage.blockCount(), "blocs de la référence");
			BlueprintData plan = library(helper).load(ref.id()).orElseThrow();
			helper.assertTrue(library(helper).file(ref.id()).map(Files::isRegularFile).orElse(false), "fichier du plan");
			helper.assertValueEqual(plan.blockCount(), storage.blockCount(), "blocs du plan");
			helper.assertValueEqual(plan.anchor(), new BlockPos(0, 1, 2), "ancre : le projecteur");
			helper.assertValueEqual(plan.anchorFacing(), Direction.WEST, "orientation de l'ancre");
			helper.assertValueEqual(plan.author(), player.getUUID(), "auteur");
			helper.assertTrue(plan.getBlockState(new BlockPos(1, 1, 1)).is(ModBlocks.BATTERY), "batterie au plan (sans contenu)");
			library(helper).delete(ref.id());
		} finally {
			TestHooks.setBlueprintHost(player.getUUID(), false);
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Quota par joueur : {@link BlueprintSettings#perPlayer} plans enregistrés, le suivant refusé ; un plan trop grand refusé. */
	@GameTest(maxTicks = 40)
	public void quotaEnforced(GameTestHelper helper) {
		UUID author = UUID.randomUUID();
		ShipBlockStorage small = new ShipBlockStorage();
		small.setBlockState(BlockPos.ZERO, armor());
		List<UUID> saved = new ArrayList<>();
		try {
			for (int i = 0; i < BlueprintSettings.perPlayer; i++) {
				BlueprintData data = BlueprintData.capture(UUID.randomUUID(), "q" + i, author, "Quota", i, small, state -> false);
				helper.assertTrue(library(helper).save(data) instanceof BlueprintLibrary.SaveResult.Saved, "plan " + i + " enregistré");
				saved.add(data.id());
			}
			BlueprintData extra = BlueprintData.capture(UUID.randomUUID(), "trop", author, "Quota", 0L, small, state -> false);
			BlueprintLibrary.SaveResult refused = library(helper).save(extra);
			helper.assertTrue(refused instanceof BlueprintLibrary.SaveResult.Refused r && r.reason() == BlueprintLibrary.Refusal.PLAYER_QUOTA,
				"quota : " + refused);
			helper.assertTrue(library(helper).file(extra.id()).isEmpty(), "aucun fichier pour le plan refusé");

			ShipBlockStorage large = new ShipBlockStorage();
			TopologyTests.box(large, BlockPos.ZERO, new BlockPos(16, 16, 14), armor());
			helper.assertTrue(large.blockCount() > BlueprintSettings.MAX_BLOCKS.get(), "plan de test trop grand");
			BlueprintLibrary.SaveResult tooLarge = library(helper).save(plan(large));
			helper.assertTrue(tooLarge instanceof BlueprintLibrary.SaveResult.Refused r && r.reason() == BlueprintLibrary.Refusal.TOO_LARGE,
				"taille : " + tooLarge);
		} finally {
			saved.forEach(id -> library(helper).delete(id));
		}
		helper.succeed();
	}

	/** Protection des vaisseaux active : capturer le vaisseau d'un autre joueur est refusé, rien n'est écrit. */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void captureRequiresOwnership(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, armor());
		storage.setBlockState(new BlockPos(1, 0, 0), armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 1, 3));
		ship.setOwner(UUID.randomUUID(), "Autre");
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			int before = library(helper).index().countBy(player.getUUID());
			BlueprintCapture.Result result = BlueprintCapture.capture(player, ship, null);
			helper.assertFalse(result.success(), "capture du vaisseau d'autrui refusée");
			helper.assertValueEqual(library(helper).index().countBy(player.getUUID()), before, "rien d'enregistré");
			ship.setOwner(player.getUUID(), player.getScoreboardName());
			BlueprintCapture.Result own = BlueprintCapture.capture(player, ship, "À moi");
			helper.assertTrue(own.success(), "son propre vaisseau : " + own.message().getString());
			helper.assertValueEqual(own.saved().name(), "À moi", "nom choisi");
			library(helper).delete(own.saved().id());
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Fichier atomique : après l'enregistrement, le fichier existe (nom tiré du nom du plan) et aucun fichier temporaire ne
	 * traîne ; relu depuis le disque (cache vidé), le plan est identique ; une entrée d'index perdue est rétablie par la relecture
	 * du dossier ; supprimé, il disparaît (fichier, index) et la suppression suivante ne trouve rien.
	 */
	@GameTest(maxTicks = 40)
	public void libraryFileAtomic(GameTestHelper helper) throws Exception {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(3, 1, 2), armor());
		storage.setBlockState(new BlockPos(1, 2, 1), facing(ModBlocks.PROJECTOR, Direction.EAST));
		BlueprintData data = plan(storage);
		BlueprintLibrary library = library(helper);
		helper.assertTrue(library.save(data) instanceof BlueprintLibrary.SaveResult.Saved, "enregistré");
		Path file = library.file(data.id()).orElseThrow();
		helper.assertTrue(Files.isRegularFile(file), "fichier présent");
		helper.assertTrue(file.getFileName().toString().startsWith("Essai"), "nom lisible : " + file.getFileName());
		try (Stream<Path> files = Files.list(library.directory())) {
			helper.assertTrue(files.noneMatch(path -> path.getFileName().toString().endsWith(".tmp")), "aucun fichier temporaire");
		}
		library.clearCache();
		BlueprintData read = library.load(data.id()).orElseThrow();
		helper.assertValueEqual(read.blockCount(), data.blockCount(), "blocs relus");
		data.forEachBlock((x, y, z, state) -> helper.assertValueEqual(read.getBlockState(x, y, z), state, "bloc relu"));
		helper.assertValueEqual(read.anchorFacing(), Direction.EAST, "ancre relue");

		library.index().remove(data.id());
		library.clearCache();
		library.refresh();
		helper.assertTrue(library.info(data.id()).isPresent(), "entrée d'index rétablie par la relecture du dossier");
		helper.assertValueEqual(library.info(data.id()).orElseThrow(), data.info(), "métadonnées relues du fichier");
		helper.assertTrue(library.load(data.id()).isPresent(), "relu après la relecture du dossier");

		helper.assertTrue(library.delete(data.id()), "supprimé");
		helper.assertFalse(Files.exists(file), "fichier retiré");
		helper.assertTrue(library.load(data.id()).isEmpty(), "plan introuvable");
		helper.assertFalse(library.delete(data.id()), "rien à supprimer");
		helper.succeed();
	}

	// --- L5.2 : projecteur ---------------------------------------------------------------------------------------

	/**
	 * Le projecteur garde une copie : chargé par l'objet (droit de configurer), il projette (index du niveau, état actif,
	 * 10 kW) ; le plan supprimé de la bibliothèque reste projeté ; sauvegardé et relu, la copie, le décalage et la rotation
	 * sont identiques. Retirer le plan arrête la projection.
	 */
	@GameTest(maxTicks = 80)
	public void projectorStoresCopy(GameTestHelper helper) {
		BlueprintData data = linePlan(armor(), armor());
		helper.assertTrue(library(helper).save(data) instanceof BlueprintLibrary.SaveResult.Saved, "enregistré");
		BlockPos pos = new BlockPos(2, 1, 2);
		battery(helper, pos.south());
		helper.setBlock(pos, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 4));
		ItemStack written = new ItemStack(ModItems.BLUEPRINT);
		written.set(ModDataComponents.BLUEPRINT, BlueprintRef.of(data.info()));
		player.setItemInHand(InteractionHand.MAIN_HAND, written);
		BlockState state = helper.getBlockState(pos);
		InteractionResult used = ((ProjectorBlock) state.getBlock()).useInGrid(ConstructionTests.context(helper, pos), state, helper.absolutePos(pos),
			player, new BlockHitResult(Vec3.atCenterOf(helper.absolutePos(pos)), Direction.SOUTH, helper.absolutePos(pos), false));
		helper.assertTrue(used.consumesAction(), "clic avec le plan");
		helper.assertTrue(projector.plan() != null && projector.plan().id().equals(data.id()), "plan chargé");
		ConstructionTests.remove(helper, player);
		library(helper).delete(data.id());
		projector.setOffset(new BlockPos(0, 2, -1));
		projector.setRotationIndex(5);
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(projector.isProjecting(), "projette (alimenté)");
			helper.assertTrue(helper.getBlockState(pos).getValue(ProjectorBlock.ACTIVE), "face avant active");
			helper.assertTrue(ProjectorIndex.entries(helper.getLevel()).stream().anyMatch(entry -> entry.projector() == projector),
				"inscrit à l'index (plan pourtant supprimé de la bibliothèque)");
			helper.assertValueEqual(projector.demand(), 0.01, "10 kW");
			CompoundTag saved = projector.saveWithFullMetadata(helper.getLevel().registryAccess());
			ProjectorBlockEntity reloaded = new ProjectorBlockEntity(helper.absolutePos(pos), helper.getBlockState(pos));
			try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
				reloaded.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
			}
			helper.assertTrue(reloaded.plan() != null && reloaded.plan().id().equals(data.id()), "copie relue");
			helper.assertValueEqual(reloaded.plan().blockCount(), data.blockCount(), "blocs de la copie");
			helper.assertValueEqual(reloaded.offset(), new BlockPos(0, 2, -1), "décalage relu");
			helper.assertValueEqual(reloaded.rotationIndex(), 5, "rotation relue");
			projector.setPlan(null);
		});
		helper.runAfterDelay(8, () -> {
			helper.assertFalse(projector.isProjecting(), "plus de plan : plus de projection");
			helper.assertFalse(ProjectorIndex.entries(helper.getLevel()).stream().anyMatch(entry -> entry.projector() == projector), "désinscrit");
			helper.succeed();
		});
	}

	// --- L5.3 : constructibilité et soudeuse à main --------------------------------------------------------------

	/**
	 * Soudeuse à main sur une case projetée appuyée contre le projecteur : squelette posé avec une plaque de l'inventaire
	 * (palier squelette), puis soudé jusqu'à complet avec la seconde plaque ; le bilan du projecteur passe à « construit » et la
	 * case suivante devient posable.
	 */
	@GameTest(maxTicks = 200)
	public void handWelderBuildsProjectedFrame(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = projector(helper, pos, Direction.NORTH, pos.south(), linePlan(armor(), armor()));
		BlockPos cell = pos.east();
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			GridContext context = ConstructionTests.context(helper, cell);
			helper.assertTrue(ProjectionService.buildableAt(context, helper.absolutePos(cell)) != null, "case appuyée posable");
			helper.assertTrue(ProjectionService.buildableAt(context, helper.absolutePos(cell.east())) == null, "case suivante sans appui");
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 5));
			try {
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				weld(helper, player, cell, 0, 1);
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, cell);
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell)), BuildStage.FRAME, "squelette");
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 1, "première plaque prise");
				weld(helper, player, cell, 1, 45);
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell)), BuildStage.COMPLETE, "soudé jusqu'au bout");
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 0, "seconde plaque prise");
				ProjectionCompare.Report report = projector.refreshReport();
				helper.assertValueEqual(report.built(), 2, "projecteur et armure construits");
				helper.assertValueEqual(report.missing(), 1, "case suivante posable");
				helper.assertValueEqual(report.remaining(), 1, "un bloc restant");
				helper.assertValueEqual(PropertyRegistry.read(projector, "remaining").orElse(-1), 1.0, "propriété remaining");
				helper.assertValueEqual(projector.statusDetail(), new StatusDetail.Status("gui.spacecraft.projector.status.remaining", "1", false),
					"état au terminal");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Case projetée sans appui (aucune case voisine occupée) : rien n'est posé, la plaque reste. */
	@GameTest(maxTicks = 60)
	public void floatingProjectedBlockRefused(GameTestHelper helper) {
		BlockPos pos = new BlockPos(1, 1, 2);
		projector(helper, pos, Direction.NORTH, pos.south(), linePlan(Blocks.AIR.defaultBlockState(), armor()));
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 5));
			try {
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				BlockPos floating = pos.east(2);
				weld(helper, player, floating, 0, 10);
				helper.assertBlockPresent(Blocks.AIR, floating);
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 2, "rien de pris");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Bloc vanilla au plan : jamais posé par une soudeuse, compté « indicatif » (pas « restant »). */
	@GameTest(maxTicks = 60)
	public void vanillaBlockNotBuildable(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = projector(helper, pos, Direction.NORTH, pos.south(), linePlan(Blocks.IRON_BLOCK.defaultBlockState()));
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 5));
			try {
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(player, Blocks.IRON_BLOCK.asItem(), 1);
				weld(helper, player, pos.east(), 0, 10);
				helper.assertBlockPresent(Blocks.AIR, pos.east());
				ProjectionCompare.Report report = projector.refreshReport();
				helper.assertValueEqual(report.indicative(), 1, "indicatif");
				helper.assertValueEqual(report.remaining(), 0, "rien de restant pour les soudeuses");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Mods de protection : {@code UseBlockCallback} refuse la case ; la soudeuse à main n'y pose rien, la soudeuse de vaisseau
	 * (du monde) non plus, alors qu'elle construit la case voisine autorisée (appuyée sur une pierre) avec deux plaques du cargo.
	 */
	@GameTest(maxTicks = 200)
	public void projectionRespectsClaims(GameTestHelper helper) {
		BlockPos pos = new BlockPos(1, 1, 2);
		ProjectorBlockEntity projector = projector(helper, pos, Direction.NORTH, pos.south(), linePlan(armor(), armor()));
		BlockPos denied = pos.east();
		BlockPos absDenied = helper.absolutePos(denied);
		DENIED_USE.add(absDenied);
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 5));
			try {
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				weld(helper, player, denied, 0, 5);
				helper.assertBlockPresent(Blocks.AIR, denied);
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 2, "rien de pris");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			// Soudeuse du monde au-dessus de la case refusée, tournée vers le bas, cargo garni.
			BlockPos welderPos = denied.above();
			helper.setBlock(welderPos.above(), ModBlocks.SMALL_CARGO_CONTAINER);
			helper.setBlock(welderPos, facing(ModBlocks.SHIP_WELDER, Direction.DOWN));
			battery(helper, welderPos.above().west());
			helper.getBlockEntity(welderPos.above(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 8));
			helper.setBlock(pos.east(2).below(), Blocks.STONE);
			helper.getBlockEntity(welderPos, ShipToolBlockEntity.class).setPlacer(ShipToolGameTests.TOOL_OWNER);
			helper.getBlockEntity(welderPos, ShipToolBlockEntity.class).setContinuous(true);
		});
		helper.runAfterDelay(4, () -> helper.succeedWhen(() -> {
			helper.assertBlockPresent(Blocks.AIR, denied);
			BlockState allowed = helper.getBlockState(pos.east(2));
			helper.assertTrue(allowed.is(ModBlocks.LIGHT_ARMOR_BLOCK) && BuildStage.isComplete(allowed), "case autorisée construite");
			helper.assertValueEqual(projector.refreshReport().built(), 2, "projecteur et case autorisée");
			helper.assertValueEqual(TopologyTests.count(helper.getBlockEntity(denied.above(2), CargoContainerBlockEntity.class), ModItems.STEEL_PLATE)
				+ TopologyTests.count(helper.getBlockEntity(denied.above(), ShipToolBlockEntity.class), ModItems.STEEL_PLATE), 6, "deux plaques prises");
			DENIED_USE.remove(absDenied);
		}));
	}

	/**
	 * Audit du 2026-12-05, 2.B3 : projection d'un projecteur de A (protection active). B, non allié, ne la bâtit pas à la soudeuse
	 * (refus au nom de A, plaques gardées) ; C, allié de A, en pose le squelette.
	 */
	@GameTest(maxTicks = 60)
	public void projectionReservedToProjectorAllies(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = projector(helper, pos, Direction.NORTH, pos.south(), linePlan(armor(), armor()));
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(3, 1, 5));
		projector.setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		BlockPos cell = pos.east();
		helper.runAfterDelay(3, cast.last(helper, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			for (ServerPlayer welder : List.of(cast.b, cast.c)) {
				welder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(welder, ModItems.STEEL_PLATE, 2);
			}
			weld(helper, cast.b, cell, 0, 3);
			helper.assertBlockPresent(Blocks.AIR, cell);
			helper.assertValueEqual(ConstructionTests.count(cast.b, ModItems.STEEL_PLATE), 2, "rien de pris à B");
			helper.assertTrue(cast.b.denied(WelderItem.PROJECTION_DENIED, cast.a.getScoreboardName()), "refus au nom de A : " + cast.b.overlays);
			weld(helper, cast.c, cell, 0, 1);
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, cell);
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell)), BuildStage.FRAME, "squelette posé par C");
			helper.succeed();
		}));
	}

	/**
	 * Audit du 2026-12-05, 2.B3 : soudeuse du monde de B au-dessus d'une case projetée par le projecteur de A : rien n'est posé ;
	 * la soudeuse passée à C (allié de A) pose le squelette.
	 */
	@GameTest(maxTicks = 200)
	public void shipWelderBuildsOnlyAlliedProjections(GameTestHelper helper) {
		BlockPos pos = new BlockPos(1, 1, 2);
		ProjectorBlockEntity projector = projector(helper, pos, Direction.NORTH, pos.south(), linePlan(armor()));
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(6, 1, 6));
		projector.setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		BlockPos cell = pos.east();
		BlockPos welderPos = cell.above();
		helper.setBlock(welderPos.above(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(welderPos, facing(ModBlocks.SHIP_WELDER, Direction.DOWN));
		battery(helper, welderPos.above().west());
		helper.getBlockEntity(welderPos.above(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 8));
		ShipToolBlockEntity welder = helper.getBlockEntity(welderPos, ShipToolBlockEntity.class);
		welder.setPlacer(cast.b.getUUID(), cast.b.getScoreboardName());
		welder.setContinuous(true);
		helper.startSequence()
			.thenExecuteAfter(40, cast.guard(helper, () -> {
				helper.assertTrue(projector.isProjecting(), "projette");
				helper.assertBlockPresent(Blocks.AIR, cell);
				welder.setPlacer(cast.c.getUUID(), cast.c.getScoreboardName());
			}))
			.thenExecuteAfter(60, cast.last(helper, () -> helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, cell)))
			.thenSucceed();
	}

	// --- L5.4 : soudeuse de vaisseau -----------------------------------------------------------------------------

	/** Disposition du chantier : deux rangées de six soudeuses (vers le sud), tubes et cargo derrière, batteries, projecteur. */
	private static final int WELDER_ROWS_Y0 = 1;
	private static final int WELDER_ROWS_Y1 = 4;

	/**
	 * Douze soudeuses du monde (deux rangées de six, vers le sud) alimentées par des tubes depuis un cargo de 128 plaques, et
	 * un projecteur dont le plan prévoit 50 armures légères devant elles : tout est posé (squelettes appuyés de proche en
	 * proche) puis soudé ; exactement 100 plaques consommées, rien au sol, projection achevée.
	 */
	@GameTest(maxTicks = 900)
	public void shipWelderBuildsProjection(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos projectorPos = new BlockPos(7, 2, 1);
		storage.setBlockState(projectorPos, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		for (int x = 1; x <= 6; x++) {
			for (int y = 1; y <= 5; y++) {
				for (int z = 2; z <= 3; z++) {
					boolean hole = z == 3 && (y == 5 || y == 4 && x <= 4);
					if (!hole) {
						storage.setBlockState(new BlockPos(x, y, z), armor());
					}
				}
			}
		}
		helper.assertValueEqual(storage.blockCount(), 51, "50 armures et le projecteur");
		BlueprintData data = plan(storage);
		helper.setBlock(new BlockPos(0, WELDER_ROWS_Y0, 0), ModBlocks.SMALL_CARGO_CONTAINER);
		for (int y = WELDER_ROWS_Y0 + 1; y <= WELDER_ROWS_Y1; y++) {
			helper.setBlock(new BlockPos(0, y, 0), ModBlocks.CONVEYOR_TUBE);
		}
		List<ShipToolBlockEntity> welders = new ArrayList<>();
		for (int row : new int[] {WELDER_ROWS_Y0, WELDER_ROWS_Y1}) {
			for (int x = 1; x <= 6; x++) {
				helper.setBlock(new BlockPos(x, row, 0), ModBlocks.CONVEYOR_TUBE);
				helper.setBlock(new BlockPos(x, row, 1), facing(ModBlocks.SHIP_WELDER, Direction.SOUTH));
			}
		}
		battery(helper, new BlockPos(7, WELDER_ROWS_Y0, 1));
		battery(helper, new BlockPos(7, WELDER_ROWS_Y1, 1));
		battery(helper, new BlockPos(7, 3, 1));
		helper.setBlock(projectorPos, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class);
		projector.setPlan(data);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(new BlockPos(0, WELDER_ROWS_Y0, 0), CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 64));
		cargo.setItem(1, new ItemStack(ModItems.STEEL_PLATE, 64));
		for (int row : new int[] {WELDER_ROWS_Y0, WELDER_ROWS_Y1}) {
			for (int x = 1; x <= 6; x++) {
				ShipToolBlockEntity welder = helper.getBlockEntity(new BlockPos(x, row, 1), ShipToolBlockEntity.class);
				// Propriétaire : sans lui, sur le serveur de test (multijoueur), rien hors de sa grille (revue finale, I4).
				welder.setPlacer(ShipToolGameTests.TOOL_OWNER);
				welder.setContinuous(true);
				welders.add(welder);
			}
		}
		long start = helper.getLevel().getGameTime();
		helper.succeedWhen(() -> {
			ProjectionCompare.Report report = projector.refreshReport();
			helper.assertTrue(report.complete(), "projection achevée : " + report);
			helper.assertValueEqual(report.built(), 51, "51 cases construites");
			int plates = TopologyTests.count(cargo, ModItems.STEEL_PLATE);
			for (ShipToolBlockEntity welder : welders) {
				plates += TopologyTests.count(welder, ModItems.STEEL_PLATE);
			}
			helper.assertValueEqual(plates, 128 - 100, "exactement 100 plaques consommées");
			helper.assertValueEqual(groundItems(helper), 0, "rien au sol");
			SpaceCraft.LOGGER.info("Projection de 50 blocs construite par 12 soudeuses en {} ticks", helper.getLevel().getGameTime() - start);
		});
	}

	/**
	 * Projection à bord : un vaisseau (pont, batterie, cargo, soudeuse vers l'est, projecteur) capturé puis projeté par son
	 * propre projecteur coïncide avec lui-même ; deux armures retirées deviennent « à construire ». Le vaisseau est lancé : la
	 * soudeuse de bord en reconstruit une avec les plaques de son cargo, la soudeuse à main d'un joueur voisin l'autre (repère
	 * local, vaisseau en mouvement), et la projection est achevée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void projectionOnBoardRepairsShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(5, 0, 2), armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 1, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 1, 0), facing(ModBlocks.SHIP_WELDER, Direction.EAST));
		storage.setBlockState(new BlockPos(3, 1, 0), armor());
		storage.setBlockState(new BlockPos(4, 1, 0), armor());
		storage.setBlockState(new BlockPos(0, 1, 2), facing(ModBlocks.PROJECTOR, Direction.EAST));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 0), CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 4));
		ShipToolBlockEntity welder = TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 0), ShipToolBlockEntity.class);
		ProjectorBlockEntity projector = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 2), ProjectorBlockEntity.class);
		projector.setPlan(plan(ship.getStorage()));
		ship.setBlockState(new BlockPos(4, 1, 0), Blocks.AIR.defaultBlockState());
		ship.setBlockState(new BlockPos(5, 0, 2), Blocks.AIR.defaultBlockState());
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(projector.isProjecting(), "projette à bord");
			ProjectionCompare.Report report = projector.refreshReport();
			helper.assertValueEqual(report.missing(), 2, "deux cases à construire");
			helper.assertValueEqual(report.built(), projector.plan().blockCount() - 2, "le reste coïncide avec le plan");
			helper.assertValueEqual(report.conflicts(), 0, "aucun conflit");
			helper.assertTrue(ProjectionService.buildableAt(ship.gridContext(), new BlockPos(5, 0, 2)) != null, "case de bord posable (repère local)");
			ship.setVelocity(new org.joml.Vector3d(0.5, 0.0, 0.0));
			welder.setContinuous(true);
		});
		helper.runAfterDelay(10, () -> {
			// Joueur voisin du coin retiré, à la position actuelle du vaisseau (pose datée de ce tick).
			BlockPos local = new BlockPos(5, 0, 2);
			Vec3 block = ship.getTransform().toWorld(Vec3.atCenterOf(local));
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
			try {
				player.snapTo(block.x + 1.6, block.y - player.getEyeHeight() + 0.5, block.z + 1.6, 135.0F, 20.0F);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				Vec3 hit = Vec3.atCenterOf(local).add(0.5, 0.0, 0.0);
				ToolTargets.set(player, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), local, Direction.EAST, hit));
				useTick(player, 0);
				helper.assertTrue(ship.getBlockState(local).is(ModBlocks.LIGHT_ARMOR_BLOCK), "squelette posé à bord par la soudeuse à main");
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 1, "plaque prise à l'inventaire");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			// Le squelette posé à la main est achevé d'un coup (la soudure à main est couverte par handWelderBuildsProjectedFrame).
			ConstructionService.weld(ship.gridContext(), new BlockPos(5, 0, 2), ComponentSource.CREATIVE, 10_000.0F);
		});
		helper.runAfterDelay(12, () -> helper.succeedWhen(() -> {
			helper.assertTrue(ship.getBlockState(new BlockPos(4, 1, 0)).is(ModBlocks.LIGHT_ARMOR_BLOCK)
				&& BuildStage.isComplete(ship.getBlockState(new BlockPos(4, 1, 0))), "armure reconstruite par la soudeuse de bord");
			helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE) + TopologyTests.count(welder, ModItems.STEEL_PLATE), 2,
				"deux plaques du cargo consommées");
			helper.assertTrue(projector.refreshReport().complete(), "projection de bord achevée : " + projector.report());
			ship.discard();
		}));
	}

	/**
	 * Mauvais bloc et bloc en trop signalés : plan en L (projecteur, trois armures) ; une armure lourde à la place d'une
	 * armure légère (conflit), une armure légère sur une case de la boîte hors plan (en trop) ; propriétés {@code conflicts}
	 * et {@code remaining} ; l'orientation compte aussi (projecteur tourné).
	 */
	@GameTest(maxTicks = 60)
	public void mismatchAndExtrasReported(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), armor());
		storage.setBlockState(new BlockPos(2, 0, 0), armor());
		storage.setBlockState(new BlockPos(2, 0, 1), armor());
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = projector(helper, pos, Direction.NORTH, pos.west(), plan(storage));
		helper.setBlock(pos.east(), armor());
		helper.setBlock(pos.east(2), ModBlocks.HEAVY_ARMOR_BLOCK);
		helper.setBlock(pos.east().south(), armor());
		helper.runAfterDelay(3, () -> {
			ProjectionCompare.Report report = projector.refreshReport();
			helper.assertValueEqual(report.built(), 2, "projecteur et une armure");
			helper.assertValueEqual(report.conflicts(), 1, "armure lourde à la place d'une légère");
			helper.assertValueEqual(report.extras(), 1, "armure en trop");
			helper.assertValueEqual(report.missing(), 1, "case appuyée à construire");
			helper.assertValueEqual(PropertyRegistry.read(projector, "conflicts").orElse(-1), 1.0, "propriété conflicts");
			helper.assertValueEqual(PropertyRegistry.read(projector, "remaining").orElse(-1), 2.0, "propriété remaining");
			// Projecteur tourné vers l'est : le plan pivote d'un quart de tour, l'armure posée n'est plus au bon endroit.
			helper.setBlock(pos, facing(ModBlocks.PROJECTOR, Direction.EAST).setValue(ProjectorBlock.ACTIVE, true));
		});
		helper.runAfterDelay(6, () -> {
			ProjectionCompare.Report turned = projector.refreshReport();
			helper.assertTrue(turned.built() == 1, "seul le projecteur coïncide après rotation : " + turned);
			helper.succeed();
		});
	}

	/**
	 * Plan modifié à la main : en jeu (hors développement et test), ni un bloc d'essai ni un successeur pas encore activé ne se construit
	 * par projection, au serveur comme au client ({@link GridCells}) ; leur case reste indicative. Posés dans le monde, ils y sont
	 * toujours « en trop », et les blocs activés comme les anciens restent constructibles.
	 */
	@GameTest
	public void unreleasedBlocksAreNotBuildable(GameTestHelper helper) {
		List<Block> closed = new ArrayList<>(List.of(ModBlocks.TEST_FOOTPRINT));
		List<Block> open = new ArrayList<>(List.of(ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.OXYGEN_TANK_1X2X1));
		for (Block legacy : BlockSuccessors.legacyBlocks()) {
			open.add(legacy);
			(BlockSuccessors.current(legacy) == legacy ? closed : open).add(BlockSuccessors.successor(legacy));
		}
		ProjectionCompare.Rules played = GridCells.worldRules(state -> GridCells.constructible(state, false), 1_000_000L);
		ProjectionCompare.Rules testing = GridCells.worldRules(GridCells::constructible, 1_000_000L);
		ProjectionCompare.Reader reader = GridCells.level(helper.getLevel());
		BlockPos gridPos = helper.absolutePos(new BlockPos(2, 1, 2));
		helper.setBlock(new BlockPos(2, 0, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		for (Block block : closed) {
			assertProjected(helper, block, gridPos, reader, played, ProjectionCompare.Status.INDICATIVE);
			assertProjected(helper, block, gridPos, reader, testing, ProjectionCompare.Status.MISSING);
		}
		for (Block block : open) {
			assertProjected(helper, block, gridPos, reader, played, ProjectionCompare.Status.MISSING);
		}
		helper.succeed();
	}

	private static void assertProjected(GameTestHelper helper, Block block, BlockPos gridPos, ProjectionCompare.Reader reader,
		ProjectionCompare.Rules rules, ProjectionCompare.Status expected) {
		BlockState state = block.defaultBlockState();
		helper.assertValueEqual(ProjectionCompare.status(new ProjectedPlan.Cell(state, state), gridPos, reader, rules), expected,
			"case projetée de " + block);
		helper.assertTrue(rules.extra().test(state), "posé hors du plan, pas en trop : " + block);
	}

	/**
	 * L'état d'écran désigne la projection que règle la rangée des couches, par la clé qu'en a le client (celle de l'index, lue par la
	 * synchronisation) : au sol, le monde et la position du bloc ; à bord, le vaisseau et la case locale.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void screenStateNamesTheProjection(GameTestHelper helper) {
		BlockPos pos = new BlockPos(1, 1, 1);
		ProjectorBlockEntity ground = projector(helper, pos, Direction.NORTH, pos.west(), linePlan(armor()));
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), armor());
		BlockPos local = new BlockPos(1, 1, 2);
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(local, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 3, 4));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProjectorBlockEntity onBoard = TopologyTests.hosted(helper, ship, local, ProjectorBlockEntity.class);
		onBoard.setPlan(plan(ship.getStorage()));
		helper.runAfterDelay(5, () -> {
			assertScreenNames(helper, ground, ProjectionPayload.WORLD, helper.absolutePos(pos), "au sol");
			assertScreenNames(helper, onBoard, ship.getId(), local, "à bord");
			ship.discard();
			helper.succeed();
		});
	}

	private static void assertScreenNames(GameTestHelper helper, ProjectorBlockEntity projector, int shipId, BlockPos gridPos, String label) {
		CompoundTag state = projector.screenState();
		helper.assertValueEqual(state.getIntOr(ProjectorBlockEntity.GRID_SHIP, Integer.MIN_VALUE), shipId, "grille, " + label);
		helper.assertValueEqual(BlockPos.of(state.getLongOr(ProjectorBlockEntity.GRID_POS, Long.MIN_VALUE)), gridPos, "case, " + label);
		ProjectorIndex.Entry entry = ProjectorIndex.entries(helper.getLevel()).stream().filter(e -> e.projector() == projector).findFirst()
			.orElse(null);
		helper.assertTrue(entry != null, "projette, " + label);
		helper.assertValueEqual(entry.projectorPos(), gridPos, "même case que l'index, " + label);
		helper.assertValueEqual(entry.ship() == null ? ProjectionPayload.WORLD : entry.ship().getId(), shipId, "même grille que l'index, " + label);
	}

	// --- Projection et vaisseau tourné ---------------------------------------------------------------------------

	/** Plan en L, sans symétrie : projecteur d'ancre (vers le nord), une armure à l'est, une soudeuse de vaisseau au sud de l'armure. */
	static BlueprintData cornerPlan() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), armor());
		storage.setBlockState(new BlockPos(1, 0, 1), facing(ModBlocks.SHIP_WELDER, Direction.EAST));
		return plan(storage);
	}

	/** Pose dans {@code storage} un projecteur en {@code pos} et, déjà construits, tous les blocs qu'il projettera avec ces réglages. */
	static void addBuiltProjection(ShipBlockStorage storage, BlockPos pos, Direction facing, BlueprintData plan, BlockPos offset, AxisRotation rotation) {
		storage.setBlockState(pos, facing(ModBlocks.PROJECTOR, facing));
		new ProjectedPlan(plan, BlueprintTransform.of(pos, facing, plan.anchor(), plan.anchorFacing(), offset, rotation))
			.forEachCell((cell, content) -> storage.setBlockState(cell, content.projected()));
	}

	/** Règle le projecteur (plan, décalage, rotation) et vérifie que sa projection coïncide avec la structure. */
	static void project(GameTestHelper helper, ProjectorBlockEntity projector, BlueprintData plan, BlockPos offset, AxisRotation rotation) {
		projector.setPlan(plan);
		projector.setOffset(offset);
		projector.setRotationIndex(rotation.index());
		assertProjectionBuilt(helper, projector, "à bord, avant");
	}

	/** Chaque case projetée est sur le bloc construit qui lui correspond. */
	static void assertProjectionBuilt(GameTestHelper helper, ProjectorBlockEntity projector, String label) {
		ProjectionCompare.Report report = projector.refreshReport();
		helper.assertTrue(report.total() == projector.plan().blockCount() && report.built() == report.total(), label
			+ " : projection à côté de la structure (décalage " + projector.offset().toShortString() + ", rotation " + projector.rotationIndex() + ") : " + report);
	}

	/**
	 * Vaisseau désassemblé après un quart de tour, projecteur décalé de (3, 0, 0) : la projection reste sur la structure. Le décalage est
	 * en axes de grille ; recopié tel quel, il désignait une autre direction du vaisseau posé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void disassemblyAfterQuarterTurnTurnsTheProjection(GameTestHelper helper) {
		disassembledProjection(helper, Direction.NORTH, AxisRotation.IDENTITY, new Quaterniond().rotationY(Math.PI / 2.0));
	}

	/** Vaisseau désassemblé sur le flanc, plan tourné par le joueur et projecteur d'une autre face que celle du plan : décalage et rotation suivent. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void disassemblyOnTheSideTurnsTheProjection(GameTestHelper helper) {
		disassembledProjection(helper, Direction.WEST, AxisRotation.quarterTurn(Direction.UP), new Quaterniond().rotationZ(Math.PI / 2.0));
	}

	private static void disassembledProjection(GameTestHelper helper, Direction facing, AxisRotation rotation, Quaterniond pose) {
		BlueprintData plan = cornerPlan();
		BlockPos offset = new BlockPos(3, 0, 0);
		BlockPos local = new BlockPos(0, 1, 0);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, -1), new BlockPos(4, 0, 1), armor());
		addBuiltProjection(storage, local, facing, plan, offset, rotation);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 4, 3));
		project(helper, TopologyTests.hosted(helper, ship, local, ProjectorBlockEntity.class), plan, offset, rotation);
		ship.setPose(ship.getTransform().position(), pose);
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		helper.runAfterDelay(2, () -> {
			ProjectorBlockEntity placed = null;
			for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-2, 0, -2)), helper.absolutePos(new BlockPos(9, 11, 9)))) {
				if (helper.getLevel().getBlockEntity(pos) instanceof ProjectorBlockEntity projector && projector.plan() != null
					&& projector.plan().id().equals(plan.id())) {
					placed = projector;
				}
			}
			helper.assertTrue(placed != null, "projecteur absent après le désassemblage");
			assertProjectionBuilt(helper, placed, "après le désassemblage");
			helper.succeed();
		});
	}

	/**
	 * Les 24 rotations sur des réglages sauvegardés : relus par un projecteur tourné, ils donnent la projection d'avant, tournée ; plan et
	 * nom gardés, original intact. Sans plan, rien ne change.
	 */
	@GameTest
	public void savedProjectionTurnsWithEveryRotation(GameTestHelper helper) {
		BlockState state = facing(ModBlocks.PROJECTOR, Direction.WEST);
		BlockPos offset = new BlockPos(3, -7, 12);
		ProjectorBlockEntity projector = new ProjectorBlockEntity(BlockPos.ZERO, state);
		var registries = helper.getLevel().registryAccess();
		CompoundTag empty = projector.saveCustomOnly(registries);
		helper.assertValueEqual(ShipDisassembler.rotateData(state, empty, AxisRotation.quarterTurn(Direction.UP)), empty, "sans plan");
		projector.setPlan(cornerPlan());
		projector.setOffset(offset);
		projector.setRotationIndex(AxisRotation.quarterTurn(Direction.EAST).index());
		projector.setCustomName("Atelier");
		CompoundTag saved = projector.saveCustomOnly(registries);
		CompoundTag original = saved.copy();
		for (AxisRotation rotation : AxisRotation.ALL) {
			ProjectorBlockEntity turned = new ProjectorBlockEntity(BlockPos.ZERO, ShipDisassembler.rotate(state, rotation));
			turned.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, ShipDisassembler.rotateData(state, saved, rotation)));
			helper.assertValueEqual(turned.offset(), rotation.apply(offset.getX(), offset.getY(), offset.getZ()), "décalage, rotation " + rotation.index());
			helper.assertValueEqual(turned.projection().transform().rotation(), rotation.compose(projector.projection().transform().rotation()),
				"rotation du plan, rotation " + rotation.index());
			helper.assertTrue(turned.plan() != null && turned.plan().sameAs(projector.plan()), "plan gardé");
			helper.assertValueEqual(turned.customName(), "Atelier", "nom gardé");
		}
		helper.assertValueEqual(saved, original, "réglages d'origine");
		helper.succeed();
	}

	/**
	 * Droits (protection des vaisseaux active) : un joueur hors équipage ne charge pas de plan dans le projecteur d'un vaisseau
	 * d'autrui et n'y pose aucun squelette projeté à la soudeuse à main ; le propriétaire, si.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void projectionRightsOnShips(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 1), armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 1, 0), facing(ModBlocks.PROJECTOR, Direction.NORTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProjectorBlockEntity projector = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 0), ProjectorBlockEntity.class);
		BlueprintData full = plan(ship.getStorage());
		helper.assertTrue(library(helper).save(full) instanceof BlueprintLibrary.SaveResult.Saved, "enregistré");
		ship.setBlockState(new BlockPos(3, 0, 1), Blocks.AIR.defaultBlockState());
		ServerPlayer stranger = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		ServerPlayer owner = ConstructionTests.player(helper, net.minecraft.world.level.GameType.SURVIVAL, new BlockPos(1, 1, 1), "proprietaire");
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		BlockPos local = new BlockPos(1, 1, 0);
		BlockState state = ship.getBlockState(local);
		BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(local).add(0, 0, -0.5), Direction.NORTH, local, false);
		ItemStack written = new ItemStack(ModItems.BLUEPRINT);
		written.set(ModDataComponents.BLUEPRINT, BlueprintRef.of(full.info()));
		stranger.setItemInHand(InteractionHand.MAIN_HAND, written.copy());
		((ProjectorBlock) state.getBlock()).useInGrid(ship.gridContext(), state, local, stranger, hit);
		helper.assertTrue(projector.plan() == null, "hors équipage : rien de chargé");
		owner.setItemInHand(InteractionHand.MAIN_HAND, written.copy());
		((ProjectorBlock) state.getBlock()).useInGrid(ship.gridContext(), state, local, owner, hit);
		helper.assertTrue(projector.plan() != null, "propriétaire : plan chargé");
		helper.runAfterDelay(5, () -> {
			try {
				BlockPos missing = new BlockPos(3, 0, 1);
				helper.assertTrue(ProjectionService.buildableAt(ship.gridContext(), missing) != null, "case posable");
				Vec3 block = ship.getTransform().toWorld(Vec3.atCenterOf(missing));
				for (ServerPlayer player : List.of(stranger, owner)) {
					player.snapTo(block.x + 1.5, block.y - player.getEyeHeight() + 0.5, block.z + 1.5, 135.0F, 20.0F);
					player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
					ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				}
				Vec3 at = Vec3.atCenterOf(missing).add(0.5, 0.0, 0.0);
				ToolTargets.set(stranger, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), missing, Direction.EAST, at));
				useTick(stranger, 0);
				helper.assertTrue(ship.getBlockState(missing).isAir(), "hors équipage : aucun squelette");
				helper.assertValueEqual(ConstructionTests.count(stranger, ModItems.STEEL_PLATE), 2, "rien de pris à l'étranger");
				ToolTargets.set(owner, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), missing, Direction.EAST, at));
				useTick(owner, 0);
				helper.assertTrue(ship.getBlockState(missing).is(ModBlocks.LIGHT_ARMOR_BLOCK), "propriétaire : squelette posé");
			} finally {
				ConstructionTests.remove(helper, stranger);
				ConstructionTests.remove(helper, owner);
				library(helper).delete(full.id());
				ship.discard();
			}
			helper.succeed();
		});
	}
}
