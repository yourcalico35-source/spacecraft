package com.spacecraft.test;

import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.HangarShutterCurtainBlock;
import com.spacecraft.content.block.door.HangarShutterGroups;
import com.spacecraft.content.block.door.ShutterOrientation;
import com.spacecraft.content.blockentity.door.HangarShutterBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ExplosionDamage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN) : pose ouverte sans toucher à la course, pose automatique, fermeture et
 * ouverture par quarts de case sur la longueur réglée (4 par défaut, 2 réglée), 12 orientations, changement de longueur porte
 * fermée, course occupée (refus), obstruction pendant la fermeture (joueur, bloc, vaisseau : tout le groupe rouvre), porte
 * large, étanchéité, redstone (désactivée par défaut, fermeture reprise quand la course se libère) ; puis construction, dégâts,
 * casse, vaisseaux, plans, logique et ancienne porte de hangar.
 *
 * <p>Zone de test 8 × 8 × 8 : caisson en (3, 6, 3), sortie vers le bas, course de (3, 5, 3) à (3, 0, 3) (longueur 6 au plus).
 * Aucun test ne modifie {@link PressureSettings}.
 */
public class HangarShutterGameTests {
	static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	static final BlockPos CAISSON = new BlockPos(3, 6, 3);
	/** Ticks d'un quart de case. */
	static final int STEP = PressureSettings.hangarShutterStepTicks;

	// --- Aides -------------------------------------------------------------------------------------------

	static BlockState shutter(ShutterOrientation orientation) {
		return ModBlocks.HANGAR_SHUTTER.defaultBlockState().setValue(HangarShutterBlock.ORIENTATION, orientation);
	}

	static void setShutter(GameTestHelper helper, BlockPos relative, ShutterOrientation orientation) {
		helper.setBlock(relative, shutter(orientation));
	}

	static HangarShutterBlockEntity entity(GameTestHelper helper, BlockPos relative) {
		return helper.getBlockEntity(relative, HangarShutterBlockEntity.class);
	}

	/** Avancement du rideau du caisson (quarts de case), lu dans les blocs. */
	static int progress(GameTestHelper helper, BlockPos relative) {
		BlockPos absolute = helper.absolutePos(relative);
		return HangarShutterBlock.progress(helper.getLevel().getBlockState(absolute), absolute, helper.getLevel()::getBlockState);
	}

	static boolean isOpen(GameTestHelper helper, BlockPos relative) {
		return helper.getBlockState(relative).getValue(HangarShutterBlock.OPEN);
	}

	static void click(GameTestHelper helper, BlockPos relative, Player player) {
		GridContext context = ConstructionTests.context(helper, relative);
		BlockPos absolute = helper.absolutePos(relative);
		BlockState state = context.getBlockState(absolute);
		if (state.getBlock() instanceof HangarShutterBlock caisson) {
			caisson.useInGrid(context, state, absolute, player, new BlockHitResult(Vec3.atCenterOf(absolute), Direction.SOUTH, absolute, false));
		} else if (state.getBlock() instanceof HangarShutterCurtainBlock curtain) {
			curtain.useInGrid(context, state, absolute, player, new BlockHitResult(Vec3.atCenterOf(absolute), Direction.SOUTH, absolute, false));
		} else {
			throw new AssertionError("ni caisson ni rideau en " + relative.toShortString() + " : " + state);
		}
	}

	/** Règle la longueur de tout le groupe du caisson (sans joueur). */
	static boolean setLength(GameTestHelper helper, BlockPos relative, int length) {
		GridContext context = ConstructionTests.context(helper, relative);
		BlockPos absolute = helper.absolutePos(relative);
		return HangarShutterGroups.setLength(context, HangarShutterGroups.collect(context, absolute), length, null);
	}

	/** Case {@code k} du rideau du caisson (relative). */
	static BlockPos cell(GameTestHelper helper, BlockPos caisson, int k) {
		return caisson.relative(HangarShutterBlock.orientation(helper.getBlockState(caisson)).exit(), k);
	}

	/** Le rideau du caisson est-il exactement de {@code cells} cases entièrement déroulées, rien au-delà (jusqu'à {@code upTo}) ? */
	static void assertCurtain(GameTestHelper helper, BlockPos caisson, int cells, int upTo, String what) {
		ShutterOrientation orientation = HangarShutterBlock.orientation(helper.getBlockState(caisson));
		for (int k = 1; k <= upTo; k++) {
			BlockPos at = caisson.relative(orientation.exit(), k);
			BlockState state = helper.getBlockState(at);
			if (k <= cells) {
				helper.assertTrue(HangarShutterCurtainBlock.isCurtainOf(state, orientation, k)
					&& state.getValue(HangarShutterCurtainBlock.EXTENT) == HangarShutterCurtainBlock.FULL, what + " : case " + k + " " + state);
			} else {
				helper.assertFalse(state.is(ModBlocks.HANGAR_SHUTTER_CURTAIN), what + " : rideau en trop à la case " + k + " " + state);
			}
		}
	}

