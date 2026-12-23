package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.DrillRules;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Outils de construction de bout en bout côté serveur (P4_DESIGN §13, étapes 6, 7 et 9) : cible annoncée puis action par
 * tick d'utilisation ({@code onUseTick}) ; débit de la soudeuse, portée, cible périmée, inventaire plein, mods de
 * protection ; soudure à bord (joueur attaché, puis vaisseau rapide) ; pose à bord à l'outil de construction ; foreuse
 * (durée déterministe, obsidienne, butin, blocs épargnés selon la règle unique du 2026-12-16, coffres vidés dans l'inventaire
 * ou au sol, boîte de Shulker, zones protégées, ni à travers un bloc non forable ni derrière un mur, portes et lits une seule
 * fois, inventaire plein ; revue du même jour : porte refusée demandée une seule fois, caisses d'un autre mod rendues une fois,
 * qu'elles gardent, lâchent ou remplacent leur contenu).
 */
public class HandToolGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	/** Positions absolues dont la casse est refusée par un « mod de protection » de test. */
	private static final Set<BlockPos> PROTECTED = new HashSet<>();
	/** Demandes {@code BEFORE} refusées par ce « mod de protection » : position absolue → nombre. */
	private static final Map<BlockPos, Integer> REFUSALS = new ConcurrentHashMap<>();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
			if (PROTECTED.contains(pos)) {
				REFUSALS.merge(pos.immutable(), 1, Integer::sum);
				return false;
			}
			return true;
		});
	}

	/** Un tick d'utilisation de l'outil tenu (même chemin que {@code LivingEntity#updatingUsingItem}). */
	static void useTick(ServerPlayer player, int elapsed) {
		ItemStack stack = player.getMainHandItem();
		stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - elapsed);
	}

	private static ToolTarget.World worldTarget(GameTestHelper helper, BlockPos relative, Direction face) {
		BlockPos pos = helper.absolutePos(relative);
		Vec3 hit = Vec3.atCenterOf(pos).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		return new ToolTarget.World(pos, face, hit);
	}

	/**
	 * Soudeuse sur un squelette d'armure légère (200 points, 2 s : 5 points par tick) : après 20 ticks, 101 points à un
	 * tick près ; complète après 40 ticks, plaque d'acier consommée.
	 */
	@GameTest
	public void welderWeldsAtTheDesignRate(GameTestHelper helper) {
		BlockPos armor = new BlockPos(1, 1, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ConstructionService.set(ConstructionTests.context(helper, armor), helper.absolutePos(armor), new ConstructionState(1, 1.0F));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 3));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
			for (int tick = 0; tick < 20; tick++) {
				ToolTargets.set(player, worldTarget(helper, armor, Direction.SOUTH));
				useTick(player, tick);
			}
			float integrity = ConstructionTests.read(helper, armor).integrity();
			helper.assertTrue(Math.abs(integrity - 101.0F) <= 5.0F + 1.0e-3F, "intégrité après 20 ticks : " + integrity);
			for (int tick = 20; tick < 41; tick++) {
				ToolTargets.set(player, worldTarget(helper, armor, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(armor)), BuildStage.COMPLETE, "palier après 41 ticks");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 0, "plaque consommée");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Cible hors de portée : rien ; cible périmée (plus de 10 ticks sans annonce) : la soudure s'arrête. */
	@GameTest(maxTicks = 40)
	public void outOfReachAndStaleTargetsDoNothing(GameTestHelper helper) {
		BlockPos armor = new BlockPos(1, 1, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ConstructionService.set(ConstructionTests.context(helper, armor), helper.absolutePos(armor), new ConstructionState(1, 1.0F));
		ServerPlayer far = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 9));
		ServerPlayer near = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 3));
		for (ServerPlayer player : List.of(far, near)) {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
		}
		ToolTargets.set(far, worldTarget(helper, armor, Direction.SOUTH));
		useTick(far, 0);
		helper.assertValueEqual(ConstructionTests.read(helper, armor).integrity(), 1.0F, "soudure hors de portée");
		ToolTargets.set(near, worldTarget(helper, armor, Direction.SOUTH));
		helper.runAfterDelay(ConstructionSettings.toolTargetTimeoutTicks + 2, () -> {
			try {
				useTick(near, 0);
				helper.assertValueEqual(ConstructionTests.read(helper, armor).integrity(), 1.0F, "soudure sur une cible périmée");
				ToolTargets.set(near, worldTarget(helper, armor, Direction.SOUTH));
				useTick(near, 1);
				helper.assertTrue(ConstructionTests.read(helper, armor).integrity() > 1.0F, "soudure refusée sur une cible fraîche");
			} finally {
				ConstructionTests.remove(helper, far);
				ConstructionTests.remove(helper, near);
			}
			helper.succeed();
		});
	}

	/** Inventaire plein : la meuleuse s'arrête avant de démonter, aucune unité perdue ni lâchée ; refus d'un mod de protection. */
	@GameTest
	public void grinderStopsOnFullInventoryAndRespectsProtection(GameTestHelper helper) {
		BlockPos armor = new BlockPos(1, 1, 1);
		BlockPos guarded = new BlockPos(3, 1, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(guarded, ModBlocks.LIGHT_ARMOR_BLOCK);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 3));
		PROTECTED.add(helper.absolutePos(guarded));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
			for (int slot = 1; slot < 36; slot++) {
				player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
			}
			for (int tick = 0; tick < 200; tick++) {
				ToolTargets.set(player, worldTarget(helper, armor, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, armor);
			helper.assertValueEqual(ConstructionTests.read(helper, armor), new ConstructionState(2, 100.0F), "meulé jusqu'au seuil, rien démonté");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 0, "plaque reçue sans place");
			helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(helper.absolutePos(armor)).inflate(3.0)).isEmpty(),
				"objets lâchés");

			player.getInventory().setItem(1, ItemStack.EMPTY);
			for (int tick = 0; tick < 200; tick++) {
				ToolTargets.set(player, worldTarget(helper, guarded, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(guarded)), BuildStage.COMPLETE, "bloc protégé meulé");
			for (int tick = 0; tick < 200; tick++) {
				ToolTargets.set(player, worldTarget(helper, armor, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertBlockNotPresent(ModBlocks.LIGHT_ARMOR_BLOCK, armor);
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 2, "plaques rendues une fois de la place faite");
		} finally {
			PROTECTED.remove(helper.absolutePos(guarded));
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Soudure à bord : joueur attaché (portée locale), puis joueur non attaché à côté d'un vaisseau lancé à 20 m/s (portée
	 * mesurée avec la pose datée que voyait le client) ; dans les deux cas la soudure est acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void welderWorksOnBoardAndOnAMovingShip(GameTestHelper helper) {
		BlockPos framePos = new BlockPos(4, 2, 3);
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, framePos,
			ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		BlockPos local = ShipInteractGameTests.local(helper, ship, framePos);
		ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(local.west(2)), -90.0F, 20.0F);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
		ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
		Vec3 hit = Vec3.atCenterOf(local).add(-0.5, 0.0, 0.0);
		ToolTargets.set(player, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), local, Direction.WEST, hit));
		useTick(player, 0);
		float attached = ship.getConstructionState(local).integrity();
		helper.assertTrue(attached > 1.0F, "soudure refusée au joueur attaché : " + attached);

		ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.INVALID, true);
		// Vers le haut (zone sans plafond) : lancé vers l'est, le pont de 6 blocs heurtait le mur de barrières x = 8 dès le 1er tick.
		ship.setVelocity(new Vector3d(0.0, 20.0, 0.0));
		IntSupplier contacts = TopologyTests.worldContacts(helper, ship);
		helper.runAfterDelay(10, () -> {
			try {
				// La portée se mesure sur la pose datée d'un vaisseau en vol libre, pas sur celle d'un vaisseau qui a heurté un mur.
				helper.assertValueEqual(contacts.getAsInt(), 0, "vol libre, sans contact pendant le vol");
				// À côté du bloc tel qu'il est maintenant ; pose datée de ce tick.
				Vec3 block = ship.getTransform().toWorld(Vec3.atCenterOf(local));
				player.snapTo(block.x - 2.5, block.y - player.getEyeHeight(), block.z, -90.0F, 0.0F);
				ToolTargets.set(player, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), local, Direction.WEST, hit));
				useTick(player, 1);
				helper.assertTrue(ship.getConstructionState(local).integrity() > attached, "soudure refusée sur un vaisseau rapide");
			} finally {
				ConstructionTests.remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Outil de construction à bord : squelette posé sur le pont pour une plaque (orientation locale), refusé à la place
	 * d'un joueur attaché. La raffinerie fait 2×4×2 cases (fiche 02) : la pose à côté du joueur écrit ses 16 cases en squelette et
	 * une seule entrée, sur sa case principale ; le refus est essayé d'abord, pour qu'aucune case déjà posée n'en fausse le motif.
	 */
	@GameTest(environment = NO_GRAVITY)
	public void constructionToolPlacesFramesOnBoard(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
			ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(clicked.above().west(2)), -90.0F, 30.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.REFINERY),
				ConstructionSelectPayload.AUTO);
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
			int entriesBefore = ship.getStorage().constructionCount();

			// Sous les pieds du joueur attaché : refusé, rien consommé.
			BlockPos underPlayer = clicked.west(2);
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, underPlayer, Direction.UP, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(underPlayer.above()).isAir(), "squelette posé dans le joueur attaché");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 2, "plaque consommée par un refus");

			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
			BlockState placed = ship.getBlockState(clicked.above());
			helper.assertTrue(placed.is(ModBlocks.REFINERY), "squelette non posé : " + placed);
			helper.assertValueEqual(BuildStage.of(placed), BuildStage.FRAME, "palier posé à bord");
			com.spacecraft.content.block.machine.MultiCellMachineBlock refinery = RefineryMultiCellGameTests.block();
			com.spacecraft.content.block.armor.shape.ShapeOrientation orientation = com.spacecraft.content.block.multicell.FootprintBlock.orientation(placed);
			BlockPos main = refinery.mainCell(placed, clicked.above());
			for (int part = 0; part < RefineryMultiCellGameTests.footprint().parts(); part++) {
				BlockState cell = ship.getBlockState(RefineryMultiCellGameTests.footprint().cell(main, orientation, part));
				helper.assertTrue(refinery.isCell(cell, orientation, part) && BuildStage.of(cell) == BuildStage.FRAME, "case " + part + " à bord : " + cell);
			}
			helper.assertValueEqual(ship.getConstructionState(main), new ConstructionState(1, 1.0F), "entrée à bord");
			helper.assertValueEqual(ship.getStorage().constructionCount(), entriesBefore + 1, "une seule entrée pour les 16 cases");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 1, "une plaque consommée");
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	// --- Foreuse -------------------------------------------------------------------------------------

	/** Point visé par la foreuse : face nord du bloc relatif (3, 3, 1), joueur en (3, 2, 0) qui la regarde. */
	static Vec3 aimDrill(GameTestHelper helper, ServerPlayer player) {
		BlockPos face = helper.absolutePos(new BlockPos(3, 3, 1));
		Vec3 hit = Vec3.atCenterOf(face).add(0.0, 0.0, -0.5);
		Vec3 look = hit.subtract(player.getEyePosition()).normalize();
		player.snapTo(player.getX(), player.getY(), player.getZ(), AttachFrames.yawOf(look), AttachFrames.pitchOf(look));
		return hit;
	}

	/** Fore jusqu'à ce que tous les candidats soient abattus (ou 200 ticks) ; renvoie le nombre de ticks. */
	static int drill(GameTestHelper helper, ServerPlayer player, Vec3 hit, List<BlockPos> candidates) {
		BlockPos face = helper.absolutePos(new BlockPos(3, 3, 1));
		int ticks = 0;
		while (ticks < 200 && candidates.stream().anyMatch(pos -> !helper.getLevel().getBlockState(pos).isAir())) {
			ToolTargets.set(player, new ToolTarget.World(face, Direction.NORTH, hit));
			useTick(player, ticks);
			ticks++;
		}
		return ticks;
	}

	/**
	 * Foreuse dans un massif de pierre, de minerai du mod, de glace et de deepslate : la sphère est creusée en
	 * {@code Σ dureté / débit} ticks à un tick près ; butin dans l'inventaire (pierre → pierre taillée, minerai → minerai
	 * brut, glace → bloc de glace sans eau, deepslate → deepslate pavée).
	 */
	@GameTest
	public void drillDigsASphereInTheExpectedTime(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		helper.setBlock(new BlockPos(3, 3, 1), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 2, 1), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 4, 1), Blocks.STONE);
		helper.setBlock(new BlockPos(2, 3, 1), Blocks.ICE);
		helper.setBlock(new BlockPos(4, 3, 1), Blocks.DEEPSLATE);
		helper.setBlock(new BlockPos(3, 3, 2), ModBlocks.ore(OreType.NICKEL));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			Vec3 point = hit.add(player.getViewVector(1.0F).scale(0.25));
			double hardness = 0.0;
			List<BlockPos> candidates = new ArrayList<>();
			BlockPos face = helper.absolutePos(new BlockPos(3, 3, 1));
			for (BlockPos pos : BlockPos.betweenClosed(face.offset(-2, -2, -2), face.offset(2, 2, 2))) {
				BlockState state = level.getBlockState(pos);
				if (Vec3.atCenterOf(pos).distanceToSqr(point) < ConstructionSettings.drillRadius * ConstructionSettings.drillRadius
					&& DrillRules.isDrillable(level, player, pos, state)) {
					hardness += state.getDestroySpeed(level, pos);
					candidates.add(pos.immutable());
				}
			}
			helper.assertValueEqual(candidates.size(), 6, "blocs dans la sphère");
			int expected = (int) Math.ceil(hardness / ConstructionSettings.drillPowerPerTick - 1.0e-9);
			int ticks = drill(helper, player, hit, candidates);
			helper.assertTrue(Math.abs(ticks - expected) <= 1, "durée " + ticks + " ticks, attendu " + expected);
			helper.assertValueEqual(ConstructionTests.count(player, Items.COBBLESTONE), 3, "pierre taillée");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.raw(OreType.NICKEL)), 1, "nickel brut");
			helper.assertValueEqual(ConstructionTests.count(player, Items.ICE), 1, "bloc de glace");
			helper.assertValueEqual(ConstructionTests.count(player, Items.COBBLED_DEEPSLATE), 1, "deepslate pavée");
			helper.assertTrue(level.getBlockState(helper.absolutePos(new BlockPos(2, 3, 1))).isAir(), "la glace a laissé de l'eau");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Règle unique des foreuses (2026-12-16) : dans la sphère, bedrock, barrière, armure légère (bloc de grille du mod) et verre
	 * collé à une minuterie (bloc vanilla de station) sont épargnés ; la pierre visée et des briques de pierre isolées (bloc de
	 * construction vanilla hors de toute station) sont forées. Attente de 5 ticks : une station est indexée au tick qui suit sa
	 * pose.
	 */
	@GameTest
	public void drillSparesUnbreakableAndStationBlocks(GameTestHelper helper) {
		BlockPos target = new BlockPos(3, 3, 1);
		BlockPos bricks = new BlockPos(3, 4, 1);
		helper.setBlock(target, Blocks.STONE);
		helper.setBlock(bricks, Blocks.STONE_BRICKS);
		helper.setBlock(new BlockPos(2, 3, 1), Blocks.BEDROCK);
		helper.setBlock(new BlockPos(4, 3, 1), Blocks.BARRIER);
		helper.setBlock(new BlockPos(3, 2, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(new BlockPos(3, 3, 3), ModBlocks.TIMER_BLOCK);
		helper.setBlock(new BlockPos(3, 3, 2), Blocks.GLASS);
		helper.runAfterDelay(5, () -> {
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
			try {
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
				Vec3 hit = aimDrill(helper, player);
				drill(helper, player, hit, List.of(helper.absolutePos(target), helper.absolutePos(bricks)));
				// Quelques ticks de plus : rien d'autre ne part.
				drillTicks(helper, player, target, hit, 20);
				helper.assertBlockNotPresent(Blocks.STONE, target);
				helper.assertBlockNotPresent(Blocks.STONE_BRICKS, bricks);
				helper.assertValueEqual(ConstructionTests.count(player, Items.COBBLESTONE), 1, "pierre taillée");
				helper.assertValueEqual(ConstructionTests.count(player, Items.STONE_BRICKS), 1, "briques de pierre isolées");
				helper.assertBlockPresent(Blocks.BEDROCK, new BlockPos(2, 3, 1));
				helper.assertBlockPresent(Blocks.BARRIER, new BlockPos(4, 3, 1));
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(3, 2, 1));
				helper.assertBlockPresent(Blocks.GLASS, new BlockPos(3, 3, 2));
				helper.assertBlockPresent(ModBlocks.TIMER_BLOCK, new BlockPos(3, 3, 3));
				helper.assertValueEqual(ground(helper, null), 0, "rien au sol");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Objets {@code item} au sol autour de la structure (null : tous). */
	private static int ground(GameTestHelper helper, @Nullable Item item) {
		int total = 0;
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(2.0))) {
			if (item == null || entity.getItem().is(item)) {
				total += entity.getItem().getCount();
			}
		}
		return total;
	}

	/** Coffre posé au bloc relatif {@code pos}, garni des piles données (un emplacement sur trois), propriétaire donné. */
	private static Container chest(GameTestHelper helper, BlockPos pos, @Nullable BlockOwner owner, ItemStack... stacks) {
		helper.setBlock(pos, Blocks.CHEST);
		BlockEntity blockEntity = helper.getBlockEntity(pos, BlockEntity.class);
		ContainerOwnership.setOwner(blockEntity, owner);
		Container container = (Container) blockEntity;
		for (int slot = 0; slot < stacks.length; slot++) {
			container.setItem(slot * 3, stacks[slot]);
		}
		return container;
	}

	/**
	 * Plus de plafond de dureté (2026-12-16) : l'obsidienne (dureté 50) se fore en {@code dureté / débit} ticks (84 à 0,6 point
	 * par tick), à un tick près, et donne un bloc d'obsidienne.
	 */
	@GameTest
	public void drillTakesObsidianInTimeByHardness(GameTestHelper helper) {
		BlockPos target = new BlockPos(3, 3, 1);
		helper.setBlock(target, Blocks.OBSIDIAN);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			double hardness = helper.getBlockState(target).getDestroySpeed(helper.getLevel(), helper.absolutePos(target));
			int expected = (int) Math.ceil(hardness / ConstructionSettings.drillPowerPerTick - 1.0e-9);
			Vec3 hit = aimDrill(helper, player);
			int ticks = drill(helper, player, hit, List.of(helper.absolutePos(target)));
			helper.assertBlockNotPresent(Blocks.OBSIDIAN, target);
			helper.assertTrue(Math.abs(ticks - expected) <= 1, "obsidienne forée en " + ticks + " ticks, attendu " + expected);
			helper.assertValueEqual(ConstructionTests.count(player, Items.OBSIDIAN), 1, "bloc d'obsidienne");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Coffre garni foré : le coffre et tout son contenu dans l'inventaire, rien au sol. */
	@GameTest
	public void drillEmptiesAChestIntoTheInventory(GameTestHelper helper) {
		BlockPos target = new BlockPos(3, 3, 1);
		chest(helper, target, null, new ItemStack(Items.IRON_INGOT, 10), new ItemStack(Items.APPLE, 3));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(target)));
			helper.assertBlockNotPresent(Blocks.CHEST, target);
			helper.assertValueEqual(ConstructionTests.count(player, Items.CHEST), 1, "coffre");
			helper.assertValueEqual(ConstructionTests.count(player, Items.IRON_INGOT), 10, "fer du coffre");
			helper.assertValueEqual(ConstructionTests.count(player, Items.APPLE), 3, "pommes du coffre");
			helper.assertValueEqual(ground(helper, null), 0, "rien au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Inventaire presque plein (une case libre) : le coffre foré y entre, le reste de son contenu tombe au sol au bloc foré ; rien
	 * de perdu ni de doublé.
	 */
	@GameTest
	public void drillChestOverflowFallsToTheGround(GameTestHelper helper) {
		BlockPos target = new BlockPos(3, 3, 1);
		chest(helper, target, null, new ItemStack(Items.IRON_INGOT, 64), new ItemStack(Items.GOLD_INGOT, 20), new ItemStack(Items.APPLE, 3));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			for (int slot = 2; slot < 36; slot++) {
				player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
			}
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(target)));
			helper.assertBlockNotPresent(Blocks.CHEST, target);
			helper.assertTrue(ground(helper, null) > 0, "rien au sol : l'inventaire n'était pas plein");
			helper.assertValueEqual(ConstructionTests.count(player, Items.CHEST) + ground(helper, Items.CHEST), 1, "coffre");
			helper.assertValueEqual(ConstructionTests.count(player, Items.IRON_INGOT) + ground(helper, Items.IRON_INGOT), 64, "fer");
			helper.assertValueEqual(ConstructionTests.count(player, Items.GOLD_INGOT) + ground(helper, Items.GOLD_INGOT), 20, "or");
			helper.assertValueEqual(ConstructionTests.count(player, Items.APPLE) + ground(helper, Items.APPLE), 3, "pommes");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Protection active : le coffre d'un inconnu se fore (le bloc va dans l'inventaire), mais son contenu tombe au sol, comme à la
	 * pioche ; rien dans l'inventaire du foreur.
	 */
	@GameTest(environment = TopologyTests.PROTECTION)
	public void drillLeavesAStrangersChestContentsOnTheGround(GameTestHelper helper) {
		BlockPos target = new BlockPos(3, 3, 1);
		chest(helper, target, new BlockOwner(UUID.randomUUID(), "inconnu"), new ItemStack(Items.IRON_INGOT, 10), new ItemStack(Items.APPLE, 3));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(target)));
			helper.assertBlockNotPresent(Blocks.CHEST, target);
			helper.assertValueEqual(ConstructionTests.count(player, Items.CHEST), 1, "coffre dans l'inventaire");
			helper.assertValueEqual(ConstructionTests.count(player, Items.IRON_INGOT), 0, "fer de l'inconnu dans l'inventaire");
			helper.assertValueEqual(ConstructionTests.count(player, Items.APPLE), 0, "pommes de l'inconnu dans l'inventaire");
			helper.assertValueEqual(ground(helper, Items.IRON_INGOT), 10, "fer de l'inconnu au sol");
			helper.assertValueEqual(ground(helper, Items.APPLE), 3, "pommes de l'inconnu au sol");
			helper.assertValueEqual(ground(helper, Items.CHEST), 0, "coffre au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Boîte de Shulker garnie : forée entière, son contenu reste dedans ; rien de sorti, rien au sol. */
	@GameTest
	public void drillKeepsShulkerContentsInTheBox(GameTestHelper helper) {
		BlockPos target = new BlockPos(3, 3, 1);
		helper.setBlock(target, Blocks.SHULKER_BOX);
		Container box = (Container) helper.getBlockEntity(target, BlockEntity.class);
		box.setItem(0, new ItemStack(Items.EMERALD, 9));
		box.setItem(4, new ItemStack(Items.COBBLESTONE, 64));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(target)));
			helper.assertBlockNotPresent(Blocks.SHULKER_BOX, target);
			helper.assertValueEqual(ConstructionTests.count(player, Items.SHULKER_BOX), 1, "boîte de Shulker");
			helper.assertValueEqual(ConstructionTests.count(player, Items.EMERALD), 0, "émeraudes sorties de la boîte");
			helper.assertValueEqual(ConstructionTests.count(player, Items.COBBLESTONE), 0, "pierre sortie de la boîte");
			ItemStack carried = ItemStack.EMPTY;
			for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
				if (player.getInventory().getItem(slot).is(Items.SHULKER_BOX)) {
					carried = player.getInventory().getItem(slot);
				}
			}
			ItemContainerContents contents = carried.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY);
			int emeralds = contents.nonEmptyItemCopyStream().filter(stack -> stack.is(Items.EMERALD)).mapToInt(ItemStack::getCount).sum();
			int cobble = contents.nonEmptyItemCopyStream().filter(stack -> stack.is(Items.COBBLESTONE)).mapToInt(ItemStack::getCount).sum();
			helper.assertValueEqual(emeralds, 9, "émeraudes dans la boîte");
			helper.assertValueEqual(cobble, 64, "pierre dans la boîte");
			helper.assertValueEqual(ground(helper, null), 0, "rien au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Zones protégées : en mode aventure, la foreuse ne fore rien ; un « mod de protection » qui refuse la casse d'un coffre le
	 * laisse en place avec son contenu (rien dans l'inventaire ni au sol), la pierre voisine permise est forée.
	 */
	@GameTest
	public void drillRespectsProtectedZones(GameTestHelper helper) {
		BlockPos target = new BlockPos(3, 3, 1);
		BlockPos stone = new BlockPos(3, 4, 1);
		helper.setBlock(target, Blocks.STONE);
		ServerPlayer adventurer = ConstructionTests.player(helper, GameType.ADVENTURE, new BlockPos(3, 2, 0));
		try {
			adventurer.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, adventurer);
			drillTicks(helper, adventurer, target, hit, 40);
			helper.assertBlockPresent(Blocks.STONE, target);
			helper.assertValueEqual(ConstructionTests.count(adventurer, Items.COBBLESTONE), 0, "pierre forée en aventure");
		} finally {
			ConstructionTests.remove(helper, adventurer);
		}
		Container guarded = chest(helper, target, null, new ItemStack(Items.DIAMOND, 4));
		helper.setBlock(stone, Blocks.STONE);
		PROTECTED.add(helper.absolutePos(target));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(stone)));
			drillTicks(helper, player, target, hit, 20);
			helper.assertBlockNotPresent(Blocks.STONE, stone);
			helper.assertBlockPresent(Blocks.CHEST, target);
			helper.assertValueEqual(TopologyTests.count(guarded, Items.DIAMOND), 4, "contenu du coffre protégé");
			helper.assertValueEqual(ConstructionTests.count(player, Items.CHEST), 0, "coffre protégé dans l'inventaire");
			helper.assertValueEqual(ConstructionTests.count(player, Items.DIAMOND), 0, "diamants du coffre protégé dans l'inventaire");
			helper.assertValueEqual(ground(helper, null), 0, "rien au sol");
		} finally {
			PROTECTED.remove(helper.absolutePos(target));
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Pas de forage à travers un bloc non forable (2026-12-16) : armure légère visée, coffre garni juste derrière, dans la
	 * sphère : le coffre reste avec son contenu ; la pierre au-dessus de l'armure, en vue, est forée.
	 */
	@GameTest
	public void drillDoesNotReachThroughUndrillableBlocks(GameTestHelper helper) {
		BlockPos armor = new BlockPos(3, 3, 1);
		BlockPos behind = new BlockPos(3, 3, 2);
		BlockPos stone = new BlockPos(3, 4, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		Container chest = chest(helper, behind, null, new ItemStack(Items.DIAMOND, 4));
		helper.setBlock(stone, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(stone)));
			drillTicks(helper, player, armor, hit, 40);
			helper.assertBlockNotPresent(Blocks.STONE, stone);
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, armor);
			helper.assertBlockPresent(Blocks.CHEST, behind);
			helper.assertValueEqual(TopologyTests.count(chest, Items.DIAMOND), 4, "contenu du coffre derrière l'armure");
			helper.assertValueEqual(ConstructionTests.count(player, Items.CHEST), 0, "coffre derrière l'armure foré");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Blocs de deux cases (défaut corrigé le 2026-12-16) : une porte en fer visée par sa moitié haute, puis un lit visé par son
	 * pied, sont forés en entier, une seule fois : une porte, puis un lit dans l'inventaire, rien au sol, les deux cases vides.
	 */
	@GameTest
	public void drillTakesDoorsAndBedsOnce(GameTestHelper helper) {
		BlockPos lower = new BlockPos(3, 2, 1);
		BlockPos upper = new BlockPos(3, 3, 1);
		helper.setBlock(lower, Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		helper.setBlock(upper, Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(lower), helper.absolutePos(upper)));
			drillTicks(helper, player, upper, hit, 5);
			helper.assertTrue(helper.getBlockState(lower).isAir() && helper.getBlockState(upper).isAir(), "porte non forée en entier");
			helper.assertValueEqual(ConstructionTests.count(player, Items.IRON_DOOR), 1, "une porte en fer");
			helper.assertValueEqual(ground(helper, null), 0, "rien au sol (porte)");
			BlockPos foot = upper;
			BlockPos head = new BlockPos(3, 3, 2);
			BlockState bed = Blocks.BED.red().defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
			helper.setBlock(foot, bed.setValue(BedBlock.PART, BedPart.FOOT));
			helper.setBlock(head, bed.setValue(BedBlock.PART, BedPart.HEAD));
			drill(helper, player, hit, List.of(helper.absolutePos(foot), helper.absolutePos(head)));
			drillTicks(helper, player, foot, hit, 5);
			helper.assertTrue(helper.getBlockState(foot).isAir() && helper.getBlockState(head).isAir(), "lit non foré en entier");
			helper.assertValueEqual(ConstructionTests.count(player, Blocks.BED.red().asItem()), 1, "un lit");
			helper.assertValueEqual(ConstructionTests.count(player, Items.IRON_DOOR), 1, "toujours une porte en fer");
			helper.assertValueEqual(ground(helper, null), 0, "rien au sol (lit)");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Revue du chantier des foreuses (M2) : porte en fer dont la moitié basse (case qui porte le butin) est refusée par un « mod de
	 * protection », visée par sa moitié haute : la casse n'est demandée qu'une fois pour la moitié basse (la case principale refusée
	 * est mémorisée avec la case visée), la porte reste entière, rien dans l'inventaire ni au sol.
	 */
	@GameTest
	public void drillAsksARefusedDoorOnce(GameTestHelper helper) {
		BlockPos lower = new BlockPos(3, 2, 1);
		BlockPos upper = new BlockPos(3, 3, 1);
		helper.setBlock(lower, Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		helper.setBlock(upper, Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
		BlockPos lowerAbs = helper.absolutePos(lower);
		PROTECTED.add(lowerAbs);
		REFUSALS.remove(lowerAbs);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			drillTicks(helper, player, upper, hit, 60);
			helper.assertBlockPresent(Blocks.IRON_DOOR, lower);
			helper.assertBlockPresent(Blocks.IRON_DOOR, upper);
			helper.assertValueEqual(REFUSALS.getOrDefault(lowerAbs, 0), 1, "casse de la moitié basse demandée");
			helper.assertValueEqual(ConstructionTests.count(player, Items.IRON_DOOR), 0, "porte refusée dans l'inventaire");
			helper.assertValueEqual(ground(helper, null), 0, "rien au sol");
		} finally {
			PROTECTED.remove(lowerAbs);
			REFUSALS.remove(lowerAbs);
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Revue du chantier des foreuses (I1) : caisse d'un « autre mod » ({@link KeepingCrate}, block entity inconnue dont la table de
	 * butin recopie l'inventaire dans l'objet rendu) garnie de 5 diamants et 3 émeraudes : forée dans l'ordre d'un joueur (retrait,
	 * puis butin calculé avec la block entity, rien de retiré à part), le contenu sort une fois, dans le tonneau rendu ; rien de
	 * doublé ni de perdu (inventaire et sol comptés, contenu des objets compris).
	 */
	@GameTest
	public void drillKeepsAnotherModsCrateWhole(GameTestHelper helper) {
		crateComesOutOnce(helper, KeepingCrate.block);
	}

	/**
	 * Contre-revue (I-b) : caisse d'un autre mod qui recopie son contenu dans son objet ET le lâche au sol à son retrait : le
	 * contenu sort une seule fois au total (au sol, lâché au retrait ; le tonneau, calculé ensuite, n'en recopie plus rien).
	 */
	@GameTest
	public void drillCountsASpillingCrateOnce(GameTestHelper helper) {
		crateComesOutOnce(helper, KeepingCrate.spilling);
	}

	/**
	 * Contre-revue (M-a) : caisse dont le retrait pose de la pierre taillée à sa place ({@code removeBlock} répond faux alors que la
	 * caisse est partie) : la casse compte comme faite, le tonneau et son contenu sont rendus une fois.
	 */
	@GameTest
	public void drillDeliversACrateReplacedOnRemoval(GameTestHelper helper) {
		crateComesOutOnce(helper, KeepingCrate.replacing);
	}

	/** Caisse de test garnie de 5 diamants et 3 émeraudes, forée : tonneau et contenu comptés une fois (inventaire et sol). */
	private static void crateComesOutOnce(GameTestHelper helper, Block crateBlock) {
		BlockPos target = new BlockPos(3, 3, 1);
		helper.setBlock(target, crateBlock);
		Container crate = (Container) helper.getBlockEntity(target, BlockEntity.class);
		crate.setItem(0, new ItemStack(Items.DIAMOND, 5));
		crate.setItem(4, new ItemStack(Items.EMERALD, 3));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(target)));
			helper.assertBlockNotPresent(crateBlock, target);
			List<ItemStack> everything = new ArrayList<>(player.getInventory().getNonEquipmentItems());
			for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(2.0))) {
				everything.add(entity.getItem());
			}
			helper.assertValueEqual(KeepingCrate.count(everything, Items.DIAMOND), 5, "diamants de la caisse (doublés ou perdus)");
			helper.assertValueEqual(KeepingCrate.count(everything, Items.EMERALD), 3, "émeraudes de la caisse (doublées ou perdues)");
			helper.assertValueEqual(KeepingCrate.count(everything, Items.BARREL), 1, "objet de la caisse");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Inventaire plein : le butin de la foreuse tombe au sol, au bloc foré. */
	@GameTest
	public void drillDropsLootWhenTheInventoryIsFull(GameTestHelper helper) {
		helper.setBlock(new BlockPos(3, 3, 1), Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			for (int slot = 1; slot < 36; slot++) {
				player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
			}
			Vec3 hit = aimDrill(helper, player);
			drill(helper, player, hit, List.of(helper.absolutePos(new BlockPos(3, 3, 1))));
			helper.assertBlockNotPresent(Blocks.STONE, new BlockPos(3, 3, 1));
			helper.assertItemEntityCountIs(Items.COBBLESTONE, new BlockPos(3, 3, 1), 2.0, 1);
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Point d'impact annoncé à plus d'un bloc du centre du bloc visé sur un axe (1,2 ou 1,5 bloc : l'ancienne borne de 2
	 * blocs en distance les acceptait) : annonce ignorée, comme vanilla ; à 0,5 bloc, acceptée.
	 */
	@GameTest
	public void announcedHitIsBoundedLikeVanilla(GameTestHelper helper) {
		BlockPos target = new BlockPos(1, 1, 1);
		helper.setBlock(target, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 3));
		try {
			BlockPos pos = helper.absolutePos(target);
			ToolTargets.forget(player.getUUID());
			for (Vec3 offset : List.of(new Vec3(1.2, 0.0, 0.0), new Vec3(0.0, 1.5, 0.0), new Vec3(0.3, 0.3, 1.1))) {
				ToolTargets.accept(player, new ToolTarget.World(pos, Direction.SOUTH, Vec3.atCenterOf(pos).add(offset)));
				helper.assertTrue(ToolTargets.resolve(player) == null, "impact accepté à " + offset + " du centre");
			}
			ToolTargets.accept(player, new ToolTarget.World(pos, Direction.SOUTH, Vec3.atCenterOf(pos).add(0.0, 0.0, 0.5)));
			helper.assertTrue(ToolTargets.resolve(player) != null, "impact refusé sur la face visée");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Vise la face nord du bloc relatif {@code face} depuis l'œil du joueur ; renvoie le point d'impact. */
	private static Vec3 aimAt(GameTestHelper helper, ServerPlayer player, BlockPos face) {
		Vec3 hit = Vec3.atCenterOf(helper.absolutePos(face)).add(0.0, 0.0, -0.5);
		Vec3 look = hit.subtract(player.getEyePosition()).normalize();
		player.snapTo(player.getX(), player.getY(), player.getZ(), AttachFrames.yawOf(look), AttachFrames.pitchOf(look));
		return hit;
	}

	private static void drillTicks(GameTestHelper helper, ServerPlayer player, BlockPos face, Vec3 hit, int ticks) {
		for (int tick = 0; tick < ticks; tick++) {
			ToolTargets.set(player, new ToolTarget.World(helper.absolutePos(face), Direction.NORTH, hit));
			useTick(player, tick);
		}
	}

	/**
	 * Portée : avec une portée d'interaction de 2 blocs (+ 1), la cible à 2,5 blocs de l'œil est forée, mais pas son voisin
	 * de la sphère, à 3,5 blocs.
	 */
	@GameTest
	public void drillOnlyTakesBlocksWithinReach(GameTestHelper helper) {
		helper.setBlock(new BlockPos(3, 3, 3), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 3, 4), Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE).setBaseValue(2.0);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimAt(helper, player, new BlockPos(3, 3, 3));
			drillTicks(helper, player, new BlockPos(3, 3, 3), hit, 40);
			helper.assertBlockNotPresent(Blocks.STONE, new BlockPos(3, 3, 3));
			helper.assertBlockPresent(Blocks.STONE, new BlockPos(3, 3, 4));
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Ligne de vue : une cible annoncée derrière un mur (hors de la sphère forée) n'est pas forée, ni le mur ; seuls des
	 * blocs de la sphère peuvent masquer un bloc foré.
	 */
	@GameTest
	public void drillDoesNotReachBehindAWall(GameTestHelper helper) {
		helper.setBlock(new BlockPos(3, 3, 1), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 3, 3), Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 0));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
			Vec3 hit = aimAt(helper, player, new BlockPos(3, 3, 3));
			drillTicks(helper, player, new BlockPos(3, 3, 3), hit, 40);
			helper.assertBlockPresent(Blocks.STONE, new BlockPos(3, 3, 3));
			helper.assertBlockPresent(Blocks.STONE, new BlockPos(3, 3, 1));
			helper.assertValueEqual(SuitService.runtime(player).energy(), 1.0, "énergie prélevée sans rien forer");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Énergie de la combinaison (P5 §5) : 20 ticks de soudure prélèvent 20 × le coût ; à sec, la soudeuse s'arrête sans
	 * souder ; la meuleuse prélève le sien ; en créatif, rien.
	 */
	@GameTest
	public void toolsDrawSuitEnergy(GameTestHelper helper) {
		BlockPos armor = new BlockPos(1, 1, 1);
		BlockPos complete = new BlockPos(3, 1, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ConstructionService.set(ConstructionTests.context(helper, armor), helper.absolutePos(armor), new ConstructionState(1, 1.0F));
		helper.setBlock(complete, ModBlocks.LIGHT_ARMOR_BLOCK);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 3));
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(2, 1, 3));
		try {
			SuitRuntime suit = SuitService.runtime(player);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
			for (int tick = 0; tick < 20; tick++) {
				ToolTargets.set(player, worldTarget(helper, armor, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertTrue(Math.abs(1.0 - suit.energy() - 20 * SuitSettings.welderEnergyPerTick) < 1.0e-9,
				String.format(Locale.ROOT, "énergie de soudure : %.8f", 1.0 - suit.energy()));
			// À sec : plus de soudure.
			suit.setEnergy(0.5 * SuitSettings.welderEnergyPerTick);
			float integrity = ConstructionTests.read(helper, armor).integrity();
			for (int tick = 20; tick < 25; tick++) {
				ToolTargets.set(player, worldTarget(helper, armor, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertValueEqual(ConstructionTests.read(helper, armor).integrity(), integrity, "soudure sans énergie");
			// Meuleuse : son propre coût par tick.
			suit.setEnergy(1.0);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
			for (int tick = 0; tick < 10; tick++) {
				ToolTargets.set(player, worldTarget(helper, complete, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertTrue(Math.abs(1.0 - suit.energy() - 10 * SuitSettings.grinderEnergyPerTick) < 1.0e-9,
				String.format(Locale.ROOT, "énergie de meulage : %.8f", 1.0 - suit.energy()));
			// Créatif : gratuit.
			creative.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
			for (int tick = 0; tick < 10; tick++) {
				ToolTargets.set(creative, worldTarget(helper, armor, Direction.SOUTH));
				useTick(creative, tick);
			}
			helper.assertValueEqual(SuitService.runtime(creative).energy(), 1.0, "énergie prélevée en créatif");
		} finally {
			ConstructionTests.remove(helper, player);
			ConstructionTests.remove(helper, creative);
		}
		helper.succeed();
	}

	/**
	 * Meulage créatif d'un conteneur, inventaire plein : son contenu, qui ne rentre pas, tombe au sol au bloc
	 * ({@code Inventory#add} l'aurait détruit, « matériaux infinis »).
	 */
	@GameTest
	public void creativeGrindingDropsContainerContentsThatDoNotFit(GameTestHelper helper) {
		BlockPos cargo = new BlockPos(1, 1, 1);
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity container = helper.getBlockEntity(cargo, CargoContainerBlockEntity.class);
		container.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		container.setItem(1, new ItemStack(Items.GOLD_INGOT, 32));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 3));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
			for (int slot = 1; slot < 36; slot++) {
				player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
			}
			for (int tick = 0; tick < 100 && helper.getBlockState(cargo).is(ModBlocks.SMALL_CARGO_CONTAINER); tick++) {
				ToolTargets.set(player, worldTarget(helper, cargo, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertBlockNotPresent(ModBlocks.SMALL_CARGO_CONTAINER, cargo);
			int iron = 0;
			int gold = 0;
			for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(helper.absolutePos(cargo)).inflate(2.0))) {
				if (item.getItem().is(Items.IRON_INGOT)) {
					iron += item.getItem().getCount();
				} else if (item.getItem().is(Items.GOLD_INGOT)) {
					gold += item.getItem().getCount();
				}
				item.discard();
			}
			helper.assertValueEqual(iron, 64, "lingots de fer au sol");
			helper.assertValueEqual(gold, 32, "lingots d'or au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Le créatif soude un squelette en un éclair sans rien consommer, et le meule sans rien recevoir. */
	@GameTest
	public void creativeToolsConsumeAndReturnNothing(GameTestHelper helper) {
		BlockPos armor = new BlockPos(1, 1, 1);
		helper.setBlock(armor, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 3));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
			for (int tick = 0; tick < 20; tick++) {
				ToolTargets.set(player, worldTarget(helper, armor, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(armor)), BuildStage.COMPLETE, "soudure créative");
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
			for (int tick = 0; tick < 40; tick++) {
				ToolTargets.set(player, worldTarget(helper, armor, Direction.SOUTH));
				useTick(player, tick);
			}
			helper.assertBlockNotPresent(ModBlocks.HEAVY_ARMOR_BLOCK, armor);
			for (Item item : List.of(ModItems.STEEL_PLATE, ModItems.METAL_GRID)) {
				helper.assertValueEqual(ConstructionTests.count(player, item), 0, "rendu en créatif : " + item);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Budget (P4_DESIGN §14) : coût d'un tick de soudure côté serveur (cible revalidée, règles, écriture de l'entrée, détail
	 * renvoyé), mesuré sur 400 ticks d'une raffinerie après échauffement. Borne large (0,2 ms par tick) ; la mesure est
	 * journalisée (cible : 4 soudeurs sous 0,05 ms).
	 */
	@GameTest
	public void weldingTickFitsTheBudget(GameTestHelper helper) {
		BlockPos refinery = new BlockPos(1, 1, 1);
		helper.setBlock(refinery, ModBlocks.REFINERY.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ConstructionService.set(ConstructionTests.context(helper, refinery), helper.absolutePos(refinery), new ConstructionState(1, 1.0F));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 3));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
			ConstructionTests.giveList(player, ModBlocks.REFINERY);
			for (int tick = 0; tick < 50; tick++) {
				ToolTargets.set(player, worldTarget(helper, refinery, Direction.SOUTH));
				useTick(player, tick);
			}
			long start = System.nanoTime();
			for (int tick = 50; tick < 450; tick++) {
				ToolTargets.set(player, worldTarget(helper, refinery, Direction.SOUTH));
				useTick(player, tick);
			}
			double perTick = (System.nanoTime() - start) / 1.0e6 / 400.0;
			SpaceCraft.LOGGER.info("[HandToolTest] tick de soudure : {} ms", String.format(Locale.ROOT, "%.4f", perTick));
			helper.assertTrue(perTick < 0.2, "tick de soudure en " + perTick + " ms");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}
}
