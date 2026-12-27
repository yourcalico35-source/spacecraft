package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.UUID;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.block.multicell.TestFootprintBlock;
import com.spacecraft.content.blockentity.TestFootprintBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.pressure.Airtightness;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.BlockMass;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.joml.Quaterniond;

/**
 * Blocs de plusieurs cases, cadre générique (MULTICELL_DESIGN, étape 5), sur le bloc de test {@code spacecraft:test_footprint}
 * (2×3×4 asymétrique, case principale (0,1,1), ports (0,0,0) nord, (1,2,3) dessus, (0,1,3) sud, case (1,2,3) en demi-dalle) :
 * pose à l'outil (4 orientations automatiques, 24 imposées, à bord), refus si une case est gênée, une seule entrée de construction
 * (soudure, meulage, dégâts, explosion), casse de n'importe quelle case (monde et bord, contenu préservé), {@code /setblock},
 * menu depuis n'importe quelle case, convoyeurs aux seuls ports, assemblage et désassemblage tourné, débris, étanchéité,
 * lumière, coût de pose et de retrait, couches d'une projection.
 */
public class MultiCellGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	static TestFootprintBlock block() {
		return (TestFootprintBlock) ModBlocks.TEST_FOOTPRINT;
	}

	static MultiCellSpec spec() {
		return block().spec();
	}

	static Footprint footprint() {
		return spec().footprint();
	}

	/** Case principale (relative) d'un bloc d'orientation {@code orientation} dont la boîte commence en {@code min} (relatif). */
	static BlockPos mainFor(BlockPos min, ShapeOrientation orientation) {
		int[] box = footprint().bounds(orientation);
		return min.offset(-box[0], -box[1], -box[2]);
	}

	/** Pose le bloc entier par sa case principale (relative), au palier donné ; {@code onPlace} pose les autres cases. */
	static void place(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, BuildStage stage) {
		helper.setBlock(main, block().mainState(orientation).setValue(BuildStage.PROPERTY, stage));
	}

	/** Toutes les cases (relatives) d'un bloc posé. */
	static List<BlockPos> cells(BlockPos main, ShapeOrientation orientation) {
		List<BlockPos> cells = new ArrayList<>();
		for (int part = 0; part < footprint().parts(); part++) {
			cells.add(footprint().cell(main, orientation, part));
		}
		return cells;
	}

	/** Le bloc entier est là, chaque case à sa place et au palier {@code stage} ; block entity sur la seule case principale. */
	static void assertWhole(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, BuildStage stage, String what) {
		for (int part = 0; part < footprint().parts(); part++) {
			BlockPos cell = footprint().cell(main, orientation, part);
			BlockState state = helper.getBlockState(cell);
			helper.assertTrue(block().isCell(state, orientation, part), what + " : case " + part + " en " + cell.toShortString() + " = " + state);
			helper.assertValueEqual(BuildStage.of(state), stage, what + " : palier de la case " + part);
			boolean main0 = part == footprint().mainPart();
			helper.assertValueEqual(helper.getLevel().getBlockEntity(helper.absolutePos(cell)) != null, main0,
				what + " : block entity de la case " + part);
		}
	}

	static void assertGone(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, String what) {
		for (BlockPos cell : cells(main, orientation)) {
			helper.assertTrue(helper.getBlockState(cell).isAir(), what + " : case restée en " + cell.toShortString() + " : " + helper.getBlockState(cell));
		}
	}

	static int groundItems(GameTestHelper helper) {
		int total = 0;
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
			total += entity.getItem().getCount();
		}
		return total;
	}

	static void clearGroundItems(GameTestHelper helper) {
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		helper.getLevel().getEntitiesOfClass(ItemEntity.class, area).forEach(ItemEntity::discard);
	}

	private static void floor(GameTestHelper helper, int y) {
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 8; z++) {
				helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
			}
		}
	}

	private static void useTool(ServerPlayer player, BlockPos absoluteClicked, Direction face) {
		Vec3 hit = Vec3.atCenterOf(absoluteClicked).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, absoluteClicked, false)));
	}

	/** Case principale (relative) du bloc de test trouvé dans la zone, ou null. */
	private static BlockPos findMain(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(pos);
			if (state.getBlock() == block() && block().isMain(state)) {
				return pos.immutable();
			}
		}
		return null;
	}

	// --- Pose -------------------------------------------------------------------------------------------

	/**
	 * Outil dans le monde, joueur en survie : dans les 4 directions du regard, une pose écrit les 24 cases en squelette pour une
	 * seule unité (pose debout, avant vers le joueur ; l'entrée sur la seule case principale) ; puis, joueur en créatif, les 24
	 * orientations imposées (blocs complets) : toutes les cases à leur place, du côté extérieur de la face cliquée.
	 */
	@GameTest(maxTicks = 40)
	public void toolPlacesTheWholeFootprint(GameTestHelper helper) {
		floor(helper, 0);
		BlockPos clicked = new BlockPos(3, 0, 3);
		BlockPos target = clicked.above();
		var id = BuiltInRegistries.BLOCK.getKey(block());
		ConstructionDefinition def = ConstructionDefinitions.get(block());
		ServerPlayer survival = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 7));
		try {
			survival.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			helper.assertTrue(ConstructionToolItem.select(survival, InteractionHand.MAIN_HAND, id, ConstructionSelectPayload.AUTO), "sélection refusée");
			Item first = def.unit(0);
			ConstructionTests.give(survival, first, 4);
			float[] yaws = {180.0F, -90.0F, 0.0F, 90.0F};
			for (float yaw : yaws) {
				survival.setYRot(yaw);
				Direction looking = survival.getDirection();
				ShapeOrientation expected = ShapeOrientation.fromBaseAndBack(Direction.DOWN, looking.getOpposite());
				int before = ConstructionTests.count(survival, first);
				useTool(survival, helper.absolutePos(clicked), Direction.UP);
				BlockPos main = findMain(helper);
				helper.assertTrue(main != null, "rien posé en regardant " + looking);
				helper.assertValueEqual(FootprintBlock.orientation(helper.getBlockState(main)), expected, "orientation automatique en regardant " + looking);
				assertWhole(helper, main, expected, BuildStage.FRAME, "pose regardant " + looking);
				helper.assertTrue(cells(main, expected).contains(target), "case visée hors du bloc");
				helper.assertValueEqual(ConstructionTests.count(survival, first), before - 1, "une unité par pose");
				helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main)) != null, "entrée de la case principale");
				for (BlockPos cell : cells(main, expected)) {
					if (!cell.equals(main)) {
						helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(cell)) == null, "entrée sur une case secondaire");
					}
				}
				helper.setBlock(main, Blocks.AIR);
				assertGone(helper, main, expected, "retrait par la case principale");
			}
		} finally {
			ConstructionTests.remove(helper, survival);
		}
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 1, 7));
		try {
			creative.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				helper.assertTrue(ConstructionToolItem.select(creative, InteractionHand.MAIN_HAND, id, ConstructionSelectPayload.AUTO,
					(byte) orientation.ordinal()), "orientation refusée : " + orientation);
				useTool(creative, helper.absolutePos(clicked), Direction.UP);
				BlockPos main = findMain(helper);
				helper.assertTrue(main != null, "rien posé dans l'orientation " + orientation);
				assertWhole(helper, main, orientation, BuildStage.COMPLETE, "orientation imposée " + orientation);
				for (BlockPos cell : cells(main, orientation)) {
					helper.assertTrue(cell.getY() >= target.getY(), orientation + " : case sous la face cliquée " + cell.toShortString());
				}
				helper.assertTrue(cells(main, orientation).contains(target), orientation + " : case visée hors du bloc");
				helper.setBlock(footprint().cell(main, orientation, 0), Blocks.AIR);
				assertGone(helper, main, orientation, "retrait par une case quelconque (" + orientation + ")");
			}
		} finally {
			ConstructionTests.remove(helper, creative);
		}
		helper.assertValueEqual(groundItems(helper), 0, "objets lâchés");
		helper.succeed();
	}

	/**
	 * Refus avant tout prélèvement si une case n'est pas libre : bloc dans une case lointaine, entité dans une case, hauteur de
	 * construction (aperçu : masque des cases gênées).
	 */
	@GameTest(maxTicks = 40)
	public void blockedCellRefusesThePlacement(GameTestHelper helper) {
		floor(helper, 0);
		BlockPos clicked = new BlockPos(3, 0, 3);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 7));
		try {
			player.setYRot(180.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block()), ConstructionSelectPayload.AUTO);
			Item first = ConstructionDefinitions.get(block()).unit(0);
			ConstructionTests.give(player, first, 2);
			ShapeOrientation orientation = ShapeOrientation.fromBaseAndBack(Direction.DOWN, player.getDirection().getOpposite());
			// Cellule de la pose prévue la plus haute et la plus éloignée : un bloc y rend la pose impossible.
			// Solveur en coordonnées relatives (zone non tournée ; GameTestHelper#relativePos est faux sans rotation).
			var placement = com.spacecraft.content.block.multicell.FootprintPlacement.solve(footprint(), orientation, clicked.above(), Direction.UP);
			BlockPos far = footprint().cell(placement.main(), orientation, footprint().part(1, 2, 3));
			helper.setBlock(far, Blocks.STONE);
			useTool(player, helper.absolutePos(clicked), Direction.UP);
			helper.assertTrue(findMain(helper) == null, "pose malgré un bloc dans une case (" + orientation + ", bloc en " + far.toShortString() + ")");
			helper.assertValueEqual(ConstructionTests.count(player, first), 2, "unité prise par un refus");
			BlockPos mainAbs = helper.absolutePos(placement.main());
			long blocked = ConstructionToolItem.blockedCellsInWorld(helper.getLevel(), player, mainAbs, block().mainState(orientation));
			helper.assertValueEqual(blocked, 1L << footprint().part(1, 2, 3), "masque des cases gênées");
			helper.setBlock(far, Blocks.AIR);
			ArmorStand stand = EntityTypes.ARMOR_STAND.create(helper.getLevel(), net.minecraft.world.entity.EntitySpawnReason.TRIGGERED);
			BlockPos standCell = footprint().cell(placement.main(), orientation, footprint().part(1, 0, 3));
			Vec3 at = Vec3.atBottomCenterOf(helper.absolutePos(standCell));
			stand.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
			helper.getLevel().addFreshEntity(stand);
			useTool(player, helper.absolutePos(clicked), Direction.UP);
			helper.assertTrue(findMain(helper) == null, "pose malgré une entité dans une case");
			helper.assertValueEqual(ConstructionTests.count(player, first), 2, "unité prise par un refus (entité)");
			stand.discard();
			// Hauteur : une case principale sous le plafond du monde laisse des cases au-dessus.
			BlockPos top = new BlockPos(mainAbs.getX(), helper.getLevel().getMaxY(), mainAbs.getZ());
			helper.assertTrue(ConstructionToolItem.blockedCellsInWorld(helper.getLevel(), player, top, block().mainState(orientation)) != 0L,
				"cases hors de la hauteur jugées libres");
			useTool(player, helper.absolutePos(clicked), Direction.UP);
			helper.assertTrue(findMain(helper) != null, "pose refusée une fois la place libre");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Une seule entrée de construction --------------------------------------------------------------

	/**
	 * Soudure par une case, meulage par une autre : paliers identiques sur les 24 cases, entrée seulement sur la case principale,
	 * liste consommée et rendue une fois, aucun objet au sol.
	 */
	@GameTest(maxTicks = 40)
	public void weldAndGrindAnyCellCountOnce(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.EAST_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 7));
		try {
			ConstructionTests.giveList(player, block());
			var list = ConstructionTests.listOf(block());
			GridContext context = ConstructionTests.context(helper, main);
			PlayerComponentSource source = new PlayerComponentSource(player);
			helper.assertTrue(ConstructionService.placeFrame(context, helper.absolutePos(main), block().mainState(orientation), source, player,
				ItemStack.EMPTY).placed(), "squelette refusé");
			assertWhole(helper, main, orientation, BuildStage.FRAME, "squelette");
			List<BlockPos> cells = cells(main, orientation);
			ConstructionDefinition def = ConstructionDefinitions.get(block());
			for (int tick = 0; tick < 4000 && !BuildStage.isComplete(helper.getBlockState(main)); tick++) {
				BlockPos at = helper.absolutePos(cells.get(tick % cells.size()));
				ConstructionService.weld(context, at, source, def.weldPerTick(1.0));
				BuildStage stage = BuildStage.of(helper.getBlockState(main));
				for (BlockPos cell : cells) {
					helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell)), stage, "palier de " + cell.toShortString() + " au tick " + tick);
				}
			}
			assertWhole(helper, main, orientation, BuildStage.COMPLETE, "soudé");
			for (var entry : list.entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), 0, "consommé une fois : " + entry.getKey());
			}
			ConstructionTests.grind(context, helper.absolutePos(cells.get(cells.size() - 1)), source, player, 20_000);
			assertGone(helper, main, orientation, "meulé par la dernière case");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main)) == null, "entrée restée");
			for (var entry : list.entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), entry.getValue(), "rendu une fois : " + entry.getKey());
			}
			helper.assertValueEqual(groundItems(helper), 0, "objets au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Dégâts sur une case secondaire : l'intégrité du bloc (entrée de la case principale) baisse une fois, toutes les cases passent
	 * « endommagées » ; une explosion qui touche plusieurs cases ne frappe le bloc qu'une fois (sa case la plus touchée).
	 */
	@GameTest(maxTicks = 40)
	public void damageAndExplosionHitTheBlockOnce(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		place(helper, main, orientation, BuildStage.COMPLETE);
		GridContext context = ConstructionTests.context(helper, main);
		ConstructionDefinition def = ConstructionDefinitions.get(block());
		BlockPos corner = footprint().cell(main, orientation, footprint().part(1, 2, 0));
		ConstructionService.damage(context, helper.absolutePos(corner), 10.0F, helper.getLevel().getRandom());
		assertWhole(helper, main, orientation, BuildStage.DAMAGED, "après un choc");
		ConstructionState state = ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main));
		helper.assertTrue(state != null && Math.abs(state.integrity() - (def.maxIntegrity() - 10.0F)) < 1.0e-3, "intégrité : " + state);
		float before = state.integrity();
		Vec3 center = Vec3.atCenterOf(helper.absolutePos(footprint().cell(main, orientation, footprint().part(1, 1, 1)))).add(0.5, 0.0, 0.0);
		helper.getLevel().explode(null, center.x, center.y, center.z, 2.0F, Level.ExplosionInteraction.TNT);
		ConstructionState after = ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main));
		if (after != null) {
			float closest = com.spacecraft.grid.construction.ExplosionDamage.points(0.5, 2.0F);
			helper.assertTrue(before - after.integrity() <= closest + 1.0e-3,
				"explosion comptée plusieurs fois : " + (before - after.integrity()) + " > " + closest);
			helper.assertTrue(before - after.integrity() > 0.0F, "explosion sans effet");
		}
		helper.succeed();
	}

	// --- Casse --------------------------------------------------------------------------------------------

	/**
	 * Monde, créatif : casser n'importe quelle case retire tout le bloc, sans objet du bloc ; le contenu de la case principale tombe au
	 * sol à l'unité près.
	 */
	@GameTest(maxTicks = 40)
	public void creativeBreakOfAnyCellRemovesTheBlock(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.WEST_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 1, 5));
		try {
			ServerLevel level = helper.getLevel();
			int[] parts = {footprint().part(1, 2, 3), footprint().mainPart(), footprint().part(0, 0, 0)};
			for (int part : parts) {
				place(helper, main, orientation, BuildStage.COMPLETE);
				TestFootprintBlockEntity container = (TestFootprintBlockEntity) level.getBlockEntity(helper.absolutePos(main));
				container.setItem(0, new ItemStack(Items.DIAMOND, 7));
				container.setItem(4, new ItemStack(Items.IRON_INGOT, 3));
				BlockPos cell = footprint().cell(main, orientation, part);
				creative.gameMode.handleBlockBreakAction(helper.absolutePos(cell), ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
					Direction.UP, level.getMaxY(), part + 1);
				assertGone(helper, main, orientation, "casse de la case " + part);
				helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(main)).inflate(6.0), Items.DIAMOND), 7,
					"diamants rendus (case " + part + ")");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(main)).inflate(6.0), Items.IRON_INGOT), 3,
					"lingots rendus (case " + part + ")");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(main)).inflate(6.0), block().asItem()), 0,
					"objet du bloc lâché (case " + part + ")");
				clearGroundItems(helper);
			}
		} finally {
			ConstructionTests.remove(helper, creative);
		}
		helper.succeed();
	}

	/**
	 * À bord, créatif : casser une case secondaire retire tout le bloc ; le contenu de la case principale est rendu (au sol au bloc :
	 * casse créative), une fois (constat 2 de MULTICELL_DESIGN, corrigé).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void creativeBreakOnBoardKeepsTheContents(GameTestHelper helper) {
		for (int x = 1; x <= 6; x++) {
			for (int z = 1; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 2, 2), orientation);
		place(helper, main, orientation, BuildStage.COMPLETE);
		TestFootprintBlockEntity container = (TestFootprintBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(main));
		container.setItem(2, new ItemStack(Items.EMERALD, 11));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos localMain = PressureTests.local(helper, ship, main);
		BlockState mainState = ship.getBlockState(localMain);
		helper.assertTrue(mainState.getBlock() == block() && block().isMain(mainState), "case principale à bord : " + mainState);
		BlockPos localCell = footprint().cell(localMain, FootprintBlock.orientation(mainState), footprint().part(1, 2, 3));
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(7, 2, 7));
		try {
			ShipInteractionService.handle(creative, ShipInteractGameTests.action(ship, localCell, Direction.UP, ShipInteractPayload.Action.START_BREAK));
			for (int part = 0; part < footprint().parts(); part++) {
				BlockPos cell = footprint().cell(localMain, FootprintBlock.orientation(mainState), part);
				helper.assertTrue(ship.getBlockState(cell).isAir(), "case " + part + " restée à bord");
			}
			helper.assertTrue(ship.getConstructionState(localMain) == null, "entrée restée à bord");
			helper.assertValueEqual(groundItems(helper) + ConstructionTests.count(creative, Items.EMERALD), 11, "contenu rendu une fois");
			helper.assertValueEqual(ConstructionTests.count(creative, block().asItem()), 0, "objet du bloc donné");
		} finally {
			ConstructionTests.remove(helper, creative);
			ship.discard();
		}
		helper.succeed();
	}

	/** {@code /setblock} d'une case secondaire pose tout le bloc (case principale et block entity comprises) ; d'air, il le retire. */
	@GameTest(maxTicks = 40)
	public void setblockAnyCellPlacesTheWholeBlock(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.SOUTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		int part = footprint().part(1, 0, 3);
		BlockPos cell = helper.absolutePos(footprint().cell(main, orientation, part));
		var server = helper.getLevel().getServer();
		var source = server.createCommandSourceStack().withSuppressedOutput().withLevel(helper.getLevel());
		server.getCommands().performPrefixedCommand(source, String.format(Locale.ROOT, "setblock %d %d %d spacecraft:test_footprint[part=%d,orientation=%s]",
			cell.getX(), cell.getY(), cell.getZ(), part, orientation.getSerializedName()));
		assertWhole(helper, main, orientation, BuildStage.COMPLETE, "/setblock d'une case secondaire");
		server.getCommands().performPrefixedCommand(source, String.format(Locale.ROOT, "setblock %d %d %d air", cell.getX(), cell.getY(), cell.getZ()));
		assertGone(helper, main, orientation, "/setblock air");
		helper.succeed();
	}

	// --- Fonctionnement -----------------------------------------------------------------------------------

	/** Clic sur n'importe quelle case : menu du conteneur de la case principale. */
	@GameTest(maxTicks = 40)
	public void clickAnyCellOpensTheMainMenu(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		place(helper, main, orientation, BuildStage.COMPLETE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			for (int part : new int[] {footprint().part(1, 2, 3), footprint().part(0, 0, 0), footprint().mainPart()}) {
				player.closeContainer();
				BlockPos cell = footprint().cell(main, orientation, part);
				BlockState state = helper.getBlockState(cell);
				GridContext context = ConstructionTests.context(helper, cell);
				block().useInGrid(context, state, helper.absolutePos(cell), player,
					new BlockHitResult(Vec3.atCenterOf(helper.absolutePos(cell)), Direction.UP, helper.absolutePos(cell), false));
				helper.assertTrue(player.containerMenu instanceof DispenserMenu, "menu de la case " + part + " : " + player.containerMenu);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Convoyeurs aux seuls ports dessinés : un tube contre chaque face de l'enveloppe ; seuls les trois tubes devant un port ont un
	 * bras vers le bloc ; les tubes des ports et la case principale sont dans un même réseau (le parcours traverse le bloc).
	 */
	@GameTest(maxTicks = 100)
	public void conveyorsOnlyAtDrawnPorts(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.EAST_UP;
		BlockPos main = mainFor(new BlockPos(2, 2, 2), orientation);
		place(helper, main, orientation, BuildStage.COMPLETE);
		List<BlockPos> portTubes = new ArrayList<>();
		List<BlockPos> otherTubes = new ArrayList<>();
		for (int part = 0; part < footprint().parts(); part++) {
			BlockPos cell = footprint().cell(main, orientation, part);
			for (Direction modelFace : Direction.values()) {
				if (!footprint().onEnvelope(part, modelFace)) {
					continue;
				}
				Direction gridFace = orientation.rotation().apply(modelFace);
				BlockPos tube = cell.relative(gridFace);
				if (tube.getX() < 0 || tube.getY() < 1 || tube.getZ() < 0 || tube.getX() > 7 || tube.getY() > 7 || tube.getZ() > 7) {
					continue;
				}
				if (spec().hasPort(part, modelFace)) {
					portTubes.add(tube);
				} else {
					otherTubes.add(tube);
				}
			}
		}
		for (BlockPos tube : otherTubes) {
			helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE);
		}
		for (BlockPos tube : portTubes) {
			helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE);
		}
		helper.assertValueEqual(portTubes.size(), 3, "tubes devant les ports");
		helper.succeedWhen(() -> {
			for (BlockPos tube : portTubes) {
				helper.assertTrue(armTowardBlock(helper, tube, main, orientation), "pas de bras vers le port en " + tube.toShortString());
			}
			for (BlockPos tube : otherTubes) {
				helper.assertFalse(armTowardBlock(helper, tube, main, orientation), "bras vers une face sans port en " + tube.toShortString());
			}
			StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(main));
			helper.assertTrue(grid != null, "pas de grille");
			ConveyorNetwork network = grid.conveyorNetwork(helper.absolutePos(main));
			helper.assertTrue(network != null, "case principale hors réseau");
			for (BlockPos tube : portTubes) {
				helper.assertTrue(grid.conveyorNetwork(helper.absolutePos(tube)) == network, "port hors du réseau du bloc : " + tube.toShortString());
			}
		});
	}

	/** Le tube {@code tube} (relatif) a-t-il un bras vers une case du bloc ? */
	private static boolean armTowardBlock(GameTestHelper helper, BlockPos tube, BlockPos main, ShapeOrientation orientation) {
		BlockState state = helper.getBlockState(tube);
		List<BlockPos> cells = cells(main, orientation);
		for (Direction direction : Direction.values()) {
			if (cells.contains(tube.relative(direction)) && state.getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(direction))) {
				return true;
			}
		}
		return false;
	}

	// --- Vaisseaux ----------------------------------------------------------------------------------------

	/**
	 * Assemblage puis désassemblage tourné (un lacet, puis un basculement) : le bloc revient entier, son orientation composée par la
	 * rotation, son entrée de construction sur la case principale ; masse totale comptée une fois à bord.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void assemblyAndTurnedDisassemblyKeepTheBlockWhole(GameTestHelper helper) {
		for (int x = 1; x <= 6; x++) {
			for (int z = 1; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 2, 2), orientation);
		place(helper, main, orientation, BuildStage.COMPLETE);
		GridContext world = ConstructionTests.context(helper, main);
		ConstructionDefinition def = ConstructionDefinitions.get(block());
		int last = def.unitCount() - 1;
		ConstructionState partial = new ConstructionState(last, def.cumulative(last));
		ConstructionService.set(world, helper.absolutePos(main), partial);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos localMain = PressureTests.local(helper, ship, main);
		helper.assertValueEqual(ship.getConstructionState(localMain), partial, "entrée de bord");
		double mass = 0.0;
		for (int part = 0; part < footprint().parts(); part++) {
			mass += BlockMass.of(ship.getBlockState(footprint().cell(localMain, orientation, part)));
		}
		helper.assertTrue(Math.abs(mass - 24_000.0) < 1.0e-6, "masse totale du bloc à bord : " + mass);
		Quaterniond turn = new Quaterniond().rotationY(Math.PI / 2.0).rotateX(Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), turn);
		AxisRotation rotation = AxisRotation.nearest(turn);
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
		BlockPos found = findMain(helper);
		helper.assertTrue(found != null, "bloc absent après le désassemblage");
		ShapeOrientation turned = orientation.then(rotation);
		helper.assertValueEqual(FootprintBlock.orientation(helper.getBlockState(found)), turned, "orientation composée");
		helper.assertValueEqual(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(found)), partial, "entrée revenue sur la case principale");
		assertWhole(helper, found, turned, BuildStage.PARTIAL, "après le désassemblage");
		helper.succeed();
	}

	/**
	 * Outil à bord : une pose écrit les 24 cases sur le pont pour une unité ; une case occupée par un bloc de bord : refus sans rien
	 * prélever.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void toolPlacesTheWholeBlockOnBoard(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
			ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(new BlockPos(bounds.minX(), bounds.minY() + 1, bounds.minZ() + 1)),
				-90.0F, 30.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block()), ConstructionSelectPayload.AUTO,
				(byte) ShapeOrientation.NORTH_UP.ordinal());
			Item first = ConstructionDefinitions.get(block()).unit(0);
			ConstructionTests.give(player, first, 2);
			var placement = com.spacecraft.content.block.multicell.FootprintPlacement.solve(footprint(), ShapeOrientation.NORTH_UP, clicked.above(), Direction.UP);
			BlockPos blocker = footprint().cell(placement.main(), ShapeOrientation.NORTH_UP, footprint().part(1, 2, 0));
			ship.setBlockState(blocker, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(placement.main()).isAir(), "pose à bord malgré une case occupée");
			helper.assertValueEqual(ConstructionTests.count(player, first), 2, "unité prise par un refus à bord");
			ship.setBlockState(blocker, Blocks.AIR.defaultBlockState());
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
			for (int part = 0; part < footprint().parts(); part++) {
				BlockState state = ship.getBlockState(footprint().cell(placement.main(), ShapeOrientation.NORTH_UP, part));
				helper.assertTrue(block().isCell(state, ShapeOrientation.NORTH_UP, part) && BuildStage.of(state) == BuildStage.FRAME,
					"case " + part + " à bord : " + state);
			}
			helper.assertTrue(ship.getConstructionState(placement.main()) != null, "entrée de bord de la case principale");
			helper.assertValueEqual(ConstructionTests.count(player, first), 1, "une unité consommée à bord");
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Aides de repère des block entities (décision 4) : avant, haut, faces du modèle dans la grille, toutes les cases depuis n'importe
	 * laquelle, centre du bloc, point du modèle dans la grille, cases d'une face du modèle.
	 */
	@GameTest
	public void frameHelpersMapTheModelToTheGrid(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.EAST_UP;
		BlockPos main = new BlockPos(10, 20, 30);
		BlockState state = block().mainState(orientation);
		helper.assertValueEqual(FootprintBlock.front(state), Direction.EAST, "avant");
		helper.assertValueEqual(FootprintBlock.up(state), Direction.UP, "haut");
		helper.assertValueEqual(com.spacecraft.content.block.SEBlock.facing(state), Direction.EAST, "SEBlock.facing");
		helper.assertValueEqual(FootprintBlock.toGrid(state, Direction.SOUTH), Direction.WEST, "dos du modèle");
		int corner = footprint().part(1, 2, 3);
		BlockPos cornerPos = footprint().cell(main, orientation, corner);
		helper.assertValueEqual(FootprintBlock.cells(block().cellState(state, corner), cornerPos), cells(main, orientation), "cases depuis un coin");
		Vec3 center = FootprintBlock.center(state, main);
		int[] box = footprint().bounds(orientation);
		Vec3 expected = new Vec3(main.getX() + (box[0] + box[3] + 1) / 2.0, main.getY() + (box[1] + box[4] + 1) / 2.0,
			main.getZ() + (box[2] + box[5] + 1) / 2.0);
		helper.assertTrue(center.distanceTo(expected) < 1.0e-9, "centre " + center + " au lieu de " + expected);
		// Coin ouest-bas-nord du modèle (0, 0, 0) : coin de la case (0,0,0) qui regarde l'avant (est), le bas et la gauche.
		Vec3 modelOrigin = FootprintBlock.toGrid(state, main, Vec3.ZERO);
		BlockPos origin = footprint().cell(main, orientation, 0);
		helper.assertTrue(modelOrigin.distanceTo(new Vec3(origin.getX() + 1.0, origin.getY(), origin.getZ())) < 1.0e-9,
			"origine du modèle dans la grille : " + modelOrigin + " (case " + origin + ")");
		var front = FootprintBlock.faceCells(state, main, Direction.NORTH);
		helper.assertValueEqual(front.size(), 6, "cases de la face avant");
		for (BlockPos cell : front) {
			helper.assertValueEqual(cell.getX(), main.getX() + box[3], "case de la face avant hors du plan est : " + cell);
		}
		helper.succeed();
	}

	/**
	 * Coût de l'appui de projection (relecture MULTICELL, point 3) : quatre blocs de test (96 cases) projetés dans le vide ; une passe
	 * de comparaison lit chaque case une fois et calcule l'appui une fois par bloc (au plus 7 lectures par case), au lieu de 6·n² par
	 * bloc.
	 */
	@GameTest
	public void projectionSupportIsComputedOncePerBlock(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		for (int i = 0; i < 4; i++) {
			BlockPos main = mainFor(new BlockPos(4 * i, 0, 0), orientation);
			for (int part = 0; part < footprint().parts(); part++) {
				storage.setBlockState(footprint().cell(main, orientation, part), block().cellState(block().mainState(orientation), part));
			}
		}
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Empreintes", null, "", 0L, storage, state -> false);
		var projection = new com.spacecraft.blueprint.ProjectedPlan(plan, new com.spacecraft.blueprint.BlueprintTransform(new BlockPos(1000, 100, 1000),
			AxisRotation.IDENTITY, BlockPos.ZERO));
		int[] reads = new int[1];
		com.spacecraft.blueprint.ProjectionCompare.Reader reader = pos -> {
			reads[0]++;
			return Blocks.AIR.defaultBlockState();
		};
		var rules = new com.spacecraft.blueprint.ProjectionCompare.Rules(BlockState::isAir, state -> true, state -> !state.isAir(), 0L);
		var report = com.spacecraft.blueprint.ProjectionCompare.compare(projection, reader, rules, null);
		helper.assertValueEqual(report.floating(), 96, "cases flottantes");
		SpaceCraft.LOGGER.info("[MultiCell] appui de projection : {} lectures pour 96 cases flottantes (4 blocs de 24)", reads[0]);
		helper.assertTrue(reads[0] <= 96 * 8, "lectures pour l'appui : " + reads[0] + " (borne " + 96 * 8 + ")");
		helper.succeed();
	}

	/** Cases de la couche {@code layer} de cette projection, montrée seule. */
	private static List<BlockPos> layerCells(ProjectedPlan projection, int layer) {
		ProjectionLayers.Filter filter = new ProjectionLayers(ProjectionLayers.Mode.SINGLE, layer).filter(projection);
		List<BlockPos> cells = new ArrayList<>();
		projection.forEachCell((gridPos, cell) -> {
			if (filter.cell(gridPos, cell)) {
				cells.add(gridPos.immutable());
			}
		});
		return cells;
	}

	/**
	 * Projection couche par couche (P9_DESIGN §9.11) : un bloc de plusieurs cases est en entier dans sa couche la plus basse. Bloc de
	 * test (24 cases) dans les 24 rotations : tout en couche 1, rien au-dessus. Porte coulissante de deux blocs posée sur une armure
	 * (l'état de sa moitié basse ne se déduit pas de la haute) : les deux moitiés en couche 2, et en couche 3 la seule armure voisine.
	 */
	@GameTest
	public void wholeBlockBelongsToItsLowestLayer(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos main = mainFor(BlockPos.ZERO, orientation);
		for (int part = 0; part < footprint().parts(); part++) {
			storage.setBlockState(footprint().cell(main, orientation, part), block().cellState(block().mainState(orientation), part));
		}
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Empreinte", null, "", 0L, storage, state -> false);
		for (AxisRotation rotation : AxisRotation.ALL) {
			ProjectedPlan projection = new ProjectedPlan(plan, new BlueprintTransform(new BlockPos(1000, 100, 1000), rotation, BlockPos.ZERO));
			helper.assertValueEqual(layerCells(projection, 1).size(), 24, "cases en couche 1, rotation " + rotation);
			for (int layer = 2; layer <= ProjectionLayers.count(projection.gridBounds()); layer++) {
				helper.assertValueEqual(layerCells(projection, layer).size(), 0, "cases en couche " + layer + ", rotation " + rotation);
			}
		}

		ShipBlockStorage doorStorage = new ShipBlockStorage();
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState door = ModBlocks.SLIDING_DOOR.defaultBlockState();
		doorStorage.setBlockState(BlockPos.ZERO, armor);
		doorStorage.setBlockState(new BlockPos(0, 1, 0), door.setValue(SlidingDoorBlock.HALF, DoorHalf.LOWER));
		doorStorage.setBlockState(new BlockPos(0, 2, 0), door.setValue(SlidingDoorBlock.HALF, DoorHalf.UPPER));
		doorStorage.setBlockState(new BlockPos(1, 2, 0), armor);
		BlueprintData doorPlan = BlueprintData.capture(UUID.randomUUID(), "Porte", null, "", 0L, doorStorage, state -> false);
		ProjectedPlan doorProjection = new ProjectedPlan(doorPlan, BlueprintTransform.IDENTITY);
		helper.assertValueEqual(layerCells(doorProjection, 1), List.of(BlockPos.ZERO), "couche 1 : l'armure sous la porte");
		helper.assertValueEqual(Set.copyOf(layerCells(doorProjection, 2)), Set.of(new BlockPos(0, 1, 0), new BlockPos(0, 2, 0)),
			"couche 2 : la porte entière");
		helper.assertValueEqual(layerCells(doorProjection, 3), List.of(new BlockPos(1, 2, 0)), "couche 3 : l'armure voisine seule");
		helper.succeed();
	}

	/**
	 * Faces internes (relecture MULTICELL, point 5a) : la case principale retirée sans mise à jour de voisinage, un tube posé dans son
	 * trou ne prend de bras vers aucune case voisine (faces internes, pas des ports) ; un tube devant un port garde son bras.
	 */
	@GameTest(maxTicks = 40)
	public void tubeInTheHoleOfAMissingCellGetsNoInternalArm(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		place(helper, main, orientation, BuildStage.COMPLETE);
		helper.getLevel().setBlock(helper.absolutePos(main), Blocks.AIR.defaultBlockState(), ShipAssembler.SILENT_FLAGS);
		helper.setBlock(main, ModBlocks.CONVEYOR_TUBE);
		BlockState tube = helper.getBlockState(main);
		for (Direction direction : Direction.values()) {
			helper.assertFalse(tube.getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(direction)), "bras vers " + direction + " dans le trou");
		}
		helper.succeed();
	}

	// --- Débris, formes, lumière, coût --------------------------------------------------------------------------

	/**
	 * Case orpheline (case principale retirée sans mise à jour de voisinage) : débris ; la soudure n'y fait rien, le meulage la
	 * retire d'un coup sans rien rendre, un choc la détruit sans récupération.
	 */
	@GameTest(maxTicks = 40)
	public void orphanCellsAreDebris(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		place(helper, main, orientation, BuildStage.COMPLETE);
		helper.getLevel().setBlock(helper.absolutePos(main), Blocks.AIR.defaultBlockState(), ShipAssembler.SILENT_FLAGS);
		BlockPos a = footprint().cell(main, orientation, footprint().part(0, 0, 0));
		BlockPos b = footprint().cell(main, orientation, footprint().part(1, 0, 0));
		GridContext context = ConstructionTests.context(helper, a);
		helper.assertTrue(MultiCellBlock.isDebris(context, helper.absolutePos(a)), "case orpheline non reconnue comme débris");
		helper.assertTrue(ConstructionService.weld(context, helper.absolutePos(a), ComponentSource.CREATIVE, 100.0F) == null, "soudure sur un débris");
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 1, 7));
		try {
			ConstructionService.grind(context, helper.absolutePos(a), new PlayerComponentSource(player), 1.0F, player);
			helper.assertTrue(helper.getBlockState(a).isAir(), "débris meulé resté");
			helper.assertTrue(player.getInventory().isEmpty(), "débris meulé a rendu des unités");
			ConstructionService.damage(context, helper.absolutePos(b), 1.0F, helper.getLevel().getRandom());
			helper.assertTrue(helper.getBlockState(b).isAir(), "débris touché resté");
			// Plan : un débris n'est jamais capturé (sinon la projection ne pourrait jamais être achevée).
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			storage.setBlockState(new BlockPos(0, 1, 0), block().cellState(block().mainState(orientation), footprint().part(1, 2, 3)));
			BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Débris", null, "", 0L, storage, state -> false);
			helper.assertValueEqual(plan.blockCount(), 1, "débris capturé dans un plan");
			helper.assertValueEqual(groundItems(helper), 0, "récupération d'un débris");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Formes et étanchéité par case : cubes pleins (même instance à tous les paliers), demi-dalle pour la case (1,2,3) ; une case
	 * fermée est étanche au palier complet et fuit aux paliers partiel et squelette.
	 */
	@GameTest
	public void shapesAndAirtightnessPerCell(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockState full = block().cellState(block().mainState(orientation), footprint().part(0, 0, 0));
		BlockState slab = block().cellState(block().mainState(orientation), footprint().part(1, 2, 3));
		helper.assertTrue(full.getCollisionShape(helper.getLevel(), BlockPos.ZERO) == Shapes.block(), "case pleine");
		helper.assertTrue(full.setValue(BuildStage.PROPERTY, BuildStage.FRAME).getCollisionShape(helper.getLevel(), BlockPos.ZERO)
			== full.getCollisionShape(helper.getLevel(), BlockPos.ZERO), "même instance de forme à tous les paliers");
		helper.assertValueEqual(slab.getCollisionShape(helper.getLevel(), BlockPos.ZERO).max(Direction.Axis.Y), 0.5, "demi-dalle");
		helper.assertTrue(Airtightness.profile(full).wall(), "case pleine non étanche");
		helper.assertFalse(Airtightness.profile(full.setValue(BuildStage.PROPERTY, BuildStage.PARTIAL)).wall(), "case partielle étanche");
		helper.assertFalse(Airtightness.profile(slab).wall(), "demi-dalle étanche sur toutes ses faces");
		helper.assertValueEqual(full.getLightDampening(), 15, "atténuation d'une case fermée");
		helper.assertValueEqual(block().cellState(full, footprint().part(1, 0, 0)).getLightDampening(), 1, "atténuation d'une case lightPassing");
		helper.assertValueEqual(full.setValue(BuildStage.PROPERTY, BuildStage.FRAME).getLightDampening(), 1, "atténuation d'un squelette");
		helper.succeed();
	}

	/** Blocs d'une case en relief à collision pleine qui gardent leurs propriétés. */
	private static final List<Block> RELIEF_CUBES = List.of(ModBlocks.SMALL_CARGO_CONTAINER, ModBlocks.CONVEYOR_JUNCTION, ModBlocks.CONNECTOR,
		ModBlocks.MERGE_BLOCK, ModBlocks.AIR_VENT, ModBlocks.GYROSCOPE, ModBlocks.GRAVITY_GENERATOR, ModBlocks.INTERIOR_LIGHT, ModBlocks.GATLING_GUN,
		ModBlocks.ROTOR, ModBlocks.ROTOR_HEAD, ModBlocks.HINGE, ModBlocks.HINGE_HEAD, ModBlocks.PISTON_HEAD, ModBlocks.WHEEL_SUSPENSION_1X1,
		ModBlocks.WHEEL_SUSPENSION_2X2, ModBlocks.WHEEL_SUSPENSION_3X3, ModBlocks.PROGRAMMABLE_BLOCK, ModBlocks.TIMER_BLOCK, ModBlocks.SENSOR,
		ModBlocks.EVENT_CONTROLLER, ModBlocks.BUTTON_PANEL, ModBlocks.PROJECTOR, ModBlocks.SHIELD_GENERATOR);

	/**
	 * Blocs d'une case en relief qui gardent leurs propriétés : modèle sans occlusion, mais dans tous leurs états le cube plein d'avant
	 * (collision, étouffement, vue, redstone, apparition de monstres, faces porteuses, étanchéité aux paliers complet et endommagé).
	 * Seule la lumière change : elle entre dans leur case, atténuée de 1 à tous les paliers. La plaque magnétique garde sa collision
	 * réduite et laisse passer la lumière.
	 */
	@GameTest
	public void reliefBlocksStayFullCubes(GameTestHelper helper) {
		Level level = helper.getLevel();
		for (Block block : RELIEF_CUBES) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				boolean operational = BuildStage.isOperational(state);
				helper.assertFalse(state.canOcclude(), "occlusion d'un modèle en relief : " + state);
				helper.assertTrue(state.isCollisionShapeFullBlock(level, BlockPos.ZERO), "collision pleine : " + state);
				helper.assertTrue(state.isSuffocating(level, BlockPos.ZERO), "étouffement : " + state);
				helper.assertTrue(state.isViewBlocking(level, BlockPos.ZERO), "vue bouchée : " + state);
				helper.assertTrue(state.isRedstoneConductor(level, BlockPos.ZERO), "conducteur de redstone : " + state);
				helper.assertValueEqual(state.isValidSpawn(level, BlockPos.ZERO, EntityTypes.ZOMBIE), state.getLightEmission() < 14,
					"apparition de monstres sur " + state);
				helper.assertValueEqual(state.getLightDampening(), 1, "atténuation de " + state);
				helper.assertValueEqual(Airtightness.profile(state).wall(), operational, "étanchéité de " + state);
				for (Direction side : Direction.values()) {
					helper.assertTrue(state.isFaceSturdy(level, BlockPos.ZERO, side), "face porteuse " + side + " : " + state);
				}
			}
		}
		for (BlockState state : ModBlocks.MAGNETIC_PLATE.getStateDefinition().getPossibleStates()) {
			helper.assertFalse(state.isCollisionShapeFullBlock(level, BlockPos.ZERO), "collision réduite : " + state);
			helper.assertValueEqual(state.getLightDampening(), 0, "atténuation de " + state);
		}
		helper.succeed();
	}

	/**
	 * Règle unique de la lumière : tout cube en relief, et toute case d'un bloc à empreinte, l'atténue de 1 dans tous ses états ; sinon
	 * faces en retrait et pièces inclinées sortent noires, éclairage lissé coupé. L'armure et les 18 anciens cubes pleins l'arrêtent
	 * toujours aux paliers complet et endommagé.
	 */
	@GameTest
	public void everyReliefBlockLetsTheLightIn(GameTestHelper helper) {
		Set<Block> cubes = new HashSet<>();
		for (Block block : ModBlocks.constructible()) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				if (block instanceof FootprintBlock ? block != ModBlocks.TEST_FOOTPRINT
					: block instanceof SEBlock && ConstructibleBehaviour.isReliefCube(state)) {
					helper.assertValueEqual(state.getLightDampening(), 1, "atténuation de " + state);
					if (!(block instanceof FootprintBlock)) {
						cubes.add(block);
					}
				}
			}
		}
		helper.assertValueEqual(cubes, Set.copyOf(RELIEF_CUBES), "cubes en relief");
		List<Block> closed = new ArrayList<>(ModBlocks.LEGACY_ONE_CELL);
		closed.addAll(List.of(ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.HEAVY_ARMOR_BLOCK));
		for (Block block : closed) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				helper.assertValueEqual(state.getLightDampening(), BuildStage.isOperational(state) ? 15 : 1, "atténuation de " + state);
			}
		}
		helper.succeed();
	}

	/**
	 * Lumière du ciel (critère « closedCellsBlockSkyLight ») : sous une case fermée du bloc, à l'abri du ciel, il fait aussi sombre
	 * que sous un mur d'armure de même forme ; une case {@code lightPassing} laisse passer la lumière atténuée de 1 ; au palier
	 * squelette, les cases fermées la laissent passer aussi.
	 */
	@GameTest(skyAccess = true, maxTicks = 200)
	public void closedCellsBlockSkyLight(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		// Bloc posé à plat sur des cubes de pierre qui ferment les côtés : 2×3×4, sur un socle percé d'une cave d'une case sous la
		// case (0,0,1) (fermée) et sous la case (1,0,0) (lightPassing).
		BlockPos min = new BlockPos(2, 2, 2);
		BlockPos main = mainFor(min, orientation);
		for (int x = 1; x <= 4; x++) {
			for (int z = 1; z <= 7; z++) {
				for (int y = 0; y <= 1; y++) {
					helper.setBlock(new BlockPos(x, y, z), ModBlocks.HEAVY_ARMOR_BLOCK);
				}
			}
		}
		BlockPos closedCave = footprint().cell(main, orientation, footprint().part(0, 0, 1)).below();
		BlockPos passingCave = footprint().cell(main, orientation, footprint().part(1, 0, 0)).below();
		helper.setBlock(closedCave, Blocks.AIR);
		helper.setBlock(passingCave, Blocks.AIR);
		place(helper, main, orientation, BuildStage.COMPLETE);
		ServerLevel level = helper.getLevel();
		helper.startSequence()
			.thenWaitUntil(() -> {
				int closed = level.getBrightness(LightLayer.SKY, helper.absolutePos(closedCave));
				int passing = level.getBrightness(LightLayer.SKY, helper.absolutePos(passingCave));
				helper.assertValueEqual(closed, 0, "lumière du ciel sous une case fermée");
				helper.assertTrue(passing >= 13, "lumière du ciel sous une case lightPassing : " + passing);
			})
			.thenExecute(() -> ConstructionService.set(ConstructionTests.context(helper, main), helper.absolutePos(main), new ConstructionState(0, 1.0F)))
			.thenWaitUntil(() -> {
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(main)), BuildStage.FRAME, "palier squelette");
				int closed = level.getBrightness(LightLayer.SKY, helper.absolutePos(closedCave));
				helper.assertTrue(closed >= 13, "lumière du ciel sous un squelette : " + closed);
			})
			.thenSucceed();
	}

	/**
	 * Une seule reconstruction de grille statique par pose et par retrait du bloc (24 cases, une block entity), y compris quand
	 * l'empreinte est à cheval sur deux chunks.
	 */
	@GameTest(maxTicks = 40)
	public void oneStaticGridRebuildPerPlacement(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		// Boîte de 2 × 3 × 4 : de préférence à cheval sur une limite de chunk (x ou z), sinon au milieu de la zone.
		BlockPos min = new BlockPos(2, 1, 2);
		boolean straddles = false;
		for (int x = 0; x <= 5 && !straddles; x++) {
			if ((helper.absolutePos(new BlockPos(x, 1, 2)).getX() & 15) == 15) {
				min = new BlockPos(x, 1, 2);
				straddles = true;
			}
		}
		for (int z = 0; z <= 3 && !straddles; z++) {
			int absolute = helper.absolutePos(new BlockPos(2, 1, z)).getZ();
			if ((absolute & 15) >= 13) {
				min = new BlockPos(2, 1, z);
				straddles = true;
			}
		}
		BlockPos main = mainFor(min, orientation);
		StaticGridManager manager = StaticGridManager.get(helper.getLevel());
		manager.gridAt(helper.absolutePos(main));
		int before = manager.gridBuilds();
		GridContext context = manager.contextAt(helper.absolutePos(main));
		ConstructionService.placeFrame(context, helper.absolutePos(main), block().mainState(orientation), ComponentSource.CREATIVE, null, ItemStack.EMPTY);
		helper.assertTrue(manager.gridAt(helper.absolutePos(main)) != null, "pas de grille après la pose");
		int afterPlace = manager.gridBuilds();
		assertWhole(helper, main, orientation, BuildStage.COMPLETE, "pose");
		ConstructionService.remove(manager.contextAt(helper.absolutePos(main)), helper.absolutePos(main), (net.minecraft.world.entity.player.Player) null);
		manager.gridAt(helper.absolutePos(main));
		int afterRemove = manager.gridBuilds();
		assertGone(helper, main, orientation, "retrait");
		SpaceCraft.LOGGER.info("[MultiCell] grilles statiques reconstruites : pose {}, retrait {} (à cheval sur deux chunks : {})", afterPlace - before,
			afterRemove - afterPlace, straddles);
		helper.assertTrue(afterPlace - before <= 1, "reconstructions à la pose : " + (afterPlace - before));
		helper.assertTrue(afterRemove - afterPlace <= 1, "reconstructions au retrait : " + (afterRemove - afterPlace));
		helper.succeed();
	}

	/**
	 * Plans (P9 lot 5) : le bloc tourne dans un plan (lacet et basculement : orientation composée, indice de case gardé) ; projeté, il
	 * est constructible depuis sa case principale même si seule une case secondaire touche la grille (appui étendu à l'empreinte) ;
	 * une soudeuse pointée sur une case secondaire pose depuis la case principale ; une pose écrit les 24 cases.
	 */
	@GameTest(maxTicks = 40)
	public void projectorBuildsTheWholeBlock(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockState mainState = block().mainState(orientation);
		AxisRotation yaw = AxisRotation.nearest(new Quaterniond().rotationY(Math.PI / 2.0));
		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotationX(Math.PI / 2.0));
		BlockState turned = BlueprintData.rotate(mainState, yaw.compose(tilt));
		helper.assertTrue(turned != null && FootprintBlock.orientation(turned) == orientation.then(yaw.compose(tilt)) && block().isMain(turned),
			"bloc tourné dans un plan : " + turned);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		BlockPos planMain = mainFor(new BlockPos(1, 0, 0), orientation);
		for (int part = 0; part < footprint().parts(); part++) {
			storage.setBlockState(footprint().cell(planMain, orientation, part), block().cellState(mainState, part));
		}
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Empreinte", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
		BlockPos projectorPos = new BlockPos(1, 1, 1);
		helper.setBlock(projectorPos.west(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(projectorPos.west(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		BlockPos main = projectorPos.offset(planMain);
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			GridContext context = ConstructionTests.context(helper, projectorPos);
			// La case principale (0,1,1) ne touche que des cases du bloc : seule la case (0,0,0), contre le projecteur, est appuyée.
			BlockPos secondary = footprint().cell(main, orientation, footprint().part(1, 2, 3));
			helper.assertValueEqual(ProjectionService.placementCell(context, helper.absolutePos(secondary)), helper.absolutePos(main),
				"soudeuse pointée sur une case secondaire : case à poser");
			helper.assertTrue(ProjectionService.buildableAt(context, helper.absolutePos(secondary)) == null, "case secondaire constructible seule");
			ProjectionService.Buildable buildable = ProjectionService.buildableAt(context, helper.absolutePos(main));
			helper.assertTrue(buildable != null, "case principale non constructible (appui par une case secondaire)");
			ConstructionService.PlaceResult placed = ProjectionService.place(context, helper.absolutePos(main), buildable, ComponentSource.CREATIVE, null,
				ItemStack.EMPTY);
			helper.assertTrue(placed.placed(), "pose de la projection refusée");
			assertWhole(helper, main, orientation, BuildStage.COMPLETE, "bloc projeté posé");
			projector.setPlan(null);
			helper.succeed();
		});
	}

	/**
	 * Coût (critère 5) : pose et retrait du bloc de test (24 cases) par le service de construction, médiane de 20, sous 2 ms ;
	 * journalisé.
	 */
	@GameTest(maxTicks = 40)
	public void placeAndRemoveCostBounded(GameTestHelper helper) {
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = mainFor(new BlockPos(2, 1, 2), orientation);
		GridContext context = ConstructionTests.context(helper, main);
		BlockPos absolute = helper.absolutePos(main);
		BlockState state = block().mainState(orientation);
		double[] place = new double[20];
		double[] remove = new double[20];
		for (int i = -5; i < 20; i++) {
			long start = System.nanoTime();
			ConstructionService.placeFrame(context, absolute, state, ComponentSource.CREATIVE, null, ItemStack.EMPTY);
			long placed = System.nanoTime();
			ConstructionService.remove(context, absolute, (net.minecraft.world.entity.player.Player) null);
			long removed = System.nanoTime();
			if (i >= 0) {
				place[i] = (placed - start) / 1.0e6;
				remove[i] = (removed - placed) / 1.0e6;
			}
		}
		Arrays.sort(place);
		Arrays.sort(remove);
		double placeMedian = (place[9] + place[10]) / 2.0;
		double removeMedian = (remove[9] + remove[10]) / 2.0;
		SpaceCraft.LOGGER.info("[MultiCell] bloc de test (24 cases) : pose {} ms, retrait {} ms (médianes de 20)",
			String.format(Locale.ROOT, "%.3f", placeMedian), String.format(Locale.ROOT, "%.3f", removeMedian));
		helper.assertTrue(placeMedian <= 2.0 && removeMedian <= 2.0, "pose " + placeMedian + " ms, retrait " + removeMedian + " ms");
		assertGone(helper, main, orientation, "après les mesures");
		helper.succeed();
	}
}