	/** Aucune case de rideau dans la boîte relative donnée. */
	static int curtainCells(GameTestHelper helper, BlockPos min, BlockPos max) {
		int count = 0;
		for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
			if (helper.getBlockState(pos).is(ModBlocks.HANGAR_SHUTTER_CURTAIN)) {
				count++;
			}
		}
		return count;
	}

	/** Aucune case de rideau ne chevauche la boîte (absolue) de l'entité. */
	static void assertNoCurtainIn(GameTestHelper helper, AABB box, String what) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			BlockState state = helper.getLevel().getBlockState(pos);
			if (state.is(ModBlocks.HANGAR_SHUTTER_CURTAIN)) {
				AABB placed = state.getCollisionShape(helper.getLevel(), pos).bounds().move(pos);
				helper.assertFalse(placed.intersects(box), what + " : case de rideau " + pos.toShortString() + " sur " + box);
			}
		}
	}

	// --- 1. Pose ----------------------------------------------------------------------------------------

	/**
	 * Critère 1 : la pose (objet de bloc, puis outil de construction en survie) ne modifie aucune case de la course, même avec un
	 * joueur et un bloc dedans ; caisson ouvert, aucun rideau, et rien ne change ensuite.
	 */
	@GameTest(maxTicks = 60)
	public void placedOpenWithoutTouchingTheCourse(GameTestHelper helper) {
		BlockPos ceiling = new BlockPos(3, 7, 3);
		BlockPos toolCeiling = new BlockPos(6, 7, 3);
		helper.setBlock(ceiling, Blocks.STONE);
		helper.setBlock(toolCeiling, Blocks.STONE);
		helper.setBlock(new BlockPos(3, 2, 3), Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 3, 3));
		ServerPlayer builder = ConstructionTests.survivalPlayer(helper, new BlockPos(6, 1, 1));
		helper.startSequence()
			.thenExecute(() -> {
				BlockPos absoluteCeiling = helper.absolutePos(ceiling);
				ItemStack item = new ItemStack(ModBlocks.HANGAR_SHUTTER);
				player.setItemInHand(InteractionHand.MAIN_HAND, item);
				item.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
					new BlockHitResult(Vec3.atCenterOf(absoluteCeiling).add(0.0, -0.5, 0.0), Direction.DOWN, absoluteCeiling, false)));
				BlockState placed = helper.getBlockState(CAISSON);
				helper.assertTrue(placed.is(ModBlocks.HANGAR_SHUTTER), "caisson non posé : " + placed);
				helper.assertTrue(placed.getValue(HangarShutterBlock.OPEN), "caisson posé fermé");
				helper.assertValueEqual(HangarShutterBlock.orientation(placed).exit(), Direction.DOWN, "sortie sous un plafond");
				// Outil de construction (survie) : squelette ouvert, une unité.
				builder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
				helper.assertTrue(ConstructionToolItem.select(builder, InteractionHand.MAIN_HAND,
					BuiltInRegistries.BLOCK.getKey(ModBlocks.HANGAR_SHUTTER), ConstructionSelectPayload.AUTO), "sélection refusée");
				ConstructionTests.giveList(builder, ModBlocks.HANGAR_SHUTTER);
				BlockPos absoluteTool = helper.absolutePos(toolCeiling);
				builder.getMainHandItem().useOn(new UseOnContext(builder, InteractionHand.MAIN_HAND,
					new BlockHitResult(Vec3.atCenterOf(absoluteTool).add(0.0, -0.5, 0.0), Direction.DOWN, absoluteTool, false)));
				BlockState frame = helper.getBlockState(toolCeiling.below());
				helper.assertTrue(frame.is(ModBlocks.HANGAR_SHUTTER) && BuildStage.of(frame) == BuildStage.FRAME, "squelette non posé : " + frame);
				helper.assertTrue(frame.getValue(HangarShutterBlock.OPEN), "squelette posé fermé");
			})
			.thenIdle(20)
			.thenExecute(() -> {
				helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 0, "cases de rideau");
				helper.assertTrue(helper.getBlockState(new BlockPos(3, 2, 3)).is(Blocks.STONE), "bloc de la course touché");
				for (int y = 0; y <= 5; y++) {
					if (y != 2) {
						helper.assertTrue(helper.getBlockState(new BlockPos(3, y, 3)).isAir(), "course touchée en y = " + y);
						helper.assertTrue(helper.getBlockState(new BlockPos(6, y, 3)).isAir(), "course de l'outil touchée en y = " + y);
					}
				}
				helper.assertTrue(isOpen(helper, CAISSON), "caisson refermé de lui-même");
				helper.assertValueEqual(entity(helper, CAISSON).length(), HangarShutterBlock.DEFAULT_LENGTH, "longueur par défaut");
				ConstructionTests.remove(helper, player);
				ConstructionTests.remove(helper, builder);
			})
			.thenSucceed();
	}

	/**
	 * Critère 5 : pose automatique, sortie par la face cliquée et panneau face au joueur, pour les 6 faces et des regards variés
	 * (règle pure), par l'objet dans le monde sur les 6 faces d'un bloc, et à bord par l'outil de construction.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void automaticPlacementOrientation(GameTestHelper helper) {
		// Règle pure : 6 faces × 6 directions principales du regard.
		for (Direction face : Direction.values()) {
			for (Direction look : Direction.values()) {
				Direction[] looking = orderedFrom(look);
				ShutterOrientation orientation = HangarShutterBlock.placementOrientation(face, looking);
				helper.assertValueEqual(orientation.exit(), face, "sortie (face " + face + ", regard " + look + ")");
				Direction.Axis expected = look.getAxis() != face.getAxis() ? look.getAxis() : looking[1].getAxis() != face.getAxis()
					? looking[1].getAxis() : looking[2].getAxis();
				helper.assertValueEqual(orientation.normal(), expected, "normale (face " + face + ", regard " + look + ")");
			}
		}
		helper.assertValueEqual(HangarShutterBlock.placementOrientation(Direction.DOWN, orderedFrom(Direction.NORTH)), ShutterOrientation.DOWN_Z,
			"plafond, regard au nord");
		helper.assertValueEqual(HangarShutterBlock.placementOrientation(Direction.EAST, orderedFrom(Direction.WEST)).normal(), Direction.Axis.Y,
			"mur, regard vers le mur : panneau horizontal");
		// Monde : objet sur les 6 faces d'un bloc central.
		BlockPos center = new BlockPos(3, 3, 3);
		helper.setBlock(center, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			BlockPos absoluteCenter = helper.absolutePos(center);
			for (Direction face : Direction.values()) {
				// Œil assez loin pour que le corps du joueur ne gêne pas la pose (au-dessus : toute la hauteur du corps).
				double distance = face == Direction.UP ? 3.4 : 2.2;
				Vec3 eye = Vec3.atCenterOf(absoluteCenter).add(face.getStepX() * distance + 0.31, face.getStepY() * distance + 0.17,
					face.getStepZ() * distance - 0.23);
				player.snapTo(eye.x, eye.y - player.getEyeHeight(), eye.z, 0.0F, 0.0F);
				Vec3 toward = Vec3.atCenterOf(absoluteCenter).subtract(eye);
				player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(absoluteCenter));
				ItemStack item = new ItemStack(ModBlocks.HANGAR_SHUTTER);
				player.setItemInHand(InteractionHand.MAIN_HAND, item);
				item.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(absoluteCenter)
					.add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5), face, absoluteCenter, false)));
				BlockState placed = helper.getBlockState(center.relative(face));
				helper.assertTrue(placed.is(ModBlocks.HANGAR_SHUTTER), "pas de caisson sur la face " + face + " : " + placed);
				ShutterOrientation orientation = HangarShutterBlock.orientation(placed);
				helper.assertValueEqual(orientation.exit(), face, "sortie sur la face " + face);
				helper.assertValueEqual(orientation, HangarShutterBlock.placementOrientation(face, Direction.orderedByNearest(player)),
					"normale sur la face " + face + " (regard " + toward + ")");
				helper.assertTrue(placed.getValue(HangarShutterBlock.OPEN), "posé fermé sur la face " + face);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		// Bord : outil de construction sur le pont, regard vers l'est et vers le bas : sortie vers le haut, normale X.
		for (Direction face : Direction.values()) {
			helper.setBlock(center.relative(face), Blocks.AIR);
		}
		helper.setBlock(center, Blocks.AIR);
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ServerPlayer crew = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
			ShipInteractGameTests.attach(helper, ship, crew, Vec3.atBottomCenterOf(clicked.above().west(2)), -90.0F, 30.0F);
			crew.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(crew, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.HANGAR_SHUTTER),
				ConstructionSelectPayload.AUTO);
			ConstructionTests.give(crew, ModItems.STEEL_PLATE, 2);
			ShipInteractionService.handle(crew, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
			BlockState placed = ship.getBlockState(clicked.above());
			helper.assertTrue(placed.is(ModBlocks.HANGAR_SHUTTER), "caisson non posé à bord : " + placed);
			helper.assertValueEqual(HangarShutterBlock.orientation(placed), ShutterOrientation.UP_X, "orientation à bord");
			helper.assertTrue(placed.getValue(HangarShutterBlock.OPEN), "posé fermé à bord");
			helper.assertTrue(ship.getBlockState(clicked.above(2)).isAir(), "course touchée à bord");
		} finally {
			ConstructionTests.remove(helper, crew);
			ship.discard();
		}
		helper.succeed();
	}

	/** Directions de la plus proche à la plus lointaine pour un regard exactement dans la direction {@code look}, puis les autres. */
	private static Direction[] orderedFrom(Direction look) {
		List<Direction> order = new ArrayList<>();
		order.add(look);
		// Regard légèrement de biais : ordre déterministe des autres directions (axes x, y, z), l'opposée en dernier.
		for (Direction direction : new Direction[] {Direction.EAST, Direction.DOWN, Direction.SOUTH, Direction.WEST, Direction.UP, Direction.NORTH}) {
			if (direction != look && direction != look.getOpposite()) {
				order.add(direction);
			}
		}
		order.add(look.getOpposite());
		return order.toArray(Direction[]::new);
	}

	// --- 2 à 4. Fermeture, ouverture, longueur ---------------------------------------------------------------

	/** Critère 2 : fermeture sur 4 blocs en 32 ± 2 ticks (4 cases entièrement déroulées), ouverture complète en 32 ± 2 ticks. */
	@GameTest(maxTicks = 120)
	public void closesOverFourAndReopens(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		long[] start = new long[1];
		int full = HangarShutterBlock.DEFAULT_LENGTH * 4;
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				click(helper, CAISSON, player);
				helper.assertFalse(isOpen(helper, CAISSON), "fermeture non demandée");
				start[0] = PressureTests.now(helper);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), full, "rideau déroulé"))
			.thenExecute(() -> {
				long elapsed = PressureTests.now(helper) - start[0];
				com.spacecraft.SpaceCraft.LOGGER.info("[Porte de hangar] fermeture sur 4 en {} ticks", elapsed);
				helper.assertTrue(Math.abs(elapsed - full * STEP) <= 2, "fermeture en " + elapsed + " ticks (attendu " + full * STEP + " ± 2)");
				assertCurtain(helper, CAISSON, 4, 6, "fermée sur 4");
				for (int k = 1; k <= 4; k++) {
					helper.assertValueEqual(helper.getBlockState(cell(helper, CAISSON, k)).getValue(HangarShutterCurtainBlock.INDEX), k, "indice " + k);
				}
				click(helper, CAISSON, player);
				start[0] = PressureTests.now(helper);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 0, "rideau rentré"))
			.thenExecute(() -> {
				long elapsed = PressureTests.now(helper) - start[0];
				com.spacecraft.SpaceCraft.LOGGER.info("[Porte de hangar] ouverture depuis 4 en {} ticks", elapsed);
				helper.assertTrue(Math.abs(elapsed - full * STEP) <= 2, "ouverture en " + elapsed + " ticks (attendu " + full * STEP + " ± 2)");
				helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 0, "rideau restant");
			})
			.thenSucceed();
	}

	/**
	 * Critères 2 et 3 : réglée sur 2, la porte se ferme sur exactement 2 cases ; la longueur est bornée à 1..12 (0 et 13 refusés par
	 * l'écran de configuration), 4 par défaut.
	 */
	@GameTest(maxTicks = 80)
	public void closesOverTwoWhenConfigured(GameTestHelper helper) {
		ConfigField field = null;
		for (ConfigField candidate : entitySchemaFields()) {
			if (candidate.id() == HangarShutterBlockEntity.FIELD_LENGTH) {
				field = candidate;
			}
		}
		helper.assertTrue(field != null, "champ de longueur absent");
		helper.assertTrue(field.normalize(new ConfigValue.Num(0)).isEmpty(), "longueur 0 acceptée");
		helper.assertTrue(field.normalize(new ConfigValue.Num(13)).isEmpty(), "longueur 13 acceptée");
		for (int length = 1; length <= HangarShutterBlock.MAX_LENGTH; length++) {
			helper.assertValueEqual(field.normalize(new ConfigValue.Num(length)).orElse(null), new ConfigValue.Num(length), "longueur " + length);
		}
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		helper.assertValueEqual(entity(helper, CAISSON).length(), HangarShutterBlock.DEFAULT_LENGTH, "longueur par défaut");
		helper.assertTrue(setLength(helper, CAISSON, 2), "longueur 2 refusée");
		helper.assertFalse(setLength(helper, CAISSON, 0), "longueur 0 acceptée par le groupe");
		helper.assertFalse(setLength(helper, CAISSON, 13), "longueur 13 acceptée par le groupe");
		long[] start = new long[1];
		helper.startSequence()
			.thenExecute(() -> {
				click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL));
				start[0] = PressureTests.now(helper);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 8, "rideau déroulé sur 2"))
			.thenIdle(10)
			.thenExecute(() -> {
				helper.assertValueEqual(progress(helper, CAISSON), 8, "rideau au-delà de 2");
				assertCurtain(helper, CAISSON, 2, 6, "fermée sur 2");
			})
			.thenSucceed();
	}

	private static List<ConfigField> entitySchemaFields() {
		return new HangarShutterBlockEntity(BlockPos.ZERO, ModBlocks.HANGAR_SHUTTER.defaultBlockState()).schema().fields();
	}

	/**
	 * Critère 4 : les 12 orientations, l'une après l'autre, ferment les cases {@code caisson + k·sortie} (longueur 2), chacune un
	 * panneau de 4/16 sur l'axe de la normale, à l'orientation du caisson.
	 */
	@GameTest(maxTicks = 600)
	public void everyOrientationClosesTheRightCells(GameTestHelper helper) {
		BlockPos caisson = new BlockPos(3, 3, 3);
		GameTestSequence sequence = helper.startSequence();
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			sequence.thenExecute(() -> {
				setShutter(helper, caisson, orientation);
				entity(helper, caisson).applyLength(2);
				click(helper, caisson, helper.makeMockPlayer(GameType.SURVIVAL));
			}).thenWaitUntil(() -> helper.assertValueEqual(progress(helper, caisson), 8, orientation + " : rideau déroulé"))
				.thenExecute(() -> {
					for (int k = 1; k <= 2; k++) {
						BlockPos at = caisson.relative(orientation.exit(), k);
						BlockState state = helper.getBlockState(at);
						helper.assertTrue(HangarShutterCurtainBlock.isCurtainOf(state, orientation, k), orientation + " case " + k + " : " + state);
						AABB box = state.getCollisionShape(helper.getLevel(), helper.absolutePos(at)).bounds();
						double thickness = switch (orientation.normal()) {
							case X -> box.getXsize();
							case Y -> box.getYsize();
							case Z -> box.getZsize();
						};
						helper.assertTrue(Math.abs(thickness - 0.25) < 1.0e-6, orientation + " : épaisseur " + thickness);
					}
					helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 2, orientation + " : cases de rideau");
					helper.setBlock(caisson, Blocks.AIR);
					helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 0,
						orientation + " : rideau resté après le retrait du caisson");
				});
		}
		sequence.thenSucceed();
	}

	/**
	 * Changement de longueur porte fermée : plus courte, le surplus se rentre ; plus longue avec la course ajoutée occupée, refus
	 * (longueur gardée) ; course libérée, elle s'allonge.
	 */
	@GameTest(maxTicks = 200)
	public void lengthChangeWhileClosed(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		BlockPos fourth = new BlockPos(3, 2, 3);
		helper.startSequence()
			.thenExecute(() -> click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL)))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 16, "fermée sur 4"))
			.thenExecute(() -> helper.assertTrue(setLength(helper, CAISSON, 2), "raccourcir refusé"))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 8, "rentrée à 2"))
			.thenExecute(() -> {
				assertCurtain(helper, CAISSON, 2, 6, "raccourcie");
				helper.assertFalse(isOpen(helper, CAISSON), "porte rouverte en raccourcissant");
				helper.setBlock(fourth, Blocks.STONE);
				helper.assertFalse(setLength(helper, CAISSON, 4), "allonger accepté sur une course occupée");
				helper.assertValueEqual(entity(helper, CAISSON).length(), 2, "longueur changée malgré le refus");
			})
			.thenIdle(10)
			.thenExecute(() -> {
				helper.assertValueEqual(progress(helper, CAISSON), 8, "rideau allongé malgré le refus");
				helper.setBlock(fourth, Blocks.AIR);
				helper.assertTrue(setLength(helper, CAISSON, 4), "allonger refusé sur une course libre");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 16, "rallongée à 4"))
			.thenSucceed();
	}

	// --- 7 à 10. Obstruction --------------------------------------------------------------------------------

	/**
	 * Critère 7 : un bloc dans la course refuse la fermeture (aucune case posée, message avec la distance, la porte reste
	 * ouverte) ; avec une longueur qui s'arrête avant lui, elle ferme.
	 */
	@GameTest(maxTicks = 80)
	public void blockInCourseRefusesClosing(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		helper.setBlock(new BlockPos(3, 3, 3), Blocks.STONE);
		TestPlayers.Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 0, 1), TestPlayers.validName("shutter"), false);
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				click(helper, CAISSON, player);
				helper.assertTrue(isOpen(helper, CAISSON), "fermeture acceptée sur une course occupée");
				helper.assertTrue(player.shown("message.spacecraft.hangar_shutter.blocked"), "refus non annoncé : " + player.overlays);
			})
			.thenIdle(10)
			.thenExecute(() -> {
				helper.assertValueEqual(progress(helper, CAISSON), 0, "rideau posé malgré le refus");
				helper.assertTrue(helper.getBlockState(new BlockPos(3, 3, 3)).is(Blocks.STONE), "bloc de la course touché");
				helper.assertTrue(setLength(helper, CAISSON, 2), "longueur 2 refusée");
				click(helper, CAISSON, player);
				helper.assertFalse(isOpen(helper, CAISSON), "fermeture sur 2 refusée");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 8, "fermée sur 2"))
			.thenExecute(() -> TestPlayers.disconnect(helper, player))
			.thenSucceed();
	}

	/**
	 * Critère 8 : un joueur dans la course n'est jamais chevauché par une case ; la fermeture s'inverse (tout le groupe rouvre,
	 * « Porte obstruée » à qui l'a commandée) ; parti, la porte se ferme en entier.
	 */
	@GameTest(maxTicks = 200)
	public void playerInCourseReopensTheGroup(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		setShutter(helper, CAISSON.east(), ShutterOrientation.DOWN_Z);
		ServerPlayer blocker = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 2, 3));
		TestPlayers.Probe user = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 0, 1), TestPlayers.validName("shutter"), false);
		boolean[] watching = {true};
		helper.onEachTick(() -> {
			if (watching[0]) {
				assertNoCurtainIn(helper, blocker.getBoundingBox(), "joueur dans la course");
			}
		});
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> click(helper, CAISSON, user))
			.thenWaitUntil(() -> helper.assertTrue(isOpen(helper, CAISSON) && isOpen(helper, CAISSON.east()), "groupe pas encore rouvert"))
			.thenExecute(() -> helper.assertTrue(user.shown("message.spacecraft.door.obstructed"), "obstruction non annoncée : " + user.overlays))
			.thenWaitUntil(() -> helper.assertTrue(progress(helper, CAISSON) == 0 && progress(helper, CAISSON.east()) == 0, "rideaux pas rentrés"))
			.thenExecute(() -> {
				watching[0] = false;
				ConstructionTests.remove(helper, blocker);
				click(helper, CAISSON, user);
			})
			.thenWaitUntil(() -> helper.assertTrue(progress(helper, CAISSON) == 16 && progress(helper, CAISSON.east()) == 16, "porte pas fermée"))
			.thenExecute(() -> TestPlayers.disconnect(helper, user))
			.thenSucceed();
	}

	/** Critère 8 : un bloc posé dans la course pendant la fermeture l'inverse ; aucune case ne le remplace. */
	@GameTest(maxTicks = 160)
	public void blockPlacedDuringClosingReopens(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		BlockPos fourth = new BlockPos(3, 2, 3);
		helper.startSequence()
			.thenExecute(() -> click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL)))
			.thenWaitUntil(() -> helper.assertTrue(progress(helper, CAISSON) >= 5, "fermeture pas commencée"))
			.thenExecute(() -> {
				helper.assertTrue(progress(helper, CAISSON) < 12, "fermeture trop avancée pour le test");
				helper.setBlock(fourth, Blocks.STONE);
			})
			.thenWaitUntil(() -> helper.assertTrue(isOpen(helper, CAISSON), "fermeture pas inversée"))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 0, "rideau pas rentré"))
			.thenExecute(() -> helper.assertTrue(helper.getBlockState(fourth).is(Blocks.STONE), "bloc remplacé"))
			.thenSucceed();
	}

	/** Critère 8 : une porte du monde ne se referme pas sur un vaisseau engagé dans sa course (inversion). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void worldDoorDoesNotCloseOnAnEngagedShip(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		BlockPos third = new BlockPos(3, 3, 3);
		helper.setBlock(third, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(third));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertTrue(helper.getBlockState(third).isAir(), "bloc resté dans le monde");
				click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL));
				helper.assertFalse(isOpen(helper, CAISSON), "fermeture refusée (le vaisseau n'est pas un bloc du monde)");
			})
			.thenWaitUntil(() -> helper.assertTrue(isOpen(helper, CAISSON), "la porte se ferme sur le vaisseau"))
			.thenExecute(() -> helper.assertTrue(progress(helper, CAISSON) <= 8, "case posée sur le vaisseau : " + progress(helper, CAISSON)))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 0, "rideau pas rentré"))
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	// --- 11, 12. Groupes ----------------------------------------------------------------------------------

	/**
	 * Critère 9 : trois caissons côte à côte de même orientation ferment et ouvrent ensemble ; un caisson voisin d'une autre
	 * orientation n'en fait pas partie ; régler un membre règle tout le groupe ; propriété « fermée » quand tous sont arrivés.
	 */
	@GameTest(maxTicks = 160)
	public void rowOfThreeClosesTogether(GameTestHelper helper) {
		BlockPos left = new BlockPos(2, 6, 3);
		BlockPos right = new BlockPos(4, 6, 3);
		BlockPos other = new BlockPos(5, 6, 3);
		setShutter(helper, left, ShutterOrientation.DOWN_Z);
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		setShutter(helper, right, ShutterOrientation.DOWN_Z);
		setShutter(helper, other, ShutterOrientation.DOWN_X);
		GridContext context = ConstructionTests.context(helper, CAISSON);
		List<BlockPos> group = HangarShutterGroups.collect(context, helper.absolutePos(CAISSON));
		helper.assertValueEqual(group.size(), 3, "taille du groupe");
		helper.assertFalse(group.contains(helper.absolutePos(other)), "autre orientation dans le groupe");
		helper.assertTrue(setLength(helper, left, 3), "longueur refusée");
		for (BlockPos member : List.of(left, CAISSON, right)) {
			helper.assertValueEqual(entity(helper, member).length(), 3, "longueur de " + member.toShortString());
		}
		helper.assertValueEqual(entity(helper, other).length(), HangarShutterBlock.DEFAULT_LENGTH, "longueur de l'autre porte");
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> click(helper, right, helper.makeMockPlayer(GameType.SURVIVAL)))
			.thenWaitUntil(() -> {
				for (BlockPos member : List.of(left, CAISSON, right)) {
					helper.assertValueEqual(progress(helper, member), 12, "membre " + member.toShortString());
				}
			})
			.thenExecute(() -> {
				helper.assertTrue(isOpen(helper, other) && progress(helper, other) == 0, "l'autre porte a bougé");
				helper.assertTrue(HangarShutterGroups.allClosed(context, group), "groupe pas « fermé »");
				click(helper, left, helper.makeMockPlayer(GameType.SURVIVAL));
				helper.assertFalse(HangarShutterGroups.allClosed(context, group), "groupe « fermé » en s'ouvrant");
			})
			.thenWaitUntil(() -> {
				for (BlockPos member : List.of(left, CAISSON, right)) {
					helper.assertValueEqual(progress(helper, member), 0, "membre ouvert " + member.toShortString());
				}
			})
			.thenSucceed();
	}

	/** Critère 9 : un obstacle chez un seul membre refuse la fermeture de tout le groupe, puis, posé en route, l'inverse. */
	@GameTest(maxTicks = 200)
	public void obstacleOnOneMemberStopsTheWholeDoor(GameTestHelper helper) {
		BlockPos left = new BlockPos(2, 6, 3);
		BlockPos right = new BlockPos(4, 6, 3);
		for (BlockPos member : List.of(left, CAISSON, right)) {
			setShutter(helper, member, ShutterOrientation.DOWN_Z);
		}
		BlockPos rightObstacle = new BlockPos(4, 4, 3);
		BlockPos leftObstacle = new BlockPos(2, 2, 3);
		helper.setBlock(rightObstacle, Blocks.STONE);
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL));
				for (BlockPos member : List.of(left, CAISSON, right)) {
					helper.assertTrue(isOpen(helper, member), "membre parti malgré l'obstacle : " + member.toShortString());
				}
			})
			.thenIdle(6)
			.thenExecute(() -> {
				helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 0, "rideau posé malgré le refus");
				helper.setBlock(rightObstacle, Blocks.AIR);
				click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL));
			})
			.thenWaitUntil(() -> helper.assertTrue(progress(helper, left) >= 5, "fermeture pas commencée"))
			.thenExecute(() -> helper.setBlock(leftObstacle, Blocks.STONE))
			.thenWaitUntil(() -> {
				for (BlockPos member : List.of(left, CAISSON, right)) {
					helper.assertTrue(isOpen(helper, member), "membre pas rouvert : " + member.toShortString());
				}
			})
			.thenWaitUntil(() -> helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 0, "rideaux pas rentrés"))
			.thenSucceed();
	}

	// --- 13. Étanchéité ------------------------------------------------------------------------------------

	/**
	 * Critère 10 : une pièce dont l'ouverture (4 blocs de haut) est fermée par la porte n'est étanche que porte entièrement fermée ;
	 * elle fuit ouverte et pendant le mouvement.
	 */
	@GameTest(skyAccess = true, maxTicks = 200)
	public void sealedOnlyWhenFullyClosed(GameTestHelper helper) {
		BlockPos min = new BlockPos(1, 0, 1);
		BlockPos max = new BlockPos(6, 6, 6);
		BlockPos center = new BlockPos(3, 3, 3);
		PressureTests.shell(helper, min, max, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int y = 1; y <= 4; y++) {
			helper.setBlock(new BlockPos(3, y, 6), Blocks.AIR);
		}
		BlockPos caisson = new BlockPos(3, 5, 6);
		setShutter(helper, caisson, ShutterOrientation.DOWN_Z);
		RoomManager rooms = PressureTests.world(helper);
		long seed = helper.absolutePos(center).asLong();
		helper.onEachTick(() -> rooms.requestSeed(seed, helper.getLevel().getGameTime()));
		Room open = PressureTests.compute(helper, center);
		helper.assertTrue(open == null || !open.isSealed(), "pièce ouverte étanche : " + open);
		boolean[] sawLeakWhileMoving = new boolean[1];
		long[] closedAt = new long[1];
		helper.startSequence()
			.thenExecute(() -> click(helper, caisson, helper.makeMockPlayer(GameType.SURVIVAL)))
			.thenWaitUntil(() -> helper.assertTrue(progress(helper, caisson) >= 10, "fermeture pas avancée"))
			.thenExecute(() -> {
				Room room = PressureTests.compute(helper, center);
				helper.assertTrue(room == null || !room.isSealed(), "étanche pendant la fermeture : " + room);
				sawLeakWhileMoving[0] = true;
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, caisson), 16, "porte pas fermée"))
			.thenExecute(() -> closedAt[0] = PressureTests.now(helper))
			.thenWaitUntil(() -> {
				Room room = rooms.roomAt(seed);
				helper.assertTrue(room != null && room.isSealed() && room.volume() == 4 * 5 * 4, "porte fermée, pièce : " + room);
			})
			.thenExecute(() -> {
				PressureTests.assertWithin(helper, closedAt[0], 5, "étanchéité après la fermeture");
				click(helper, caisson, helper.makeMockPlayer(GameType.SURVIVAL));
			})
			.thenWaitUntil(() -> helper.assertTrue(progress(helper, caisson) <= 15, "ouverture pas commencée"))
			.thenExecute(() -> {
				Room room = PressureTests.compute(helper, center);
				helper.assertTrue(room == null || room.status() == RoomStatus.LEAKING || !room.isSealed(), "étanche en s'ouvrant : " + room);
				helper.assertTrue(sawLeakWhileMoving[0], "fuite pendant la fermeture non vérifiée");
			})
			.thenSucceed();
	}

	// --- 24. Redstone ---------------------------------------------------------------------------------------

	/**
	 * Critère 16 : la redstone est sans effet tant que le réglage est coupé (ni {@code powered}, ni ouverture) ; activé, le signal
	 * présent est pris au tick suivant (ouverture), et sa perte referme la porte.
	 */
	@GameTest(maxTicks = 200)
	public void redstoneIgnoredUntilEnabled(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		BlockPos source = CAISSON.above();
		helper.startSequence()
			.thenExecute(() -> click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL)))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 16, "porte pas fermée"))
			.thenExecute(() -> helper.setBlock(source, Blocks.REDSTONE_BLOCK))
			.thenIdle(10)
			.thenExecute(() -> {
				helper.assertFalse(helper.getBlockState(CAISSON).getValue(HangarShutterBlock.POWERED), "signal retenu sans le réglage");
				helper.assertFalse(isOpen(helper, CAISSON), "porte ouverte par la redstone sans le réglage");
				helper.assertValueEqual(progress(helper, CAISSON), 16, "rideau bougé sans le réglage");
				helper.assertTrue(entity(helper, CAISSON).setReactsToRedstone(true), "réglage non changé");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 0, "signal présent pas pris au réglage"))
			.thenExecute(() -> {
				helper.assertTrue(helper.getBlockState(CAISSON).getValue(HangarShutterBlock.POWERED), "signal non retenu");
				helper.setBlock(source, Blocks.AIR);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 16, "porte pas refermée sans signal"))
			.thenSucceed();
	}

	/**
	 * Redstone : une fermeture due à la perte du signal, refusée parce que la course est occupée, reste demandée et reprend
	 * d'elle-même quand la course se libère (la porte ne reste pas ouverte sans signal).
	 */
	@GameTest(maxTicks = 200)
	public void redstoneClosingResumesWhenTheCourseClears(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		BlockPos source = CAISSON.above();
		BlockPos obstacle = new BlockPos(3, 4, 3);
		helper.startSequence()
			.thenExecute(() -> {
				entity(helper, CAISSON).setReactsToRedstone(true);
				helper.setBlock(source, Blocks.REDSTONE_BLOCK);
			})
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(CAISSON).getValue(HangarShutterBlock.POWERED), "signal non retenu"))
			.thenExecute(() -> {
				helper.setBlock(obstacle, Blocks.STONE);
				helper.setBlock(source, Blocks.AIR);
			})
			.thenIdle(12)
			.thenExecute(() -> {
				helper.assertTrue(isOpen(helper, CAISSON), "fermeture acceptée sur une course occupée");
				helper.assertValueEqual(progress(helper, CAISSON), 0, "rideau posé malgré l'obstacle");
				helper.setBlock(obstacle, Blocks.AIR);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 16, "fermeture pas reprise"))
			.thenSucceed();
	}

	// --- 14 à 18. Construction, dégâts, casse ----------------------------------------------------------------

	/** Cases protégées pour la casse (protection consultée par les outils), comme {@code TallDoorGameTests}. */
	private static final Set<BlockPos> DENIED_BREAK = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED_BREAK.contains(pos));
	}

	private static Map<Item, Integer> counts(Player player, Map<Item, Integer> list) {
		Map<Item, Integer> counts = new HashMap<>();
		for (Item item : list.keySet()) {
			counts.put(item, ConstructionTests.count(player, item));
		}
		return counts;
	}

	static int groundItems(GameTestHelper helper) {
		int total = 0;
		AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(8, 8, 8)))).inflate(3.0);
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
			total += entity.getItem().getCount();
		}
		return total;
	}

	/** {@code ticks} ticks de meuleuse à main sur la face sud de la case relative {@code relative}. */
	private static void grindAimed(GameTestHelper helper, ServerPlayer player, BlockPos relative, int ticks) {
		BlockPos pos = helper.absolutePos(relative);
		for (int tick = 0; tick < ticks; tick++) {
			ToolTargets.set(player, new ToolTarget.World(pos, Direction.SOUTH, Vec3.atCenterOf(pos).add(0.0, 0.0, 0.5)));
			ItemStack stack = player.getMainHandItem();
			stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - tick);
		}
	}

	/** Séquence qui ferme la porte du caisson relatif (clic) et attend son rideau de {@code quarters} quarts. */
	static GameTestSequence closed(GameTestHelper helper, BlockPos caisson, int quarters) {
		return helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> click(helper, caisson, helper.makeMockPlayer(GameType.SURVIVAL)))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, caisson), quarters, "porte pas fermée"));
	}

	/**
	 * Critère 11 et décision 5 : toute opération visée sur le rideau s'applique au caisson. Lecture et fonctionnement par le
	 * rideau ; meuleuse à main pointée sur le rideau : protection consultée sur le caisson ; paliers du rideau recopiés du caisson
	 * (entrée sur le caisson seulement) ; soudure par le rideau ; meulage complet par la pointe : la porte et tout le rideau
	 * disparaissent, la liste est rendue exactement une fois, rien au sol.
	 */
	@GameTest(maxTicks = 200)
	public void toolsOnTheCurtainWorkTheCaisson(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 5));
		Map<Item, Integer> list = ConstructionTests.listOf(ModBlocks.HANGAR_SHUTTER);
		closed(helper, CAISSON, 16).thenExecute(() -> {
			try {
				GridContext context = ConstructionTests.context(helper, CAISSON);
				BlockPos caisson = helper.absolutePos(CAISSON);
				BlockPos tip = helper.absolutePos(cell(helper, CAISSON, 4));
				ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.HANGAR_SHUTTER);
				helper.assertValueEqual(ConstructionService.read(context, tip), ConstructionService.read(context, caisson), "lecture par le rideau");
				helper.assertTrue(context.isFunctional(tip), "rideau d'une porte complète jugé hors service");
				Map<Item, Integer> before = counts(player, list);
				// Meuleuse à main sur le rideau : la protection du caisson l'arrête, celle de la seule case visée non (deux joueurs :
				// l'accord d'une cible est gardé par session).
				ServerPlayer guarded = ConstructionTests.survivalPlayer(helper, new BlockPos(4, 1, 5));
				guarded.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
				DENIED_BREAK.add(caisson);
				grindAimed(helper, guarded, cell(helper, CAISSON, 2), 20);
				ConstructionTests.remove(helper, guarded);
				helper.assertTrue(BuildStage.isComplete(helper.getBlockState(CAISSON)), "caisson protégé meulé par son rideau");
				DENIED_BREAK.remove(caisson);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
				DENIED_BREAK.add(helper.absolutePos(cell(helper, CAISSON, 2)));
				grindAimed(helper, player, cell(helper, CAISSON, 2), 20);
				DENIED_BREAK.remove(helper.absolutePos(cell(helper, CAISSON, 2)));
				ConstructionState ground = ConstructionTests.read(helper, CAISSON);
				helper.assertTrue(ground != null && ground.integrity() < def.maxIntegrity(), "meulage par le rideau refusé : " + ground);
				BuildStage stage = BuildStage.of(helper.getBlockState(CAISSON));
				helper.assertTrue(stage != BuildStage.COMPLETE, "palier du caisson inchangé");
				for (int k = 1; k <= 4; k++) {
					BlockPos at = cell(helper, CAISSON, k);
					helper.assertValueEqual(BuildStage.of(helper.getBlockState(at)), stage, "palier recopié sur la case " + k);
					helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(at)) == null, "entrée sur la case " + k);
				}
				// Soudure par la première case du rideau, avec ce que la meuleuse a rendu.
				player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
				PlayerComponentSource source = new PlayerComponentSource(player);
				ConstructionRules.WeldResult welded = ConstructionTests.weld(context, helper.absolutePos(cell(helper, CAISSON, 1)), source, 4000);
				helper.assertTrue(welded != null && BuildStage.isComplete(helper.getBlockState(CAISSON)), "soudure par le rideau : " + welded);
				for (int k = 1; k <= 4; k++) {
					helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell(helper, CAISSON, k))), BuildStage.COMPLETE, "case " + k + " ressoudée");
				}
				helper.assertValueEqual(counts(player, list), before, "soudure : rendu de la meuleuse consommé exactement");
				// Meulage complet par la pointe : tout disparaît, la liste entière est rendue une fois.
				ConstructionTests.grind(context, tip, source, player, 20_000);
				helper.assertTrue(helper.getBlockState(CAISSON).isAir(), "caisson resté");
				helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 0, "rideau resté après le meulage");
				helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), caisson) == null, "entrée restée");
				for (Map.Entry<Item, Integer> entry : list.entrySet()) {
					helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), before.get(entry.getKey()) + entry.getValue(),
						"rendu une fois : " + entry.getKey());
				}
				helper.assertValueEqual(groundItems(helper), 0, "objets au sol");
			} finally {
				DENIED_BREAK.clear();
				ConstructionTests.remove(helper, player);
			}
		}).thenSucceed();
	}

	/**
	 * Critère 11 (monde) : le rideau est incassable à la main en survie ; en créatif, casser une case du rideau retire la porte
	 * entière (caisson et rideau), sans aucun objet ni entrée restée.
	 */
	@GameTest(maxTicks = 120)
	public void creativeBreakOfACurtainCellRemovesTheDoor(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		closed(helper, CAISSON, 16).thenExecute(() -> {
			ServerLevel level = helper.getLevel();
			BlockPos second = helper.absolutePos(cell(helper, CAISSON, 2));
			ServerPlayer survivor = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 5));
			ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 1, 5));
			try {
				helper.assertValueEqual(level.getBlockState(second).getDestroyProgress(survivor, level, second), 0.0F, "progression de casse à la main");
				creative.gameMode.handleBlockBreakAction(second, ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, Direction.SOUTH,
					level.getMaxY(), 1);
				helper.assertTrue(helper.getBlockState(CAISSON).isAir(), "caisson resté après la casse du rideau");
				helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 0, "rideau resté");
				helper.assertTrue(ChunkConstructionStore.get(level, helper.absolutePos(CAISSON)) == null, "entrée restée");
				helper.assertValueEqual(groundItems(helper), 0, "objets lâchés");
				helper.assertValueEqual(ConstructionTests.count(creative, ModBlocks.HANGAR_SHUTTER.asItem()), 0, "objet de porte donné");
			} finally {
				ConstructionTests.remove(helper, survivor);
				ConstructionTests.remove(helper, creative);
			}
		}).thenSucceed();
	}

	/**
	 * Critère 11 (bord) : deux portes fermées assemblées sur un pont ; en créatif, casser une case du rideau de l'une retire toute
	 * la porte, casser le caisson de l'autre retire tout son rideau ; rien n'est rendu, aucune entrée ne reste, le pont reste
	 * d'un seul tenant.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void creativeBreakOfACurtainCellRemovesTheDoorOnBoard(GameTestHelper helper) {
		BlockPos first = new BlockPos(2, 6, 3);
		BlockPos second = new BlockPos(4, 6, 3);
		for (int x = 1; x <= 5; x++) {
			helper.setBlock(new BlockPos(x, 1, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		setShutter(helper, first, ShutterOrientation.DOWN_Z);
		setShutter(helper, second, ShutterOrientation.DOWN_Z);
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				click(helper, first, helper.makeMockPlayer(GameType.SURVIVAL));
				click(helper, second, helper.makeMockPlayer(GameType.SURVIVAL));
			})
			.thenWaitUntil(() -> helper.assertTrue(progress(helper, first) == 16 && progress(helper, second) == 16, "portes pas fermées"))
			.thenExecute(() -> {
				ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)));
				helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
				ShipEntity ship = result.ship();
				ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 2, 6));
				try {
					BlockPos firstLocal = PressureTests.local(helper, ship, first);
					BlockPos secondLocal = PressureTests.local(helper, ship, second);
					helper.assertTrue(ship.getBlockState(firstLocal.below(4)).is(ModBlocks.HANGAR_SHUTTER_CURTAIN), "rideau pas assemblé");
					ShipInteractionService.handle(creative, ShipInteractGameTests.action(ship, firstLocal.below(2), Direction.SOUTH,
						ShipInteractPayload.Action.START_BREAK));
					ShipInteractionService.handle(creative, ShipInteractGameTests.action(ship, secondLocal, Direction.SOUTH,
						ShipInteractPayload.Action.START_BREAK));
					for (BlockPos caisson : List.of(firstLocal, secondLocal)) {
						for (int k = 0; k <= 4; k++) {
							helper.assertTrue(ship.getBlockState(caisson.below(k)).isAir(), "case restée à bord : " + caisson.below(k).toShortString());
						}
						helper.assertTrue(ship.getConstructionState(caisson) == null, "entrée restée à bord");
					}
					helper.assertTrue(!ship.isRemoved() && ship.getStorage().blockCount() == 5, "pont scindé ou abîmé : " + ship.getStorage().blockCount());
					helper.assertValueEqual(groundItems(helper), 0, "objets lâchés");
					helper.assertValueEqual(ConstructionTests.count(creative, ModBlocks.HANGAR_SHUTTER.asItem()), 0, "objet de porte donné");
				} finally {
					ConstructionTests.remove(helper, creative);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Critère 11 : une explosion vanilla contre le rideau touche le caisson une seule fois, par la case la plus proche du centre
	 * (pas la somme des cases).
	 */
	@GameTest(maxTicks = 120)
	public void explosionOnTheCurtainHitsTheCaissonOnce(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		closed(helper, CAISSON, 16).thenExecute(() -> {
			Vec3 center = Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 2, 4)));
			float radius = 3.0F;
			float expected = 0.0F;
			for (int k = 0; k <= 4; k++) {
				Vec3 at = Vec3.atCenterOf(helper.absolutePos(CAISSON.below(k)));
				expected = Math.max(expected, ExplosionDamage.points(at.distanceTo(center), radius));
			}
			ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.HANGAR_SHUTTER);
			helper.assertTrue(expected > 0.0F && expected < def.maxIntegrity(), "dégâts attendus hors bornes : " + expected);
			helper.getLevel().explode(null, center.x, center.y, center.z, radius, Level.ExplosionInteraction.TNT);
			ConstructionState state = ConstructionTests.read(helper, CAISSON);
			helper.assertTrue(state != null && Math.abs(def.maxIntegrity() - state.integrity() - expected) < 1.0e-2,
				"intégrité perdue : " + (state == null ? "porte détruite" : def.maxIntegrity() - state.integrity()) + ", attendu " + expected);
			for (int k = 1; k <= 4; k++) {
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell(helper, CAISSON, k))), BuildStage.of(helper.getBlockState(CAISSON)),
					"palier de la case " + k + " après l'explosion");
			}
		}).thenSucceed();
	}

	/** Critère 10 et décision 6 : caisson partiel, porte fermée : le rideau est partiel (palier recopié) et la pièce fuit. */
	@GameTest(skyAccess = true, maxTicks = 200)
	public void partialCaissonMakesTheCurtainLeak(GameTestHelper helper) {
		BlockPos center = new BlockPos(3, 3, 3);
		PressureTests.shell(helper, new BlockPos(1, 0, 1), new BlockPos(6, 6, 6), ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int y = 1; y <= 4; y++) {
			helper.setBlock(new BlockPos(3, y, 6), Blocks.AIR);
		}
		BlockPos caisson = new BlockPos(3, 5, 6);
		setShutter(helper, caisson, ShutterOrientation.DOWN_Z);
		RoomManager rooms = PressureTests.world(helper);
		long seed = helper.absolutePos(center).asLong();
		helper.onEachTick(() -> rooms.requestSeed(seed, helper.getLevel().getGameTime()));
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.HANGAR_SHUTTER);
		closed(helper, caisson, 16)
			.thenWaitUntil(() -> helper.assertTrue(rooms.roomAt(seed) != null && rooms.roomAt(seed).isSealed(), "pièce fermée pas étanche"))
			.thenExecute(() -> {
				int last = def.unitCount() - 1;
				GridContext context = ConstructionTests.context(helper, caisson);
				helper.assertTrue(ConstructionService.set(context, helper.absolutePos(cell(helper, caisson, 3)),
					new ConstructionState(last, def.cumulative(last))), "état imposé refusé par le rideau");
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(caisson)), BuildStage.PARTIAL, "caisson partiel");
				for (int k = 1; k <= 4; k++) {
					helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell(helper, caisson, k))), BuildStage.PARTIAL, "case " + k + " partielle");
				}
			})
			.thenWaitUntil(() -> {
				Room room = rooms.roomAt(seed);
				helper.assertTrue(room == null || !room.isSealed(), "porte partielle étanche : " + room);
			})
			.thenExecute(() -> ConstructionService.set(ConstructionTests.context(helper, caisson), helper.absolutePos(caisson), ConstructionRules.full(def)))
			.thenWaitUntil(() -> helper.assertTrue(rooms.roomAt(seed) != null && rooms.roomAt(seed).isSealed(), "porte complétée pas étanche"))
			.thenSucceed();
	}

	/**
	 * Un caisson sous son seuil critique est figé : le rideau ne bouge plus (même en pleine fermeture) et un clic (sur le rideau)
	 * est refusé avec le message P4 ; réparé, il reprend.
	 */
	@GameTest(maxTicks = 200)
	public void belowCriticalTheDoorIsFrozen(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.HANGAR_SHUTTER);
		TestPlayers.Probe user = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 0, 1), TestPlayers.validName("shutter"), false);
		int[] frozenAt = new int[1];
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> click(helper, CAISSON, user))
			.thenWaitUntil(() -> helper.assertTrue(progress(helper, CAISSON) >= 6, "fermeture pas commencée"))
			.thenExecute(() -> {
				int critical = def.criticalUnit();
				ConstructionService.set(ConstructionTests.context(helper, CAISSON), helper.absolutePos(CAISSON),
					new ConstructionState(critical, def.cumulative(critical)));
				helper.assertFalse(ConstructionTests.context(helper, CAISSON).isFunctional(helper.absolutePos(CAISSON)), "caisson encore fonctionnel");
				frozenAt[0] = progress(helper, CAISSON);
			})
			.thenIdle(12)
			.thenExecute(() -> {
				helper.assertValueEqual(progress(helper, CAISSON), frozenAt[0], "rideau bougé hors service");
				user.clearMessages();
				click(helper, cell(helper, CAISSON, 1), user);
				helper.assertFalse(isOpen(helper, CAISSON), "clic accepté hors service");
				helper.assertTrue(user.shown("message.spacecraft.construction.not_functional"), "refus non annoncé : " + user.overlays);
				ConstructionService.set(ConstructionTests.context(helper, CAISSON), helper.absolutePos(CAISSON), ConstructionRules.full(def));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 16, "fermeture pas reprise après réparation"))
			.thenExecute(() -> TestPlayers.disconnect(helper, user))
			.thenSucceed();
	}

	// --- 19 à 22. Vaisseaux ---------------------------------------------------------------------------------

	/** Avancement du rideau d'un caisson de vaisseau (case locale). */
	static int progress(ShipEntity ship, BlockPos local) {
		return HangarShutterBlock.progress(ship.getBlockState(local), local, ship::getBlockState);
	}

	static void click(ShipEntity ship, BlockPos local, Player player) {
		GridContext context = ship.gridContext();
		BlockState state = ship.getBlockState(local);
		if (context == null || !(state.getBlock() instanceof HangarShutterBlock caisson)) {
			throw new AssertionError("pas de caisson à bord en " + local.toShortString() + " : " + state);
		}
		caisson.useInGrid(context, state, local, player, new BlockHitResult(Vec3.atCenterOf(local), Direction.SOUTH, local, false));
	}

	/** Nombre de cases de rideau entièrement ou partiellement déroulées sous le caisson de vaisseau (sortie vers le bas). */
	private static int cells(ShipEntity ship, BlockPos local) {
		int count = 0;
		for (int k = 1; k <= HangarShutterBlock.MAX_LENGTH && ship.getBlockState(local.below(k)).is(ModBlocks.HANGAR_SHUTTER_CURTAIN); k++) {
			count++;
		}
		return count;
	}

	/**
	 * Critère 12 et 19 : à bord, la porte se ferme et se rouvre ; la masse et le centre de masse du vaisseau ne changent pas
	 * (rideau sans masse, à 1e-9 près) ; la coque (échantillons de collision) n'est refaite que lorsqu'une case apparaît ou
	 * disparaît, jamais pour un quart de case (même forme de collision) ; l'hôte des block entities n'est pas refait.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void onBoardClosesOpensAndKeepsTheHost(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 0), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 5, 0), TopologyTests.armor());
		BlockPos caisson = new BlockPos(1, 5, 0);
		storage.setBlockState(caisson, shutter(ShutterOrientation.DOWN_Z));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 9, 2));
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		double[] mass = new double[1];
		org.joml.Vector3d center = new org.joml.Vector3d();
		int[] version = new int[1];
		int[] hullChanges = new int[1];
		int[] cellChanges = new int[1];
		Object[] lastHull = new Object[1];
		int[] lastCells = new int[1];
		boolean[] watching = new boolean[1];
		helper.onEachTick(() -> {
			if (!watching[0] || ship.isRemoved()) {
				return;
			}
			helper.assertTrue(Math.abs(ship.getMass() - mass[0]) < 1.0e-9, "masse " + ship.getMass() + " ≠ " + mass[0]);
			helper.assertTrue(ship.getCenterOfMass().distance(center) < 1.0e-9, "centre de masse déplacé : " + ship.getCenterOfMass());
			Object hull = ship.getCollisionBody().hull();
			int count = cells(ship, caisson);
			if (hull != lastHull[0]) {
				hullChanges[0]++;
				helper.assertTrue(count != lastCells[0], "coque refaite sans nouvelle case (" + count + " cases)");
			}
			if (count != lastCells[0]) {
				cellChanges[0]++;
			}
			lastHull[0] = hull;
			lastCells[0] = count;
		});
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				helper.assertTrue(ship.blockEntityHost() != null && ship.blockEntityHost().isLoaded(), "hôte des block entities chargé");
				version[0] = ship.blockEntityHost().version();
				mass[0] = ship.getMass();
				center.set(ship.getCenterOfMass());
				lastHull[0] = ship.getCollisionBody().hull();
				lastCells[0] = 0;
				watching[0] = true;
				click(ship, caisson, player);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(ship, caisson), 16, "porte de bord pas fermée"))
			.thenExecute(() -> {
				helper.assertValueEqual(cells(ship, caisson), 4, "cases de bord");
				helper.assertTrue(ship.getBlockState(caisson.below(4)).getValue(HangarShutterCurtainBlock.EXTENT) == HangarShutterCurtainBlock.FULL,
					"pointe pas déroulée");
				click(ship, caisson, player);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(ship, caisson), 0, "porte de bord pas rouverte"))
			.thenExecute(() -> {
				watching[0] = false;
				helper.assertTrue(hullChanges[0] >= 1 && hullChanges[0] <= cellChanges[0] && cellChanges[0] <= 8,
					"coques refaites : " + hullChanges[0] + ", changements de cases : " + cellChanges[0]);
				helper.assertValueEqual(ship.blockEntityHost().version(), version[0], "version de l'hôte après une fermeture et une ouverture");
				com.spacecraft.SpaceCraft.LOGGER.info("[Porte de hangar] à bord : {} coques refaites pour {} cases posées ou retirées (32 quarts)", hullChanges[0],
					cellChanges[0]);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Décision 2 (bord) : une porte de vaisseau ne se ferme pas dans un bloc du monde ni dans un autre vaisseau qui occupe
	 * l'emplacement d'une case de sa course : la fermeture s'inverse, rien n'est posé dessus.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void onBoardDoorDoesNotCloseIntoTheWorld(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos caisson = new BlockPos(0, 0, 0);
		storage.setBlockState(caisson, shutter(ShutterOrientation.DOWN_Z));
		storage.setBlockState(new BlockPos(1, 0, 0), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 7, 3));
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		BlockPos[] third = new BlockPos[1];
		ShipEntity[] other = new ShipEntity[1];
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				third[0] = BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(caisson.below(3))));
				helper.getLevel().setBlockAndUpdate(third[0], Blocks.STONE.defaultBlockState());
				click(ship, caisson, player);
				helper.assertFalse(ship.getBlockState(caisson).getValue(HangarShutterBlock.OPEN), "fermeture refusée (le monde n'est pas à bord)");
			})
			.thenWaitUntil(() -> helper.assertTrue(ship.getBlockState(caisson).getValue(HangarShutterBlock.OPEN), "la porte de bord se ferme dans le monde"))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(ship, caisson), 0, "rideau de bord pas rentré"))
			.thenExecute(() -> {
				helper.assertTrue(helper.getLevel().getBlockState(third[0]).is(Blocks.STONE), "bloc du monde touché");
				helper.getLevel().setBlockAndUpdate(third[0], Blocks.AIR.defaultBlockState());
				ShipBlockStorage single = new ShipBlockStorage();
				single.setBlockState(BlockPos.ZERO, TopologyTests.armor());
				other[0] = ShipEntity.create(helper.getLevel(), single, third[0]);
				helper.assertTrue(helper.getLevel().addFreshEntity(other[0]), "ajout du second vaisseau");
			})
			.thenIdle(2)
			.thenExecute(() -> click(ship, caisson, player))
			.thenWaitUntil(() -> helper.assertTrue(ship.getBlockState(caisson).getValue(HangarShutterBlock.OPEN), "la porte de bord se ferme dans un autre vaisseau"))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(ship, caisson), 0, "rideau de bord pas rentré (vaisseau)"))
			.thenExecute(() -> {
				other[0].discard();
				click(ship, caisson, player);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(ship, caisson), 16, "porte de bord pas fermée sur une course libre"))
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	/**
	 * Critère 13 : une porte fermée s'assemble avec son rideau (dans le stockage, sans entrée de construction) ; le vaisseau
	 * couché d'un quart de tour se désassemble : caisson et rideau reviennent tournés ensemble, et la porte se rouvre puis se
	 * referme normalement.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 240)
	public void assemblyWithClosedCurtainAndTurnedDisassembly(GameTestHelper helper) {
		BlockPos caisson = new BlockPos(3, 5, 3);
		helper.setBlock(caisson.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(new BlockPos(2, 1, 3), ModBlocks.HEAVY_ARMOR_BLOCK);
		setShutter(helper, caisson, ShutterOrientation.DOWN_Z);
		BlockPos[] found = new BlockPos[1];
		AxisRotation[] turn = new AxisRotation[1];
		closed(helper, caisson, 16).thenExecute(() -> {
			helper.assertTrue(helper.getBlockState(new BlockPos(3, 1, 3)).is(ModBlocks.HANGAR_SHUTTER_CURTAIN), "pointe contre le bloc lourd");
			ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(caisson.above()));
			helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
			ShipEntity ship = result.ship();
			BlockPos local = PressureTests.local(helper, ship, caisson);
			helper.assertValueEqual(progress(ship, local), 16, "rideau à bord");
			for (int k = 1; k <= 4; k++) {
				helper.assertTrue(ship.getConstructionState(local.below(k)) == null, "entrée sur la case " + k + " à bord");
			}
			helper.assertValueEqual(curtainCells(helper, new BlockPos(0, 0, 0), new BlockPos(7, 7, 7)), 0, "rideau resté dans le monde");
			Quaterniond tilt = new Quaterniond().rotationX(Math.PI / 2.0);
			ship.setPose(ship.getTransform().position(), tilt);
			turn[0] = AxisRotation.nearest(tilt);
			ShipOperationResult back = ShipDisassembler.disassemble(ship);
			helper.assertTrue(back.success(), "désassemblage couché refusé : " + back.message().getString());
			for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(0, 0, 0)), helper.absolutePos(new BlockPos(7, 7, 7)))) {
				if (helper.getLevel().getBlockState(pos).is(ModBlocks.HANGAR_SHUTTER)) {
					// GameTestHelper#relativePos tourne d'un demi-tour un test sans rotation : position relative par différence.
					found[0] = pos.immutable().subtract(helper.absolutePos(BlockPos.ZERO));
				}
			}
			helper.assertTrue(found[0] != null, "caisson absent après le désassemblage");
			ShutterOrientation orientation = HangarShutterBlock.orientation(helper.getBlockState(found[0]));
			helper.assertValueEqual(orientation, ShutterOrientation.DOWN_Z.rotated(turn[0]), "orientation tournée");
			helper.assertValueEqual(orientation.exit(), turn[0].apply(Direction.DOWN), "sortie tournée");
			assertCurtain(helper, found[0], 4, 4, "rideau revenu tourné");
		})
			.thenIdle(3)
			.thenExecute(() -> {
				helper.assertValueEqual(progress(helper, found[0]), 16, "rideau du désassemblage retiré");
				click(helper, found[0], helper.makeMockPlayer(GameType.SURVIVAL));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, found[0]), 0, "porte désassemblée pas rouverte"))
			.thenExecute(() -> click(helper, found[0], helper.makeMockPlayer(GameType.SURVIVAL)))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, found[0]), 16, "porte désassemblée pas refermée"))
			.thenSucceed();
	}

	// --- 25, 26. Logique, terminal, pipette ---------------------------------------------------------------------

	private static com.spacecraft.logic.ActionService.Result act(com.spacecraft.content.blockentity.SEBlockEntity source,
		com.spacecraft.content.blockentity.SEBlockEntity target, String action, com.spacecraft.logic.ActionArg arg) {
		GridContext context = source.gridContext();
		if (context == null) {
			throw new AssertionError("source hors de toute grille : " + source);
		}
		return com.spacecraft.logic.ActionService.perform(context, new com.spacecraft.logic.Agent.BlockAgent(source),
			new com.spacecraft.logic.ActionSlot(new com.spacecraft.logic.ActionTarget.BlockRef(target.blockId()), action, arg));
	}

	private static double property(com.spacecraft.content.blockentity.SEBlockEntity target, String id) {
		return com.spacecraft.logic.PropertyRegistry.read(target, id).orElse(-1.0);
	}

	/**
	 * Critère 16 : actions {@code open}, {@code close}, {@code toggle}, {@code set_length} (1 à 12, tout le groupe),
	 * {@code redstone_toggle} et propriétés {@code open}, {@code closed}, {@code length}, {@code redstone} justes ; une fermeture
	 * dont la course est occupée est refusée ; au terminal, une entrée par caisson (le rideau n'en a pas) ; réglage de la longueur
	 * par l'écran de configuration (tout le groupe).
	 */
	@GameTest(maxTicks = 300)
	public void logicActionsAndTerminal(GameTestHelper helper) {
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		setShutter(helper, CAISSON.east(), ShutterOrientation.DOWN_Z);
		helper.setBlock(CAISSON.above(), ModBlocks.BATTERY);
		var source = helper.getBlockEntity(CAISSON.above(), com.spacecraft.content.blockentity.BatteryBlockEntity.class);
		HangarShutterBlockEntity target = entity(helper, CAISSON);
		com.spacecraft.logic.ActionArg none = com.spacecraft.logic.ActionArg.NONE;
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertValueEqual(property(target, "open"), 1.0, "propriété open (posée ouverte)");
				helper.assertValueEqual(property(target, "closed"), 0.0, "propriété closed (posée ouverte)");
				helper.assertValueEqual(property(target, "length"), (double) HangarShutterBlock.DEFAULT_LENGTH, "propriété length");
				helper.assertValueEqual(property(target, "redstone"), 0.0, "propriété redstone");
				helper.assertValueEqual(act(source, target, "set_length", new com.spacecraft.logic.ActionArg.Num(13)),
					com.spacecraft.logic.ActionService.Result.BAD_ARG, "longueur 13");
				helper.assertValueEqual(act(source, target, "set_length", new com.spacecraft.logic.ActionArg.Num(3)),
					com.spacecraft.logic.ActionService.Result.OK, "longueur 3");
				helper.assertValueEqual(entity(helper, CAISSON.east()).length(), 3, "longueur du voisin du groupe");
				helper.assertValueEqual(act(source, target, "close", none), com.spacecraft.logic.ActionService.Result.OK, "action close");
				helper.assertValueEqual(property(target, "open"), 0.0, "propriété open en fermeture");
				helper.assertValueEqual(property(target, "closed"), 0.0, "propriété closed en fermeture");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(property(target, "closed"), 1.0, "propriété closed"))
			.thenExecute(() -> {
				helper.assertValueEqual(progress(helper, CAISSON), 12, "fermée sur 3");
				helper.assertValueEqual(progress(helper, CAISSON.east()), 12, "voisin fermé sur 3");
				helper.assertValueEqual(act(source, target, "toggle", none), com.spacecraft.logic.ActionService.Result.OK, "action toggle");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 0, "ouverte par toggle"))
			.thenExecute(() -> {
				helper.setBlock(cell(helper, CAISSON.east(), 2), Blocks.STONE);
				helper.assertTrue(act(source, target, "close", none) != com.spacecraft.logic.ActionService.Result.OK,
					"fermeture acceptée sur une course occupée");
				helper.assertTrue(isOpen(helper, CAISSON), "porte partie malgré le refus");
				helper.setBlock(cell(helper, CAISSON.east(), 2), Blocks.AIR);
				helper.assertValueEqual(act(source, target, "redstone_toggle", none), com.spacecraft.logic.ActionService.Result.OK, "redstone_toggle");
				helper.assertValueEqual(property(target, "redstone"), 1.0, "propriété redstone activée");
				long caissons = com.spacecraft.logic.terminal.ConstructView.snapshot(ConstructionTests.context(helper, CAISSON), null, null).entries().stream()
					.filter(entry -> entry.block() == ModBlocks.HANGAR_SHUTTER).count();
				helper.assertValueEqual(caissons, 2L, "caissons au terminal");
				ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 0, 1));
				try {
					helper.assertTrue(target.configure(player, HangarShutterBlockEntity.FIELD_LENGTH, new ConfigValue.Num(2)), "longueur réglée à l'écran");
					helper.assertValueEqual(entity(helper, CAISSON.east()).length(), 2, "longueur du groupe réglée à l'écran");
					helper.assertValueEqual(target.configValue(HangarShutterBlockEntity.FIELD_LENGTH), new ConfigValue.Num(2), "valeur à l'écran");
				} finally {
					ConstructionTests.remove(helper, player);
				}
				helper.assertValueEqual(act(source, target, "open", none), com.spacecraft.logic.ActionService.Result.NO_EFFECT, "open déjà ouverte");
				helper.assertValueEqual(act(source, target, "close", none), com.spacecraft.logic.ActionService.Result.OK, "action close");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 8, "fermée sur 2"))
			.thenExecute(() -> helper.assertValueEqual(act(source, target, "open", none), com.spacecraft.logic.ActionService.Result.OK, "action open"))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 0, "ouverte par open"))
			.thenSucceed();
	}

	/**
	 * Pipette de l'outil de construction sur une case du rideau : la porte de hangar est sélectionnée, à l'orientation du caisson
	 * ; le rideau lui-même n'est jamais sélectionnable ; le bloc choisi (clic molette) d'une case du rideau est l'objet de la porte.
	 */
	@GameTest(maxTicks = 100)
	public void pipetteOnTheCurtainSelectsTheCaisson(GameTestHelper helper) {
		BlockPos caisson = new BlockPos(3, 3, 3);
		setShutter(helper, caisson, ShutterOrientation.EAST_Y);
		entity(helper, caisson).applyLength(2);
		closed(helper, caisson, 8).thenExecute(() -> {
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 6));
			try {
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
				helper.assertFalse(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND,
					BuiltInRegistries.BLOCK.getKey(ModBlocks.HANGAR_SHUTTER_CURTAIN), ConstructionSelectPayload.AUTO), "rideau sélectionnable");
				BlockPos curtain = helper.absolutePos(cell(helper, caisson, 2));
				helper.assertTrue(helper.getLevel().getBlockState(curtain).is(ModBlocks.HANGAR_SHUTTER_CURTAIN), "pas de rideau visé");
				player.setShiftKeyDown(true);
				player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
					new BlockHitResult(Vec3.atCenterOf(curtain).add(0.0, 0.5, 0.0), Direction.UP, curtain, false)));
				com.spacecraft.content.item.ConstructionSelection selection = ConstructionToolItem.selection(player.getMainHandItem());
				helper.assertTrue(selection != null && selection.block().equals(BuiltInRegistries.BLOCK.getKey(ModBlocks.HANGAR_SHUTTER)),
					"pipette du rideau : " + selection);
				helper.assertValueEqual(selection.orientation().orElse(null), ShutterOrientation.EAST_Y.toShape(), "orientation copiée");
				ItemStack clone = helper.getLevel().getBlockState(curtain).getCloneItemStack(helper.getLevel(), curtain, false);
				helper.assertTrue(clone.is(ModBlocks.HANGAR_SHUTTER.asItem()), "bloc choisi du rideau : " + clone);
				// L'orientation imposée par la sélection pose bien la porte dans cette orientation.
				BlockState imposed = ConstructionToolItem.placementState(ModBlocks.HANGAR_SHUTTER, new net.minecraft.world.item.context.BlockPlaceContext(
					new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(curtain), Direction.NORTH, curtain, false))),
					selection);
				helper.assertTrue(imposed != null && HangarShutterBlock.orientation(imposed) == ShutterOrientation.EAST_Y, "état imposé : " + imposed);
			} finally {
				ConstructionTests.remove(helper, player);
			}
		}).thenSucceed();
	}

	// --- Mesures (étape 12) ---------------------------------------------------------------------------------

	/**
	 * Mesure (étape 12) : grille statique d'une base pleine (toute la zone de test en armure, 507 membres, plus le caisson). La
	 * fermeture ajoute les cases du rideau à la grille sans la refaire (membre sans block entity posé contre une seule grille) ;
	 * l'ouverture les en retire sans la refaire non plus (retrait incrémental : les voisins de la case restent reliés sans elle).
	 * Avant ce retrait incrémental, chaque ouverture refaisait la grille 4 fois (une par case, au rythme du délai de 10 ticks) ; le
	 * temps des constructions est journalisé (pour extrapoler à une grande base).
	 */
	@GameTest(maxTicks = 200)
	public void worldGridRebuildsWhileTheCurtainMoves(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 0, 0), new BlockPos(7, 7, 7))) {
			boolean course = pos.getX() == 3 && pos.getZ() == 3 && pos.getY() >= 2 && pos.getY() <= 6;
			if (!course) {
				level.setBlock(helper.absolutePos(pos), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
			}
		}
		setShutter(helper, CAISSON, ShutterOrientation.DOWN_Z);
		StaticGridManager manager = StaticGridManager.get(level);
		long start = System.nanoTime();
		manager.flush();
		long buildNanos = System.nanoTime() - start;
		BlockPos caisson = helper.absolutePos(CAISSON);
		long[] lastId = new long[1];
		int[] rebuilds = new int[2];
		long[] builds = new long[2];
		int[] phase = {-1};
		helper.onEachTick(() -> {
			StaticGrid grid = manager.gridAt(caisson);
			long id = grid == null ? -1 : grid.id();
			if (phase[0] >= 0 && id != lastId[0]) {
				rebuilds[phase[0]]++;
			}
			lastId[0] = id;
		});
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				StaticGrid grid = manager.gridAt(caisson);
				helper.assertTrue(grid != null && grid.size() >= 500, "grille de la base : " + (grid == null ? "absente" : grid.size()));
				lastId[0] = grid.id();
				phase[0] = 0;
				click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 16, "porte pas fermée"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 2)
			.thenExecute(() -> {
				helper.assertTrue(manager.gridAt(helper.absolutePos(cell(helper, CAISSON, 4))) == manager.gridAt(caisson), "rideau hors de la grille");
				phase[0] = 1;
				builds[0] = manager.gridBuilds();
				builds[1] = manager.gridBuildNanos();
				click(helper, CAISSON, helper.makeMockPlayer(GameType.SURVIVAL));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, CAISSON), 0, "porte pas ouverte"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 2)
			.thenExecute(() -> {
				int members = manager.gridAt(caisson).size();
				long levelBuilds = manager.gridBuilds() - builds[0];
				long levelNanos = manager.gridBuildNanos() - builds[1];
				com.spacecraft.SpaceCraft.LOGGER.info("[Porte de hangar] grille statique de {} membres : première construction {} µs ; reconstructions"
					+ " pendant la fermeture : {}, pendant l'ouverture : {} ; constructions du niveau pendant l'ouverture : {} en {} µs (tous tests)",
					members, buildNanos / 1000, rebuilds[0], rebuilds[1], levelBuilds, levelNanos / 1000);
				helper.assertValueEqual(rebuilds[0], 0, "reconstructions de la grille pendant la fermeture");
				// Retrait incrémental (voisins du rideau reliés sans lui) : plus de parcours complet à l'ouverture.
				helper.assertValueEqual(rebuilds[1], 0, "reconstructions de la grille pendant l'ouverture");
				helper.assertValueEqual(members, 508, "membres après l'ouverture (rideau retiré de la grille)");
			})
			.thenSucceed();
	}

	/**
	 * Mesure (corrections après revue, point 3) : porte large de 3 caissons dans un mur d'armure posé sur une dalle d'armure de
	 * 2 d'épaisseur (sol membre de grille) : les trois cases d'une même rangée apparaissent et disparaissent dans le même tick. On
	 * compte les reconstructions complètes de la grille pendant la fermeture et pendant l'ouverture.
	 */
	@GameTest(maxTicks = 240)
	public void wideDoorOnAMemberFloorKeepsTheWorldGrid(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 0, 0), new BlockPos(7, 7, 7))) {
			boolean slab = pos.getY() <= 1;
			boolean wall = pos.getZ() == 3 && pos.getY() >= 2;
			boolean opening = pos.getX() >= 2 && pos.getX() <= 4 && pos.getY() >= 2 && pos.getY() <= 6;
			if (slab || wall && !opening) {
				level.setBlock(helper.absolutePos(pos), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
			}
		}
		BlockPos middle = new BlockPos(3, 6, 3);
		for (int x = 2; x <= 4; x++) {
			setShutter(helper, new BlockPos(x, 6, 3), ShutterOrientation.DOWN_Z);
		}
		StaticGridManager manager = StaticGridManager.get(level);
		BlockPos caisson = helper.absolutePos(middle);
		long[] lastId = new long[1];
		int[] rebuilds = new int[2];
		int[] phase = {-1};
		helper.onEachTick(() -> {
			StaticGrid grid = manager.gridAt(caisson);
			long id = grid == null ? -1 : grid.id();
			if (phase[0] >= 0 && id != lastId[0]) {
				rebuilds[phase[0]]++;
			}
			lastId[0] = id;
		});
		int[] members = new int[2];
		helper.startSequence()
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 2)
			.thenExecute(() -> {
				StaticGrid grid = manager.gridAt(caisson);
				helper.assertTrue(grid != null && grid.blockEntities().size() == 3, "grille de la base : " + grid);
				members[0] = grid.size();
				lastId[0] = grid.id();
				phase[0] = 0;
				click(helper, middle, helper.makeMockPlayer(GameType.SURVIVAL));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, middle), 16, "porte large pas fermée"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 2)
			.thenExecute(() -> {
				helper.assertValueEqual(manager.gridAt(caisson).size(), members[0] + 12, "rideaux dans la grille");
				phase[0] = 1;
				click(helper, middle, helper.makeMockPlayer(GameType.SURVIVAL));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(helper, middle), 0, "porte large pas ouverte"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 2)
			.thenExecute(() -> {
				members[1] = manager.gridAt(caisson).size();
				com.spacecraft.SpaceCraft.LOGGER.info("[Porte de hangar] porte large de 3 sur un sol membre ({} membres) : reconstructions de la grille"
					+ " pendant la fermeture : {}, pendant l'ouverture : {}", members[0], rebuilds[0], rebuilds[1]);
				helper.assertValueEqual(members[1], members[0], "membres après l'ouverture");
				helper.assertValueEqual(rebuilds[0], 0, "reconstructions pendant la fermeture de la porte large");
				helper.assertValueEqual(rebuilds[1], 0, "reconstructions pendant l'ouverture de la porte large");
			})
			.thenSucceed();
	}

	// --- Corrections après revue ----------------------------------------------------------------------------

	/**
	 * Point 4 : une fermeture demandée par la redstone et refusée (course d'un membre occupée) n'est surveillée que par le caisson
	 * qui a reçu le front (un seul contrôle de la course du groupe, toutes les {@code REDSTONE_RETRY_TICKS} ticks) ; la course
	 * libérée, la porte large se ferme quand même.
	 */
	@GameTest(maxTicks = 200)
	public void redstoneClosingIsWatchedByOneCaisson(GameTestHelper helper) {
		BlockPos left = new BlockPos(2, 6, 3);
		BlockPos right = new BlockPos(4, 6, 3);
		for (BlockPos member : List.of(left, CAISSON, right)) {
			setShutter(helper, member, ShutterOrientation.DOWN_Z);
		}
		BlockPos source = CAISSON.above();
		BlockPos obstacle = new BlockPos(4, 3, 3);
		long[] cleared = new long[1];
		helper.startSequence()
			.thenExecute(() -> {
				entity(helper, CAISSON).setReactsToRedstone(true);
				helper.setBlock(source, Blocks.REDSTONE_BLOCK);
			})
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(CAISSON).getValue(HangarShutterBlock.POWERED), "signal non retenu"))
			.thenExecute(() -> {
				helper.setBlock(obstacle, Blocks.STONE);
				helper.setBlock(source, Blocks.AIR);
			})
			.thenIdle(3)
			.thenExecute(() -> {
				helper.assertTrue(isOpen(helper, CAISSON) && isOpen(helper, left) && isOpen(helper, right), "fermeture acceptée sur une course occupée");
				helper.assertTrue(entity(helper, CAISSON).redstoneClosePending(), "fermeture redstone non gardée par le caisson du signal");
				helper.assertFalse(entity(helper, left).redstoneClosePending() || entity(helper, right).redstoneClosePending(),
					"fermeture redstone surveillée par plusieurs membres");
				helper.setBlock(obstacle, Blocks.AIR);
				cleared[0] = PressureTests.now(helper);
			})
			.thenWaitUntil(() -> {
				for (BlockPos member : List.of(left, CAISSON, right)) {
					helper.assertValueEqual(progress(helper, member), 16, "fermeture reprise, membre " + member.toShortString());
				}
			})
			.thenExecute(() -> PressureTests.assertWithin(helper, cleared[0], 10 + 16 * STEP + 4, "reprise de la fermeture"))
			.thenSucceed();
	}

	/**
	 * Point 5 : le rideau ne sort pas de la bordure du monde (comme les cases secondaires) : une case hors bordure est un obstacle
	 * (refus de la fermeture). La bordure est réduite le temps d'un seul passage du test, puis rendue.
	 */
	@GameTest
	public void worldBorderStopsTheCurtain(GameTestHelper helper) {
		BlockPos caisson = new BlockPos(1, 3, 3);
		setShutter(helper, caisson, ShutterOrientation.EAST_Z);
		ServerLevel level = helper.getLevel();
		net.minecraft.world.level.border.WorldBorder border = level.getWorldBorder();
		double centerX = border.getCenterX();
		double centerZ = border.getCenterZ();
		double size = border.getSize();
		BlockPos absolute = helper.absolutePos(caisson);
		try {
			border.setCenter(absolute.getX() + 0.5, absolute.getZ() + 0.5);
			border.setSize(5.0);
			GridContext context = ConstructionTests.context(helper, caisson);
			int firstOutside = -1;
			for (int k = 1; k <= 4; k++) {
				BlockPos cell = absolute.east(k);
				boolean inside = border.isWithinBounds(cell);
				helper.assertValueEqual(HangarShutterGroups.cellFree(context, cell), inside, "case " + k + " (dans la bordure : " + inside + ")");
				if (!inside && firstOutside < 0) {
					firstOutside = k;
				}
			}
			helper.assertTrue(firstOutside > 0, "bordure de test sans effet sur la course");
			HangarShutterGroups.Obstacle obstacle = HangarShutterGroups.firstObstacle(context, HangarShutterGroups.collect(context, absolute));
			helper.assertTrue(obstacle != null && obstacle.distance() == firstOutside, "obstacle de bordure : " + obstacle);
			helper.assertFalse(HangarShutterBlock.command(context, absolute, false, null), "fermeture hors de la bordure acceptée");
		} finally {
			border.setCenter(centerX, centerZ);
			border.setSize(size);
		}
		helper.succeed();
	}

	/**
	 * Point 6 : une case de rideau orpheline ({@code /setblock}, sans caisson) a une liste nominale : meulée, elle rend une plaque
	 * d'acier, jamais les composants d'une porte.
	 */
	@GameTest
	public void orphanCurtainGivesANominalList(GameTestHelper helper) {
		BlockPos orphan = new BlockPos(3, 2, 3);
		helper.setBlock(orphan, HangarShutterCurtainBlock.curtain(ShutterOrientation.DOWN_Z, 2, 4, BuildStage.COMPLETE));
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.HANGAR_SHUTTER_CURTAIN);
		helper.assertValueEqual(def.unitCount(), 1, "unités de la liste du rideau");
		helper.assertTrue(def.unit(0) == ModItems.STEEL_PLATE, "unité du rideau : " + def.unit(0));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			GridContext context = ConstructionTests.context(helper, orphan);
			ConstructionTests.grind(context, helper.absolutePos(orphan), new PlayerComponentSource(player), player, 2000);
			helper.assertTrue(helper.getBlockState(orphan).isAir(), "rideau orphelin pas meulé");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 1, "plaques d'acier rendues");
			for (Item item : ConstructionTests.listOf(ModBlocks.HANGAR_SHUTTER).keySet()) {
				if (item != ModItems.STEEL_PLATE) {
					helper.assertValueEqual(ConstructionTests.count(player, item), 0, "composant de porte rendu : " + item);
				}
			}
			helper.assertValueEqual(groundItems(helper), 0, "objets au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- 27. Ancienne porte de hangar ------------------------------------------------------------------------

	/**
	 * Critère 15 : les anciennes portes de hangar ({@code hangar_door}) posées par un monde existant s'animent, sont étanches et
	 * fonctionnent à bord ; elles ne sont plus dans la palette ni dans l'onglet créatif, l'outil et la pipette les refusent, et leur
	 * objet ne se pose plus (monde et bord).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void legacyHangarDoorsStillWorkButCannotBePlaced(GameTestHelper helper) {
		helper.assertFalse(ConstructionDefinitions.isInPalette(ModBlocks.HANGAR_DOOR), "ancienne porte dans la palette");
		helper.assertTrue(ConstructionDefinitions.isHidden(ModBlocks.HANGAR_DOOR), "ancienne porte pas cachée");
		helper.assertTrue(ConstructionDefinitions.isInPalette(ModBlocks.HANGAR_SHUTTER), "porte de hangar absente de la palette");
		helper.assertFalse(ModBlocks.DOORS.contains(ModBlocks.HANGAR_DOOR), "ancienne porte dans l'onglet créatif");
		helper.assertTrue(ModBlocks.DOORS.contains(ModBlocks.HANGAR_SHUTTER), "porte de hangar absente de l'onglet créatif");
		helper.assertTrue(com.spacecraft.grid.GridMembership.isMember(ModBlocks.HANGAR_DOOR.defaultBlockState()), "ancienne porte hors des grilles");
		helper.assertTrue(com.spacecraft.grid.GridMembership.isMember(ModBlocks.HANGAR_SHUTTER_CURTAIN.defaultBlockState()), "rideau hors des grilles");
		// Ancienne porte du monde : un clic l'ouvre toujours.
		BlockState legacy = ModBlocks.HANGAR_DOOR.defaultBlockState().setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.SOUTH);
		BlockPos door = new BlockPos(3, 2, 3);
		helper.setBlock(door.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(door, legacy);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 6));
		try {
			// Outil et pipette refusés, objet refusé (monde).
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			helper.assertFalse(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.HANGAR_DOOR),
				ConstructionSelectPayload.AUTO), "ancienne porte sélectionnée");
			ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, helper.getBlockState(door));
			helper.assertTrue(ConstructionToolItem.selection(player.getMainHandItem()) == null, "ancienne porte prise à la pipette");
			BlockPos support = helper.absolutePos(new BlockPos(1, 1, 1));
			helper.setBlock(new BlockPos(1, 1, 1), Blocks.STONE);
			ItemStack item = new ItemStack(ModBlocks.HANGAR_DOOR);
			player.setItemInHand(InteractionHand.MAIN_HAND, item);
			item.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(support).add(0.0, 0.5, 0.0), Direction.UP, support, false)));
			helper.assertTrue(helper.getBlockState(new BlockPos(1, 2, 1)).isAir(), "objet de l'ancienne porte posé dans le monde");
			helper.assertValueEqual(item.getCount(), 1, "objet de l'ancienne porte consommé");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		GridContext context = ConstructionTests.context(helper, door);
		BlockState state = helper.getBlockState(door);
		((com.spacecraft.content.block.door.SlidingDoorBlock) state.getBlock()).useInGrid(context, state, helper.absolutePos(door),
			helper.makeMockPlayer(GameType.SURVIVAL), new BlockHitResult(Vec3.atCenterOf(helper.absolutePos(door)), Direction.SOUTH,
				helper.absolutePos(door), false));
		helper.assertTrue(helper.getBlockState(door).getValue(com.spacecraft.content.block.door.SlidingDoorBlock.OPEN), "ancienne porte pas ouverte");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(helper.getBlockState(door).getValue(com.spacecraft.content.block.door.SlidingDoorBlock.PHASE),
				com.spacecraft.content.block.door.SlidingDoorBlock.OPEN_PHASE, "ancienne porte animée"))
			.thenExecute(() -> {
				// À bord : l'ancienne porte assemblée fonctionne ; son objet ne s'y pose pas.
				helper.setBlock(door, Blocks.AIR);
				helper.setBlock(door.below(), Blocks.AIR);
				helper.setBlock(new BlockPos(1, 1, 1), Blocks.AIR);
				ShipEntity ship = ShipInteractGameTests.deck(helper, 6, new BlockPos(5, 2, 3), legacy);
				ServerPlayer crew = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
				try {
					var bounds = ship.getStorage().bounds();
					BlockPos local = new BlockPos(bounds.minX() + 4, bounds.minY() + 1, bounds.minZ() + 1);
					helper.assertTrue(ship.getBlockState(local).is(ModBlocks.HANGAR_DOOR), "ancienne porte pas assemblée : " + ship.getBlockState(local));
					BlockState onBoard = ship.getBlockState(local);
					((com.spacecraft.content.block.door.SlidingDoorBlock) onBoard.getBlock()).useInGrid(ship.gridContext(), onBoard, local, crew,
						new BlockHitResult(Vec3.atCenterOf(local), Direction.SOUTH, local, false));
					helper.assertTrue(ship.getBlockState(local).getValue(com.spacecraft.content.block.door.SlidingDoorBlock.OPEN),
						"ancienne porte de bord pas commandée");
					BlockPos clicked = new BlockPos(bounds.minX() + 2, bounds.minY(), bounds.minZ() + 1);
					ShipInteractGameTests.attach(helper, ship, crew, Vec3.atBottomCenterOf(clicked.above().west(1)), -90.0F, 30.0F);
					crew.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.HANGAR_DOOR));
					ShipInteractionService.handle(crew, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
					helper.assertTrue(ship.getBlockState(clicked.above()).isAir(), "objet de l'ancienne porte posé à bord");
					helper.assertValueEqual(crew.getMainHandItem().getCount(), 1, "objet de l'ancienne porte consommé à bord");
					// Témoin : la porte de hangar à caisson se pose au même endroit.
					crew.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.HANGAR_SHUTTER));
					ShipInteractionService.handle(crew, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
					helper.assertTrue(ship.getBlockState(clicked.above()).is(ModBlocks.HANGAR_SHUTTER), "témoin : porte de hangar non posée à bord");
					helper.runAfterDelay(3 * PressureSettings.hangarDoorPhaseTicks + 4, () -> {
						helper.assertValueEqual(ship.getBlockState(local).getValue(com.spacecraft.content.block.door.SlidingDoorBlock.PHASE),
							com.spacecraft.content.block.door.SlidingDoorBlock.OPEN_PHASE, "ancienne porte de bord pas animée");
						ship.discard();
					});
				} finally {
					ConstructionTests.remove(helper, crew);
				}
			})
			.thenIdle(3 * PressureSettings.hangarDoorPhaseTicks + 6)
			.thenSucceed();
	}

	// --- 23. Plans et projection -----------------------------------------------------------------------------

	/**
	 * Critère 14 : le plan d'un vaisseau à porte fermée n'a aucune case de rideau (boîte des seuls blocs gardés) et son caisson est
	 * ouvert ; tourné dans un plan (basculement compris), le caisson garde un état valide à l'orientation tournée ; le rideau n'est
	 * jamais constructible ni « en trop » ; projeté, seul le caisson se construit, ouvert, sans toucher à sa course.
	 */
	@GameTest(maxTicks = 40)
	public void blueprintKeepsTheCaissonOpenWithoutCurtain(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 4, 0), ModBlocks.PROJECTOR.defaultBlockState().setValue(com.spacecraft.content.block.SEBlock.FACING,
			Direction.NORTH));
		BlockState closedCaisson = shutter(ShutterOrientation.DOWN_Z).setValue(HangarShutterBlock.OPEN, false);
		storage.setBlockState(new BlockPos(1, 4, 0), closedCaisson);
		for (int k = 1; k <= 4; k++) {
			storage.setBlockState(new BlockPos(1, 4 - k, 0), HangarShutterCurtainBlock.curtain(ShutterOrientation.DOWN_Z, k, 4, BuildStage.COMPLETE));
		}
		com.spacecraft.blueprint.BlueprintData plan = com.spacecraft.blueprint.BlueprintData.capture(java.util.UUID.randomUUID(), "Hangar",
			java.util.UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage, state -> state.is(ModBlocks.PROJECTOR));
		int[] curtains = new int[1];
		BlockPos[] caissonInPlan = new BlockPos[1];
		plan.forEachBlock((x, y, z, state) -> {
			if (state.is(ModBlocks.HANGAR_SHUTTER_CURTAIN)) {
				curtains[0]++;
			}
			if (state.is(ModBlocks.HANGAR_SHUTTER)) {
				caissonInPlan[0] = new BlockPos(x, y, z);
			}
		});
		helper.assertValueEqual(curtains[0], 0, "cases de rideau dans le plan");
		helper.assertValueEqual(plan.blockCount(), 2, "blocs du plan");
		helper.assertValueEqual(plan.bounds().getYSpan(), 1, "hauteur du plan (sans le rideau)");
		helper.assertValueEqual(caissonInPlan[0], new BlockPos(1, 0, 0), "caisson dans le plan");
		BlockState planned = plan.getBlockState(caissonInPlan[0]);
		helper.assertTrue(planned.getValue(HangarShutterBlock.OPEN), "caisson fermé dans le plan");
		helper.assertTrue(com.spacecraft.blueprint.BlueprintData.matches(planned, closedCaisson), "porte fermée jugée différente du plan");
		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotationX(Math.PI / 2.0));
		BlockState tilted = com.spacecraft.blueprint.BlueprintData.rotate(planned, tilt);
		helper.assertTrue(tilted != null && tilted.getValue(HangarShutterBlock.ORIENTATION).exit() == tilt.apply(Direction.DOWN),
			"caisson basculé dans un plan : " + tilted);
		BlockState curtain = HangarShutterCurtainBlock.curtain(ShutterOrientation.DOWN_Z, 2, 4, BuildStage.COMPLETE);
		helper.assertFalse(com.spacecraft.blueprint.GridCells.constructible(curtain), "rideau constructible par projection");
		helper.assertFalse(com.spacecraft.blueprint.GridCells.shipRules(com.spacecraft.blueprint.GridCells::constructible).extra().test(curtain),
			"rideau « en trop » à bord");
		helper.assertFalse(com.spacecraft.blueprint.GridCells.worldRules(com.spacecraft.blueprint.GridCells::constructible, 1_000_000L).extra()
			.test(curtain), "rideau « en trop » dans le monde");
		// Projection : seul le caisson est à construire.
		BlockPos projectorPos = new BlockPos(2, 3, 2);
		helper.setBlock(projectorPos.south(), ModBlocks.BATTERY);
		com.spacecraft.content.blockentity.BatteryBlockEntity battery = helper.getBlockEntity(projectorPos.south(),
			com.spacecraft.content.blockentity.BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.NORTH));
		com.spacecraft.blueprint.ProjectorBlockEntity projector = helper.getBlockEntity(projectorPos, com.spacecraft.blueprint.ProjectorBlockEntity.class);
		projector.setPlan(plan);
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(projector.isProjecting(), "projette");
			BlockPos caisson = projectorPos.east();
			GridContext context = ConstructionTests.context(helper, caisson);
			com.spacecraft.blueprint.ProjectionService.Buildable buildable = com.spacecraft.blueprint.ProjectionService.buildableAt(context,
				helper.absolutePos(caisson));
			helper.assertTrue(buildable != null && buildable.state().is(ModBlocks.HANGAR_SHUTTER), "caisson non constructible : " + buildable);
			for (int k = 1; k <= 3; k++) {
				helper.assertTrue(com.spacecraft.blueprint.ProjectionService.buildableAt(context, helper.absolutePos(caisson.below(k))) == null,
					"case " + k + " de la course constructible");
			}
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 6));
			try {
				ConstructionTests.give(player, ConstructionDefinitions.get(ModBlocks.HANGAR_SHUTTER).unit(0), 1);
				ConstructionService.PlaceResult placed = com.spacecraft.blueprint.ProjectionService.place(context, helper.absolutePos(caisson), buildable,
					new PlayerComponentSource(player), player, ItemStack.EMPTY);
				helper.assertTrue(placed.placed(), "pose de la projection refusée");
				BlockState built = helper.getBlockState(caisson);
				helper.assertTrue(built.is(ModBlocks.HANGAR_SHUTTER) && built.getValue(HangarShutterBlock.OPEN), "caisson projeté : " + built);
				helper.assertValueEqual(HangarShutterBlock.orientation(built), ShutterOrientation.DOWN_Z, "orientation projetée");
				for (int k = 1; k <= 3; k++) {
					helper.assertTrue(helper.getBlockState(caisson.below(k)).isAir(), "course touchée par la projection en " + k);
				}
			} finally {
				ConstructionTests.remove(helper, player);
			}
			projector.setPlan(null);
			helper.succeed();
		});
	}

	/**
	 * Le rideau qui rentre ne scinde pas le vaisseau qui porte la porte (le caisson tient au pont) : à l'ouverture, aucun morceau
	 * ne se détache, le vaisseau garde ses blocs.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void curtainRemovalDoesNotSplitTheShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 0), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 5, 0), TopologyTests.armor());
		BlockPos caisson = new BlockPos(1, 5, 0);
		storage.setBlockState(caisson, shutter(ShutterOrientation.DOWN_Z));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 9, 2));
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		int blocks = storage.blockCount();
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> click(ship, caisson, player))
			.thenWaitUntil(() -> helper.assertValueEqual(progress(ship, caisson), 16, "porte de bord pas fermée"))
			.thenExecute(() -> {
				helper.assertValueEqual(ship.getStorage().blockCount(), blocks + 4, "blocs du vaisseau fermé");
				click(ship, caisson, player);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(progress(ship, caisson), 0, "porte de bord pas rouverte"))
			.thenIdle(3)
			.thenExecute(() -> {
				helper.assertFalse(ship.isRemoved(), "vaisseau retiré");
				helper.assertValueEqual(ship.getStorage().blockCount(), blocks, "blocs du vaisseau rouvert");
				AABB around = ship.getBoundingBox().inflate(4.0);
				long others = ShipManager.get(helper.getLevel()).intersecting(around).stream().filter(other -> other != ship).count();
				helper.assertValueEqual(others, 0L, "morceaux détachés à l'ouverture");
				ship.discard();
			})
			.thenSucceed();
	}
}
