package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectionLayers.Mode;
import com.spacecraft.blueprint.ProjectionLayersService;
import com.spacecraft.blueprint.ProjectionLayersService.Answer;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectionSync;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.ProjectionLayersAnswerPayload;
import com.spacecraft.network.payload.ProjectionLayersAnswerPayload.Verdict;
import com.spacecraft.network.payload.ProjectionLayersRequestPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Couches d'une projection communes à tous (P9_DESIGN §9.11), côté serveur : réglage changé par un équipier, reçu par ceux qui voient
 * la projection et par ceux qui arrivent ; demandes refusées ; soudeuses à main et de vaisseau qui ne commencent que les couches
 * montrées et finissent partout ce qui est commencé, au sol et à bord ; bloc à cheval sur deux couches ; sauvegarde ; couche gardée d'une
 * grille à l'autre tant que le haut reste le haut, sinon retour à « Tout ».
 *
 * <p>Chantier commun : projecteur au pied d'une colonne de trois armures à l'est (couches 1 à 3), chacune appuyée sur une pierre, donc
 * toutes posables d'emblée.
 */
public class ProjectionLayersGameTests {
	private static final BlockPos PROJECTOR = new BlockPos(1, 1, 3);
	private static final BlockPos COLUMN = PROJECTOR.east();
	private static final int LAYERS = 3;

	// --- Aides -----------------------------------------------------------------------------------------------

	private static BlockState facing(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	private static BlockState armor() {
		return ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	}

	private static BlueprintData plan(ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), "Couches", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
	}

