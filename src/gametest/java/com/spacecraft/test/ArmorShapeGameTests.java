package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.HullSampler;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.interact.ShipPlaceContext;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Formes d'armure, lot 1 (ARMOR_SHAPES_DESIGN §8 et §9) : rotations et miroirs exacts des états réels, pose automatique dans
 * le monde et à bord, orientation imposée et pipette, marche sur des rampes, vaisseau à quille en V et vaisseau sur une
 * rampe du monde, désassemblage couché, plans et projection, pièce étanche, ancienne pente intacte, masses et composants,
 * coque échantillonnée sur les polygones exacts. Les parcours de toutes les formes ({@link #shapes()}) valent aussi pour la vitre ;
 * ce qui lui est propre (faces cachées, lumière, étanchéité) : {@link WindowShapeGameTests}.
 */
public class ArmorShapeGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;

	private static List<ArmorShapeBlock> shapes() {
		List<ArmorShapeBlock> blocks = new ArrayList<>();
		for (Block block : ModBlocks.ARMOR_SHAPES) {
			blocks.add((ArmorShapeBlock) block);
		}
		return blocks;
	}

	private static BlockState shape(ArmorMaterial material, ArmorShape shape, ShapeOrientation orientation) {
		ArmorShapeBlock block = (ArmorShapeBlock) ModBlocks.armorShape(material, shape);
		return block.oriented(block.defaultBlockState(), orientation);
	}

	private static String key(double[] p) {
		return Math.round(p[0] * 1024) + "," + Math.round(p[1] * 1024) + "," + Math.round(p[2] * 1024);
	}

	/** Géométrie exacte de l'état : ses faces (ensembles de sommets), non convexes comprises (repère du bloc). */
	private static Set<Set<Long>> vertices(BlockState state) {
		return ArmorShape.faceKeys(((ArmorShapeBlock) state.getBlock()).geometry(state), null);
	}

	/** Géométrie de l'état tournée autour du centre du bloc. */
	private static Set<Set<Long>> rotatedVertices(BlockState state, AxisRotation rotation) {
		return ArmorShape.faceKeys(((ArmorShapeBlock) state.getBlock()).geometry(state), rotation.matrix());
	}

	// --- Rotations ----------------------------------------------------------------------------------

	/**
	 * L'eau et la lave qui coulent n'emportent aucun bloc du mod : vanilla remplace sans butin un bloc dont la boîte de collision est
	 * petite, comme la pointe de coin 2×1, un tube de convoyeur ou l'ancienne porte de hangar ouverte. Pièces de rendu
	 * ({@code *_part*}, jamais posées) à part. Une source d'eau contre les trois pointes et un tube le montre.
	 */
	@GameTest(maxTicks = 60)
	public void flowingWaterDestroysNoBlock(GameTestHelper helper) {
		for (Block block : BuiltInRegistries.BLOCK) {
			var id = BuiltInRegistries.BLOCK.getKey(block);
			if (!id.getNamespace().equals(SpaceCraft.MOD_ID) || id.getPath().contains("_part")) {
				continue;
			}
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				helper.assertTrue(!state.canBeReplaced(Fluids.FLOWING_WATER) && !state.canBeReplaced(Fluids.FLOWING_LAVA), state + " emporté par un fluide");
			}
		}
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
			}
		}
		BlockPos source = new BlockPos(3, 2, 3);
		Map<BlockPos, Block> kept = Map.of(
			source.above(), ModBlocks.CONVEYOR_TUBE,
			source.north(), ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.CORNER_2X1_TIP),
			source.east(), ModBlocks.armorShape(ArmorMaterial.HEAVY, ArmorShape.CORNER_2X1_TIP),
			source.south(), ModBlocks.armorShape(ArmorMaterial.WINDOW, ArmorShape.CORNER_2X1_TIP));
		kept.forEach(helper::setBlock);
		helper.setBlock(source, Blocks.WATER);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertBlockPresent(Blocks.WATER, source.west()))
			.thenIdle(10)
			.thenExecute(() -> kept.forEach((pos, block) -> helper.assertBlockPresent(block, pos)))
			.thenSucceed();
	}

	/**
	 * Pour chaque état réel, chacune des 24 rotations (désassemblage et plans) et chaque miroir : la géométrie de l'état tourné
	 * est la géométrie tournée, le palier est gardé, l'orientation est canonique.
	 */
	@GameTest(maxTicks = 20)
	public void everyStateRotatesAndMirrorsExactly(GameTestHelper helper) {
		int checked = 0;
		for (ArmorShapeBlock block : shapes()) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				for (AxisRotation rotation : AxisRotation.ALL) {
					BlockState disassembled = ShipDisassembler.rotate(state, rotation);
					BlockState planned = BlueprintData.rotate(state, rotation);
					helper.assertTrue(disassembled != null && planned != null, state + " non tournable par " + rotation);
					Set<Set<Long>> expected = rotatedVertices(state, rotation);
					helper.assertValueEqual(vertices(disassembled), expected, state + " par " + rotation + " (désassemblage)");
					helper.assertValueEqual(vertices(planned), expected, state + " par " + rotation + " (plan)");
					helper.assertValueEqual(BuildStage.of(disassembled), BuildStage.of(state), "palier gardé");
					helper.assertValueEqual(block.canonical(disassembled), disassembled, "orientation canonique");
					checked++;
				}
				for (Rotation rotation : Rotation.values()) {
					helper.assertValueEqual(vertices(state.rotate(rotation)), rotatedVertices(state, ShapeOrientation.yaw(rotation)), state + " " + rotation);
				}
				for (Mirror mirror : Mirror.values()) {
					helper.assertValueEqual(vertices(state.mirror(mirror)), ArmorShape.faceKeys(block.geometry(state), ShapeOrientation.mirrorMatrix(mirror)),
						state + " miroir " + mirror);
				}
			}
		}
		helper.assertValueEqual(checked, ModBlocks.ARMOR_SHAPES.size() * 96 * 24, "couples (état, rotation)");
		helper.succeed();
	}

	// --- Pose ---------------------------------------------------------------------------------------

	/** Orientation de pose attendue : base contre le support, dos vers la première direction du regard d'un autre axe. */
	private static ShapeOrientation expectedPlacement(ArmorShape shape, Direction face, Vec3 look) {
		Direction base = face.getOpposite();
		Direction back = null;
		List<Direction> nearest = new ArrayList<>(List.of(Direction.values()));
		nearest.sort((a, b) -> Double.compare(look.dot(Vec3.atLowerCornerOf(b.getUnitVec3i())), look.dot(Vec3.atLowerCornerOf(a.getUnitVec3i()))));
		for (Direction direction : nearest) {
			if (direction.getAxis() != base.getAxis()) {
				back = direction;
				break;
			}
		}
		return shape.canonical(ShapeOrientation.fromBaseAndBack(base, back));
	}

	/** Regards d'essai pour une face cliquée : les 4 directions perpendiculaires, un peu inclinées vers la face. */
	private static List<Vec3> looks(Direction face) {
		List<Vec3> looks = new ArrayList<>();
		Vec3 into = Vec3.atLowerCornerOf(face.getOpposite().getUnitVec3i());
		for (Direction direction : Direction.values()) {
			if (direction.getAxis() != face.getAxis()) {
				looks.add(Vec3.atLowerCornerOf(direction.getUnitVec3i()).add(into.scale(0.4)).normalize());
			}
		}
		return looks;
	}

	private static void look(ServerPlayer player, Vec3 look) {
		float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
		float pitch = (float) Math.toDegrees(Math.asin(-look.y));
		player.setYRot(yaw);
		player.setXRot(pitch);
		player.setYHeadRot(yaw);
		player.yRotO = yaw;
		player.xRotO = pitch;
		player.yHeadRotO = yaw;
	}

	/** Règle automatique : 6 faces cliquées × 4 regards, dans le monde ({@code BlockPlaceContext}) et à bord ({@code ShipPlaceContext}). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void automaticPlacementInWorldAndOnShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 4, 5));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1));
		try {
			BlockPos support = helper.absolutePos(new BlockPos(2, 3, 2));
			int cases = 0;
			for (ArmorShapeBlock block : shapes()) {
				for (Direction face : Direction.values()) {
					for (Vec3 look : looks(face)) {
						ShapeOrientation expected = expectedPlacement(block.shape(), face, look);
						look(player, look);
						Vec3 hit = Vec3.atCenterOf(support).add(Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5));
						BlockPlaceContext world = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(block), new BlockHitResult(hit, face,
							support, false));
						BlockState placed = block.getStateForPlacement(world);
						helper.assertValueEqual(ArmorShapeBlock.orientation(placed), expected, block + " monde, face " + face + ", regard " + look);
						ShipPlaceContext onBoard = new ShipPlaceContext(ship, player, InteractionHand.MAIN_HAND, new ItemStack(block), BlockPos.ZERO, face,
							new Vec3(0.5, 0.5, 0.5).add(Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5)), look);
						helper.assertValueEqual(ArmorShapeBlock.orientation(block.getStateForPlacement(onBoard)), expected,
							block + " à bord, face " + face + ", regard " + look);
						cases++;
					}
				}
			}
			helper.assertValueEqual(cases, ModBlocks.ARMOR_SHAPES.size() * 24, "cas de pose");
			// Cas typique : pente posée sur le sol en regardant vers le nord, la rampe monte en s'éloignant (dos au nord).
			look(player, new Vec3(0, -0.5, -1).normalize());
			ArmorShapeBlock slope = (ArmorShapeBlock) ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1);
			BlockState floor = slope.getStateForPlacement(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(slope),
				new BlockHitResult(Vec3.atCenterOf(support).add(0, 0.5, 0), Direction.UP, support, false)));
			helper.assertValueEqual(ArmorShapeBlock.orientation(floor), ShapeOrientation.NORTH_UP, "pente posée au sol, regard au nord");
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Orientation imposée à l'outil : acceptée pour une forme et ramenée à sa forme canonique, refusée hors bornes ou pour un
	 * autre bloc ; appliquée à la pose. La pipette copie l'orientation d'une forme posée.
	 */
	@GameTest
	public void forcedOrientationAndPipette(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos target = base.above();
		helper.setBlock(base, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			Block slope = ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1);
			var slopeId = BuiltInRegistries.BLOCK.getKey(slope);
			// down_south est équivalent à north_up pour la pente (symétrie de 180° autour de sa normale).
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, slopeId, ConstructionSelectPayload.AUTO,
				(byte) ShapeOrientation.DOWN_SOUTH.ordinal()), "orientation refusée");
			helper.assertValueEqual(ConstructionToolItem.selection(player.getMainHandItem()).orientation().orElseThrow(), ShapeOrientation.NORTH_UP,
				"orientation canonique");
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, slopeId, ConstructionSelectPayload.AUTO,
				(byte) ShapeOrientation.UP_EAST.ordinal()), "orientation refusée");
			ShapeOrientation forced = ArmorShape.SLOPE_1X1.canonical(ShapeOrientation.UP_EAST);
			helper.assertTrue(!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, slopeId, ConstructionSelectPayload.AUTO, (byte) 24),
				"orientation hors bornes acceptée");
			helper.assertTrue(!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, slopeId, ConstructionSelectPayload.AUTO, (byte) -2),
				"orientation négative acceptée");
			helper.assertTrue(!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.PILOT_SEAT),
				ConstructionSelectPayload.AUTO, (byte) 3), "orientation de forme acceptée pour un autre bloc");
			helper.assertValueEqual(ConstructionToolItem.selection(player.getMainHandItem()).orientation().orElseThrow(), forced, "sélection inchangée");
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
			BlockPos absoluteBase = helper.absolutePos(base);
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
			helper.assertBlockPresent(slope, target);
			helper.assertValueEqual(ArmorShapeBlock.orientation(helper.getBlockState(target)), forced, "orientation imposée à la pose");
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.FRAME, "squelette");

			// Pipette sur un coin lourd posé : bloc et orientation copiés.
			BlockPos corner = new BlockPos(4, 1, 2);
			ShapeOrientation cornerOrientation = ArmorShape.CORNER.canonical(ShapeOrientation.WEST_SOUTH);
			helper.setBlock(corner, shape(ArmorMaterial.HEAVY, ArmorShape.CORNER, cornerOrientation));
			player.setShiftKeyDown(true);
			BlockPos absoluteCorner = helper.absolutePos(corner);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absoluteCorner), Direction.UP, absoluteCorner, false)));
			player.setShiftKeyDown(false);
			helper.assertValueEqual(ConstructionToolItem.selectedBlock(player.getMainHandItem()), ModBlocks.armorShape(ArmorMaterial.HEAVY, ArmorShape.CORNER),
				"bloc copié");
			helper.assertValueEqual(ConstructionToolItem.selection(player.getMainHandItem()).orientation().orElseThrow(), cornerOrientation,
				"orientation copiée");
			// Ctrl+R : retour à la pose automatique (orientation absente).
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.armorShape(
				ArmorMaterial.HEAVY, ArmorShape.CORNER)), ConstructionSelectPayload.AUTO, ConstructionSelectPayload.AUTO), "auto refusé");
			helper.assertTrue(ConstructionToolItem.selection(player.getMainHandItem()).orientation().isEmpty(), "auto");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Collision des entités ----------------------------------------------------------------------

	/**
	 * Joueur fictif déplacé vers le nord sur une rampe ; hauteur relevée contre la hauteur de repos exacte (surface la plus
	 * haute sous ses pieds, boîte de 0,6). Renvoie {écart moyen, écart max, z atteint}.
	 */
	private static double[] walk(GameTestHelper helper, double startZ, double endZ, java.util.function.DoubleUnaryOperator surface) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 1, 7));
		try {
			BlockPos origin = helper.absolutePos(BlockPos.ZERO);
			double x = origin.getX() + 3.5;
			player.setPos(x, origin.getY() + surface.applyAsDouble(startZ - 0.3) + 0.01, origin.getZ() + startZ);
			double sum = 0.0;
			double max = 0.0;
			int samples = 0;
			for (int step = 0; step < 400; step++) {
				player.move(MoverType.SELF, new Vec3(0.0, -0.3, -0.03));
				double z = player.getZ() - origin.getZ();
				if (z <= endZ) {
					break;
				}
				double rest = surface.applyAsDouble(z - 0.3);
				double deviation = player.getY() - origin.getY() - rest;
				sum += Math.abs(deviation);
				max = Math.max(max, Math.abs(deviation));
				samples++;
			}
			return new double[] {sum / Math.max(1, samples), max, player.getZ() - origin.getZ()};
		} finally {
			ConstructionTests.remove(helper, player);
		}
	}

	/** Rampe de pentes 1×1 montant vers le nord : le joueur suit la surface (marches de 1/8) sans se bloquer. */
	@GameTest(maxTicks = 20)
	public void playerWalksUpASlopeRamp(GameTestHelper helper) {
		BlockState slope = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, ShapeOrientation.NORTH_UP);
		for (int x = 2; x <= 4; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
			// Surface y = 6 − z entre z = 2 et 5 ; palier en y = 4 au nord.
			helper.setBlock(new BlockPos(x, 1, 4), slope);
			helper.setBlock(new BlockPos(x, 1, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 2, 3), slope);
			for (int y = 1; y <= 2; y++) {
				helper.setBlock(new BlockPos(x, y, 2), Blocks.STONE);
			}
			helper.setBlock(new BlockPos(x, 3, 2), slope);
			for (int y = 1; y <= 3; y++) {
				helper.setBlock(new BlockPos(x, y, 1), Blocks.STONE);
			}
		}
		double[] result = walk(helper, 6.5, 1.6, z -> Math.clamp(6.0 - z, 1.0, 4.0));
		SpaceCraft.LOGGER.info("[Formes] marche sur rampe 1×1 : écart moyen {}, max {}, z atteint {}", fmt(result[0]), fmt(result[1]), fmt(result[2]));
		helper.assertTrue(result[2] <= 1.7, "joueur bloqué sur la rampe en z = " + result[2]);
		helper.assertTrue(result[0] <= 0.07, "écart moyen à la surface : " + result[0]);
		helper.assertTrue(result[1] <= 0.13, "écart max à la surface : " + result[1]);
		helper.succeed();
	}

	/** Rampe de pentes 2×1 (base au nord, pointe au sud, même orientation) : la rampe y = 4 − z/2 se prolonge et se monte. */
	@GameTest(maxTicks = 20)
	public void playerWalksUpATwoByOneRamp(GameTestHelper helper) {
		BlockState base = shape(ArmorMaterial.HEAVY, ArmorShape.SLOPE_2X1_BASE, ShapeOrientation.NORTH_UP);
		BlockState tip = shape(ArmorMaterial.HEAVY, ArmorShape.SLOPE_2X1_TIP, ShapeOrientation.NORTH_UP);
		for (int x = 2; x <= 4; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
			helper.setBlock(new BlockPos(x, 1, 5), tip);
			helper.setBlock(new BlockPos(x, 1, 4), base);
			helper.setBlock(new BlockPos(x, 1, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 1, 2), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 2, 3), tip);
			helper.setBlock(new BlockPos(x, 2, 2), base);
			helper.setBlock(new BlockPos(x, 1, 1), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 2, 1), Blocks.STONE);
		}
		double[] result = walk(helper, 6.7, 1.6, z -> Math.clamp(4.0 - z / 2.0, 1.0, 3.0));
		SpaceCraft.LOGGER.info("[Formes] marche sur rampe 2×1 : écart moyen {}, max {}, z atteint {}", fmt(result[0]), fmt(result[1]), fmt(result[2]));
		helper.assertTrue(result[2] <= 1.7, "joueur bloqué sur la rampe 2×1 en z = " + result[2]);
		helper.assertTrue(result[0] <= 0.07, "écart moyen à la surface : " + result[0]);
		helper.assertTrue(result[1] <= 0.13, "écart max à la surface : " + result[1]);
		helper.succeed();
	}

	private static String fmt(double value) {
		return String.format(Locale.ROOT, "%.3f", value);
	}

	// --- Vaisseaux et pentes ------------------------------------------------------------------------

	/** Point le plus bas de la coque (y monde relatif au test). */
	private static double lowestSample(GameTestHelper helper, ShipEntity ship) {
		HullSamples hull = ship.getCollisionBody().hull();
		ShipTransform pose = ship.getTransform();
		BlockPos origin = helper.absolutePos(BlockPos.ZERO);
		Vector3d p = new Vector3d();
		double lowest = Double.MAX_VALUE;
		for (int i = 0; i < hull.size(); i++) {
			pose.localToWorld(hull.x(i), hull.y(i), hull.z(i), p);
			lowest = Math.min(lowest, p.y - origin.getY());
		}
		return lowest;
	}

	/** Pénétration maximale d'un échantillon de coque dans les boîtes de collision des blocs du monde. */
	private static double maxPenetration(GameTestHelper helper, ShipEntity ship) {
		HullSamples hull = ship.getCollisionBody().hull();
		ShipTransform pose = ship.getTransform();
		Vector3d p = new Vector3d();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		double deepest = 0.0;
		for (int i = 0; i < hull.size(); i++) {
			pose.localToWorld(hull.x(i), hull.y(i), hull.z(i), p);
			cursor.set(Math.floor(p.x), Math.floor(p.y), Math.floor(p.z));
			BlockBoxes boxes = BlockBoxes.of(helper.getLevel().getBlockState(cursor), cursor);
			double u = p.x - cursor.getX(), v = p.y - cursor.getY(), w = p.z - cursor.getZ();
			for (int box = 0; box < boxes.count(); box++) {
				double depth = Math.min(Math.min(Math.min(u - boxes.get(box, 0), boxes.get(box, 3) - u), Math.min(v - boxes.get(box, 1), boxes.get(box, 4) - v)),
					Math.min(w - boxes.get(box, 2), boxes.get(box, 5) - w));
				deepest = Math.max(deepest, depth);
			}
		}
		return deepest;
	}

	/**
	 * Vaisseau à quille en V (deux pentes sous deux cubes), lâché sur un sol plat avec un léger roulis : il bascule sur la face
	 * inclinée d'une pente (sa vraie surface, à 45°), s'immobilise et s'endort en moins de 5 s, échantillon le plus bas sur le
	 * sol à 0,05 près, sans pénétration au-delà de 0,05.
	 */
	@GameTest(skyAccess = true, maxTicks = 200)
	public void vKeelShipTipsOntoItsSlopeAndSleeps(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		for (int z = 2; z <= 4; z++) {
			helper.setBlock(new BlockPos(3, 5, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(new BlockPos(4, 5, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(new BlockPos(3, 4, z), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, ShapeOrientation.fromBaseAndBack(Direction.UP, Direction.EAST)));
			helper.setBlock(new BlockPos(4, 4, z), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, ShapeOrientation.fromBaseAndBack(Direction.UP, Direction.WEST)));
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 5, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(3.0)));
		long released = helper.getTick();
		double[] lowest = {Double.MAX_VALUE};
		long[] asleepAt = {-1};
		helper.onEachTick(() -> {
			lowest[0] = Math.min(lowest[0], lowestSample(helper, ship));
			if (ship.isAsleep() && asleepAt[0] < 0) {
				asleepAt[0] = helper.getTick();
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(ship.isAsleep(), "le vaisseau doit s'endormir (état " + ship.getMotionState() + ")");
			Vector3d up = ship.getTransform().rotation().transform(new Vector3d(0, 1, 0), new Vector3d());
			double tilt = Math.toDegrees(Math.acos(Math.clamp(up.y, -1.0, 1.0)));
			double bottom = lowestSample(helper, ship);
			SpaceCraft.LOGGER.info("[Formes] quille en V : endormi après {} ticks, inclinaison {}°, bas {}, plus bas atteint {}", asleepAt[0] - released,
				fmt(tilt), fmt(bottom), fmt(lowest[0]));
			helper.assertTrue(asleepAt[0] - released <= 100, "endormi après " + (asleepAt[0] - released) + " ticks (> 5 s)");
			helper.assertTrue(Math.abs(tilt - 45.0) < 6.0, "le vaisseau doit reposer sur la face inclinée (45°) : " + tilt + "°");
			helper.assertTrue(Math.abs(bottom - 1.0) < 0.05, "échantillon le plus bas attendu sur le sol (y = 1) : " + bottom);
			helper.assertTrue(lowest[0] > 1.0 - 0.05, "pénétration dans le sol : " + lowest[0]);
			ship.discard();
		});
	}

	/**
	 * Vaisseau cubique lâché sur une rampe de pentes du monde (cible en marches au lot 1) : il s'immobilise (|v| < 0,05 m/s
	 * après 3 s) sans pénétrer de plus de 0,1. Pas de glissade : il tient comme sur un escalier (documenté pour le lot 1). Zone large
	 * ({@link TopologyTests#WIDE}), sol de pierre prolongé jusqu'en z = 15 : dans la zone de 8, rien ne prouvait qu'il tenait sur la
	 * rampe, il pouvait finir contre le mur de barrières z = 8 au pied de la pente.
	 */
	@GameTest(structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 200)
	public void cubeShipRestsOnAWorldSlopeRamp(GameTestHelper helper) {
		BlockState slope = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, ShapeOrientation.NORTH_UP);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 15; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
			helper.setBlock(new BlockPos(x, 1, 5), slope);
			helper.setBlock(new BlockPos(x, 1, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 2, 4), slope);
			helper.setBlock(new BlockPos(x, 1, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 2, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 3, 3), slope);
			for (int y = 1; y <= 3; y++) {
				helper.setBlock(new BlockPos(x, y, 2), Blocks.STONE);
			}
		}
		for (BlockPos pos : BlockPos.betweenClosed(3, 7, 4, 4, 8, 5)) {
			helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 7, 4)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		double[] deepest = {0.0};
		helper.onEachTick(() -> deepest[0] = Math.max(deepest[0], maxPenetration(helper, ship)));
		helper.runAfterDelay(100, () -> {
			double speed = ship.getVelocity().length();
			SpaceCraft.LOGGER.info("[Formes] cube sur rampe du monde : vitesse {} m/s, pénétration max {}, état {}", fmt(speed), fmt(deepest[0]),
				ship.getMotionState());
			helper.assertTrue(speed < 0.05, "vitesse après 3 s : " + speed + " m/s");
			helper.assertTrue(deepest[0] <= 0.1, "pénétration : " + deepest[0]);
			ship.discard();
			helper.succeed();
		});
	}

	// --- Désassemblage couché -------------------------------------------------------------------------

	private static void tiltedDisassembly(GameTestHelper helper, Quaterniond tilt) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		Map<Block, BlockState> placed = new java.util.LinkedHashMap<>();
		ShapeOrientation[] orientations = ShapeOrientation.values();
		int index = 0;
		for (ArmorShapeBlock block : shapes()) {
			ShapeOrientation orientation = orientations[(index * 7 + 3) % orientations.length];
			BlockState state = block.oriented(block.defaultBlockState(), orientation);
			placed.put(block, state);
			// Étages de 4 × 6 : le vaisseau reste dans la zone du test quel que soit le nombre de matériaux.
			storage.setBlockState(new BlockPos(index % 4, 1 + index / 24, index / 4 % 6), state);
			index++;
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
		ship.setPose(ship.getTransform().position(), tilt);
		AxisRotation rotation = AxisRotation.nearest(tilt);
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		Map<Block, BlockState> found = new HashMap<>();
		for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-2, -2, -2)), helper.absolutePos(new BlockPos(9, 9, 9)))) {
			BlockState state = helper.getLevel().getBlockState(pos);
			if (placed.containsKey(state.getBlock())) {
				found.put(state.getBlock(), state);
			}
		}
		for (Map.Entry<Block, BlockState> entry : placed.entrySet()) {
			BlockState world = found.get(entry.getKey());
			helper.assertTrue(world != null, entry.getKey() + " absent après le désassemblage");
			helper.assertValueEqual(vertices(world), rotatedVertices(entry.getValue(), rotation), entry.getKey() + " : géométrie reposée");
		}
	}

	/** Vaisseau couché (90° autour de X) portant toutes les formes : chaque bloc reposé a la géométrie monde attendue. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void shipTiltedAroundXDisassemblesShapes(GameTestHelper helper) {
		tiltedDisassembly(helper, new Quaterniond().rotationX(Math.PI / 2.0));
		helper.succeed();
	}

	/** Même chose couché autour de Z. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void shipTiltedAroundZDisassemblesShapes(GameTestHelper helper) {
		tiltedDisassembly(helper, new Quaterniond().rotationZ(-Math.PI / 2.0));
		helper.succeed();
	}

	// --- Plans ----------------------------------------------------------------------------------------

	/**
	 * Plans : un état non canonique ({@code /setblock}) est normalisé en forme canonique et palier complet ; l'état prévu tourné
	 * correspond au bloc réel tourné par le désassemblage, quelle que soit la forme équivalente posée.
	 */
	@GameTest(maxTicks = 20)
	public void blueprintNormalizesRotatesAndMatchesShapes(GameTestHelper helper) {
		int compared = 0;
		for (ArmorShapeBlock block : shapes()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				BlockState raw = block.defaultBlockState().setValue(ArmorShapeBlock.ORIENTATION, orientation).setValue(BuildStage.PROPERTY, BuildStage.DAMAGED);
				BlockState normalized = BlueprintData.normalize(raw);
				helper.assertValueEqual(BuildStage.of(normalized), BuildStage.COMPLETE, "palier normalisé");
				helper.assertValueEqual(ArmorShapeBlock.orientation(normalized), block.shape().canonical(orientation), "orientation normalisée");
				helper.assertTrue(BlueprintData.matches(normalized, raw), block + " " + orientation + " : forme équivalente en conflit");
				for (AxisRotation rotation : AxisRotation.ALL) {
					BlockState planned = BlueprintData.rotate(normalized, rotation);
					BlockState real = ShipDisassembler.rotate(raw, rotation);
					helper.assertTrue(BlueprintData.matches(planned, real), block + " " + orientation + " par " + rotation);
					compared++;
				}
			}
			BlockState a = block.oriented(block.defaultBlockState(), ShapeOrientation.NORTH_UP);
			for (ShapeOrientation other : block.shape().canonicalOrientations()) {
				if (other != ShapeOrientation.NORTH_UP) {
					helper.assertTrue(!BlueprintData.matches(a, block.oriented(block.defaultBlockState(), other)), block + " : orientations distinctes confondues");
				}
			}
		}
		helper.assertTrue(compared > 0, "rien comparé");
		helper.succeed();
	}

	// --- Étanchéité -----------------------------------------------------------------------------------

	private static final BlockPos ROOM_MIN = new BlockPos(1, 1, 1);
	private static final BlockPos ROOM_MAX = new BlockPos(5, 5, 5);
	private static final BlockPos ROOM_CENTER = new BlockPos(3, 3, 3);

	/** Coquille d'armure dont la paroi est est faite de pentes, une face pleine vers l'intérieur (ouest). */
	private static void slopeWalledShell(GameTestHelper helper) {
		PressureTests.shell(helper, ROOM_MIN, ROOM_MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockState slope = shape(ArmorMaterial.HEAVY, ArmorShape.SLOPE_1X1, ShapeOrientation.fromBaseAndBack(Direction.DOWN, Direction.WEST));
		for (int y = ROOM_MIN.getY() + 1; y < ROOM_MAX.getY(); y++) {
			for (int z = ROOM_MIN.getZ() + 1; z < ROOM_MAX.getZ(); z++) {
				helper.setBlock(new BlockPos(ROOM_MAX.getX(), y, z), slope);
			}
		}
	}

	/** Paroi faite des faces arrière pleines de pentes : la pièce tient la pression (volume 27). */
	@GameTest(skyAccess = true)
	public void slopeBacksSealARoom(GameTestHelper helper) {
		slopeWalledShell(helper);
		Room room = PressureTests.compute(helper, ROOM_CENTER);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "paroi de pentes non étanche : " + room);
		helper.assertValueEqual(room.volume(), 27, "volume");
		helper.succeed();
	}

	/** Une pente de la paroi au palier partiel fuit ; un coin à la place d'une pente ne bouche rien. */
	@GameTest(skyAccess = true, maxTicks = 40)
	public void partialSlopeAndCornerLeak(GameTestHelper helper) {
		slopeWalledShell(helper);
		PressureTests.compute(helper, ROOM_CENTER);
		BlockPos wall = new BlockPos(ROOM_MAX.getX(), 3, 3);
		helper.setBlock(wall, helper.getBlockState(wall).setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(PressureTests.roomAt(helper, ROOM_CENTER) != null
				&& PressureTests.roomAt(helper, ROOM_CENTER).status() == RoomStatus.LEAKING, "pente partielle encore étanche"))
			.thenExecute(() -> helper.setBlock(wall, shape(ArmorMaterial.LIGHT, ArmorShape.CORNER, ShapeOrientation.NORTH_UP)))
			.thenIdle(5)
			.thenExecute(() -> helper.assertTrue(PressureTests.roomAt(helper, ROOM_CENTER) != null
				&& PressureTests.roomAt(helper, ROOM_CENTER).status() == RoomStatus.LEAKING, "un coin bouche la paroi"))
			.thenExecute(() -> helper.setBlock(wall, shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1,
				ShapeOrientation.fromBaseAndBack(Direction.DOWN, Direction.WEST))))
			.thenWaitUntil(() -> helper.assertTrue(PressureTests.roomAt(helper, ROOM_CENTER) != null
				&& PressureTests.roomAt(helper, ROOM_CENTER).status() == RoomStatus.SEALED, "pente complète pas encore étanche"))
			.thenSucceed();
	}

	// --- Ancienne pente, contenu, masses ---------------------------------------------------------------

	/**
	 * Ancienne pente : même bloc, mêmes propriétés d'escalier ; hors onglet créatif et hors palette, toujours déclarée (soudée,
	 * meulée, 1 plaque), sélectionnable à la pipette ; renommée « (ancienne) » par les langues.
	 */
	@GameTest
	public void legacySlopeIsUntouched(GameTestHelper helper) {
		Block legacy = ModBlocks.LIGHT_ARMOR_SLOPE;
		helper.assertValueEqual(BuiltInRegistries.BLOCK.getKey(legacy).getPath(), "light_armor_slope", "identifiant");
		BlockState state = legacy.defaultBlockState();
		for (String property : List.of("facing", "half", "shape", "waterlogged", "build_stage")) {
			helper.assertTrue(state.getProperties().stream().anyMatch(p -> p.getName().equals(property)), "propriété " + property + " perdue");
		}
		helper.assertTrue(!ModBlocks.ARMOR.contains(legacy), "ancienne pente dans l'onglet créatif");
		helper.assertTrue(ConstructionDefinitions.isDeclared(legacy) && ConstructionDefinitions.isLegacy(legacy), "ancienne pente non déclarée");
		helper.assertTrue(ConstructionDefinitions.declared().stream().noneMatch(entry -> entry.block() == legacy), "ancienne pente dans la palette");
		helper.assertValueEqual(ConstructionDefinitions.get(legacy).unitCount(), 1, "une plaque");
		BlockPos pos = new BlockPos(3, 1, 3);
		helper.setBlock(pos, state.setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, helper.getBlockState(pos));
			helper.assertValueEqual(ConstructionToolItem.selectedBlock(player.getMainHandItem()), legacy, "pipette sur l'ancienne pente");
			GridContext context = ConstructionTests.context(helper, pos);
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
			PlayerComponentSource source = new PlayerComponentSource(player);
			ConstructionTests.weld(context, helper.absolutePos(pos), source, 400);
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(pos)), BuildStage.COMPLETE, "ancienne pente soudée");
			helper.assertValueEqual(helper.getBlockState(pos).getValue(net.minecraft.world.level.block.StairBlock.FACING), state.getValue(
				net.minecraft.world.level.block.StairBlock.FACING), "orientation d'escalier gardée");
			ConstructionTests.grind(context, helper.absolutePos(pos), source, player, 2000);
			helper.assertBlockNotPresent(legacy, pos);
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Les 12 formes de chaque matériau sont dans l'onglet créatif (sous leur cube) et dans la palette (variantes de leur cube). */
	@GameTest(maxTicks = 20)
	public void shapesAreInTheCreativeTabAndPalette(GameTestHelper helper) {
		helper.assertValueEqual(ModBlocks.ARMOR_SHAPES.size(), ArmorShape.values().length * ArmorMaterial.values().length, "formes enregistrées");
		for (Block block : ModBlocks.ARMOR_SHAPES) {
			ArmorShapeBlock shape = (ArmorShapeBlock) block;
			helper.assertTrue(ModBlocks.ARMOR.contains(block), block + " absent de l'onglet");
			helper.assertTrue(ConstructionDefinitions.declared().stream().anyMatch(entry -> entry.block() == block), block + " absent de la palette");
			helper.assertValueEqual(ConstructionDefinitions.leader(block), ModBlocks.armorBlock(shape.material()), block + " : tête de groupe");
			helper.assertValueEqual(block.getStateDefinition().getPossibleStates().size(), 96, block + " : états");
		}
		helper.assertValueEqual(ConstructionDefinitions.variants(ModBlocks.LIGHT_ARMOR_BLOCK).size(), ArmorShape.values().length, "formes légères");
		helper.assertValueEqual(ConstructionDefinitions.variants(ModBlocks.HEAVY_ARMOR_BLOCK).size(), ArmorShape.values().length, "formes lourdes");
		helper.assertValueEqual(ConstructionDefinitions.variants(ModBlocks.WINDOW_BLOCK).size(), ArmorShape.values().length, "formes en vitre");
		long armorLeaders = ConstructionDefinitions.declared().stream()
			.filter(entry -> entry.category() == ConstructionDefinitions.Category.ARMOR && entry.isLeader()).count();
		helper.assertTrue(armorLeaders <= 9, "la catégorie armure doit tenir sur une ligne repliée : " + armorLeaders);
		helper.succeed();
	}

	/**
	 * Masses et composants du tableau du § 4 (recopiés ici, indépendants des formules : légère, lourde, vitre) : masse du vaisseau =
	 * somme de la table ; un bloc complet meulé rend exactement ses composants.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void massAndComponentsFollowTheTable(GameTestHelper helper) {
		Map<ArmorShape, double[]> masses = Map.ofEntries(Map.entry(ArmorShape.SLOPE_1X1, new double[] {260, 1720, 210}),
			Map.entry(ArmorShape.CORNER, new double[] {80, 530, 60}), Map.entry(ArmorShape.INV_CORNER, new double[] {420, 2770, 340}),
			Map.entry(ArmorShape.HALF_BLOCK, new double[] {250, 1650, 200}), Map.entry(ArmorShape.SLOPE_2X1_BASE, new double[] {380, 2510, 300}),
			Map.entry(ArmorShape.SLOPE_2X1_TIP, new double[] {140, 920, 110}),
			// Lot 2 (tableau du § 4).
			Map.entry(ArmorShape.CORNER_2X1_BASE, new double[] {150, 960, 120}), Map.entry(ArmorShape.CORNER_2X1_TIP, new double[] {20, 140, 20}),
			Map.entry(ArmorShape.INV_CORNER_2X1_BASE, new double[] {480, 3160, 380}),
			Map.entry(ArmorShape.INV_CORNER_2X1_TIP, new double[] {350, 2340, 280}),
			Map.entry(ArmorShape.SLOPED_CORNER, new double[] {170, 1100, 130}), Map.entry(ArmorShape.INV_SLOPED_CORNER, new double[] {330, 2200, 270}));
		Map<ArmorShape, int[][]> components = Map.ofEntries(Map.entry(ArmorShape.SLOPE_1X1, new int[][] {{1}, {2, 1, 1}}),
			Map.entry(ArmorShape.CORNER, new int[][] {{1}, {1, 1, 0}}), Map.entry(ArmorShape.INV_CORNER, new int[][] {{2}, {3, 2, 2}}),
			Map.entry(ArmorShape.HALF_BLOCK, new int[][] {{1}, {2, 1, 1}}), Map.entry(ArmorShape.SLOPE_2X1_BASE, new int[][] {{2}, {3, 2, 2}}),
			Map.entry(ArmorShape.SLOPE_2X1_TIP, new int[][] {{1}, {1, 1, 1}}),
			Map.entry(ArmorShape.CORNER_2X1_BASE, new int[][] {{1}, {1, 1, 1}}), Map.entry(ArmorShape.CORNER_2X1_TIP, new int[][] {{1}, {1, 1, 0}}),
			Map.entry(ArmorShape.INV_CORNER_2X1_BASE, new int[][] {{2}, {4, 2, 2}}), Map.entry(ArmorShape.INV_CORNER_2X1_TIP, new int[][] {{1}, {3, 1, 1}}),
			// Coin incliné et noue légers : 1 plaque, comme l'ancienne pente (conversion sans toucher aux entrées de construction).
			Map.entry(ArmorShape.SLOPED_CORNER, new int[][] {{1}, {1, 1, 1}}), Map.entry(ArmorShape.INV_SLOPED_CORNER, new int[][] {{1}, {3, 1, 1}}));
		// Vitre : une poutrelle, puis ces verres pare-balles.
		Map<ArmorShape, Integer> glass = Map.ofEntries(Map.entry(ArmorShape.SLOPE_1X1, 1), Map.entry(ArmorShape.CORNER, 1), Map.entry(ArmorShape.INV_CORNER, 2),
			Map.entry(ArmorShape.HALF_BLOCK, 1), Map.entry(ArmorShape.SLOPE_2X1_BASE, 2), Map.entry(ArmorShape.SLOPE_2X1_TIP, 1),
			Map.entry(ArmorShape.CORNER_2X1_BASE, 1), Map.entry(ArmorShape.CORNER_2X1_TIP, 1), Map.entry(ArmorShape.INV_CORNER_2X1_BASE, 2),
			Map.entry(ArmorShape.INV_CORNER_2X1_TIP, 1), Map.entry(ArmorShape.SLOPED_CORNER, 1), Map.entry(ArmorShape.INV_SLOPED_CORNER, 1));
		Map<ArmorShape, float[]> seconds = Map.ofEntries(Map.entry(ArmorShape.SLOPE_1X1, new float[] {1, 3, 1.5F}),
			Map.entry(ArmorShape.CORNER, new float[] {1, 3, 1.5F}),
			Map.entry(ArmorShape.INV_CORNER, new float[] {1.5F, 5, 2.5F}), Map.entry(ArmorShape.HALF_BLOCK, new float[] {1, 3, 1.5F}),
			Map.entry(ArmorShape.SLOPE_2X1_BASE, new float[] {1.5F, 4.5F, 2.5F}), Map.entry(ArmorShape.SLOPE_2X1_TIP, new float[] {1, 3, 1.5F}),
			Map.entry(ArmorShape.CORNER_2X1_BASE, new float[] {1, 3, 1.5F}), Map.entry(ArmorShape.CORNER_2X1_TIP, new float[] {1, 3, 1.5F}),
			Map.entry(ArmorShape.INV_CORNER_2X1_BASE, new float[] {2, 6, 3}), Map.entry(ArmorShape.INV_CORNER_2X1_TIP, new float[] {1.5F, 4.5F, 2}),
			Map.entry(ArmorShape.SLOPED_CORNER, new float[] {1, 3, 1.5F}), Map.entry(ArmorShape.INV_SLOPED_CORNER, new float[] {1.5F, 4, 2}));
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(5, 0, 5), TopologyTests.armor());
		double expected = 36 * 500.0;
		int index = 0;
		for (ArmorMaterial material : ArmorMaterial.values()) {
			int m = material.ordinal();
			for (ArmorShape shape : ArmorShape.values()) {
				Block block = ModBlocks.armorShape(material, shape);
				storage.setBlockState(new BlockPos(index % 6, 1, index / 6), block.defaultBlockState());
				expected += masses.get(shape)[m];
				index++;
				ConstructionDefinition def = ConstructionDefinitions.get(block);
				helper.assertValueEqual(def.buildSeconds(), seconds.get(shape)[m], block + " : temps de soudure");
				if (material == ArmorMaterial.WINDOW) {
					helper.assertValueEqual(def.totalOf(ModItems.GIRDER), 1, block + " : poutrelle");
					helper.assertValueEqual(def.totalOf(ModItems.BULLETPROOF_GLASS), glass.get(shape), block + " : verres pare-balles");
					helper.assertValueEqual(def.unitCount(), 1 + glass.get(shape), block + " : rien d'autre");
					continue;
				}
				int[] counts = components.get(shape)[m];
				helper.assertValueEqual(def.totalOf(ModItems.STEEL_PLATE), material == ArmorMaterial.LIGHT ? counts[0] : counts[0] + counts[2],
					block + " : plaques");
				helper.assertValueEqual(def.totalOf(ModItems.METAL_GRID), material == ArmorMaterial.LIGHT ? 0 : counts[1], block + " : grilles");
			}
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 1));
		helper.assertTrue(Math.abs(ship.getMass() - expected) < 1.0e-6, "masse du vaisseau " + ship.getMass() + " ≠ " + expected);
		ship.discard();

		// Meulage d'un coin inversé lourd complet : 5 plaques et 2 grilles rendues.
		BlockPos pos = new BlockPos(3, 1, 3);
		helper.setBlock(pos, ModBlocks.armorShape(ArmorMaterial.HEAVY, ArmorShape.INV_CORNER));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			ConstructionTests.grind(ConstructionTests.context(helper, pos), helper.absolutePos(pos), new PlayerComponentSource(player), player, 5000);
			helper.assertBlockNotPresent(ModBlocks.armorShape(ArmorMaterial.HEAVY, ArmorShape.INV_CORNER), pos);
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 5, "plaques rendues");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.METAL_GRID), 2, "grilles rendues");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Coque ------------------------------------------------------------------------------------------

	/** Clés des échantillons de coque d'un stockage, en coordonnées locales arrondies au 1/64. */
	private static List<double[]> samples(ShipBlockStorage storage) {
		HullSamples hull = HullSampler.sample(storage);
		List<double[]> points = new ArrayList<>();
		for (int i = 0; i < hull.size(); i++) {
			points.add(new double[] {hull.x(i), hull.y(i), hull.z(i)});
		}
		return points;
	}

	/**
	 * Coque des formes (HullSamplerShapesTest du plan, en GameTest : les blocs du mod ne s'enregistrent pas en JUnit) :
	 * échantillons sur les polygones exacts ; deux pentes côte à côte n'échantillonnent pas leur triangle commun ; le dos d'une
	 * pente contre un cube : aucune des deux faces n'est échantillonnée ; un cube seul garde ses 26 échantillons.
	 */
	@GameTest(maxTicks = 20)
	public void hullSamplesExactPolygons(GameTestHelper helper) {
		BlockState slope = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, ShapeOrientation.NORTH_UP);
		// Pente seule : chaque échantillon est sur une face exacte (pas sur les marches de voxels).
		ShipBlockStorage single = new ShipBlockStorage();
		single.setBlockState(BlockPos.ZERO, slope);
		ShapeGeometry geometry = ((ArmorShapeBlock) slope.getBlock()).geometry(slope);
		for (double[] p : samples(single)) {
			boolean onFace = false;
			for (ShapeGeometry.Face face : geometry.faces()) {
				double[] n = face.normal();
				double[] q = face.vertices()[0];
				onFace |= Math.abs(n[0] * (p[0] - q[0]) + n[1] * (p[1] - q[1]) + n[2] * (p[2] - q[2])) < 1.0 / 64;
			}
			helper.assertTrue(onFace && geometry.contains(p[0], p[1], p[2], 1.0 / 64), "échantillon hors des faces exactes : " + key(p));
		}
		// Deux pentes côte à côte (x = 0 et 1) : rien à l'intérieur du triangle commun (plan x = 1).
		ShipBlockStorage pair = new ShipBlockStorage();
		pair.setBlockState(BlockPos.ZERO, slope);
		pair.setBlockState(new BlockPos(1, 0, 0), slope);
		for (double[] p : samples(pair)) {
			boolean insideSharedTriangle = Math.abs(p[0] - 1.0) < 1.0e-9 && p[1] > 1.0e-6 && p[2] > 1.0e-6 && p[1] + p[2] < 1.0 - 1.0e-6;
			helper.assertTrue(!insideSharedTriangle, "triangle commun échantillonné en " + key(p));
		}
		// Dos (nord) de la pente contre un cube : aucun échantillon à l'intérieur du carré commun (plan z = 0).
		ShipBlockStorage back = new ShipBlockStorage();
		back.setBlockState(BlockPos.ZERO, slope);
		back.setBlockState(new BlockPos(0, 0, -1), TopologyTests.armor());
		for (double[] p : samples(back)) {
			boolean insideSharedSquare = Math.abs(p[2]) < 1.0e-9 && p[0] > 1.0e-6 && p[0] < 1.0 - 1.0e-6 && p[1] > 1.0e-6 && p[1] < 1.0 - 1.0e-6;
			helper.assertTrue(!insideSharedSquare, "face commune pente/cube échantillonnée en " + key(p));
		}
		// Cube seul : inchangé (3 × 3 points par face, 26 points distincts).
		ShipBlockStorage cube = new ShipBlockStorage();
		cube.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		helper.assertValueEqual(samples(cube).size(), 26, "échantillons d'un cube");
		SpaceCraft.LOGGER.info("[Formes] échantillons : pente seule {}, deux pentes {}, pente + cube {}, cube {}", samples(single).size(),
			samples(pair).size(), samples(back).size(), samples(cube).size());

		// Toit 10 × 10 de pentes sur un plancher de cubes, contre un toit plat (deux couches de cubes) : échantillons et mise à jour.
		ShipBlockStorage roof = new ShipBlockStorage();
		ShipBlockStorage flat = new ShipBlockStorage();
		for (int x = 0; x < 10; x++) {
			for (int z = 0; z < 10; z++) {
				roof.setBlockState(new BlockPos(x, 0, z), TopologyTests.armor());
				roof.setBlockState(new BlockPos(x, 1, z), slope);
				flat.setBlockState(new BlockPos(x, 0, z), TopologyTests.armor());
				flat.setBlockState(new BlockPos(x, 1, z), TopologyTests.armor());
			}
		}
		int roofSamples = samples(roof).size();
		int flatSamples = samples(flat).size();
		com.spacecraft.ship.collision.ShipHull hull = new com.spacecraft.ship.collision.ShipHull(roof);
		hull.samples();
		java.util.Random random = new java.util.Random(7L);
		long start = System.nanoTime();
		int updates = 400;
		for (int i = 0; i < updates; i++) {
			BlockPos pos = new BlockPos(random.nextInt(10), 1, random.nextInt(10));
			roof.setBlockState(pos, roof.getBlockState(pos).is(slope.getBlock()) ? TopologyTests.armor() : slope);
			hull.samples();
		}
		double perUpdate = (System.nanoTime() - start) / 1.0e6 / updates;
		double roofArea = exposedArea(roof);
		double flatArea = exposedArea(flat);
		double density = (roofSamples / roofArea) / (flatSamples / flatArea);
		SpaceCraft.LOGGER.info("[Formes] toit 10 × 10 en dents de scie : {} échantillons (toit plat {}, rapport {}) pour une surface {} fois plus grande ;"
			+ " densité {} fois celle du toit plat ; mise à jour de la coque {} ms par bloc", roofSamples, flatSamples,
			fmt(roofSamples / (double) flatSamples), fmt(roofArea / flatArea), fmt(density), fmt(perUpdate));
		// Échantillons par unité de surface exposée : une forme n'en met pas plus qu'un cube (le surcroît vient de la surface).
		helper.assertTrue(density <= 1.3, "toit de pentes : densité d'échantillons " + density + " fois celle du toit plat");
		helper.assertTrue(perUpdate <= 0.2 * 3, "mise à jour de la coque : " + perUpdate + " ms par bloc");
		helper.succeed();
	}

	/**
	 * Surface exposée d'un stockage selon les règles de la coque : faces exactes des formes sauf celles que le voisin recouvre,
	 * faces de cubes sauf contre un cube plein ou la face pleine d'une forme.
	 */
	private static double exposedArea(ShipBlockStorage storage) {
		double[] area = {0.0};
		storage.forEachBlock((x, y, z, state) -> {
			if (state.isAir()) {
				return;
			}
			if (state.getBlock() instanceof ArmorShapeBlock block) {
				for (ShapeGeometry.Face face : block.geometry(state).faces()) {
					Direction side = face.boundary();
					if (side != null) {
						BlockState neighbor = storage.getBlockState(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ());
						int mine = com.spacecraft.content.block.armor.shape.ShapeProfiles.profile(block.shape(), ArmorShapeBlock.orientation(state), side);
						if (!neighbor.isAir() && (BlockBoxes.of(neighbor, BlockPos.ZERO).isFull()
							|| com.spacecraft.content.block.armor.shape.ShapeProfiles.covers(ArmorShapeBlock.profile(neighbor, side.getOpposite()), mine))) {
							continue;
						}
					}
					area[0] += face.area();
				}
				return;
			}
			for (Direction side : Direction.values()) {
				BlockState neighbor = storage.getBlockState(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ());
				boolean covered = !neighbor.isAir() && (BlockBoxes.of(neighbor, BlockPos.ZERO).isFull()
					|| ArmorShapeBlock.profile(neighbor, side.getOpposite()) == com.spacecraft.content.block.armor.shape.ShapeProfiles.FULL);
				area[0] += covered ? 0.0 : 1.0;
			}
		});
		return area[0];
	}

	/**
	 * Projection d'un plan contenant une forme par un projecteur tourné vers l'est (plan pris vers le nord) : la case projetée
	 * attend la forme tournée ; soudée à la soudeuse depuis la projection, le bloc réel a exactement la géométrie tournée.
	 */
	@GameTest(maxTicks = 200)
	public void rotatedProjectionIsWeldedAsTheRotatedShape(GameTestHelper helper) {
		ShapeOrientation local = ArmorShape.SLOPE_2X1_BASE.canonical(ShapeOrientation.SOUTH_WEST);
		BlockState planned = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_2X1_BASE, local);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), planned);
		BlueprintData plan = BlueprintData.capture(java.util.UUID.randomUUID(), "Formes", java.util.UUID.randomUUID(), "Testeur", System.currentTimeMillis(),
			storage, state -> state.is(ModBlocks.PROJECTOR));
		BlockPos pos = new BlockPos(3, 1, 3);
		helper.setBlock(pos.north(), ModBlocks.BATTERY);
		com.spacecraft.content.blockentity.BatteryBlockEntity battery = helper.getBlockEntity(pos.north(),
			com.spacecraft.content.blockentity.BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.EAST));
		com.spacecraft.blueprint.ProjectorBlockEntity projector = helper.getBlockEntity(pos, com.spacecraft.blueprint.ProjectorBlockEntity.class);
		projector.setPlan(plan);
		AxisRotation yaw = ShapeOrientation.yaw(Rotation.CLOCKWISE_90);
		BlockState expected = BlueprintData.rotate(BlueprintData.normalize(planned), yaw);
		BlockPos cell = pos.offset(yaw.apply(1, 0, 0));
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			GridContext context = ConstructionTests.context(helper, cell);
			com.spacecraft.blueprint.ProjectionService.Buildable buildable = com.spacecraft.blueprint.ProjectionService.buildableAt(context,
				helper.absolutePos(cell));
			helper.assertTrue(buildable != null, "case projetée posable");
			helper.assertTrue(BlueprintData.matches(expected, buildable.state()), "état projeté " + buildable.state() + " ≠ " + expected);
			helper.assertValueEqual(vertices(buildable.state()), rotatedVertices(planned, yaw), "géométrie projetée tournée");
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(6, 1, 6));
			try {
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				BlockPos absolute = helper.absolutePos(cell);
				for (int tick = 0; tick < 120 && !(helper.getBlockState(cell).is(planned.getBlock()) && BuildStage.isComplete(helper.getBlockState(cell)));
					tick++) {
					com.spacecraft.content.item.ToolTargets.set(player, new com.spacecraft.content.item.ToolTarget.World(absolute, Direction.UP,
						Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0)));
					ItemStack stack = player.getMainHandItem();
					stack.getItem().onUseTick(player.level(), player, stack, com.spacecraft.content.item.HandToolItem.USE_DURATION - tick);
				}
				BlockState real = helper.getBlockState(cell);
				helper.assertTrue(real.getBlock() == planned.getBlock(), "forme non posée depuis la projection : " + real);
				helper.assertValueEqual(BuildStage.of(real), BuildStage.COMPLETE, "soudée jusqu'au bout");
				helper.assertValueEqual(vertices(real), rotatedVertices(planned, yaw), "géométrie réelle tournée");
				helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 0, "deux plaques prises");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	// --- Conversion des anciennes pentes (lot 2) -------------------------------------------------------

	/** Accord (sur 512 cellules de 1/8) entre la forme de collision d'un état et la géométrie exacte d'une forme orientée. */
	private static int agreement(BlockState stairs, ShapeGeometry geometry) {
		List<net.minecraft.world.phys.AABB> boxes = stairs.setValue(BuildStage.PROPERTY, BuildStage.COMPLETE)
			.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs();
		int score = 0;
		for (int x = 0; x < 8; x++) {
			for (int y = 0; y < 8; y++) {
				for (int z = 0; z < 8; z++) {
					double cx = (x + 0.5) / 8, cy = (y + 0.5) / 8, cz = (z + 0.5) / 8;
					boolean in = boxes.stream().anyMatch(box -> box.contains(cx, cy, cz));
					score += in == geometry.contains(cx, cy, cz, 1.0e-9) ? 1 : 0;
				}
			}
		}
		return score;
	}

	private static BlockState legacy(Direction facing, net.minecraft.world.level.block.state.properties.Half half,
		net.minecraft.world.level.block.state.properties.StairsShape shape) {
		return ModBlocks.LIGHT_ARMOR_SLOPE.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, facing)
			.setValue(net.minecraft.world.level.block.StairBlock.HALF, half).setValue(net.minecraft.world.level.block.StairBlock.SHAPE, shape);
	}

	/**
	 * Conversion des anciennes pentes du monde (40 : 4 orientations × 2 moitiés × 5 formes d'escalier) : le comptage ne modifie
	 * rien et compte par nature ; la conversion donne pente / coin incliné / noue légers, l'escalier droit avec la base contre sa
	 * moitié pleine et le dos vers son orientation, la forme qui épouse le mieux l'escalier dans tous les cas, palier et entrée de
	 * construction gardés. La commande de comptage répond.
	 */
	@GameTest(maxTicks = 20)
	public void legacySlopesConvertInTheWorld(GameTestHelper helper) {
		net.minecraft.world.level.block.state.properties.StairsShape[] shapes = net.minecraft.world.level.block.state.properties.StairsShape.values();
		Map<BlockPos, BlockState> placed = new java.util.LinkedHashMap<>();
		// En damier (aucun escalier voisin à l'horizontale : la forme d'escalier ne se recalcule pas), trois couches.
		int index = 0;
		for (Direction facing : Direction.Plane.HORIZONTAL) {
			for (net.minecraft.world.level.block.state.properties.Half half : net.minecraft.world.level.block.state.properties.Half.values()) {
				for (net.minecraft.world.level.block.state.properties.StairsShape stairs : shapes) {
					int within = index % 16;
					BlockPos pos = new BlockPos((within % 4) * 2, 1 + (index / 16) * 2, (within / 4) * 2);
					BlockState state = legacy(facing, half, stairs);
					if (index == 0) {
						state = state.setValue(BuildStage.PROPERTY, BuildStage.FRAME);
					}
					helper.setBlock(pos, state);
					index++;
				}
			}
		}
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			if (helper.getBlockState(pos).is(ModBlocks.LIGHT_ARMOR_SLOPE)) {
				placed.put(pos.immutable(), helper.getBlockState(pos));
			}
		}
		helper.assertValueEqual(placed.size(), 40, "anciennes pentes posées");
		BlockPos frame = new BlockPos(0, 1, 0);
		ConstructionTests.context(helper, frame).setConstructionState(helper.absolutePos(frame), new com.spacecraft.grid.construction.ConstructionState(1, 60.0F));
		BlockPos center = helper.absolutePos(new BlockPos(3, 1, 3));
		com.spacecraft.content.block.armor.LegacySlopeConversion.Report count = com.spacecraft.content.block.armor.LegacySlopeConversion.world(helper.getLevel(),
			center, 4, false);
		helper.assertValueEqual(count.total(), 40, "anciennes pentes comptées : " + count);
		helper.assertValueEqual(count.straight(), 8, "droites");
		helper.assertValueEqual(count.outer(), 16, "angles extérieurs");
		helper.assertValueEqual(count.inner(), 16, "angles intérieurs");
		helper.assertValueEqual(count.entries(), 1, "entrées de construction");
		for (Map.Entry<BlockPos, BlockState> entry : placed.entrySet()) {
			helper.assertValueEqual(helper.getBlockState(entry.getKey()), entry.getValue(), "le comptage a modifié " + entry.getKey());
		}
		net.minecraft.commands.CommandSourceStack source = helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel())
			.withPosition(Vec3.atCenterOf(center)).withSuppressedOutput();
		helper.getLevel().getServer().getCommands().performPrefixedCommand(source, "spacecraft armor legacy count 4");

		com.spacecraft.content.block.armor.LegacySlopeConversion.Report done = com.spacecraft.content.block.armor.LegacySlopeConversion.world(helper.getLevel(),
			center, 4, true);
		helper.assertValueEqual(done.total(), 40, "anciennes pentes converties : " + done);
		// Point 11 : les correspondances gardent les faces étanches pleines (seule la découpe des flancs change, de la marche au triangle).
		helper.assertValueEqual(done.airtightChanged(), 0, "faces étanches pleines changées");
		for (Map.Entry<BlockPos, BlockState> entry : placed.entrySet()) {
			BlockState old = entry.getValue();
			BlockState now = helper.getBlockState(entry.getKey());
			helper.assertTrue(now.getBlock() instanceof ArmorShapeBlock, entry.getKey() + " non converti : " + now);
			ArmorShapeBlock block = (ArmorShapeBlock) now.getBlock();
			helper.assertValueEqual(block.material(), ArmorMaterial.LIGHT, "matériau");
			helper.assertValueEqual(BuildStage.of(now), BuildStage.of(old), "palier gardé");
			helper.assertValueEqual(block.shape(), com.spacecraft.content.block.armor.LegacySlopeConversion.target(
				com.spacecraft.content.block.armor.LegacySlopeConversion.kind(old)), "forme cible");
			int score = agreement(old, block.geometry(now));
			for (ShapeOrientation other : block.shape().canonicalOrientations()) {
				helper.assertTrue(agreement(old, block.shape().geometry(other)) <= score, old + " : orientation " + other + " épouse mieux l'escalier");
			}
			// Au mieux 416 cellules sur 512 (escalier droit / pente) et 396 (angle extérieur / coin incliné) : formes différentes par nature.
			helper.assertTrue(score >= 384, old + " : accord " + score + " / 512");
			if (old.getValue(net.minecraft.world.level.block.StairBlock.SHAPE) == net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT) {
				Direction base = old.getValue(net.minecraft.world.level.block.StairBlock.HALF) == net.minecraft.world.level.block.state.properties.Half.BOTTOM
					? Direction.DOWN : Direction.UP;
				helper.assertValueEqual(ArmorShapeBlock.orientation(now), ArmorShape.SLOPE_1X1.canonical(ShapeOrientation.fromBaseAndBack(base,
					old.getValue(net.minecraft.world.level.block.StairBlock.FACING))), old + " : orientation de la pente");
			}
		}
		helper.assertValueEqual(ConstructionTests.read(helper, frame), new com.spacecraft.grid.construction.ConstructionState(1, 60.0F),
			"entrée de construction gardée");
		helper.succeed();
	}

	/**
	 * Conversion à bord : les anciennes pentes d'un vaisseau deviennent des formes (par le stockage : masse incrémentale, coque,
	 * maillage), palier et entrée gardés ; la masse suit (300 kg l'ancienne pente, 260 / 170 / 330 les nouvelles).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void legacySlopesConvertOnAShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), legacy(Direction.NORTH, net.minecraft.world.level.block.state.properties.Half.BOTTOM,
			net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT).setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		storage.setBlockState(new BlockPos(1, 1, 0), legacy(Direction.EAST, net.minecraft.world.level.block.state.properties.Half.BOTTOM,
			net.minecraft.world.level.block.state.properties.StairsShape.OUTER_LEFT));
		storage.setBlockState(new BlockPos(2, 1, 0), legacy(Direction.SOUTH, net.minecraft.world.level.block.state.properties.Half.TOP,
			net.minecraft.world.level.block.state.properties.StairsShape.INNER_RIGHT));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
		ship.setConstructionState(new BlockPos(0, 1, 0), new com.spacecraft.grid.construction.ConstructionState(1, 70.0F));
		double before = ship.getMass();
		com.spacecraft.content.block.armor.LegacySlopeConversion.Report report = com.spacecraft.content.block.armor.LegacySlopeConversion.ship(ship, true);
		helper.assertValueEqual(report.total(), 3, "converties : " + report);
		helper.assertValueEqual(report.ships(), 1, "vaisseau");
		BlockState slope = ship.getBlockState(new BlockPos(0, 1, 0));
		helper.assertTrue(slope.getBlock() == ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1), "pente : " + slope);
		helper.assertValueEqual(ArmorShapeBlock.orientation(slope), ShapeOrientation.NORTH_UP, "pente vers le nord, base en bas");
		helper.assertValueEqual(BuildStage.of(slope), BuildStage.PARTIAL, "palier gardé");
		helper.assertValueEqual(ship.getStorage().getConstructionState(new BlockPos(0, 1, 0)), new com.spacecraft.grid.construction.ConstructionState(1, 70.0F),
			"entrée gardée");
		helper.assertTrue(ship.getBlockState(new BlockPos(1, 1, 0)).getBlock() == ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.SLOPED_CORNER),
			"coin incliné");
		helper.assertTrue(ship.getBlockState(new BlockPos(2, 1, 0)).getBlock() == ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.INV_SLOPED_CORNER),
			"noue");
		double expected = before - 3 * 300.0 + 260.0 + 170.0 + 330.0;
		helper.assertTrue(Math.abs(ship.getMass() - expected) < 1.0e-6, "masse " + ship.getMass() + " ≠ " + expected);
		helper.assertValueEqual(com.spacecraft.content.block.armor.LegacySlopeConversion.ship(ship, false).total(), 0, "plus d'anciennes pentes");
		ship.discard();
		helper.succeed();
	}

	// --- Corrections après revue ----------------------------------------------------------------------

	private static void placeRaw(GameTestHelper helper, BlockPos relative, BlockState state) {
		// Sans mise à jour de forme : les escaliers gardent la forme choisie, même incohérente avec leurs voisins.
		helper.getLevel().setBlock(helper.absolutePos(relative), state, net.minecraft.world.level.block.Block.UPDATE_CLIENTS
			| net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
	}

	/**
	 * Point 1 : la conversion relève tout avant d'écrire, sans mise à jour de forme des voisins. Toit en L et rangée d'anciennes
	 * pentes adjacentes aux formes d'escalier incohérentes avec leurs voisins (qu'un recalcul vanilla changerait), plus une
	 * ancienne pente juste hors du rayon : chaque bloc converti a la forme cible de son état d'origine, la pente hors rayon est
	 * intacte, et le comptage annonçait exactement ce qui a été converti.
	 */
	@GameTest(maxTicks = 20)
	public void legacyConversionKeepsNeighbourShapes(GameTestHelper helper) {
		net.minecraft.world.level.block.state.properties.Half bottom = net.minecraft.world.level.block.state.properties.Half.BOTTOM;
		net.minecraft.world.level.block.state.properties.StairsShape straight = net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT;
		net.minecraft.world.level.block.state.properties.StairsShape outerLeft = net.minecraft.world.level.block.state.properties.StairsShape.OUTER_LEFT;
		net.minecraft.world.level.block.state.properties.StairsShape outerRight = net.minecraft.world.level.block.state.properties.StairsShape.OUTER_RIGHT;
		net.minecraft.world.level.block.state.properties.StairsShape innerRight = net.minecraft.world.level.block.state.properties.StairsShape.INNER_RIGHT;
		Map<BlockPos, BlockState> placed = new java.util.LinkedHashMap<>();
		// Toit en L : rangée vers le nord (z = 1) et rangée vers l'ouest (x = 1), angle extérieur au coin.
		placed.put(new BlockPos(1, 1, 1), legacy(Direction.NORTH, bottom, outerLeft));
		for (int x = 2; x <= 4; x++) {
			placed.put(new BlockPos(x, 1, 1), legacy(Direction.NORTH, bottom, straight));
		}
		for (int z = 2; z <= 4; z++) {
			placed.put(new BlockPos(1, 1, z), legacy(Direction.WEST, bottom, straight));
		}
		// Rangée contiguë vers le nord aux formes incohérentes (vanilla les remettrait droites).
		net.minecraft.world.level.block.state.properties.StairsShape[] row = {straight, outerLeft, innerRight, straight, outerRight};
		for (int i = 0; i < row.length; i++) {
			placed.put(new BlockPos(2 + i, 1, 6), legacy(Direction.NORTH, bottom, row[i]));
		}
		for (Map.Entry<BlockPos, BlockState> entry : placed.entrySet()) {
			placeRaw(helper, entry.getKey(), entry.getValue());
		}
		// Juste hors du rayon (centre (3, 1, 3), rayon 3 : x ≤ 6), collée à la rangée.
		BlockPos outside = new BlockPos(7, 1, 6);
		BlockState outsideState = legacy(Direction.NORTH, bottom, outerLeft);
		placeRaw(helper, outside, outsideState);
		for (Map.Entry<BlockPos, BlockState> entry : placed.entrySet()) {
			helper.assertValueEqual(helper.getBlockState(entry.getKey()), entry.getValue(), "pose sans recalcul en " + entry.getKey());
		}
		BlockPos center = helper.absolutePos(new BlockPos(3, 1, 3));
		var counted = com.spacecraft.content.block.armor.LegacySlopeConversion.world(helper.getLevel(), center, 3, false);
		var done = com.spacecraft.content.block.armor.LegacySlopeConversion.world(helper.getLevel(), center, 3, true);
		helper.assertValueEqual(done, counted, "comptage et conversion");
		helper.assertValueEqual(done.total(), placed.size(), "converties");
		for (Map.Entry<BlockPos, BlockState> entry : placed.entrySet()) {
			BlockState old = entry.getValue();
			BlockState now = helper.getBlockState(entry.getKey());
			helper.assertTrue(now.getBlock() instanceof ArmorShapeBlock, entry.getKey() + " non converti : " + now);
			ArmorShape expected = com.spacecraft.content.block.armor.LegacySlopeConversion.target(com.spacecraft.content.block.armor.LegacySlopeConversion.kind(old));
			helper.assertValueEqual(((ArmorShapeBlock) now.getBlock()).shape(), expected, entry.getKey() + " (" + old + ") : forme cible");
			helper.assertValueEqual(now, com.spacecraft.content.block.armor.LegacySlopeConversion.convert(old), entry.getKey() + " : état converti");
		}
		helper.assertValueEqual(helper.getBlockState(outside), outsideState, "ancienne pente hors du rayon modifiée");
		helper.succeed();
	}

	/**
	 * Point 2 : rien n'est converti sans confirmation. Sans entité ni centre explicite, la commande refuse ; l'aperçu donne un
	 * jeton lié à la source, au centre et au rayon ; un mauvais jeton, un autre rayon ou un autre centre sont refusés ; le bon
	 * jeton convertit une fois, puis ne sert plus. Même chose pour un vaisseau.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void legacyCommandsNeedConfirmation(GameTestHelper helper) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
		BlockPos slope = new BlockPos(3, 1, 3);
		placeRaw(helper, slope, legacy(Direction.NORTH, net.minecraft.world.level.block.state.properties.Half.BOTTOM,
			net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT));
		var server = helper.getLevel().getServer();
		var dispatcher = server.getCommands().getDispatcher();
		net.minecraft.commands.CommandSourceStack console = server.createCommandSourceStack().withLevel(helper.getLevel()).withSuppressedOutput();
		BlockPos c = helper.absolutePos(slope);
		String at = c.getX() + " " + c.getY() + " " + c.getZ();
		helper.assertValueEqual(dispatcher.execute("spacecraft armor legacy convert 2", console), 0, "console sans centre");
		helper.assertTrue(dispatcher.execute("spacecraft armor legacy convert 2 " + at, console) >= 1, "aperçu : au moins une ancienne pente");
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_SLOPE, slope);
		String token = com.spacecraft.command.ArmorCommands.pendingToken(console);
		helper.assertTrue(token != null, "aucun jeton");
		helper.assertValueEqual(dispatcher.execute("spacecraft armor legacy convert 2 " + at + " confirm 000000" + (token.equals("000000") ? "1" : ""), console),
			0, "mauvais jeton");
		helper.assertValueEqual(dispatcher.execute("spacecraft armor legacy convert 3 " + at + " confirm " + token, console), 0, "autre rayon");
		helper.assertValueEqual(dispatcher.execute("spacecraft armor legacy convert 2 " + c.getX() + " " + c.getY() + " " + (c.getZ() + 1) + " confirm "
			+ token, console), 0, "autre centre");
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_SLOPE, slope);
		helper.assertValueEqual(dispatcher.execute("spacecraft armor legacy convert 2 " + at + " confirm " + token, console), 1, "conversion confirmée");
		helper.assertTrue(helper.getBlockState(slope).getBlock() instanceof ArmorShapeBlock, "convertie");
		placeRaw(helper, slope, legacy(Direction.EAST, net.minecraft.world.level.block.state.properties.Half.BOTTOM,
			net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT));
		helper.assertValueEqual(dispatcher.execute("spacecraft armor legacy convert 2 " + at + " confirm " + token, console), 0, "jeton réutilisé");
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_SLOPE, slope);

		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), legacy(Direction.SOUTH, net.minecraft.world.level.block.state.properties.Half.BOTTOM,
			net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 4, 1));
		String id = ship.getUUID().toString();
		helper.assertValueEqual(dispatcher.execute("spacecraft armor legacy ship " + id, console), 1, "aperçu du vaisseau");
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_SLOPE, slope);
		helper.assertTrue(com.spacecraft.content.block.armor.LegacySlopeConversion.isLegacy(ship.getBlockState(new BlockPos(0, 1, 0))), "vaisseau intact");
		String shipToken = com.spacecraft.command.ArmorCommands.pendingToken(console);
		helper.assertValueEqual(dispatcher.execute("spacecraft armor legacy ship " + id + " confirm " + shipToken, console), 1, "vaisseau converti");
		helper.assertTrue(ship.getBlockState(new BlockPos(0, 1, 0)).getBlock() instanceof ArmorShapeBlock, "pente du vaisseau convertie");
		ship.discard();
		helper.succeed();
	}

	/** Point 9 : un vaisseau illisible (ses écritures seraient ignorées) est ignoré et compté comme tel, rien n'est déclaré converti. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void unreadableShipIsSkippedByTheConversion(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), legacy(Direction.NORTH, net.minecraft.world.level.block.state.properties.Half.BOTTOM,
			net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 4, 1));
		net.minecraft.nbt.CompoundTag saved = TopologyTests.save(helper, ship);
		ship.discard();
		saved.remove("UUID");
		saved.remove("blocks");
		ShipEntity unreadable = TopologyTests.read(helper, saved);
		helper.assertTrue(unreadable.isUnreadable(), "vaisseau lisible");
		var report = com.spacecraft.content.block.armor.LegacySlopeConversion.ship(unreadable, true);
		helper.assertValueEqual(report.total(), 0, "pentes déclarées converties");
		helper.assertValueEqual(report.skippedShips(), 1, "vaisseau ignoré");
		unreadable.discard();
		helper.succeed();
	}

	/** Point 4 : comme les dalles et les escaliers, une forme n'est un chemin ni à pied, ni en vol, ni dans l'eau. */
	@GameTest(maxTicks = 20)
	public void shapesAreNotPathfindable(GameTestHelper helper) {
		for (ArmorShapeBlock block : shapes()) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				for (net.minecraft.world.level.pathfinder.PathComputationType type : net.minecraft.world.level.pathfinder.PathComputationType.values()) {
					helper.assertTrue(!state.isPathfindable(type), state + " : chemin " + type);
				}
			}
		}
		helper.succeed();
	}
}
