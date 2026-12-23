package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintIds;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintResolver;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.BlueprintTransfer;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectionSync;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProjectorIndex;
import com.spacecraft.blueprint.UploadedBlueprints;
import com.spacecraft.command.BlueprintCommands;
import com.spacecraft.config.IntSetting;
import com.spacecraft.config.ServerConfigData;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import com.spacecraft.network.payload.BlueprintUploadPayload;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolStatus;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Tailles réglables des vaisseaux et des plans ({@code /spacecraft config}, 2026-12-09) : plafond d'un assemblage
 * ({@code ships.max_assembly_blocks}, borné aussi par {@code ships.max_blocks}) ; taille maximale d'un vaisseau pour la pose à bord
 * (objet de bloc, outil de construction, soudure d'une projection, bloc à plusieurs cases), 0 sans limite ; réglage baissé sous un
 * vaisseau existant (rien retiré, soudure, meulage et scission permis) ; commande (niveaux, bornes, fichier du monde, remise) ;
 * plans : envoi refusé au-delà du réglage avec sa valeur, limites figées à la réception, plan rangé puis rendu inutilisable par la
 * baisse (hôtel des ventes, aperçu, projecteur), projecteur qui garde un plan plus grand que le réglage, projection trop grosse
 * pour le paquet jamais envoyée ({@code ProjectionSync}) ; soudeuse de vaisseau qui soude encore un squelette derrière des cases
 * projetées refusées par la taille.
 *
 * <p>Un réglage changé dans un test du lot principal l'est et rétabli dans le même appel (fil du serveur) : aucun autre test ne le
 * voit. Les tests qui le gardent plusieurs ticks sont dans le lot à part {@value #SIZES}, remis aux défauts au démontage (avec la
 * projection trop grosse, qui charge le réseau d'un plan de 61 200 blocs) ; la soudeuse de vaisseau, qui garde
 * {@code ships.max_blocks} à la taille de son vaisseau, a son propre lot ({@value #SIZE_WELDER}).
 */
public class ShipSizeGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String SIZES = "spacecraft-test:ship_sizes";
	private static final String SIZE_WELDER = "spacecraft-test:ship_size_welder";
	private static final String TOO_LARGE_TO_GROW = "message.spacecraft.ship.too_large_to_grow";
	private static final String ASSEMBLY_TOO_LARGE = "message.spacecraft.ship.assemble.too_large";
	private static final String UPLOAD_TOO_MANY = "message.spacecraft.blueprint.upload.too_many_blocks";
	private static final BlueprintUploadPayload.Target MAIN = new BlueprintUploadPayload.Target.Hand(InteractionHand.MAIN_HAND);

	/**
	 * Source de composants toujours servie, qui ne pose pas en bloc complet (squelette, comme une soudeuse en survie) ; reprise par
	 * {@link BaseLimitGameTests}.
	 */
	static final ComponentSource STOCKED = new ComponentSource() {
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

	// --- Aides -----------------------------------------------------------------------------------------------

	private static String suffix() {
		return UUID.randomUUID().toString().substring(0, 6);
	}

	/** Le message est-il traduit par {@code key}, avec {@code argument} en premier argument ? */
	private static boolean says(@Nullable Component message, String key, Object argument) {
		return message != null && message.getContents() instanceof TranslatableContents contents && contents.getKey().equals(key)
			&& contents.getArgs().length > 0 && String.valueOf(contents.getArgs()[0]).equals(String.valueOf(argument));
	}

	/** Plan plein de {@code sx × sy × sz} blocs d'armure légère, sans ancre. */
	private static BlueprintData boxPlan(String name, int sx, int sy, int sz) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(sx - 1, sy - 1, sz - 1), TopologyTests.armor());
		return BlueprintData.capture(UUID.randomUUID(), name + " " + suffix(), UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> false);
	}

	private static byte[] bytes(BlueprintData data) {
		try {
			return BlueprintFiles.encodeTransfer(data);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static ProjectorBlockEntity worldProjector(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos.south(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos.south(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		return helper.getBlockEntity(pos, ProjectorBlockEntity.class);
	}

	private static boolean indexed(GameTestHelper helper, ProjectorBlockEntity projector) {
		return ProjectorIndex.entries(helper.getLevel()).stream().anyMatch(entry -> entry.projector() == projector);
	}

	// --- 1 : assemblage ----------------------------------------------------------------------------------------

	/**
	 * Ligne de 9 blocs : refusée avec {@code ships.max_assembly_blocks} à 8 (« plus de 8 »), rien n'est retiré du monde ; refusée
	 * aussi avec {@code ships.max_blocks} à 8 (le plus petit des deux) ; assemblée à 9 avec {@code ships.max_blocks} à 0 (ignoré).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void assemblyFollowsBothSettings(GameTestHelper helper) {
		for (int x = 1; x <= 9; x++) {
			helper.setBlock(new BlockPos(x, 1, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		BlockPos start = helper.absolutePos(new BlockPos(1, 1, 2));
		int assembly = ShipSettings.MAX_ASSEMBLY_BLOCKS.get();
		int ship = ShipSettings.MAX_BLOCKS.get();
		ShipEntity assembled = null;
		try {
			// Réglages changés et rétablis dans le même appel (fil du serveur) : aucun autre test ne les voit.
			ShipSettings.MAX_ASSEMBLY_BLOCKS.set(8);
			ShipOperationResult refused = ShipAssembler.assemble(helper.getLevel(), start);
			helper.assertTrue(!refused.success() && says(refused.message(), ASSEMBLY_TOO_LARGE, 8), "plafond d'assemblage : " + refused.message().getString());
			for (int x = 1; x <= 9; x++) {
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(x, 1, 2));
			}
			ShipSettings.MAX_ASSEMBLY_BLOCKS.set(4_096);
			ShipSettings.MAX_BLOCKS.set(8);
			refused = ShipAssembler.assemble(helper.getLevel(), start);
			helper.assertTrue(!refused.success() && says(refused.message(), ASSEMBLY_TOO_LARGE, 8), "borné par ships.max_blocks : "
				+ refused.message().getString());
			ShipSettings.MAX_BLOCKS.set(0);
			ShipSettings.MAX_ASSEMBLY_BLOCKS.set(9);
			ShipOperationResult accepted = ShipAssembler.assemble(helper.getLevel(), start);
			helper.assertTrue(accepted.success(), "9 blocs au plafond de 9 : " + accepted.message().getString());
			assembled = accepted.ship();
			helper.assertValueEqual(assembled.getStorage().blockCount(), 9, "blocs assemblés");
		} finally {
			ShipSettings.MAX_ASSEMBLY_BLOCKS.set(assembly);
			ShipSettings.MAX_BLOCKS.set(ship);
			if (assembled != null) {
				assembled.discard();
			}
		}
		helper.succeed();
	}

	// --- 2 : construction à bord ---------------------------------------------------------------------------------

	/**
	 * Vaisseau de N blocs, {@code ships.max_blocks} à N : l'objet de bloc est refusé (rien consommé, refus annoncé avec la limite) ;
	 * à 0, il est posé. L'outil de construction pose une raffinerie de 16 cases : refusée à la limite, puis avec 15 cases de place
	 * (rien consommé), posée avec 16.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void constructionStopsAtTheShipSize(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 2, 3), TestPlayers.uniqueName("taille"), false);
		int previous = ShipSettings.MAX_BLOCKS.get();
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
			ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(clicked.above().west(2)), -90.0F, 30.0F);
			BlockPos floor = new BlockPos(bounds.minX(), bounds.minY(), bounds.minZ() + 2);
			int size = ship.getStorage().blockCount();
			// Réglage changé et rétabli dans le même appel (fil du serveur) : aucun autre test ne le voit.
			ShipSettings.MAX_BLOCKS.set(size);

			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.LIGHT_ARMOR_BLOCK, 4));
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, floor, Direction.UP, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(floor.above()).isAir(), "bloc posé au-delà de la taille : " + ship.getBlockState(floor.above()));
			helper.assertValueEqual(player.getMainHandItem().getCount(), 4, "bloc consommé par un refus");
			helper.assertTrue(player.overlays.stream().anyMatch(message -> says(message, TOO_LARGE_TO_GROW, size)), "refus annoncé : " + player.overlays);
			helper.assertValueEqual(ship.getStorage().blockCount(), size, "taille après le refus");

			ShipSettings.MAX_BLOCKS.set(0);
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, floor, Direction.UP, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(floor.above()).is(ModBlocks.LIGHT_ARMOR_BLOCK), "0 : bloc posé, " + ship.getBlockState(floor.above()));
			helper.assertValueEqual(player.getMainHandItem().getCount(), 3, "un bloc consommé");
			int grown = ship.getStorage().blockCount();

			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.REFINERY),
				ConstructionSelectPayload.AUTO);
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
			int cells = RefineryMultiCellGameTests.footprint().parts();
			for (int room : new int[] {0, cells - 1}) {
				player.clearMessages();
				ShipSettings.MAX_BLOCKS.set(grown + room);
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
				helper.assertTrue(ship.getBlockState(clicked.above()).isAir(), "raffinerie posée avec " + room + " cases de place");
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 2, "plaque consommée par un refus (" + room + ")");
				helper.assertTrue(player.shown(TOO_LARGE_TO_GROW), "refus de l'outil annoncé (" + room + ") : " + player.overlays);
			}
			ShipSettings.MAX_BLOCKS.set(grown + cells);
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(clicked.above()).is(ModBlocks.REFINERY), "raffinerie non posée avec " + cells + " cases de place");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 1, "une plaque consommée");
			helper.assertValueEqual(ship.getStorage().blockCount(), grown + cells, "taille atteinte");
		} finally {
			ShipSettings.MAX_BLOCKS.set(previous);
			TestPlayers.disconnect(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Soudure d'une projection à bord ({@code ProjectionService#place}, comme la soudeuse de vaisseau) : refusée à la taille maximale,
	 * avec le message ; posée avec une case de place ; réglage baissé sous la nouvelle taille, le squelette se soude jusqu'au bout.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void projectionStopsAtTheShipSize(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(4, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 2), ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		BlockPos cell = new BlockPos(3, 1, 1);
		storage.setBlockState(cell, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProjectorBlockEntity projector = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 2), ProjectorBlockEntity.class);
		projector.setPlan(BlueprintData.capture(UUID.randomUUID(), "Taille", UUID.randomUUID(), "Testeur", System.currentTimeMillis(),
			ship.getStorage(), state -> state.is(ModBlocks.PROJECTOR)));
		ship.setBlockState(cell, Blocks.AIR.defaultBlockState());
		helper.runAfterDelay(5, () -> {
			int previous = ShipSettings.MAX_BLOCKS.get();
			try {
				helper.assertTrue(projector.isProjecting(), "projette à bord");
				GridContext context = ship.gridContext();
				ProjectionService.Buildable buildable = ProjectionService.buildableAt(context, cell);
				helper.assertTrue(buildable != null, "case projetée constructible");
				int size = ship.getStorage().blockCount();
				// Réglage changé et rétabli dans le même appel (fil du serveur) : aucun autre test ne le voit.
				ShipSettings.MAX_BLOCKS.set(size);
				ConstructionService.PlaceResult refused = ProjectionService.place(context, cell, buildable, STOCKED, null, ItemStack.EMPTY);
				helper.assertFalse(refused.limited(), "motif : la taille, pas la limite de vaisseaux");
				helper.assertTrue(!refused.placed() && says(refused.refused(), TOO_LARGE_TO_GROW, size), "projection soudée au-delà de la taille : "
					+ refused);
				helper.assertTrue(ship.getBlockState(cell).isAir(), "case posée malgré le refus");
				ShipSettings.MAX_BLOCKS.set(size + 1);
				helper.assertTrue(ProjectionService.place(context, cell, buildable, STOCKED, null, ItemStack.EMPTY).placed(), "case de place : posée");
				ShipSettings.MAX_BLOCKS.set(size);
				ConstructionRules.WeldResult welded = ConstructionTests.weld(context, cell, STOCKED, 2_000);
				helper.assertTrue(welded != null && welded.outcome() == ConstructionRules.WeldOutcome.COMPLETE,
					"soudure au-dessus du réglage : " + (welded == null ? null : welded.outcome()));
			} finally {
				ShipSettings.MAX_BLOCKS.set(previous);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Soudeuse de vaisseau réelle (vers l'est) sur un vaisseau à sa taille maximale ({@code ships.max_blocks} réglé à sa taille pour
	 * tout le lot {@value #SIZE_WELDER}) : quatre cases projetées par son propre projecteur, plus proches de sa face avant qu'un
	 * squelette d'armure, sont refusées sans compter parmi ses cibles du tick ({@code ShipToolSettings#maxTargets} : 4) ; le squelette
	 * se soude jusqu'au bout avec les plaques du cargo, aucune case projetée n'est posée, puis l'état passe à « vaisseau à sa taille
	 * maximale ».
	 */
	@GameTest(environment = SIZE_WELDER, maxTicks = 300)
	public void shipWelderWeldsPastRefusedProjections(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, -1), new BlockPos(5, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 1, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 1, 0), ModBlocks.SHIP_WELDER.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		storage.setBlockState(new BlockPos(0, 1, 2), ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		// Face avant de la soudeuse en (3 ; 1,5 ; 0,5) : ces cases sont à 0,5, 1,1, 1,1 et 1,5 bloc, le squelette à 1,8.
		List<BlockPos> projected = List.of(new BlockPos(3, 1, 0), new BlockPos(3, 1, 1), new BlockPos(3, 1, -1), new BlockPos(4, 1, 0));
		BlockPos frame = new BlockPos(4, 1, 1);
		projected.forEach(cell -> storage.setBlockState(cell, TopologyTests.armor()));
		storage.setBlockState(frame, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 0), CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 16));
		ShipToolBlockEntity welder = TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 0), ShipToolBlockEntity.class);
		ProjectorBlockEntity projector = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 2), ProjectorBlockEntity.class);
		projector.setPlan(BlueprintData.capture(UUID.randomUUID(), "Soudeuse", UUID.randomUUID(), "Testeur", System.currentTimeMillis(),
			ship.getStorage(), state -> state.is(ModBlocks.PROJECTOR)));
		projected.forEach(cell -> ship.setBlockState(cell, Blocks.AIR.defaultBlockState()));
		ship.setBlockState(frame, Blocks.AIR.defaultBlockState());
		helper.assertTrue(ConstructionService.placeFrame(ship.gridContext(), frame, TopologyTests.armor(), STOCKED, null, ItemStack.EMPTY).placed(),
			"squelette posé aux réglages par défaut");
		int size = ship.getStorage().blockCount();
		// Gardé à la taille du vaisseau plusieurs ticks : lot à part, remis au démontage.
		ShipSettings.MAX_BLOCKS.set(size);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(projector.isProjecting(), "projette à bord");
				for (BlockPos cell : projected) {
					helper.assertTrue(ProjectionService.buildableAt(ship.gridContext(), cell) != null, "case projetée non constructible : " + cell);
				}
				welder.setContinuous(true);
			})
			.thenWaitUntil(() -> helper.assertTrue(BuildStage.isComplete(ship.getBlockState(frame)), "squelette pas soudé derrière les cases "
				+ "refusées : " + ship.getBlockState(frame) + ", état " + welder.status()))
			.thenWaitUntil(() -> helper.assertValueEqual(welder.status(), ShipToolStatus.SHIP_SIZE, "état une fois le squelette soudé"))
			.thenExecute(() -> {
				try {
					for (BlockPos cell : projected) {
						helper.assertTrue(ship.getBlockState(cell).isAir(), "case projetée posée au-delà de la taille : " + cell);
					}
					helper.assertValueEqual(ship.getStorage().blockCount(), size, "taille du vaisseau");
				} finally {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- 3 : réglage baissé sous un vaisseau existant (lot à part) -----------------------------------------------------

	/**
	 * Haltère de 19 blocs et un squelette, {@code ships.max_blocks} baissé à 5 pour tout le lot : le vaisseau reste entier ;
	 * le squelette se soude jusqu'au bout, un bloc se meule, et le pont retiré scinde toujours le vaisseau en deux.
	 */
	@GameTest(environment = SIZES, maxTicks = 60)
	public void loweringBelowAShipRemovesNothing(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(3, 0, 1), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(4, 0, 0), new BlockPos(6, 0, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
		BlockPos frame = new BlockPos(0, 1, 0);
		helper.assertTrue(ConstructionService.placeFrame(ship.gridContext(), frame, TopologyTests.armor(), STOCKED, null, ItemStack.EMPTY).placed(),
			"squelette posé aux réglages par défaut");
		int size = ship.getStorage().blockCount();
		// Gardé baissé plusieurs ticks : lot à part, remis au démontage.
		ShipSettings.MAX_BLOCKS.set(5);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				try {
					helper.assertTrue(!ship.isRemoved() && ship.getStorage().blockCount() == size, "vaisseau touché par la baisse : "
						+ ship.getStorage().blockCount() + " blocs sur " + size);
					GridContext context = ship.gridContext();
					ConstructionRules.WeldResult welded = ConstructionTests.weld(context, frame, STOCKED, 2_000);
					helper.assertTrue(welded != null && welded.outcome() == ConstructionRules.WeldOutcome.COMPLETE,
						"soudure au-dessus du réglage : " + (welded == null ? null : welded.outcome()));
					BlockPos corner = new BlockPos(6, 0, 2);
					ConstructionTests.grind(context, corner, STOCKED, null, 2_000);
					helper.assertTrue(ship.getBlockState(corner).isAir(), "meulage au-dessus du réglage : " + ship.getBlockState(corner));
					TopologyTests.removeAndSplit(ship, new BlockPos(3, 0, 1));
					ShipEntity child = TopologyTests.onlyChild(helper, ship);
					helper.assertValueEqual(ship.getStorage().blockCount() + child.getStorage().blockCount(), size - 2, "blocs après la scission");
					child.discard();
				} finally {
					ShipSettings.MAX_BLOCKS.reset();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- 4 : commande --------------------------------------------------------------------------------------------

	/** Messages reçus par une source de commande. */
	private static final class Recorder implements CommandSource {
		final List<Component> lines = new CopyOnWriteArrayList<>();

		@Override
		public void sendSystemMessage(Component message) {
			lines.add(message);
		}

		@Override
		public boolean acceptsSuccess() {
			return true;
		}

		@Override
		public boolean acceptsFailure() {
			return true;
		}

		@Override
		public boolean shouldInformAdmins() {
			return false;
		}

		boolean said(String key) {
			return lines.stream().anyMatch(line -> TestPlayers.hasKey(line, key));
		}
	}

	private static int run(MinecraftServer server, CommandSourceStack source, String command) {
		return ShipLimitGameTests.run(server, source, command);
	}

	/**
	 * {@code /spacecraft config} pour les tailles : {@code ships.max_blocks 0} accepté au niveau 3 et gardé avec le monde, refusé au
	 * niveau 2 ({@code admin_only}) ; {@code ships.max_assembly_blocks 0} et {@code blueprints.max_blocks 16385} hors bornes
	 * ({@code out_of_range}) ; l'enveloppe des sections (1 024) acceptée ; remises à leur défaut, plus rien dans le fichier.
	 */
	@GameTest(maxTicks = 20)
	public void configCommandSetsTheSizes(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		Recorder recorder = new Recorder();
		CommandSourceStack admin = server.createCommandSourceStack().withSource(recorder).withPermission(LevelBasedPermissionSet.ADMIN);
		CommandSourceStack gamemaster = server.createCommandSourceStack().withSource(recorder).withPermission(LevelBasedPermissionSet.GAMEMASTER);
		try {
			// Réglages changés et rétablis dans le même appel (fil du serveur) : aucun autre test ne les voit.
			helper.assertValueEqual(run(server, admin, "spacecraft config ships.max_blocks 0"), 1, "0 au niveau 3");
			helper.assertValueEqual(ShipSettings.MAX_BLOCKS.get(), 0, "réglage changé");
			helper.assertValueEqual(stored(server).get("ships.max_blocks"), 0, "gardé avec le monde");
			helper.assertValueEqual(run(server, gamemaster, "spacecraft config ships.max_blocks 100"), 0, "niveau 2 accepté");
			helper.assertTrue(recorder.said("command.spacecraft.config.admin_only"), "refus du niveau 2 : " + recorder.lines);
			helper.assertValueEqual(ShipSettings.MAX_BLOCKS.get(), 0, "changé au niveau 2");
			helper.assertValueEqual(run(server, gamemaster, "spacecraft config ships.max_blocks"), 1, "lecture au niveau 2");

			recorder.lines.clear();
			helper.assertValueEqual(run(server, admin, "spacecraft config ships.max_assembly_blocks 0"), 0, "assemblage à 0 accepté");
			helper.assertValueEqual(run(server, admin, "spacecraft config ships.max_assembly_blocks 32769"), 0, "au-dessus du plafond accepté");
			helper.assertValueEqual(run(server, admin, "spacecraft config blueprints.max_blocks 16385"), 0, "au-dessus de l'enveloppe accepté");
			helper.assertValueEqual(run(server, admin, "spacecraft config ships.max_blocks 1000001"), 0, "au-dessus d'un million accepté");
			helper.assertTrue(recorder.said("command.spacecraft.config.out_of_range"), "hors bornes annoncé : " + recorder.lines);
			helper.assertValueEqual(ShipSettings.MAX_ASSEMBLY_BLOCKS.get(), 4_096, "assemblage changé par un refus");
			helper.assertValueEqual(BlueprintSettings.MAX_BLOCKS.get(), 4_096, "plans changés par un refus");
			helper.assertValueEqual(run(server, admin, "spacecraft config blueprints.max_sections 1024"), 1, "enveloppe des sections");
			helper.assertValueEqual(BlueprintSettings.MAX_SECTIONS.get(), BlueprintSettings.MAX_SECTIONS_CEILING, "sections changées");
			helper.assertValueEqual(run(server, admin, "spacecraft config ships.max_assembly_blocks 32768"), 1, "plafond d'assemblage");

			helper.assertValueEqual(run(server, admin, "spacecraft config reset ships.max_blocks"), 1, "remise de ships.max_blocks");
			helper.assertValueEqual(run(server, admin, "spacecraft config reset blueprints.max_sections"), 1, "remise des sections");
			helper.assertValueEqual(run(server, admin, "spacecraft config reset ships.max_assembly_blocks"), 1, "remise de l'assemblage");
			helper.assertValueEqual(ShipSettings.MAX_BLOCKS.get(), 16_384, "défaut rétabli");
			helper.assertValueEqual(BlueprintSettings.MAX_SECTIONS.get(), 256, "défaut des sections rétabli");
			helper.assertTrue(stored(server).keySet().stream().noneMatch(name -> name.startsWith("ships.max") || name.startsWith("blueprints.")),
				"défauts gardés dans le fichier : " + stored(server));
		} finally {
			ShipSettings.SIZE_SETTINGS.forEach(IntSetting::reset);
			BlueprintSettings.SIZE_SETTINGS.forEach(IntSetting::reset);
			ServerConfigData.store(server);
		}
		helper.succeed();
	}

	private static Map<String, Integer> stored(MinecraftServer server) {
		return server.getDataStorage().computeIfAbsent(ServerConfigData.TYPE).values();
	}

	// --- 5 : plans -------------------------------------------------------------------------------------------------

	/** Envoi attendu jusqu'à sa fin. */
	private static CompletableFuture<BlueprintTransfer.Outcome> upload(ServerPlayer player, byte[] bytes) {
		RateLimits.forget(player);
		return BlueprintTransfer.onUpload(player, new BlueprintUploadPayload(MAIN, bytes));
	}

	/**
	 * Envoi n° {@code index} parti et traité. Une étape en échec ({@code thenExecute}) n'arrête pas la séquence dans le même tick et
	 * le dernier échec l'emporte : attendre un envoi précis, jamais parti après un échec, garde le message du premier.
	 */
	private static boolean sent(List<CompletableFuture<BlueprintTransfer.Outcome>> steps, int index) {
		return steps.size() > index && steps.get(index).isDone();
	}

	/** Dernier message de barre d'action (ou de chat) de clé {@code key} reçu par la sonde, ou null. */
	private static @Nullable Component lastMessage(PacketProbe probe, String key) {
		Component found = null;
		for (PacketProbe.Received received : probe.received()) {
			if (received.packet() instanceof ClientboundSystemChatPacket chat && TestPlayers.hasKey(chat.content(), key)) {
				found = chat.content();
			}
		}
		return found;
	}

	/** Plan écrit de cet identifiant dans l'inventaire du joueur, ou null. */
	private static @Nullable BlueprintRef written(ServerPlayer player, UUID id) {
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			BlueprintRef ref = BlueprintItem.ref(stack);
			if (ref != null && ref.id().equals(id)) {
				return ref;
			}
		}
		return null;
	}

	private static ItemStack writtenStack(BlueprintData data) {
		ItemStack stack = new ItemStack(ModItems.BLUEPRINT);
		stack.set(ModDataComponents.BLUEPRINT, new BlueprintRef(data.id(), data.name(), data.blockCount()));
		return stack;
	}

	/**
	 * Envois de plans selon {@code blueprints.max_blocks} (réglage changé et rétabli autour de chaque appel) : 5 000 blocs refusés aux
	 * réglages par défaut (« au plus 4 096 ») ; limites figées à la réception (envoi reçu à 4 999, réglage rétabli aussitôt : le
	 * retour sur le fil du serveur, au tick suivant, annonce toujours « au plus 4 999 ») ; réglage relevé à 6 000 le temps de la
	 * réception : rangé. Revenu à 4 096 : inutilisable pour l'hôtel des ventes, l'aperçu et le projecteur ({@code too_large}), sans
	 * être retiré ; relevé de nouveau, utilisable et chargé.
	 */
	@GameTest(maxTicks = 200)
	public void uploadsFollowTheSetting(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "tailles-" + suffix());
		ServerPlayer player = probe.player;
		TestHooks.setAssumeBlueprintChannel(player.getUUID(), true);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 4));
		BlueprintData large = boxPlan("Grand", 20, 10, 25);
		byte[] largeBytes = bytes(large);
		UUID largeId = BlueprintIds.uploadId(player.getUUID(), largeBytes);
		ProjectorBlockEntity projector = worldProjector(helper, new BlockPos(4, 1, 4));
		List<CompletableFuture<BlueprintTransfer.Outcome>> steps = new CopyOnWriteArrayList<>();
		helper.startSequence()
			.thenExecute(() -> {
				helper.assertValueEqual(large.blockCount(), 5_000, "grand plan");
				steps.add(upload(player, largeBytes));
			})
			.thenWaitUntil(() -> helper.assertTrue(sent(steps, 0), "premier envoi traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(steps.get(0).join(), BlueprintTransfer.Outcome.TOO_MANY_BLOCKS, "5 000 blocs aux réglages par défaut");
				helper.assertTrue(says(lastMessage(probe, UPLOAD_TOO_MANY), UPLOAD_TOO_MANY, 4_096), "refus « au plus 4 096 »");
				helper.assertValueEqual(player.getMainHandItem().getCount(), 4, "vierge consommé par un refus");
				int previous = BlueprintSettings.MAX_BLOCKS.get();
				try {
					// Réglage changé le temps de la réception seulement : décodage et message gardent la valeur reçue (le décodage d'un
					// plan de 5 000 blocs dure bien plus que cet appel : son retour vient après le rétablissement).
					BlueprintSettings.MAX_BLOCKS.set(large.blockCount() - 1);
					steps.add(upload(player, largeBytes));
				} finally {
					BlueprintSettings.MAX_BLOCKS.set(previous);
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(sent(steps, 1), "envoi figé traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(steps.get(1).join(), BlueprintTransfer.Outcome.TOO_MANY_BLOCKS, "limites figées à la réception");
				helper.assertTrue(says(lastMessage(probe, UPLOAD_TOO_MANY), UPLOAD_TOO_MANY, large.blockCount() - 1),
					"refus « au plus 4 999 » (limite de la réception) : " + lastMessage(probe, UPLOAD_TOO_MANY));
				int previous = BlueprintSettings.MAX_BLOCKS.get();
				try {
					BlueprintSettings.MAX_BLOCKS.set(6_000);
					steps.add(upload(player, largeBytes));
				} finally {
					BlueprintSettings.MAX_BLOCKS.set(previous);
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(sent(steps, 2), "envoi relevé traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(steps.get(2).join(), BlueprintTransfer.Outcome.WRITTEN, "5 000 blocs reçus à 6 000");
				helper.assertTrue(UploadedBlueprints.get(server).contains(largeId), "grand plan absent du dépôt ; envois : "
					+ steps.stream().map(CompletableFuture::join).toList() + ", rangés : " + UploadedBlueprints.get(server).entriesOf(player.getUUID()));
				helper.assertTrue(written(player, largeId) != null, "objet écrit");
				BlueprintData stored = BlueprintResolver.resolve(server, largeId).orElseThrow(() -> helper.assertionException("grand plan introuvable"));

				// Réglage revenu à 4 096 : le plan reste rangé mais n'est plus utilisable.
				helper.assertFalse(BlueprintResolver.usable(stored), "utilisable au-dessus du réglage");
				helper.assertValueEqual(BlueprintMarketApi.check(server, writtenStack(stored)), BlueprintMarketApi.Check.UNUSABLE, "hôtel des ventes");
				Component load = projector.load(player, written(player, largeId));
				helper.assertTrue(load.getContents() instanceof TranslatableContents contents && contents.getKey().equals("message.spacecraft.blueprint.too_large")
					&& String.valueOf(contents.getArgs()[1]).equals("4096"), "projecteur : " + load.getString());
				helper.assertTrue(projector.plan() == null, "plan chargé au-dessus du réglage");
				SimpleContainer container = new SimpleContainer(54);
				container.setItem(BlueprintCommands.PREVIEW_SLOT, writtenStack(stored));
				player.openMenu(new SimpleMenuProvider((id, inventory, opener) -> ChestMenu.sixRows(id, inventory, container), Component.literal("HDV")));
				RateLimits.forget(player);
				probe.reset();
				helper.assertValueEqual(BlueprintMarketApi.showPreview(player, BlueprintCommands.PREVIEW_SLOT), BlueprintMarketApi.Preview.SHOWN, "aperçu");
				List<BlueprintPreviewShowPayload> previews = probe.payloads(BlueprintPreviewShowPayload.class);
				helper.assertTrue(previews.size() == 1 && previews.getFirst().status() == BlueprintPreviewShowPayload.Status.UNUSABLE
					&& previews.getFirst().contents() == null, "aperçu sans contenu : " + previews);
				helper.assertTrue(UploadedBlueprints.get(server).contains(largeId), "plan retiré par la baisse");

				// Relevé (dans le même appel) : utilisable, aperçu complet, chargé dans le projecteur.
				int previous = BlueprintSettings.MAX_BLOCKS.get();
				try {
					BlueprintSettings.MAX_BLOCKS.set(6_000);
					helper.assertTrue(BlueprintResolver.usable(stored), "relevé : utilisable");
					helper.assertValueEqual(BlueprintMarketApi.check(server, writtenStack(stored)), BlueprintMarketApi.Check.OK, "relevé : hôtel des ventes");
					RateLimits.forget(player);
					probe.reset();
					BlueprintMarketApi.showPreview(player, BlueprintCommands.PREVIEW_SLOT);
					List<BlueprintPreviewShowPayload> shown = probe.payloads(BlueprintPreviewShowPayload.class);
					helper.assertTrue(shown.size() == 1 && shown.getFirst().status() == BlueprintPreviewShowPayload.Status.OK, "relevé : aperçu " + shown);
					projector.load(player, written(player, largeId));
					helper.assertTrue(projector.plan() != null && projector.plan().id().equals(largeId), "relevé : chargé dans le projecteur");
				} finally {
					BlueprintSettings.MAX_BLOCKS.set(previous);
				}
				player.closeContainer();
				projector.setPlan(null);
				TestHooks.setAssumeBlueprintChannel(player.getUUID(), false);
				RateLimits.forget(player);
				probe.remove(helper);
			})
			.thenSucceed();
	}

	/**
	 * Projecteur qui projette un plan de 10 blocs, {@code blueprints.max_blocks} baissé à 5 pour tout le lot : il continue de
	 * projeter, et sa copie relue de son NBT (chunk rechargé, redémarrage) garde le plan.
	 */
	@GameTest(environment = SIZES, maxTicks = 60)
	public void projectorKeepsAPlanAboveTheSetting(GameTestHelper helper) {
		BlueprintData plan = boxPlan("Projeté", 5, 2, 1);
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = worldProjector(helper, pos);
		projector.setPlan(plan);
		// Gardé baissé plusieurs ticks : lot à part, remis au démontage.
		BlueprintSettings.MAX_BLOCKS.set(5);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				helper.assertFalse(BlueprintResolver.usable(plan), "plan de test utilisable");
				helper.assertTrue(projector.isProjecting() && indexed(helper, projector), "ne projette plus après la baisse");
				helper.assertTrue(projector.plan() != null && projector.plan().id().equals(plan.id()), "plan retiré par la baisse");
				CompoundTag saved = projector.saveWithFullMetadata(helper.getLevel().registryAccess());
				ProjectorBlockEntity reloaded = new ProjectorBlockEntity(helper.absolutePos(pos), helper.getBlockState(pos));
				try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
					reloaded.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
				}
				helper.assertTrue(reloaded.plan() != null && reloaded.plan().blockCount() == plan.blockCount(), "plan perdu à la relecture");
				projector.setPlan(null);
				BlueprintSettings.MAX_BLOCKS.reset();
			})
			.thenSucceed();
	}

	/**
	 * Plan relu au-delà de l'enveloppe (NBT d'un projecteur, jusqu'aux plafonds absolus) dont le contenu ne tient pas dans le paquet
	 * ({@link BlueprintContentsPayload#MAX_SIZE}) : ni contenu ni projection envoyés, compté et journalisé ; le petit plan d'un
	 * projecteur voisin part normalement. 3 600 sections de 17 états distincts (palette de 5 bits, environ 2,7 Kio par section). Lot à
	 * part ({@value #SIZES}) : le plan pèse sur le serveur et sur l'envoi des projections.
	 */
	@GameTest(environment = SIZES, maxTicks = 100)
	public void oversizedProjectionIsNotSent(GameTestHelper helper) {
		BlueprintData huge = oversizedPlan();
		helper.assertFalse(BlueprintContentsPayload.fits(huge), "plan de test pas assez gros : " + huge.networkBytes().length + " octets");
		BlueprintData small = boxPlan("Voisin", 2, 1, 1);
		ProjectorBlockEntity big = worldProjector(helper, new BlockPos(2, 1, 2));
		big.setPlan(huge);
		ProjectorBlockEntity neighbour = worldProjector(helper, new BlockPos(5, 1, 2));
		neighbour.setPlan(small);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 1, 5), "trop-gros-" + suffix());
		long skipped = ProjectionSync.skippedOversize();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(indexed(helper, big) && indexed(helper, neighbour), "projecteurs pas encore inscrits"))
			.thenExecute(() -> {
				try {
					for (int sync = 1; sync <= 2; sync++) {
						ProjectionSync.sync(probe.player);
						helper.assertFalse(ProjectionSync.clientHasPlan(probe.player, huge.id()), "plan trop gros envoyé (" + sync + ")");
						helper.assertTrue(probe.payloads(BlueprintContentsPayload.class).stream().noneMatch(p -> p.data().id().equals(huge.id())),
							"contenu trop gros envoyé");
						helper.assertTrue(probe.payloads(ProjectionPayload.class).stream().noneMatch(p -> p.planId().equals(huge.id())),
							"projection du plan trop gros envoyée");
						helper.assertTrue(ProjectionSync.clientHasPlan(probe.player, small.id()), "plan voisin non envoyé");
						helper.assertTrue(ProjectionSync.skippedOversize() >= skipped + sync, "plan trop gros non compté");
					}
				} finally {
					big.setPlan(null);
					neighbour.setPlan(null);
					probe.remove(helper);
				}
			})
			.thenSucceed();
	}

	/** 3 600 sections de 16³ (15 × 16 × 15), 17 blocs d'états distincts dans chacune (16 laines et l'armure légère) : 61 200 blocs. */
	private static BlueprintData oversizedPlan() {
		List<BlockState> states = new ArrayList<>();
		for (DyeColor color : DyeColor.values()) {
			states.add(Blocks.WOOL.pick(color).defaultBlockState());
		}
		states.add(TopologyTests.armor());
		ShipBlockStorage storage = new ShipBlockStorage();
		int section = 0;
		for (int sx = 0; sx < 15; sx++) {
			for (int sy = 0; sy < 16; sy++) {
				for (int sz = 0; sz < 15; sz++) {
					for (int i = 0; i < states.size(); i++) {
						int cell = (section * 131 + i * 241) & 4095;
						storage.setBlockState(new BlockPos(sx * 16 + (cell & 15), sy * 16 + ((cell >> 4) & 15), sz * 16 + (cell >> 8)), states.get(i));
					}
					section++;
				}
			}
		}
		return BlueprintData.capture(UUID.randomUUID(), "Trop gros " + suffix(), UUID.randomUUID(), "Testeur", 0L, storage, state -> false);
	}
}