	/** Colonne de {@link #LAYERS} armures à l'est du projecteur (vers le nord). */
	private static BlueprintData columnPlan() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		for (int y = 0; y < LAYERS; y++) {
			storage.setBlockState(new BlockPos(1, y, 0), armor());
		}
		return plan(storage);
	}

	private static void battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
	}

	private static ProjectorBlockEntity projector(GameTestHelper helper, BlockPos pos, BlueprintData plan) {
		battery(helper, pos.south());
		helper.setBlock(pos, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		return projector;
	}

	private static ProjectorBlockEntity site(GameTestHelper helper) {
		for (int y = 0; y < LAYERS; y++) {
			helper.setBlock(COLUMN.east().above(y), Blocks.STONE);
		}
		return projector(helper, PROJECTOR, columnPlan());
	}

	private static ProjectionLayers layers(Mode mode, int layer) {
		return new ProjectionLayers(mode, layer);
	}

	private static ProjectionLayersRequestPayload request(GameTestHelper helper, UUID planId, ProjectionLayers layers, int sequence) {
		return new ProjectionLayersRequestPayload(ProjectionPayload.WORLD, helper.absolutePos(PROJECTOR), planId, layers, sequence);
	}

	/** Demande de {@code player} sur le chantier, avec le plan du projecteur. */
	private static Answer ask(GameTestHelper helper, ProjectorBlockEntity projector, ServerPlayer player, ProjectionLayers layers) {
		return ProjectionLayersService.request(player, request(helper, projector.plan().id(), layers, 1));
	}

	/** Un relevé de ce que le client a reçu : couches de la projection du chantier, dans l'ordre, et réponses à ses demandes. */
	private record Received(List<ProjectionLayers> layers, List<ProjectionLayersAnswerPayload> answers) {
	}

	private static Received received(GameTestHelper helper, Probe player) {
		Received received = new Received(new ArrayList<>(), new ArrayList<>());
		for (Packet<?> packet : player.sentPackets()) {
			if (packet instanceof ClientboundCustomPayloadPacket custom) {
				if (custom.payload() instanceof ProjectionPayload projection && projection.projector().equals(helper.absolutePos(PROJECTOR))) {
					received.layers().add(projection.layers());
				} else if (custom.payload() instanceof ProjectionLayersAnswerPayload answer) {
					received.answers().add(answer);
				}
			}
		}
		return received;
	}

	private static ServerPlayer welder(GameTestHelper helper, Item item, int count) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 6));
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
		ConstructionTests.give(player, item, count);
		return player;
	}

	/** {@code ticks} ticks de soudeuse à main sur la face sud de la case relative. */
	private static void weld(GameTestHelper helper, ServerPlayer player, BlockPos relative, int ticks) {
		BlockPos pos = helper.absolutePos(relative);
		for (int tick = 0; tick < ticks; tick++) {
			ToolTargets.set(player, new ToolTarget.World(pos, Direction.SOUTH, Vec3.atCenterOf(pos).add(0.0, 0.0, 0.5)));
			ItemStack stack = player.getMainHandItem();
			stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - tick);
		}
	}

	private static boolean built(GameTestHelper helper, BlockPos relative) {
		BlockState state = helper.getBlockState(relative);
		return state.is(ModBlocks.LIGHT_ARMOR_BLOCK) && BuildStage.isComplete(state);
	}

	// --- Réglage commun --------------------------------------------------------------------------------------

	/**
	 * Projecteur de A, protection active. C, allié, montre la couche 2 : A, B et C la reçoivent aussitôt, une fois ; C seul reçoit une
	 * réponse. B, inconnu, puis C spectateur sont refusés : rien ne change ni ne part. Un joueur qui arrive ensuite reçoit la couche 2
	 * avec la projection ; une synchronisation de plus n'envoie rien à A.
	 */
	@GameTest(maxTicks = 60)
	public void crewChangesTheLayerForEveryone(GameTestHelper helper) {
		ProjectorBlockEntity projector = site(helper);
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(2, 1, 6));
		projector.setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		helper.runAfterDelay(3, cast.last(helper, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			UUID planId = projector.plan().id();
			List<Probe> viewers = List.of(cast.a, cast.b, cast.c);
			for (Probe viewer : viewers) {
				ProjectionSync.sync(viewer);
				helper.assertValueEqual(received(helper, viewer).layers(), List.of(ProjectionLayers.ALL), "tout au départ");
			}

			ProjectionLayers second = layers(Mode.SINGLE, 2);
			helper.assertValueEqual(ProjectionLayersService.request(cast.c, request(helper, planId, second, 7)), Answer.ACCEPTED, "équipier");
			helper.assertValueEqual(projector.layers(), second, "réglage du projecteur");
			for (Probe viewer : viewers) {
				Received got = received(helper, viewer);
				helper.assertValueEqual(got.layers(), List.of(second), "reçu par " + viewer.getScoreboardName());
				helper.assertValueEqual(got.answers(), viewer == cast.c ? List.of(new ProjectionLayersAnswerPayload(7, Verdict.ACCEPTED)) : List.of(),
					"réponse au seul demandeur");
			}

			helper.assertValueEqual(ProjectionLayersService.request(cast.b, request(helper, planId, layers(Mode.SINGLE, 1), 8)), Answer.DENIED, "inconnu");
			helper.assertTrue(cast.b.denied(WelderItem.PROJECTION_DENIED, cast.a.getScoreboardName()), "refus au nom de A : " + cast.b.overlays);
			helper.assertValueEqual(received(helper, cast.b), new Received(List.of(), List.of(new ProjectionLayersAnswerPayload(8, Verdict.REFUSED))), "refus à B");
			cast.c.switchMode(GameType.SPECTATOR);
			helper.assertValueEqual(ProjectionLayersService.request(cast.c, request(helper, planId, layers(Mode.SINGLE, 1), 9)), Answer.UNABLE, "spectateur");
			helper.assertValueEqual(projector.layers(), second, "réglage inchangé par les refus");

			ProjectionSync.sync(cast.op);
			helper.assertValueEqual(received(helper, cast.op).layers(), List.of(second), "reçu par l'arrivant");
			ProjectionSync.sync(cast.a);
			helper.assertValueEqual(received(helper, cast.a), new Received(List.of(), List.of()), "rien de plus à A");
			helper.succeed();
		}));
	}

	/**
	 * Numéro hors des couches, plan périmé, projecteur absent, joueur trop loin, projection retirée : refus, réglage intact. Rafale : remise
	 * à plus tard, sans message.
	 */
	@GameTest(maxTicks = 60)
	public void badLayerRequestsAreRefused(GameTestHelper helper) {
		ProjectorBlockEntity projector = site(helper);
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 6), TestPlayers.uniqueName("couches"), false);
		helper.runAfterDelay(3, () -> {
			try {
				ProjectionLayers chosen = layers(Mode.UP_TO, LAYERS);
				helper.assertValueEqual(ask(helper, projector, player, chosen), Answer.ACCEPTED, "dernière couche");
				for (Mode mode : Mode.values()) {
					helper.assertValueEqual(ask(helper, projector, player, layers(mode, 0)), Answer.OUT_OF_BOUNDS, "couche 0, " + mode);
					helper.assertValueEqual(ask(helper, projector, player, layers(mode, LAYERS + 1)), Answer.OUT_OF_BOUNDS, "au-dessus du plan, " + mode);
				}
				helper.assertTrue(player.shown(ProjectionLayersService.REFUSED), "refus annoncé");
				helper.assertValueEqual(ProjectionLayersService.request(player, request(helper, UUID.randomUUID(), layers(Mode.SINGLE, 1), 1)),
					Answer.STALE, "autre plan");
				helper.assertValueEqual(ProjectionLayersService.request(player, new ProjectionLayersRequestPayload(ProjectionPayload.WORLD,
					helper.absolutePos(COLUMN), projector.plan().id(), layers(Mode.SINGLE, 1), 1)), Answer.STALE, "pas un projecteur");

				RateLimits.forget(player);
				Vec3 near = player.position();
				player.snapTo(near.x, near.y + 70.0, near.z);
				helper.assertValueEqual(ask(helper, projector, player, layers(Mode.SINGLE, 1)), Answer.TOO_FAR, "à 70 blocs");
				player.snapTo(near.x, near.y, near.z);
				for (int i = 1; i < LogicSettings.configPerSecond; i++) {
					helper.assertValueEqual(ask(helper, projector, player, chosen), Answer.ACCEPTED, "demande " + i + " de la seconde");
				}
				received(helper, player);
				player.overlays.clear();
				helper.assertValueEqual(ask(helper, projector, player, layers(Mode.SINGLE, 1)), Answer.TOO_FAST, "débit épuisé");
				helper.assertValueEqual(received(helper, player).answers(), List.of(new ProjectionLayersAnswerPayload(1, Verdict.LATER)), "à redemander");
				helper.assertTrue(player.overlays.isEmpty(), "rien d'annoncé : " + player.overlays);
				helper.assertValueEqual(projector.layers(), chosen, "réglage inchangé par les refus");

				RateLimits.forget(player);
				UUID oldPlan = projector.plan().id();
				projector.setPlan(columnPlan());
				helper.assertValueEqual(ProjectionLayersService.request(player, request(helper, oldPlan, layers(Mode.SINGLE, 1), 1)), Answer.STALE,
					"plan remplacé dans le même tick");
				helper.assertValueEqual(projector.layers(), ProjectionLayers.ALL, "autre plan : tout");
				UUID newPlan = projector.plan().id();
				projector.setPlan(null);
				helper.assertValueEqual(ProjectionLayersService.request(player, request(helper, newPlan, layers(Mode.SINGLE, 1), 1)), Answer.STALE,
					"plan retiré");
			} finally {
				TestPlayers.disconnect(helper, player);
			}
			helper.succeed();
		});
	}

	// --- Soudeuses ---------------------------------------------------------------------------------------------

	/**
	 * Soudeuse à main : « une couche » (2) ne commence que la 2, « jusqu'à » (2) prend aussi la 1, « tout » la 3 ; rien n'est pris pour une
	 * case masquée. Le squelette de la couche 2, masqué ensuite, se soude jusqu'au bout.
	 */
	@GameTest(maxTicks = 60)
	public void handWelderStartsOnlyShownLayers(GameTestHelper helper) {
		ProjectorBlockEntity projector = site(helper);
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = welder(helper, ModItems.STEEL_PLATE, 2 * LAYERS);
			try {
				projector.setLayers(layers(Mode.SINGLE, 2));
				weld(helper, player, COLUMN, 3);
				weld(helper, player, COLUMN.above(2), 3);
				helper.assertBlockPresent(Blocks.AIR, COLUMN);
				helper.assertBlockPresent(Blocks.AIR, COLUMN.above(2));
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 6, "rien de pris pour une couche masquée");
				weld(helper, player, COLUMN.above(), 1);
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(COLUMN.above())), BuildStage.FRAME, "squelette de la couche montrée");

				projector.setLayers(layers(Mode.SINGLE, 3));
				weld(helper, player, COLUMN.above(), 45);
				helper.assertTrue(built(helper, COLUMN.above()), "bloc commencé puis masqué : soudé jusqu'au bout");
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 4, "ses deux plaques");

				projector.setLayers(layers(Mode.UP_TO, 2));
				weld(helper, player, COLUMN.above(2), 3);
				helper.assertBlockPresent(Blocks.AIR, COLUMN.above(2));
				weld(helper, player, COLUMN, 1);
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, COLUMN);

				projector.setLayers(layers(Mode.ALL, 2));
				weld(helper, player, COLUMN.above(2), 1);
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, COLUMN.above(2));
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Soudeuse de vaisseau qui a les trois cases à portée : « une couche » (1), puis « jusqu'à » (2), puis « tout » ne construisent que ce
	 * qui est montré, deux plaques par bloc ; le squelette de la couche 3, masqué aussitôt posé, est achevé.
	 */
	@GameTest(maxTicks = 400)
	public void shipWelderStartsOnlyShownLayers(GameTestHelper helper) {
		ProjectorBlockEntity projector = site(helper);
		projector.setLayers(layers(Mode.SINGLE, 1));
		BlockPos welderPos = COLUMN.above().north(2);
		BlockPos cargoPos = welderPos.north();
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(welderPos, facing(ModBlocks.SHIP_WELDER, Direction.SOUTH));
		battery(helper, cargoPos.west());
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 16));
		ShipToolBlockEntity welder = helper.getBlockEntity(welderPos, ShipToolBlockEntity.class);
		welder.setPlacer(ShipToolGameTests.TOOL_OWNER);
		welder.setContinuous(true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(built(helper, COLUMN), "couche 1 construite"))
			.thenExecuteAfter(40, () -> {
				helper.assertBlockPresent(Blocks.AIR, COLUMN.above());
				helper.assertBlockPresent(Blocks.AIR, COLUMN.above(2));
				projector.setLayers(layers(Mode.UP_TO, 2));
			})
			.thenWaitUntil(() -> helper.assertTrue(built(helper, COLUMN.above()), "couche 2 construite"))
			.thenExecuteAfter(40, () -> {
				helper.assertBlockPresent(Blocks.AIR, COLUMN.above(2));
				projector.setLayers(layers(Mode.ALL, 2));
			})
			.thenWaitUntil(() -> helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, COLUMN.above(2)))
			.thenExecute(() -> {
				helper.assertFalse(built(helper, COLUMN.above(2)), "encore un squelette");
				projector.setLayers(layers(Mode.SINGLE, 1));
			})
			.thenWaitUntil(() -> helper.assertTrue(built(helper, COLUMN.above(2)), "squelette masqué achevé"))
			.thenExecute(() -> helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE) + TopologyTests.count(welder, ModItems.STEEL_PLATE),
				16 - 2 * LAYERS, "deux plaques par bloc"))
			.thenSucceed();
	}

	/**
	 * Porte de deux blocs à cheval sur les couches 1 et 2, en entier dans la 1 comme à l'affichage : couche 2 seule, sa moitié haute ne se
	 * pose pas, mais l'armure voisine de la même hauteur si ; couche 1 seule, la porte entière se pose par sa moitié haute.
	 */
	@GameTest(maxTicks = 60)
	public void blockAcrossTwoLayersFollowsItsLowest(GameTestHelper helper) {
		BlockState door = ModBlocks.SLIDING_DOOR.defaultBlockState();
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), door.setValue(SlidingDoorBlock.HALF, DoorHalf.LOWER));
		storage.setBlockState(new BlockPos(1, 1, 0), door.setValue(SlidingDoorBlock.HALF, DoorHalf.UPPER));
		storage.setBlockState(new BlockPos(2, 1, 0), armor());
		ProjectorBlockEntity projector = projector(helper, PROJECTOR, plan(storage));
		BlockPos upper = COLUMN.above();
		BlockPos neighbour = upper.east();
		helper.setBlock(neighbour.below(), Blocks.STONE);
		helper.runAfterDelay(3, () -> {
			Item first = ConstructionDefinitions.get(ModBlocks.SLIDING_DOOR).unit(0);
			ServerPlayer player = welder(helper, first, 1);
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
			try {
				projector.setLayers(layers(Mode.SINGLE, 2));
				weld(helper, player, upper, 3);
				weld(helper, player, COLUMN, 3);
				helper.assertBlockPresent(Blocks.AIR, upper);
				helper.assertBlockPresent(Blocks.AIR, COLUMN);
				weld(helper, player, neighbour, 1);
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, neighbour);

				projector.setLayers(layers(Mode.SINGLE, 1));
				ConstructionTests.give(player, first, 1);
				weld(helper, player, upper, 1);
				helper.assertBlockPresent(ModBlocks.SLIDING_DOOR, upper);
				helper.assertBlockPresent(ModBlocks.SLIDING_DOOR, COLUMN);
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Deux projections sur la même case : masquée par la première inscrite, elle se construit par la seconde, qui la montre. */
	@GameTest(maxTicks = 60)
	public void cellHiddenByOneProjectionIsBuiltFromAnother(GameTestHelper helper) {
		ProjectorBlockEntity first = projector(helper, PROJECTOR, columnPlan());
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(new BlockPos(-1, 0, 0), armor());
		storage.setBlockState(new BlockPos(-1, 1, 0), armor());
		ProjectorBlockEntity second = projector(helper, COLUMN.east(), plan(storage));
		helper.runAfterDelay(3, () -> {
			BlockPos cell = helper.absolutePos(COLUMN);
			var context = ConstructionTests.context(helper, COLUMN);
			ProjectionService.Buildable before = ProjectionService.buildableAt(context, cell);
			helper.assertTrue(before != null, "case posable");
			ProjectorBlockEntity hiding = before.entry().projector();
			ProjectorBlockEntity showing = hiding == first ? second : first;
			hiding.setLayers(layers(Mode.SINGLE, 2));
			ProjectionService.Buildable after = ProjectionService.buildableAt(context, cell);
			helper.assertTrue(after != null && after.entry().projector() == showing, "construite par la projection qui la montre");
			showing.setLayers(layers(Mode.SINGLE, 2));
			helper.assertTrue(ProjectionService.buildableAt(context, cell) == null, "masquée par les deux");
			helper.succeed();
		});
	}

	// --- Sauvegarde --------------------------------------------------------------------------------------------

	private static ProjectorBlockEntity reloaded(GameTestHelper helper, CompoundTag saved) {
		ProjectorBlockEntity projector = new ProjectorBlockEntity(helper.absolutePos(PROJECTOR), helper.getBlockState(PROJECTOR));
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			projector.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
		return projector;
	}

	/**
	 * Couches relues d'une sauvegarde, « Tout » sans elles (monde d'avant) ; numéro borné par un plan basculé et retrouvé d'aplomb ; gardées
	 * par le même plan rechargé, oubliées par un autre plan ou sans plan.
	 */
	@GameTest
	public void layersAreSavedWithTheProjector(GameTestHelper helper) {
		ProjectorBlockEntity projector = site(helper);
		ProjectionLayers top = layers(Mode.UP_TO, LAYERS);
		helper.assertFalse(projector.saveWithFullMetadata(helper.getLevel().registryAccess()).contains(ProjectorBlockEntity.LAYERS_KEY),
			"rien d'écrit pour « Tout »");
		helper.assertTrue(projector.setLayers(top), "réglage changé");
		helper.assertFalse(projector.setLayers(layers(Mode.UP_TO, 40)), "borné : le même");
		CompoundTag saved = projector.saveWithFullMetadata(helper.getLevel().registryAccess());
		helper.assertValueEqual(reloaded(helper, saved).layers(), top, "relues");
		CompoundTag old = saved.copy();
		old.remove(ProjectorBlockEntity.LAYERS_KEY);
		helper.assertValueEqual(reloaded(helper, old).layers(), ProjectionLayers.ALL, "ancienne sauvegarde");

		projector.setRotationIndex(AxisRotation.quarterTurn(Direction.EAST).index());
		int turned = ProjectionLayers.count(projector.projection().gridBounds());
		helper.assertTrue(turned < LAYERS, "plan couché : " + turned + " couche(s)");
		helper.assertValueEqual(projector.layers(), layers(Mode.UP_TO, turned), "numéro borné");
		projector.setRotationIndex(0);
		helper.assertValueEqual(projector.layers(), top, "numéro retrouvé");

		BlueprintData plan = projector.plan();
		projector.setPlan(plan);
		helper.assertValueEqual(projector.layers(), top, "même plan rechargé");
		projector.setPlan(columnPlan());
		helper.assertValueEqual(projector.layers(), ProjectionLayers.ALL, "autre plan");
		projector.setLayers(top);
		projector.setPlan(null);
		projector.setPlan(plan);
		helper.assertValueEqual(projector.layers(), ProjectionLayers.ALL, "plan retiré puis remis");
		helper.succeed();
	}

	// --- D'une grille à l'autre --------------------------------------------------------------------------------

	/** Cases montrées par le projecteur, passées par {@code place} (repère de la grille vers celui de la comparaison). */
	private static Set<BlockPos> shown(ProjectorBlockEntity projector, UnaryOperator<BlockPos> place) {
		ProjectedPlan projection = projector.projection();
		ProjectionLayers.Filter filter = projector.layers().filter(projection);
		Set<BlockPos> cells = new HashSet<>();
		projection.forEachCell((cell, content) -> {
			if (filter.cell(cell, content)) {
				cells.add(place.apply(cell.immutable()));
			}
		});
		return cells;
	}

	/** Cases montrées à bord, en cases du monde (vaisseau d'aplomb). */
	private static Set<BlockPos> shownAboard(ShipEntity ship, ProjectorBlockEntity projector) {
		return shown(projector, cell -> BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(cell))));
	}

	/**
	 * Base assemblée en vaisseau, vaisseau déchargé puis rechargé, puis désassemblé d'aplomb : la grille ne tourne pas, la couche choisie
	 * reste et montre les mêmes cases du monde.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void layersFollowTheirGrid(GameTestHelper helper) {
		BlockPos base = new BlockPos(3, 5, 3);
		for (int x = -1; x <= 1; x++) {
			helper.setBlock(base.offset(x, -1, 0), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		ProjectorBlockEntity ground = projector(helper, base, columnPlan());
		helper.setBlock(base.offset(0, -1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		ProjectionLayers second = layers(Mode.SINGLE, 2);
		ProjectionLayers third = layers(Mode.SINGLE, 3);
		ground.setLayers(second);
		Set<BlockPos> cells = Set.of(helper.absolutePos(base.east().above()));
		ShipEntity[] ship = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(shown(ground, cell -> cell), cells, "couche 2 au sol");
				ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(base));
				helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
				ship[0] = result.ship();
				helper.assertValueEqual(onBoard(helper, ship[0]).layers(), second, "gardée dès l'assemblage");
			})
			.thenExecuteAfter(3, () -> {
				ProjectorBlockEntity projector = onBoard(helper, ship[0]);
				helper.assertValueEqual(projector.layers(), second, "gardée à bord");
				helper.assertValueEqual(shownAboard(ship[0], projector), cells, "mêmes cases à bord");
				helper.assertTrue(projector.setLayers(third), "réglage changé à bord");
				ship[0].blockEntityHost().saveTo(ship[0].getStorage());
				ship[0].blockEntityHost().unload();
			})
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(onBoard(helper, ship[0]).layers(), third, "vaisseau rechargé");
				ShipOperationResult result = ShipDisassembler.disassemble(ship[0]);
				helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
			})
			.thenExecuteAfter(3, () -> {
				ProjectorBlockEntity projector = helper.getBlockEntity(base, ProjectorBlockEntity.class);
				helper.assertValueEqual(projector.layers(), third, "redevenu une base");
				helper.assertValueEqual(shown(projector, cell -> cell), Set.of(helper.absolutePos(base.east().above(2))), "couche 3 au sol");
			})
			.thenSucceed();
	}

	private static ProjectorBlockEntity onBoard(GameTestHelper helper, ShipEntity ship) {
		for (var blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
			if (blockEntity instanceof ProjectorBlockEntity projector) {
				return projector;
			}
		}
		throw helper.assertionException("projecteur absent du vaisseau");
	}

	/** Petit vaisseau : pont de 3 × 3, passerelle en x = 3, et au bout la batterie et le projecteur ({@link #TAIL}). */
	private static final BlockPos TAIL = new BlockPos(4, 1, 1);

	private static ShipEntity tailedShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), armor());
		TopologyTests.box(storage, new BlockPos(3, 0, 1), new BlockPos(5, 0, 1), armor());
		storage.setBlockState(TAIL, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(TAIL.east(), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, TAIL.east(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProjectorBlockEntity projector = TopologyTests.hosted(helper, ship, TAIL, ProjectorBlockEntity.class);
		projector.setPlan(columnPlan());
		projector.setLayers(layers(Mode.UP_TO, 2));
		return ship;
	}

	/** Passerelle coupée : le morceau détaché emporte le projecteur, sa couche et les mêmes cases montrées. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 40)
	public void detachedPieceKeepsItsLayers(GameTestHelper helper) {
		ShipEntity ship = tailedShip(helper);
		helper.runAfterDelay(3, () -> {
			Set<BlockPos> cells = shownAboard(ship, TopologyTests.hosted(helper, ship, TAIL, ProjectorBlockEntity.class));
			TopologyTests.removeAndSplit(ship, new BlockPos(3, 0, 1));
			ShipEntity piece = TopologyTests.onlyChild(helper, ship);
			ProjectorBlockEntity projector = TopologyTests.hosted(helper, piece, TAIL, ProjectorBlockEntity.class);
			helper.assertValueEqual(projector.layers(), layers(Mode.UP_TO, 2), "couche gardée par le morceau");
			helper.assertValueEqual(shownAboard(piece, projector), cells, "mêmes cases");
			helper.runAfterDelay(3, () -> {
				helper.assertTrue(projector.isProjecting(), "projette encore");
				helper.assertValueEqual(projector.layers(), layers(Mode.UP_TO, 2), "couche gardée ensuite");
				ship.discard();
				piece.discard();
				helper.succeed();
			});
		});
	}

	/** Vaisseau passé dans une autre dimension (même chemin que l'espace et la Terre) : couche gardée, projection reprise. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 3000)
	public void layersCrossDimensions(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = tailedShip(helper);
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		OrbitGameTests.forceNether(nether, destination, true);
		ShipEntity[] arrived = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				arrived[0] = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(arrived[0] != null && arrived[0].level() == nether, "transfert refusé");
				helper.assertValueEqual(onBoard(helper, arrived[0]).layers(), layers(Mode.UP_TO, 2), "couche gardée à l'arrivée");
			})
			.thenWaitUntil(() -> helper.assertTrue(onBoard(helper, arrived[0]).isProjecting(), "ne projette pas encore dans le Nether"))
			.thenExecute(() -> {
				helper.assertValueEqual(onBoard(helper, arrived[0]).layers(), layers(Mode.UP_TO, 2), "couche gardée ensuite");
				arrived[0].discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Les 24 rotations de grille sur des réglages sauvegardés : la couche reste, et montre les mêmes blocs tournés, pour les 4 qui laissent
	 * le haut en haut ; les 20 autres montrent tout.
	 */
	@GameTest
	public void layersSurviveOnlyUprightTurns(GameTestHelper helper) {
		BlockState state = facing(ModBlocks.PROJECTOR, Direction.WEST);
		ProjectorBlockEntity projector = new ProjectorBlockEntity(BlockPos.ZERO, state);
		projector.setPlan(columnPlan());
		projector.setOffset(new BlockPos(3, -7, 12));
		ProjectionLayers chosen = layers(Mode.SINGLE, 2);
		helper.assertTrue(projector.setLayers(chosen), "réglage changé");
		var registries = helper.getLevel().registryAccess();
		CompoundTag saved = projector.saveCustomOnly(registries);
		int kept = 0;
		for (AxisRotation rotation : AxisRotation.ALL) {
			ProjectorBlockEntity turned = new ProjectorBlockEntity(BlockPos.ZERO, ShipDisassembler.rotate(state, rotation));
			turned.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, ShipDisassembler.rotateData(state, saved, rotation)));
			if (rotation.apply(Direction.UP) == Direction.UP) {
				kept++;
				helper.assertValueEqual(turned.layers(), chosen, "haut gardé, rotation " + rotation.index());
				helper.assertValueEqual(shown(turned, cell -> cell), shown(projector, cell -> rotation.apply(cell.getX(), cell.getY(), cell.getZ())),
					"mêmes blocs, rotation " + rotation.index());
			} else {
				helper.assertValueEqual(turned.layers(), ProjectionLayers.ALL, "basculée, rotation " + rotation.index());
			}
		}
		helper.assertValueEqual(kept, 4, "rotations d'aplomb");
		helper.assertTrue(saved.contains(ProjectorBlockEntity.LAYERS_KEY), "réglages d'origine intacts");
		helper.succeed();
	}

	/** Vaisseau posé après un quart de tour à plat : couche gardée. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 40)
	public void turnedShipKeepsItsLayers(GameTestHelper helper) {
		disassembled(helper, new Quaterniond().rotationY(Math.PI / 2.0), layers(Mode.UP_TO, 2));
	}

	/** Vaisseau posé sur le flanc : ses anciennes couches seraient verticales, tout est montré. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 40)
	public void tippedShipShowsEverything(GameTestHelper helper) {
		disassembled(helper, new Quaterniond().rotationZ(Math.PI / 2.0), ProjectionLayers.ALL);
	}

	private static void disassembled(GameTestHelper helper, Quaterniond pose, ProjectionLayers expected) {
		ShipEntity ship = tailedShip(helper);
		UUID planId = TopologyTests.hosted(helper, ship, TAIL, ProjectorBlockEntity.class).plan().id();
		ship.setPose(ship.getTransform().position(), pose);
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		helper.runAfterDelay(2, () -> {
			ProjectorBlockEntity placed = null;
			for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-2, 0, -2)), helper.absolutePos(new BlockPos(9, 11, 9)))) {
				if (helper.getLevel().getBlockEntity(pos) instanceof ProjectorBlockEntity projector && projector.plan() != null
					&& projector.plan().id().equals(planId)) {
					placed = projector;
				}
			}
			helper.assertTrue(placed != null, "projecteur absent après le désassemblage");
			helper.assertValueEqual(placed.layers(), expected, "couches après le désassemblage");
			helper.succeed();
		});
	}

	// --- À bord d'un vaisseau incliné --------------------------------------------------------------------------

	/** Colonnes à construire à bord, trois armures sur le pont : devant la soudeuse de vaisseau, et hors de sa portée. */
	private static final BlockPos TOOL_COLUMN = new BlockPos(4, 1, 1);
	private static final BlockPos HAND_COLUMN = new BlockPos(4, 1, 5);

	private static boolean built(ShipEntity ship, BlockPos local) {
		BlockState state = ship.getBlockState(local);
		return state.is(ModBlocks.LIGHT_ARMOR_BLOCK) && BuildStage.isComplete(state);
	}

	private static Answer askAboard(ShipEntity ship, ProjectorBlockEntity projector, ServerPlayer player, ProjectionLayers layers) {
		return ProjectionLayersService.request(player,
			new ProjectionLayersRequestPayload(ship.getId(), projector.gridPos(), projector.plan().id(), layers, 1));
	}

	/** Un tick de soudeuse à main sur la face sud d'une case du vaisseau, l'œil à deux blocs devant elle. */
	private static void weldAboard(ServerPlayer player, ShipEntity ship, BlockPos local) {
		Vec3 eye = ship.getTransform().toWorld(Vec3.atCenterOf(local).add(0.0, 0.0, 2.0));
		player.snapTo(eye.x, eye.y - player.getEyeHeight(), eye.z, 180.0F, 0.0F);
		ToolTargets.set(player, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), local, Direction.SOUTH,
			Vec3.atCenterOf(local).add(0.0, 0.0, 0.5)));
		ItemStack stack = player.getMainHandItem();
		stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION);
	}

	/**
	 * Vaisseau incliné qui projette son propre plan, deux colonnes retirées (couches 2 à 4, au-dessus du pont). Un joueur change la couche
	 * par l'identifiant du vaisseau (la même demande pour une grille du monde ne trouve rien) et la reçoit sous cette clé ; la soudeuse à
	 * main, puis celle du vaisseau, ne commencent que les ponts montrés.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 400)
	public void tiltedShipIsBuiltDeckByDeck(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(5, 0, 6), armor());
		BlockPos cargoPos = new BlockPos(1, 2, 1);
		BlockPos welderPos = cargoPos.east();
		BlockPos batteryPos = cargoPos.below();
		BlockPos projectorPos = new BlockPos(0, 1, 5);
		storage.setBlockState(batteryPos, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(welderPos, facing(ModBlocks.SHIP_WELDER, Direction.EAST));
		storage.setBlockState(projectorPos, facing(ModBlocks.PROJECTOR, Direction.EAST));
		for (BlockPos column : List.of(TOOL_COLUMN, HAND_COLUMN)) {
			TopologyTests.box(storage, column, column.offset(1, 2, 0), armor());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 13, 4));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, batteryPos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, cargoPos, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 16));
		ShipToolBlockEntity tool = TopologyTests.hosted(helper, ship, welderPos, ShipToolBlockEntity.class);
		ProjectorBlockEntity projector = TopologyTests.hosted(helper, ship, projectorPos, ProjectorBlockEntity.class);
		projector.setPlan(plan(ship.getStorage()));
		for (BlockPos column : List.of(TOOL_COLUMN, HAND_COLUMN)) {
			for (int y = 0; y < LAYERS; y++) {
				ship.setBlockState(column.above(y), Blocks.AIR.defaultBlockState());
			}
		}
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(0.4).rotateX(0.3));
		Probe crew = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(8, 1, 8), TestPlayers.uniqueName("ponts"), false);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(projector.isProjecting(), "projette à bord");
				ProjectionSync.sync(crew);
				crew.sentPackets();
				ProjectionLayers first = layers(Mode.SINGLE, 2);
				helper.assertValueEqual(ProjectionLayersService.request(crew, new ProjectionLayersRequestPayload(ProjectionPayload.WORLD,
					projector.gridPos(), projector.plan().id(), first, 1)), Answer.STALE, "même case, grille du monde");
				helper.assertValueEqual(askAboard(ship, projector, crew, first), Answer.ACCEPTED, "par l'identifiant du vaisseau");
				helper.assertValueEqual(projector.layers(), first, "réglage du projecteur");
				List<ProjectionPayload> sent = new ArrayList<>();
				for (Packet<?> packet : crew.sentPackets()) {
					if (packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof ProjectionPayload projection) {
						sent.add(projection);
					}
				}
				helper.assertTrue(sent.size() == 1 && sent.getFirst().shipId() == ship.getId() && sent.getFirst().projector().equals(projectorPos)
					&& sent.getFirst().layers().equals(first), "reçue sous la clé du vaisseau : " + sent);

				crew.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(crew, ModItems.STEEL_PLATE, 6);
				weldAboard(crew, ship, HAND_COLUMN.above());
				weldAboard(crew, ship, HAND_COLUMN.above(2));
				helper.assertTrue(ship.getBlockState(HAND_COLUMN.above()).isAir() && ship.getBlockState(HAND_COLUMN.above(2)).isAir(), "ponts masqués, à la main");
				helper.assertValueEqual(ConstructionTests.count(crew, ModItems.STEEL_PLATE), 6, "rien de pris");
				weldAboard(crew, ship, HAND_COLUMN);
				helper.assertTrue(ship.getBlockState(HAND_COLUMN).is(ModBlocks.LIGHT_ARMOR_BLOCK), "pont montré, à la main");
				helper.assertValueEqual(askAboard(ship, projector, crew, layers(Mode.UP_TO, 3)), Answer.ACCEPTED, "jusqu'au suivant");
				weldAboard(crew, ship, HAND_COLUMN.above(2));
				helper.assertTrue(ship.getBlockState(HAND_COLUMN.above(2)).isAir(), "pont du dessus toujours masqué");
				weldAboard(crew, ship, HAND_COLUMN.above());
				helper.assertTrue(ship.getBlockState(HAND_COLUMN.above()).is(ModBlocks.LIGHT_ARMOR_BLOCK), "pont suivant, à la main");

				helper.assertValueEqual(askAboard(ship, projector, crew, first), Answer.ACCEPTED, "retour au premier");
				tool.setContinuous(true);
			})
			.thenWaitUntil(() -> helper.assertTrue(built(ship, TOOL_COLUMN), "premier pont construit"))
			.thenExecuteAfter(40, () -> {
				helper.assertTrue(ship.getBlockState(TOOL_COLUMN.above()).isAir() && ship.getBlockState(TOOL_COLUMN.above(2)).isAir(), "ponts masqués, au vaisseau");
				helper.assertValueEqual(askAboard(ship, projector, crew, layers(Mode.UP_TO, 3)), Answer.ACCEPTED, "jusqu'au suivant");
			})
			.thenWaitUntil(() -> helper.assertTrue(built(ship, TOOL_COLUMN.above()), "pont suivant construit"))
			.thenExecuteAfter(40, () -> {
				helper.assertTrue(ship.getBlockState(TOOL_COLUMN.above(2)).isAir(), "dernier pont masqué");
				TestPlayers.disconnect(helper, crew);
				ship.discard();
			})
			.thenSucceed();
	}
}
