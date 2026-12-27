package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.TurretGeometry;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.ship.ControlSeatBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.logic.SensorBlockEntity;
import com.spacecraft.logic.SensorBox;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.interact.ShipPlaceContext;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.WorldJointLink;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Face et roulis (FACING_ROLL_DESIGN) : les 34 blocs à {@code facing} seul prennent les 24 orientations ({@code facing} + {@code roll}).
 * <ul>
 *   <li>Liste des blocs, roulis 0 par défaut, nombre d'états (journal : avant / après).</li>
 *   <li>Pose à la main, dans le monde et à bord : « selon le regard » (capteur) et « face cliquée » (tourelle, charnière), haut du
 *       modèle droit dans la vue du joueur ; tourelle au sol ou au plafond : canon au repos dans le sens du regard ; attendus codés en
 *       dur. Vaisseau tourné en lacet : regard ramené en local par le service d'interaction. Blocs à socle : toujours debout.</li>
 *   <li>Outil de construction : orientation imposée posée telle quelle ; pipette : orientation complète copiée ; ancienne sélection à
 *       face seule : roulis de la pose automatique ; orientation reportée d'un bloc à l'autre (palette, pipette).</li>
 *   <li>Charnière au roulis 1 : axe tourné, tête au même roulis ; rotor au roulis 3 : axe de la face. Tourelle : repos tourné.</li>
 *   <li>Désassemblage d'un vaisseau tourné en lacet : un capteur face vers le haut change de roulis et sa boîte tourne avec lui.</li>
 *   <li>Lacet et miroir vanilla ({@code BlockState#rotate}, {@code #mirror}) : orientation entière, attendus codés en dur.</li>
 * </ul>
 */
public class FacingRollGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Les 34 blocs attendus (identifiants sans espace de noms), comme {@code FacingRotationTest#ROLLED}. */
	private static final Set<String> EXPECTED = new TreeSet<>(List.of("small_cargo_container", "large_cargo_container", "air_vent",
		"oxygen_hydrogen_generator", "oxygen_tank", "hydrogen_tank", "hydrogen_engine", "gravity_generator", "beacon", "antenna", "timer_block",
		"sensor", "event_controller", "programmable_block", "button_panel", "projector", "landing_gear", "magnetic_plate", "connector",
		"merge_block", "rotor", "hinge", "piston", "rotor_head", "hinge_head", "piston_head", "ship_drill", "ship_welder", "ship_grinder",
		"gatling_gun", "missile_launcher", "gatling_turret", "missile_turret", "medical_room"));

	/** Les 34 blocs à face et roulis, dans l'ordre des identifiants attendus. */
	static List<Block> rolledBlocks() {
		return EXPECTED.stream().map(id -> BuiltInRegistries.BLOCK.getValue(Identifier.fromNamespaceAndPath(SpaceCraft.MOD_ID, id))).toList();
	}

	/**
	 * Ensemble des {@link FacingRollBlock} = les 34 identifiants attendus ; chacun porte {@code facing} et {@code roll} (0 à 3),
	 * roulis 0 par défaut, et 4 fois plus d'états qu'avant ; un bloc du mod à {@code facing} sans roulis n'est qu'un siège ou une porte
	 * (coulissante ou de hangar, hors du lot). Journal : états du registre et des 34 blocs, et le nombre d'avant le roulis.
	 */
	@GameTest
	public void thirtyFourBlocksCarryTheRoll(GameTestHelper helper) {
		Set<String> found = new TreeSet<>();
		Set<String> facingOnly = new TreeSet<>();
		int rolledStates = 0;
		int modStates = 0;
		for (Block block : BuiltInRegistries.BLOCK) {
			Identifier id = BuiltInRegistries.BLOCK.getKey(block);
			if (!SpaceCraft.MOD_ID.equals(id.getNamespace())) {
				continue;
			}
			BlockState defaults = block.defaultBlockState();
			int states = block.getStateDefinition().getPossibleStates().size();
			modStates += states;
			if (block instanceof FacingRollBlock) {
				found.add(id.getPath());
				rolledStates += states;
				helper.assertTrue(defaults.hasProperty(SEBlock.FACING) && defaults.hasProperty(SEBlock.ROLL), "facing et roll : " + id);
				helper.assertValueEqual(defaults.getValue(SEBlock.ROLL), 0, "roulis par défaut de " + id);
				helper.assertValueEqual(SEBlock.ROLL.getPossibleValues(), List.of(0, 1, 2, 3), "valeurs du roulis");
				helper.assertValueEqual(states % 4, 0, "états de " + id + " : 4 par état d'avant le roulis");
			} else {
				helper.assertTrue(!defaults.hasProperty(SEBlock.ROLL), "roulis hors d'un FacingRollBlock : " + id);
				if (defaults.hasProperty(SEBlock.FACING)) {
					facingOnly.add(id.getPath());
					helper.assertTrue(block instanceof ControlSeatBlock || block instanceof SlidingDoorBlock, "bloc à facing seul hors du lot : " + id);
				}
			}
		}
		helper.assertValueEqual(found, EXPECTED, "blocs à face et roulis");
		int registry = Block.BLOCK_STATE_REGISTRY.size();
		SpaceCraft.LOGGER.info("[FacingRoll] {} blocs à face et roulis, {} états (avant le roulis : {}) ; états du mod : {} (avant : {}) ;"
			+ " registre des états : {} (avant : {}) ; facing seul : {}", found.size(), rolledStates, rolledStates / 4, modStates,
			modStates - rolledStates * 3 / 4, registry, registry - rolledStates * 3 / 4, facingOnly);
		helper.succeed();
	}

	// --- Pose à la main -----------------------------------------------------------------------------------------

	/** Cas de pose : bloc, face cliquée, regard (monde ou local au vaisseau), orientation attendue. */
	private record Placement(Block block, Direction face, Vec3 look, ShapeOrientation expected) {
	}

	private static List<Placement> placements() {
		return List.of(
			// Capteur (selon le regard : sa face avant regarde le joueur) ; posé au sol vu de dessus, tourné vers le nord : le haut du
			// modèle va au nord (roulis 2) ; tourné vers le sud : l'état d'avant le roulis (roulis 0).
			new Placement(ModBlocks.SENSOR, Direction.UP, new Vec3(0.0, -1.0, -0.3), ShapeOrientation.UP_NORTH),
			new Placement(ModBlocks.SENSOR, Direction.UP, new Vec3(0.0, -1.0, 0.3), ShapeOrientation.UP_SOUTH),
			// Au plafond, vu de dessous en regardant vers le nord : le haut de la vue est au sud.
			new Placement(ModBlocks.SENSOR, Direction.DOWN, new Vec3(0.0, 1.0, -0.3), ShapeOrientation.DOWN_SOUTH),
			// Sur un mur : roulis 0, haut en haut.
			new Placement(ModBlocks.SENSOR, Direction.WEST, new Vec3(1.0, 0.0, 0.0), ShapeOrientation.WEST_UP),
			// Tourelle (face cliquée) : au sol ou au plafond, canon au repos dans le sens du regard (UP_SOUTH : repos au nord, DOWN_EAST :
			// repos à l'est) ; au mur, roulis 0 (repos vers le haut).
			new Placement(ModBlocks.GATLING_TURRET, Direction.UP, new Vec3(0.0, -1.0, -0.3), ShapeOrientation.UP_SOUTH),
			new Placement(ModBlocks.GATLING_TURRET, Direction.NORTH, new Vec3(0.0, 0.0, 1.0), ShapeOrientation.NORTH_UP),
			new Placement(ModBlocks.GATLING_TURRET, Direction.DOWN, new Vec3(1.0, 1.0, 0.0), ShapeOrientation.DOWN_EAST),
			// Charnière (face cliquée), au sol, tournée vers l'ouest.
			new Placement(ModBlocks.HINGE, Direction.UP, new Vec3(-1.0, -1.0, 0.0), ShapeOrientation.UP_WEST));
	}

	static void look(ServerPlayer player, Vec3 look) {
		Vec3 unit = look.normalize();
		float yaw = (float) Math.toDegrees(Math.atan2(-unit.x, unit.z));
		float pitch = (float) Math.toDegrees(Math.asin(-unit.y));
		player.setYRot(yaw);
		player.setXRot(pitch);
		player.setYHeadRot(yaw);
		player.yRotO = yaw;
		player.xRotO = pitch;
		player.yHeadRotO = yaw;
	}

	/** Pose à la main dans le monde ({@code BlockPlaceContext}) et à bord ({@code ShipPlaceContext}) : orientation attendue. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void handPlacementIsUprightInTheView(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 4, 5));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1));
		try {
			BlockPos support = helper.absolutePos(new BlockPos(2, 3, 2));
			for (Placement placement : placements()) {
				look(player, placement.look());
				Vec3 offset = Vec3.atLowerCornerOf(placement.face().getUnitVec3i()).scale(0.5);
				BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(support).add(offset), placement.face(), support, false);
				BlockState world = placement.block().getStateForPlacement(new BlockPlaceContext(player, InteractionHand.MAIN_HAND,
					new ItemStack(placement.block()), hit));
				String label = BuiltInRegistries.BLOCK.getKey(placement.block()).getPath() + ", face " + placement.face() + ", regard " + placement.look();
				helper.assertTrue(world != null, "pose refusée : " + label);
				helper.assertValueEqual(FacingRollBlock.orientation(world), placement.expected(), "monde : " + label);
				helper.assertValueEqual(world.getValue(SEBlock.FACING), placement.expected().north(), "face avant, monde : " + label);
				ShipPlaceContext onBoard = new ShipPlaceContext(ship, player, InteractionHand.MAIN_HAND, new ItemStack(placement.block()), BlockPos.ZERO,
					placement.face(), new Vec3(0.5, 0.5, 0.5).add(offset), placement.look());
				BlockState local = placement.block().getStateForPlacement(onBoard);
				helper.assertTrue(local != null, "pose à bord refusée : " + label);
				helper.assertValueEqual(FacingRollBlock.orientation(local), placement.expected(), "à bord : " + label);
			}
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}


	/**
	 * Blocs à socle (bloc programmable, minuterie, contrôleur d'événements, projecteur, panneau de boutons) : posés debout, avant vers le
	 * joueur, sur un sol, sous un plafond ou contre un mur, à la main dans le monde et à bord et à la pose automatique de l'outil. Le
	 * regard plongeant ne les couche plus sur le dos. Une orientation imposée (touches de rotation) reste libre, face vers le haut comprise.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void blocksWithABaseStandUpright(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 4, 5));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1));
		// Face visée, regard, orientation attendue : avant opposé à la direction horizontale du regard, haut en haut.
		record View(Direction face, Vec3 look, ShapeOrientation expected) {
		}
		List<View> views = List.of(
			new View(Direction.UP, new Vec3(0.0, -1.0, -0.3), ShapeOrientation.SOUTH_UP),
			new View(Direction.UP, new Vec3(0.3, -1.0, 0.0), ShapeOrientation.WEST_UP),
			new View(Direction.DOWN, new Vec3(0.0, 1.0, 0.3), ShapeOrientation.NORTH_UP),
			new View(Direction.WEST, new Vec3(1.0, 0.0, 0.0), ShapeOrientation.WEST_UP),
			new View(Direction.EAST, new Vec3(-1.0, -0.2, 0.1), ShapeOrientation.EAST_UP));
		ConstructionSelection auto = null;
		try {
			BlockPos support = helper.absolutePos(new BlockPos(2, 3, 2));
			for (Block block : List.of(ModBlocks.PROGRAMMABLE_BLOCK, ModBlocks.TIMER_BLOCK, ModBlocks.EVENT_CONTROLLER, ModBlocks.PROJECTOR,
				ModBlocks.BUTTON_PANEL)) {
				for (View view : views) {
					look(player, view.look());
					Vec3 offset = Vec3.atLowerCornerOf(view.face().getUnitVec3i()).scale(0.5);
					BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(support).add(offset), view.face(), support, false);
					BlockPlaceContext hand = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(block), hit);
					BlockPlaceContext tool = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL), hit);
					ShipPlaceContext onBoard = new ShipPlaceContext(ship, player, InteractionHand.MAIN_HAND, new ItemStack(block), BlockPos.ZERO, view.face(),
						new Vec3(0.5, 0.5, 0.5).add(offset), view.look());
					String label = BuiltInRegistries.BLOCK.getKey(block).getPath() + ", face " + view.face() + ", regard " + view.look();
					List<BlockState> placed = List.of(block.getStateForPlacement(hand), block.getStateForPlacement(onBoard),
						ConstructionToolItem.placementState(block, tool, auto), ConstructionToolItem.placementState(block, onBoard, auto));
					List<String> ways = List.of("main dans le monde", "main à bord", "outil dans le monde", "outil à bord");
					for (int i = 0; i < placed.size(); i++) {
						helper.assertValueEqual(FacingRollBlock.orientation(placed.get(i)), view.expected(), ways.get(i) + " : " + label);
					}
					ConstructionSelection imposed = new ConstructionSelection(BuiltInRegistries.BLOCK.getKey(block), Optional.empty(),
						Optional.of(ShapeOrientation.UP_NORTH));
					helper.assertValueEqual(FacingRollBlock.orientation(ConstructionToolItem.placementState(block, tool, imposed)), ShapeOrientation.UP_NORTH,
						"orientation imposée gardée : " + label);
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Pose à la main sur un vaisseau tourné de 90° en lacet, joueur dans le monde (non attaché) : le service d'interaction ramène son
	 * regard en local. Codé en dur : regard vers le nord du monde = est local ; capteur au sol face vers le haut, haut du modèle vers
	 * l'est local ({@code UP_EAST}, et non {@code UP_NORTH} comme sur une grille non tournée) ; tourelle au sol (3 × 3 × 3 cases), canon
	 * au repos vers l'est local ({@code EAST_UP}).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void handPlacementOnAYawedShipFollowsTheLocalLook(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos sensorFloor = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
			BlockPos turretFloor = sensorFloor.east(2);
			// Pieds à deux blocs à l'ouest local de la case posée (au sud dans le monde), regard plongeant vers le nord du monde.
			Vec3 feet = ship.getTransform().toWorld(Vec3.atBottomCenterOf(sensorFloor.above().west(2)));
			player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
			look(player, new Vec3(0.0, -1.0, -0.3));
			helper.assertTrue(!ShipAttachable.isAttached(player), "joueur non attaché : regard du monde ramené en local");
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.SENSOR));
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, sensorFloor, Direction.UP, ShipInteractPayload.Action.PLACE));
			BlockState sensor = ship.getBlockState(sensorFloor.above());
			helper.assertTrue(sensor.is(ModBlocks.SENSOR), "capteur non posé : " + sensor);
			helper.assertValueEqual(FacingRollBlock.orientation(sensor), ShapeOrientation.UP_EAST, "capteur : haut du modèle vers l'est local");
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.GATLING_TURRET));
			ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, turretFloor, Direction.UP, ShipInteractPayload.Action.PLACE));
			BlockState turret = ship.getBlockState(turretFloor.above());
			helper.assertTrue(turret.is(ModBlocks.GATLING_TURRET_3X3X3), "tourelle non posée : " + turret);
			helper.assertValueEqual(FootprintBlock.orientation(turret), ShapeOrientation.EAST_UP, "tourelle : orientation locale");
			Vec3 rest = TurretGeometry.frame(turret).forward();
			helper.assertTrue(rest.distanceTo(Direction.EAST.getUnitVec3()) < 1.0e-9, "tourelle : canon au repos vers l'est local : " + rest);
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Tourelle posée au sol ou au plafond, pour chacun des quatre regards horizontaux : canon au repos ({@code TurretBlockEntity#barrel})
	 * dans le sens du regard, loin du joueur, à la main dans le monde et à bord, à la pose automatique de l'outil et pour une ancienne
	 * sélection à face seule. Au mur : roulis 0 (canon au repos vers le haut). Même règle pour la tourelle d'une case et pour celle de
	 * 3 × 3 × 3 cases. Les tourelles déjà posées gardent leur roulis ({@link #turretRestTurnsWithTheRoll}).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void turretPlacementAimsWhereThePlayerLooks(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(13, 4, 13));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1));
		BlockPos probe = new BlockPos(2, 1, 6);
		ConstructionSelection auto = null;
		try {
			helper.setBlock(new BlockPos(8, 4, 8), ModBlocks.LIGHT_ARMOR_BLOCK);
			BlockPos support = helper.absolutePos(new BlockPos(8, 4, 8));
			List<Object[]> cases = new java.util.ArrayList<>();
			for (Direction mount : List.of(Direction.UP, Direction.DOWN)) {
				for (Direction look : Direction.Plane.HORIZONTAL) {
					// Regard vers la surface cliquée (vers le bas pour un sol, vers le haut pour un plafond), dans la direction look.
					cases.add(new Object[] {mount, look.getUnitVec3().add(mount.getUnitVec3().scale(-2.0)), look.getUnitVec3()});
				}
			}
			cases.add(new Object[] {Direction.NORTH, new Vec3(0.0, 0.0, 1.0), Direction.UP.getUnitVec3()});
			cases.add(new Object[] {Direction.EAST, new Vec3(-1.0, -0.2, 0.0), Direction.UP.getUnitVec3()});
			for (Object[] entry : cases) {
				Direction mount = (Direction) entry[0];
				Vec3 view = (Vec3) entry[1];
				Vec3 rest = (Vec3) entry[2];
				look(player, view);
				Vec3 offset = Vec3.atLowerCornerOf(mount.getUnitVec3i()).scale(0.5);
				BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(support).add(offset), mount, support, false);
				BlockPlaceContext toolContext = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL), hit);
				BlockState old = null;
				for (Block block : List.of(ModBlocks.GATLING_TURRET, ModBlocks.GATLING_TURRET_3X3X3)) {
					ConstructionSelection facingOnly = new ConstructionSelection(BuiltInRegistries.BLOCK.getKey(block), Optional.of(mount));
					List<BlockState> placed = List.of(
						block.getStateForPlacement(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(block), hit)),
						block.getStateForPlacement(new ShipPlaceContext(ship, player, InteractionHand.MAIN_HAND, new ItemStack(block), BlockPos.ZERO, mount,
							new Vec3(0.5, 0.5, 0.5).add(offset), view)),
						ConstructionToolItem.placementState(block, toolContext, auto),
						ConstructionToolItem.placementState(block, toolContext, facingOnly));
					List<String> ways = List.of("main dans le monde", "main à bord", "outil, pose automatique", "outil, ancienne sélection à face seule");
					for (int i = 0; i < placed.size(); i++) {
						BlockState state = placed.get(i);
						String label = BuiltInRegistries.BLOCK.getKey(block).getPath() + ", monture " + mount + ", regard " + view + ", " + ways.get(i);
						helper.assertTrue(state != null && state.is(block), "pose refusée : " + label);
						TurretAim.Frame frame = TurretGeometry.frame(state);
						helper.assertTrue(frame.up().distanceTo(mount.getUnitVec3()) < 1.0e-9, "monture " + frame.up() + " : " + label);
						helper.assertTrue(frame.forward().distanceTo(rest) < 1.0e-9, "canon au repos " + frame.forward() + ", attendu " + rest + " : " + label);
					}
					old = old == null ? placed.get(0) : old;
				}
				helper.setBlock(probe, old);
				TurretBlockEntity turret = helper.getBlockEntity(probe, TurretBlockEntity.class);
				helper.assertTrue(turret.barrel().distanceTo(rest) < 1.0e-9, "canon au repos de la tourelle posée " + turret.barrel() + ", attendu " + rest
					+ " (monture " + mount + ", regard " + view + ")");
				helper.setBlock(probe, Blocks.AIR);
			}
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	// --- Outil de construction ----------------------------------------------------------------------------------

	/**
	 * Orientation imposée à l'outil (touches de rotation) : acceptée pour un bloc à face et roulis, gardée telle quelle (pas de forme
	 * canonique) et posée telle quelle, quel que soit le regard. Pipette : bloc et orientation complète copiés (face et roulis).
	 */
	@GameTest(maxTicks = 20)
	public void toolImposesTheOrientationAndPipetteCopiesIt(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos target = base.above();
		helper.setBlock(base, Blocks.STONE);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			look(player, new Vec3(0.0, -1.0, 0.3));
			BlockPos absoluteBase = helper.absolutePos(base);
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false);
			List<Placement> forced = List.of(new Placement(ModBlocks.SENSOR, Direction.UP, Vec3.ZERO, ShapeOrientation.UP_EAST),
				new Placement(ModBlocks.HINGE, Direction.UP, Vec3.ZERO, ShapeOrientation.NORTH_DOWN),
				new Placement(ModBlocks.GATLING_GUN, Direction.UP, Vec3.ZERO, ShapeOrientation.DOWN_WEST),
				new Placement(ModBlocks.BUTTON_PANEL, Direction.UP, Vec3.ZERO, ShapeOrientation.EAST_SOUTH));
			for (Placement placement : forced) {
				Identifier id = BuiltInRegistries.BLOCK.getKey(placement.block());
				helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, id, ConstructionSelectPayload.AUTO,
					(byte) placement.expected().ordinal()), "orientation refusée : " + id + " " + placement.expected());
				helper.assertValueEqual(ConstructionToolItem.selection(player.getMainHandItem()).orientation().orElseThrow(), placement.expected(),
					"orientation gardée telle quelle : " + id);
				player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
				helper.assertBlockPresent(placement.block(), target);
				helper.assertValueEqual(FacingRollBlock.orientation(helper.getBlockState(target)), placement.expected(), "orientation posée : " + id);
				helper.setBlock(target, Blocks.AIR);
			}

			// Pipette (accroupi + clic) sur des blocs posés à des orientations quelconques : orientation complète copiée.
			BlockPos picked = new BlockPos(4, 1, 2);
			for (Placement placement : List.of(new Placement(ModBlocks.SENSOR, Direction.UP, Vec3.ZERO, ShapeOrientation.WEST_DOWN),
				new Placement(ModBlocks.HINGE, Direction.UP, Vec3.ZERO, ShapeOrientation.UP_WEST))) {
				helper.setBlock(picked, FacingRollBlock.withOrientation(placement.block().defaultBlockState(), placement.expected()));
				BlockPos absolute = helper.absolutePos(picked);
				player.setShiftKeyDown(true);
				player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
					new BlockHitResult(Vec3.atCenterOf(absolute), Direction.UP, absolute, false)));
				player.setShiftKeyDown(false);
				helper.assertValueEqual(ConstructionToolItem.selectedBlock(player.getMainHandItem()), placement.block(), "bloc copié");
				helper.assertValueEqual(ConstructionToolItem.selection(player.getMainHandItem()).orientation().orElseThrow(), placement.expected(),
					"orientation copiée : " + placement.block());
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}


	/**
	 * Ancienne sélection à face seule (composant d'avant le roulis : bloc et face, sans orientation), posée à l'outil : face imposée,
	 * roulis de la pose automatique pour cette face, comme à la main (codé en dur, regard plongeant vers le nord) : capteur au sol,
	 * haut du modèle au nord ; tourelle au sol, canon au repos au nord (l'ancien identifiant pose celle de 3 × 3 × 3 cases) ; charnière au mur ouest, roulis 0 ; capteur au plafond, haut du
	 * modèle au sud.
	 */
	@GameTest(maxTicks = 20)
	public void oldFacingSelectionIsPlacedWithTheAutoRoll(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos target = base.above();
		helper.setBlock(base, Blocks.STONE);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			look(player, new Vec3(0.0, -1.0, -0.3));
			BlockPos absoluteBase = helper.absolutePos(base);
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false);
			List<Placement> cases = List.of(new Placement(ModBlocks.SENSOR, Direction.UP, Vec3.ZERO, ShapeOrientation.UP_NORTH),
				new Placement(ModBlocks.GATLING_TURRET, Direction.UP, Vec3.ZERO, ShapeOrientation.NORTH_UP),
				new Placement(ModBlocks.HINGE, Direction.WEST, Vec3.ZERO, ShapeOrientation.WEST_UP),
				new Placement(ModBlocks.SENSOR, Direction.DOWN, Vec3.ZERO, ShapeOrientation.DOWN_SOUTH));
			for (Placement placement : cases) {
				Identifier id = BuiltInRegistries.BLOCK.getKey(placement.block());
				// Composant tel qu'il était écrit avant le roulis : bloc et face seulement.
				CompoundTag old = new CompoundTag();
				old.putString("block", id.toString());
				old.putString("facing", placement.face().getSerializedName());
				ConstructionSelection selection = ConstructionSelection.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
				helper.assertTrue(selection.orientation().isEmpty() && selection.facing().orElseThrow() == placement.face(), "ancienne sélection relue : " + selection);
				player.getMainHandItem().set(ModDataComponents.CONSTRUCTION_SELECTION, selection);
				player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
				BlockState state = helper.getBlockState(target);
				if (placement.block() == ModBlocks.GATLING_TURRET) {
					helper.assertBlockPresent(ModBlocks.GATLING_TURRET_3X3X3, target);
					helper.assertValueEqual(FootprintBlock.orientation(state), placement.expected(), "pose automatique : " + id);
					helper.setBlock(target, Blocks.AIR);
					continue;
				}
				helper.assertBlockPresent(placement.block(), target);
				helper.assertValueEqual(SEBlock.facing(state), placement.face(), "face imposée : " + id);
				helper.assertValueEqual(FacingRollBlock.orientation(state), placement.expected(), "roulis de la pose automatique : " + id + " " + placement.face());
				helper.setBlock(target, Blocks.AIR);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Changement de bloc (palette, pipette ; {@code ConstructionToolItem#carried}) : l'orientation entière d'un bloc à face et roulis
	 * passe à un autre bloc à face et roulis ; à un bloc à face seule (suspension, quatre faces horizontales), sa face si elle est
	 * permise ; une face seule passe à un bloc à face et roulis ; l'orientation d'une forme d'armure n'est pas reportée, et rien ne
	 * passe d'un bloc à face et roulis à une forme d'armure ou à un bloc à empreinte (pose automatique). Mêmes règles à la pipette du
	 * serveur.
	 */
	@GameTest(maxTicks = 20)
	public void orientationIsCarriedToTheNextBlock(GameTestHelper helper) {
		Identifier sensor = BuiltInRegistries.BLOCK.getKey(ModBlocks.SENSOR);
		Identifier suspension = BuiltInRegistries.BLOCK.getKey(ModBlocks.WHEEL_SUSPENSION_1X1);
		ConstructionSelection upEast = new ConstructionSelection(sensor, Optional.empty(), Optional.of(ShapeOrientation.UP_EAST));
		ConstructionSelection westDown = new ConstructionSelection(sensor, Optional.empty(), Optional.of(ShapeOrientation.WEST_DOWN));
		ConstructionSelection hinge = ConstructionToolItem.carried(upEast, ModBlocks.HINGE);
		helper.assertValueEqual(hinge.block(), BuiltInRegistries.BLOCK.getKey(ModBlocks.HINGE), "bloc de la nouvelle sélection");
		helper.assertTrue(hinge.facing().isEmpty() && hinge.orientation().orElseThrow() == ShapeOrientation.UP_EAST, "face et roulis reportés : " + hinge);
		ConstructionSelection refused = ConstructionToolItem.carried(upEast, ModBlocks.WHEEL_SUSPENSION_1X1);
		helper.assertTrue(refused.facing().isEmpty() && refused.orientation().isEmpty(), "face vers le haut refusée à la suspension : " + refused);
		ConstructionSelection west = ConstructionToolItem.carried(westDown, ModBlocks.WHEEL_SUSPENSION_1X1);
		helper.assertTrue(west.facing().orElseThrow() == Direction.WEST && west.orientation().isEmpty(), "face reportée à la suspension : " + west);
		ConstructionSelection east = ConstructionToolItem.carried(new ConstructionSelection(suspension, Optional.of(Direction.EAST)), ModBlocks.SENSOR);
		helper.assertTrue(east.facing().orElseThrow() == Direction.EAST && east.orientation().isEmpty(), "face seule reportée au capteur : " + east);
		ConstructionSelection shape = new ConstructionSelection(BuiltInRegistries.BLOCK.getKey(ModBlocks.LIGHT_ARMOR_SLOPE), Optional.empty(),
			Optional.of(ShapeOrientation.EAST_UP));
		ConstructionSelection fromShape = ConstructionToolItem.carried(shape, ModBlocks.SENSOR);
		helper.assertTrue(fromShape.facing().isEmpty() && fromShape.orientation().isEmpty(), "orientation de forme non reportée : " + fromShape);
		ConstructionSelection none = ConstructionToolItem.carried(null, ModBlocks.SENSOR);
		helper.assertTrue(none.facing().isEmpty() && none.orientation().isEmpty(), "sans sélection : pose automatique");
		// Vers une forme d'armure ou un bloc à empreinte (orientation parmi les 24, sans avant) : rien n'est reporté.
		for (Block target : List.of(ModBlocks.LIGHT_ARMOR_SLOPE, ModBlocks.BATTERY)) {
			for (ConstructionSelection from : List.of(upEast, westDown)) {
				ConstructionSelection toShape = ConstructionToolItem.carried(from, target);
				helper.assertTrue(toShape.block().equals(BuiltInRegistries.BLOCK.getKey(target)) && toShape.facing().isEmpty()
					&& toShape.orientation().isEmpty(), "vers " + target + " : pose automatique : " + toShape);
			}
		}

		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, sensor, ConstructionSelectPayload.AUTO,
				(byte) ShapeOrientation.UP_EAST.ordinal()), "capteur UP_EAST sélectionné");
			ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, ModBlocks.HINGE);
			ConstructionSelection picked = ConstructionToolItem.selection(player.getMainHandItem());
			helper.assertTrue(picked.block().equals(BuiltInRegistries.BLOCK.getKey(ModBlocks.HINGE)) && picked.orientation().orElseThrow() == ShapeOrientation.UP_EAST,
				"pipette du serveur vers la charnière : " + picked);
			ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, ModBlocks.WHEEL_SUSPENSION_1X1.defaultBlockState());
			picked = ConstructionToolItem.selection(player.getMainHandItem());
			helper.assertTrue(picked.block().equals(suspension) && picked.facing().isEmpty() && picked.orientation().isEmpty(),
				"pipette vers la suspension, face refusée : " + picked);
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, sensor, ConstructionSelectPayload.AUTO,
				(byte) ShapeOrientation.WEST_DOWN.ordinal()), "capteur WEST_DOWN sélectionné");
			ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, ModBlocks.WHEEL_SUSPENSION_1X1.defaultBlockState());
			picked = ConstructionToolItem.selection(player.getMainHandItem());
			helper.assertTrue(picked.block().equals(suspension) && picked.facing().orElseThrow() == Direction.WEST && picked.orientation().isEmpty(),
				"pipette vers la suspension, face ouest reportée : " + picked);
			for (Block target : List.of(ModBlocks.LIGHT_ARMOR_SLOPE, ModBlocks.BATTERY)) {
				helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, sensor, ConstructionSelectPayload.AUTO,
					(byte) ShapeOrientation.WEST_DOWN.ordinal()), "capteur WEST_DOWN sélectionné");
				ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, target);
				picked = ConstructionToolItem.selection(player.getMainHandItem());
				helper.assertTrue(picked.block().equals(BuiltInRegistries.BLOCK.getKey(target)) && picked.facing().isEmpty() && picked.orientation().isEmpty(),
					"pipette du serveur vers " + target + " : pose automatique : " + picked);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Charnière, rotor, tourelle -----------------------------------------------------------------------------

	/** Base posée dans le monde face vers le haut au roulis {@code roll}, batterie chargée à l'est, cargo à l'ouest avec une plaque. */
	private static JointBaseBlockEntity rolledWorldBase(GameTestHelper helper, BlockPos pos, Block block, int roll) {
		helper.setBlock(pos, block.defaultBlockState().setValue(SEBlock.FACING, Direction.UP).setValue(SEBlock.ROLL, roll));
		helper.setBlock(pos.east(), ModBlocks.BATTERY);
		helper.getBlockEntity(pos.east(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(pos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(pos.west(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
		return helper.getBlockEntity(pos, JointBaseBlockEntity.class);
	}

	/**
	 * Charnière face vers le haut au roulis 1 : axe d'articulation tourné d'un quart de tour autour du haut (est → nord, codé en dur),
	 * même point d'axe qu'au roulis 0 ; la tête apparaît à l'orientation de la base. Rotor au roulis 3 : axe = la face (haut), tête
	 * au même roulis.
	 */
	@GameTest(maxTicks = 200)
	public void rolledJointsTurnTheirHingeAxisAndHead(GameTestHelper helper) {
		JointBaseBlockEntity hinge = rolledWorldBase(helper, new BlockPos(2, 1, 2), ModBlocks.HINGE, 1);
		JointBaseBlockEntity rotor = rolledWorldBase(helper, new BlockPos(6, 1, 6), ModBlocks.ROTOR, 3);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, hinge) != null && hinge.worldLink() != null
				&& JointTests.head(helper, rotor) != null && rotor.worldLink() != null, "têtes liées"))
			.thenExecute(() -> {
				check(helper, hinge, JointKind.HINGE, 1, ShapeOrientation.UP_EAST, Direction.NORTH);
				check(helper, rotor, JointKind.ROTOR, 3, ShapeOrientation.UP_WEST, Direction.UP);
				JointTests.discardHead(helper, hinge);
				JointTests.discardHead(helper, rotor);
			})
			.thenSucceed();
	}

	private static void check(GameTestHelper helper, JointBaseBlockEntity base, JointKind kind, int roll, ShapeOrientation orientation,
		Direction axis) {
		helper.assertValueEqual(FacingRollBlock.orientation(base.getBlockState()), orientation, kind + " : orientation de la base");
		ShipEntity head = JointTests.requireHead(helper, base);
		BlockState headState = head.getBlockState(BlockPos.ZERO);
		helper.assertValueEqual(FacingRollBlock.orientation(headState), orientation, kind + " : tête à l'orientation de la base : " + headState);
		WorldJointLink link = base.worldLink();
		JointAxis expected = JointAxis.spawn(kind, base.gridPos(), Direction.UP, roll);
		helper.assertTrue(link.axis().axis().distance(axis.getStepX(), axis.getStepY(), axis.getStepZ()) < 1.0e-9,
			kind + " : axe " + link.axis().axis() + ", attendu " + axis);
		helper.assertTrue(link.axis().origin().distance(JointAxis.spawn(kind, base.gridPos(), Direction.UP).origin()) < 1.0e-9,
			kind + " : point d'axe du roulis 0");
		helper.assertTrue(link.axis().axis().distance(expected.axis()) < 1.0e-9, kind + " : axe de JointAxis.spawn au roulis " + roll);
	}

	/**
	 * Tourelle : canon au repos le long du lacet nul de sa monture, tourné avec le roulis ; codé en dur : au sol, nord au roulis 0
	 * (l'état d'avant le roulis), ouest au roulis 1 ; au mur nord, haut au roulis 0, est au roulis 1. Pivot inchangé.
	 */
	@GameTest(maxTicks = 20)
	public void turretRestTurnsWithTheRoll(GameTestHelper helper) {
		Object[][] cases = {{Direction.UP, 0, new Vec3(0, 0, -1)}, {Direction.UP, 1, new Vec3(-1, 0, 0)}, {Direction.NORTH, 0, new Vec3(0, 1, 0)},
			{Direction.NORTH, 1, new Vec3(1, 0, 0)}, {Direction.UP, 2, new Vec3(0, 0, 1)}};
		BlockPos pos = new BlockPos(2, 2, 2);
		for (Object[] entry : cases) {
			Direction mount = (Direction) entry[0];
			int roll = (Integer) entry[1];
			Vec3 rest = (Vec3) entry[2];
			helper.setBlock(pos, ModBlocks.GATLING_TURRET.defaultBlockState().setValue(SEBlock.FACING, mount).setValue(SEBlock.ROLL, roll));
			TurretBlockEntity turret = helper.getBlockEntity(pos, TurretBlockEntity.class);
			helper.assertTrue(turret.barrel().distanceTo(rest) < 1.0e-9, mount + " roulis " + roll + " : canon au repos " + turret.barrel()
				+ ", attendu " + rest);
			helper.assertTrue(turret.frame().up().distanceTo(mount.getUnitVec3()) < 1.0e-9, "monture inchangée");
			Vec3 pivot = Vec3.atCenterOf(helper.absolutePos(pos)).add(mount.getUnitVec3().scale(0.5 + TurretBlockEntity.PIVOT_HEIGHT));
			helper.assertTrue(turret.pivot().distanceTo(pivot) < 1.0e-9, "pivot inchangé : " + turret.pivot());
			helper.setBlock(pos, Blocks.AIR);
		}
		helper.succeed();
	}

	// --- Désassemblage en lacet ---------------------------------------------------------------------------------

	/**
	 * Vaisseau tourné de 90° en lacet portant un capteur face vers le haut au roulis 0 (étendues asymétriques) : au désassemblage, le
	 * capteur reste face vers le haut mais prend le roulis 1 ({@code UP_SOUTH} tourné : {@code UP_EAST}), et sa boîte dans le monde est
	 * celle qu'il avait à bord (même forme autour du bloc). Avant le roulis, la boîte restait figée sur la grille du monde.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void yawDisassemblyTurnsAnUpSensorAndItsBox(GameTestHelper helper) {
		BlockPos sensorLocal = new BlockPos(1, 1, 0);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 1), TopologyTests.armor());
		storage.setBlockState(sensorLocal, ModBlocks.SENSOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
		int[] extents = {5, 1, 2, 3, 4, 6};
		helper.runAfterDelay(2, () -> {
			AABB expected;
			AxisRotation rotation;
			try {
				SensorBlockEntity onBoard = TopologyTests.hosted(helper, ship, sensorLocal, SensorBlockEntity.class);
				for (int i = 0; i < SensorBox.COUNT; i++) {
					onBoard.setExtent(i, extents[i]);
				}
				Quaterniond yaw = new Quaterniond().rotationY(Math.PI / 2.0);
				ship.setPose(ship.getTransform().position(), yaw);
				rotation = AxisRotation.nearest(yaw);
				// Boîte vue du monde à bord, relative au centre du capteur.
				AABB world = ship.getTransform().toWorldAabb(onBoard.localBox());
				Vec3 center = ship.getTransform().toWorld(Vec3.atCenterOf(sensorLocal));
				expected = world.move(center.scale(-1.0));
			} catch (RuntimeException | AssertionError failure) {
				ship.discard();
				throw failure;
			}
			ShipOperationResult result = ShipDisassembler.disassemble(ship);
			helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
			BlockPos found = null;
			for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-2, -2, -2)), helper.absolutePos(new BlockPos(9, 9, 9)))) {
				if (helper.getLevel().getBlockState(pos).is(ModBlocks.SENSOR)) {
					found = pos.immutable();
				}
			}
			helper.assertTrue(found != null, "capteur posé par le désassemblage");
			BlockState state = helper.getLevel().getBlockState(found);
			helper.assertValueEqual(state.getValue(SEBlock.FACING), Direction.UP, "face vers le haut gardée");
			helper.assertValueEqual(FacingRollBlock.orientation(state), ShapeOrientation.UP_SOUTH.then(rotation), "orientation tournée en lacet");
			helper.assertValueEqual(FacingRollBlock.orientation(state), ShapeOrientation.UP_EAST, "UP_SOUTH tourné d'un quart de tour : UP_EAST");
			helper.assertValueEqual(state.getValue(SEBlock.ROLL), 1, "roulis pris au lacet");
			SensorBlockEntity inWorld = (SensorBlockEntity) helper.getLevel().getBlockEntity(found);
			for (int i = 0; i < SensorBox.COUNT; i++) {
				helper.assertValueEqual(inWorld.extent(i), extents[i], "étendue " + i + " gardée");
			}
			AABB actual = inWorld.localBox().move(Vec3.atCenterOf(found).scale(-1.0));
			helper.assertTrue(same(actual, expected), "boîte tournée avec le capteur : " + actual + ", attendu " + expected);
			helper.succeed();
		});
	}

	// --- Lacet et miroir vanilla --------------------------------------------------------------------------------

	/**
	 * {@code BlockState#rotate} et {@code #mirror} ({@code SEBlock}) sur les 34 blocs : orientation entière tournée ou passée au miroir,
	 * attendus codés en dur. Face horizontale au roulis 0 : le résultat d'avant (face tournée, haut en haut). Face verticale : le lacet
	 * et le miroir changent le roulis (avant, l'état restait tel quel).
	 */
	@GameTest
	public void vanillaRotateAndMirrorTurnTheWholeOrientation(GameTestHelper helper) {
		Object[][] rotations = {
			{ShapeOrientation.NORTH_UP, Rotation.CLOCKWISE_90, ShapeOrientation.EAST_UP, 0},
			{ShapeOrientation.NORTH_EAST, Rotation.CLOCKWISE_90, ShapeOrientation.EAST_SOUTH, 1},
			{ShapeOrientation.UP_SOUTH, Rotation.CLOCKWISE_90, ShapeOrientation.UP_WEST, 3},
			{ShapeOrientation.DOWN_NORTH, Rotation.CLOCKWISE_90, ShapeOrientation.DOWN_EAST, 1},
			{ShapeOrientation.UP_SOUTH, Rotation.CLOCKWISE_180, ShapeOrientation.UP_NORTH, 2},
			{ShapeOrientation.UP_EAST, Rotation.COUNTERCLOCKWISE_90, ShapeOrientation.UP_NORTH, 2}};
		Object[][] mirrors = {
			{ShapeOrientation.NORTH_UP, Mirror.LEFT_RIGHT, ShapeOrientation.SOUTH_UP, 0},
			{ShapeOrientation.EAST_UP, Mirror.LEFT_RIGHT, ShapeOrientation.EAST_UP, 0},
			{ShapeOrientation.EAST_UP, Mirror.FRONT_BACK, ShapeOrientation.WEST_UP, 0},
			{ShapeOrientation.UP_SOUTH, Mirror.LEFT_RIGHT, ShapeOrientation.UP_NORTH, 2},
			{ShapeOrientation.UP_SOUTH, Mirror.FRONT_BACK, ShapeOrientation.UP_SOUTH, 0},
			{ShapeOrientation.UP_EAST, Mirror.FRONT_BACK, ShapeOrientation.UP_WEST, 3},
			{ShapeOrientation.DOWN_NORTH, Mirror.LEFT_RIGHT, ShapeOrientation.DOWN_SOUTH, 2}};
		int checked = 0;
		for (Block block : rolledBlocks()) {
			String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
			for (Object[] entry : rotations) {
				BlockState state = FacingRollBlock.withOrientation(block.defaultBlockState(), (ShapeOrientation) entry[0]);
				BlockState turned = state.rotate((Rotation) entry[1]);
				String label = name + " " + entry[0] + " " + entry[1];
				helper.assertValueEqual(FacingRollBlock.orientation(turned), (ShapeOrientation) entry[2], "lacet : " + label);
				helper.assertValueEqual(turned.getValue(SEBlock.ROLL), (Integer) entry[3], "roulis après le lacet : " + label);
				checked++;
			}
			for (Object[] entry : mirrors) {
				BlockState state = FacingRollBlock.withOrientation(block.defaultBlockState(), (ShapeOrientation) entry[0]);
				BlockState mirrored = state.mirror((Mirror) entry[1]);
				String label = name + " " + entry[0] + " " + entry[1];
				helper.assertValueEqual(FacingRollBlock.orientation(mirrored), (ShapeOrientation) entry[2], "miroir : " + label);
				helper.assertValueEqual(mirrored.getValue(SEBlock.ROLL), (Integer) entry[3], "roulis après le miroir : " + label);
				checked++;
			}
		}
		helper.assertValueEqual(checked, 34 * (rotations.length + mirrors.length), "cas vérifiés");
		helper.succeed();
	}

	static boolean same(AABB a, AABB b) {
		double eps = 1.0e-6;
		return Math.abs(a.minX - b.minX) < eps && Math.abs(a.minY - b.minY) < eps && Math.abs(a.minZ - b.minZ) < eps
			&& Math.abs(a.maxX - b.maxX) < eps && Math.abs(a.maxY - b.maxY) < eps && Math.abs(a.maxZ - b.maxZ) < eps;
	}
}
