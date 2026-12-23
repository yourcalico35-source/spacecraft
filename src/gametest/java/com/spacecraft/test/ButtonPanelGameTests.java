package com.spacecraft.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.math.Quadrant;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.ButtonLabels;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.ButtonLabelsPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Panneau de boutons (retour de jeu du 2026-10-22 : « un appui déclenche tous les boutons paramétrés ») : chaque bouton ne
 * lance que sa liste, visé là où le modèle le dessine, dans le monde dans les six orientations (vrai chemin serveur d'un
 * clic droit, {@code ServerPlayerGameMode#useItemOn}) et à bord d'un vaisseau tourné quelconque (payload
 * {@code ShipInteractPayload} injecté) ; un appui hors des boutons (liseré, séparation, autre face) ne lance rien ; droits
 * inchangés (« utilisable par tous »).
 *
 * <p>La visée ne passe pas par le code du mod : le point d'un pixel de la face avant est calculé à partir du blockstate généré
 * ({@code assets/spacecraft/blockstates/button_panel.json}) et de la rotation vanilla de son modèle ({@link #modelPoint}), pour
 * chaque face et chaque roulis (FACING_ROLL_DESIGN : 24 orientations, quadrants x, y et z).
 */
public class ButtonPanelGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Coin haut-gauche de chaque bouton dans la texture {@code button_panel_front} (pixels), côté 4 ({@code gen_textures.py}). */
	private static final double[][] BUTTON_CORNERS = {{3, 3}, {9, 3}, {3, 9}, {9, 9}};
	/** Pixels de la face avant hors de tout bouton : liseré, coins, séparations verticale et horizontale, croisement. */
	private static final double[][] OFF_BUTTON_PIXELS = {{1, 1}, {15, 8}, {8, 4.5}, {4.5, 8}, {8, 8}, {14.5, 14.5}};
	/** Rotations (x, y, z) de chaque face et de chaque roulis ({@code [roulis]}), lues dans le blockstate généré. */
	private static final Map<Direction, int[][]> ROTATIONS = readRotations();

	/** « Mod de protection » de test : joueurs dont l'utilisation des blocs du monde est refusée. */
	private static final Set<UUID> DENY_USE = ConcurrentHashMap.newKeySet();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENY_USE.contains(player.getUUID()) ? InteractionResult.FAIL : InteractionResult.PASS);
	}

	// --- Géométrie du modèle (indépendante du code du mod) ----------------------------------------------

	private static Map<Direction, int[][]> readRotations() {
		String path = "/assets/spacecraft/blockstates/button_panel.json";
		try (InputStream in = ButtonPanelGameTests.class.getResourceAsStream(path)) {
			if (in == null) {
				throw new IllegalStateException("blockstate introuvable : " + path);
			}
			JsonObject variants = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("variants");
			Map<Direction, int[][]> rotations = new EnumMap<>(Direction.class);
			int found = 0;
			for (Map.Entry<String, JsonElement> entry : variants.entrySet()) {
				List<String> properties = List.of(entry.getKey().split(","));
				if (!properties.contains("build_stage=complete")) {
					continue;
				}
				for (Direction facing : Direction.values()) {
					for (int roll = 0; roll < 4; roll++) {
						if (properties.contains("facing=" + facing.getSerializedName()) && properties.contains("roll=" + roll)) {
							JsonObject variant = entry.getValue().getAsJsonObject();
							int[] rotation = {variant.has("x") ? variant.get("x").getAsInt() : 0, variant.has("y") ? variant.get("y").getAsInt() : 0,
								variant.has("z") ? variant.get("z").getAsInt() : 0};
							int[][] rolls = rotations.computeIfAbsent(facing, f -> new int[4][]);
							if (rolls[roll] == null) {
								rolls[roll] = rotation;
								found++;
							} else if (!Arrays.equals(rolls[roll], rotation)) {
								throw new IllegalStateException("rotations différentes selon l'état pour " + facing + ", roulis " + roll);
							}
						}
					}
				}
			}
			if (rotations.size() != 6 || found != 24) {
				throw new IllegalStateException("orientations du blockstate : " + rotations.keySet() + ", " + found + " (face, roulis)");
			}
			return rotations;
		} catch (IOException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static Quadrant quadrant(int degrees) {
		return switch (Math.floorMod(degrees, 360)) {
			case 0 -> Quadrant.R0;
			case 90 -> Quadrant.R90;
			case 180 -> Quadrant.R180;
			case 270 -> Quadrant.R270;
			default -> throw new IllegalArgumentException("rotation " + degrees);
		};
	}

	/**
	 * Point (relatif au coin du bloc) sous le pixel {@code (px, py)} de la face avant (0 à 16, origine en haut à gauche, vue de
	 * face), sans le code du mod : face nord du modèle orientable vanilla (UV par défaut de {@code FaceBakery} :
	 * {@code u = 16 − 16x}, {@code v = 16 − 16y}, {@code z = 0}), tournée autour du centre du bloc par la rotation vanilla du
	 * blockstate ({@code Quadrant.fromXYZAngles}, comme {@code Variant} et {@code FaceBakery#rotateVertexBy}), au roulis {@code roll}.
	 */
	static Vec3 modelPoint(Direction facing, int roll, double px, double py) {
		int[] rotation = ROTATIONS.get(facing)[roll];
		Matrix3d matrix = new Matrix3d(Quadrant.fromXYZAngles(quadrant(rotation[0]), quadrant(rotation[1]), quadrant(rotation[2])).transformation());
		Vector3d point = matrix.transform(new Vector3d(0.5 - px / 16.0, 0.5 - py / 16.0, -0.5));
		return new Vec3(point.x + 0.5, point.y + 0.5, point.z + 0.5);
	}

	/** {@link #modelPoint(Direction, int, double, double)} au roulis 0. */
	static Vec3 modelPoint(Direction facing, double px, double py) {
		return modelPoint(facing, 0, px, py);
	}

	/** Centre du bouton {@code button} (0 à 3) sur la face avant au roulis {@code roll}, relatif au coin du bloc. */
	static Vec3 buttonPoint(Direction facing, int roll, int button) {
		return modelPoint(facing, roll, BUTTON_CORNERS[button][0] + 2.0, BUTTON_CORNERS[button][1] + 2.0);
	}

	/** Centre du bouton {@code button} (0 à 3) sur la face avant au roulis 0, relatif au coin du bloc. */
	static Vec3 buttonPoint(Direction facing, int button) {
		return buttonPoint(facing, 0, button);
	}

	// --- Montage --------------------------------------------------------------------------------------

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	private static BlockState facing(Direction direction) {
		return ModBlocks.BUTTON_PANEL.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	private static BlockState facing(Direction direction, int roll) {
		return facing(direction).setValue(SEBlock.ROLL, roll);
	}

	/** Liste d'une action : arrêter la lampe. */
	private static ActionList offList(SEBlockEntity lamp) {
		return ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(lamp.blockId()), "off")));
	}

	/** Panneau monté dans le monde : batterie derrière lui, une lampe par bouton contre la batterie (même grille). */
	private record WorldRig(ButtonPanelBlockEntity panel, BlockPos panelPos, List<InteriorLightBlockEntity> lamps, List<BlockPos> placed) {
	}

	private static WorldRig worldRig(GameTestHelper helper, Direction facing) {
		return worldRig(helper, facing, 0);
	}

	private static WorldRig worldRig(GameTestHelper helper, Direction facing, int roll) {
		BlockPos battery = new BlockPos(4, 3, 4);
		BlockPos panelPos = battery.relative(facing);
		List<BlockPos> placed = new ArrayList<>(List.of(battery, panelPos));
		helper.setBlock(battery, ModBlocks.BATTERY);
		BatteryBlockEntity cell = helper.getBlockEntity(battery, BatteryBlockEntity.class);
		cell.setStored(cell.capacity());
		helper.setBlock(panelPos, facing(facing, roll));
		ButtonPanelBlockEntity panel = helper.getBlockEntity(panelPos, ButtonPanelBlockEntity.class);
		List<InteriorLightBlockEntity> lamps = new ArrayList<>();
		for (Direction side : Direction.values()) {
			if (side == facing || lamps.size() == ButtonPanelBlockEntity.BUTTONS) {
				continue;
			}
			BlockPos lampPos = battery.relative(side);
			helper.setBlock(lampPos, ModBlocks.INTERIOR_LIGHT);
			lamps.add(helper.getBlockEntity(lampPos, InteriorLightBlockEntity.class));
			placed.add(lampPos);
		}
		for (int i = 0; i < lamps.size(); i++) {
			panel.setActionList(i, offList(lamps.get(i)));
		}
		return new WorldRig(panel, panelPos, lamps, placed);
	}

	/** Clic droit à main vide du joueur sur le point {@code local} (relatif au coin du bloc), par le vrai chemin serveur. */
	private static InteractionResult click(GameTestHelper helper, ServerPlayer player, BlockPos relative, Vec3 local, Direction face) {
		BlockPos world = helper.absolutePos(relative);
		BlockHitResult hit = new BlockHitResult(Vec3.atLowerCornerOf(world).add(local), face, world, false);
		return player.gameMode.useItemOn(player, helper.getLevel(), ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
	}

	/** Lampes allumées (vrai) ou éteintes, dans l'ordre des boutons. */
	private static List<Boolean> lampStates(List<InteriorLightBlockEntity> lamps) {
		return lamps.stream().map(SEBlockEntity::isEnabled).toList();
	}

	private static List<Boolean> onlyOff(int button) {
		List<Boolean> expected = new ArrayList<>();
		for (int i = 0; i < ButtonPanelBlockEntity.BUTTONS; i++) {
			expected.add(i != button);
		}
		return expected;
	}

	/** Le panneau allume le bouton {@code button}, lui seul (état de bloc). */
	private static void assertLit(GameTestHelper helper, BlockState state, int button, String where) {
		helper.assertTrue(state.getValue(ButtonPanelBlock.PRESSED), where + " : panneau allumé");
		helper.assertValueEqual(state.getValue(ButtonPanelBlock.BUTTON), button, where + " : bouton allumé");
	}

	/**
	 * Appuie sur chaque bouton puis hors des boutons : seule la lampe du bouton appuyé s'éteint (rallumée ensuite) et lui seul
	 * s'allume ; aucun appui hors bouton ne lance quoi que ce soit.
	 */
	private static void checkButtons(GameTestHelper helper, ServerPlayer player, WorldRig rig, Direction facing) {
		checkButtons(helper, player, rig, facing, 0);
	}

	private static void checkButtons(GameTestHelper helper, ServerPlayer player, WorldRig rig, Direction facing, int roll) {
		for (int i = 0; i < ButtonPanelBlockEntity.BUTTONS; i++) {
			click(helper, player, rig.panelPos(), buttonPoint(facing, roll, i), facing);
			helper.assertValueEqual(lampStates(rig.lamps()), onlyOff(i), "face " + facing + ", roulis " + roll + ", bouton " + (i + 1) + " (appuis "
				+ rig.panel().presses() + ", alimenté " + rig.panel().isPowered() + ") : lampes");
			helper.assertValueEqual(rig.panel().lastButton(), i, "face " + facing + ", roulis " + roll + " : bouton retenu");
			assertLit(helper, helper.getBlockState(rig.panelPos()), i, "face " + facing + ", roulis " + roll + ", bouton " + (i + 1));
			rig.lamps().get(i).setEnabled(true);
		}
		int presses = rig.panel().presses();
		for (double[] pixel : OFF_BUTTON_PIXELS) {
			click(helper, player, rig.panelPos(), modelPoint(facing, roll, pixel[0], pixel[1]), facing);
		}
		Vec3 back = new Vec3(0.5, 0.5, 0.5).subtract(facing.getUnitVec3().scale(0.5));
		click(helper, player, rig.panelPos(), back, facing.getOpposite());
		Direction side = facing.getAxis() == Direction.Axis.Y ? Direction.EAST : Direction.UP;
		click(helper, player, rig.panelPos(), new Vec3(0.5, 0.5, 0.5).add(side.getUnitVec3().scale(0.5)), side);
		helper.assertValueEqual(rig.panel().presses(), presses, "face " + facing + " : appuis hors des boutons acceptés");
		helper.assertValueEqual(lampStates(rig.lamps()), onlyOff(-1), "face " + facing + " : lampes après les appuis hors des boutons");
	}

	// --- Tests ----------------------------------------------------------------------------------------

	/**
	 * Monde, six orientations l'une après l'autre : chaque bouton visé là où le modèle le dessine ne lance que sa liste ;
	 * liseré, séparations, face arrière et flanc ne lancent rien.
	 */
	@GameTest(maxTicks = 200)
	public void eachButtonFiresOnlyItsListInSixOrientations(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("buttons"));
		GameTestSequence sequence = helper.startSequence();
		List<WorldRig> rigs = new ArrayList<>();
		for (Direction facing : Direction.values()) {
			// Montage précédent retiré, puis le suivant posé : la grille statique de la batterie, refaite au plus tôt
			// REBUILD_COOLDOWN ticks après sa construction, réunit le nouveau panneau et ses lampes avant les appuis.
			sequence.thenExecute(() -> {
				if (!rigs.isEmpty()) {
					for (BlockPos pos : rigs.getLast().placed()) {
						helper.setBlock(pos, Blocks.AIR);
					}
				}
				rigs.add(worldRig(helper, facing));
			});
			sequence.thenExecuteAfter(StaticGridManager.REBUILD_COOLDOWN + 3, () -> checkButtons(helper, player, rigs.getLast(), facing));
		}
		sequence.thenExecute(() -> ConstructionTests.remove(helper, player)).thenSucceed();
	}

	/**
	 * Roulis (FACING_ROLL_DESIGN) : panneaux tournés autour de leur face (face vers le haut au roulis 2, nord au roulis 1, bas au
	 * roulis 3, est au roulis 2) ; chaque bouton visé là où le modèle tourné le dessine ne lance que sa liste, rien ailleurs.
	 */
	@GameTest(maxTicks = 200)
	public void eachButtonFiresOnlyItsListWhenRolled(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rolled"));
		GameTestSequence sequence = helper.startSequence();
		List<WorldRig> rigs = new ArrayList<>();
		Direction[] facings = {Direction.UP, Direction.NORTH, Direction.DOWN, Direction.EAST};
		int[] rolls = {2, 1, 3, 2};
		for (int index = 0; index < facings.length; index++) {
			Direction facing = facings[index];
			int roll = rolls[index];
			sequence.thenExecute(() -> {
				if (!rigs.isEmpty()) {
					for (BlockPos pos : rigs.getLast().placed()) {
						helper.setBlock(pos, Blocks.AIR);
					}
				}
				rigs.add(worldRig(helper, facing, roll));
			});
			sequence.thenExecuteAfter(StaticGridManager.REBUILD_COOLDOWN + 3, () -> checkButtons(helper, player, rigs.getLast(), facing, roll));
		}
		sequence.thenExecute(() -> ConstructionTests.remove(helper, player)).thenSucceed();
	}

	/**
	 * À bord d'un vaisseau tourné de travers (lacet, tangage et roulis quelconques) : deux panneaux, face vers le haut du
	 * vaisseau et face à l'est, pressés par le payload d'interaction (point d'impact local) ; seule la liste du bouton visé
	 * part, rien hors des boutons.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void shipPanelsFireOnlyTheAimedButton(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		BlockPos battery = new BlockPos(1, 1, 1);
		BlockPos upPanel = new BlockPos(1, 2, 1);
		BlockPos eastPanel = new BlockPos(2, 1, 1);
		List<BlockPos> lampPositions = List.of(new BlockPos(0, 1, 0), new BlockPos(0, 1, 2), new BlockPos(3, 1, 0), new BlockPos(3, 1, 2));
		storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(upPanel, facing(Direction.UP));
		storage.setBlockState(eastPanel, facing(Direction.EAST));
		for (BlockPos lamp : lampPositions) {
			storage.setBlockState(lamp, ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
		ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotateYXZ(Math.toRadians(35.0), Math.toRadians(-110.0),
			Math.toRadians(50.0)));
		ship.setAnchored(true);
		BatteryBlockEntity cell = TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class);
		cell.setStored(cell.capacity());
		List<InteriorLightBlockEntity> lamps = new ArrayList<>();
		for (BlockPos lamp : lampPositions) {
			lamps.add(TopologyTests.hosted(helper, ship, lamp, InteriorLightBlockEntity.class));
		}
		Map<BlockPos, Direction> panels = Map.of(upPanel, Direction.UP, eastPanel, Direction.EAST);
		for (BlockPos pos : panels.keySet()) {
			ButtonPanelBlockEntity panel = TopologyTests.hosted(helper, ship, pos, ButtonPanelBlockEntity.class);
			for (int i = 0; i < lamps.size(); i++) {
				panel.setActionList(i, offList(lamps.get(i)));
			}
		}
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("ship-buttons"));
		helper.runAfterDelay(3, () -> {
			try {
				for (Map.Entry<BlockPos, Direction> entry : panels.entrySet()) {
					BlockPos local = entry.getKey();
					Direction facing = entry.getValue();
					ButtonPanelBlockEntity panel = TopologyTests.hosted(helper, ship, local, ButtonPanelBlockEntity.class);
					// Œil du joueur à 1,5 bloc devant la face avant, en repère monde (portée vérifiée en local par le service).
					Vec3 eye = ship.getTransform().toWorld(Vec3.atCenterOf(local).add(facing.getUnitVec3().scale(1.5)));
					player.snapTo(eye.x, eye.y - player.getEyeHeight(), eye.z, 0.0F, 0.0F);
					for (int i = 0; i < ButtonPanelBlockEntity.BUTTONS; i++) {
						Vec3 hit = Vec3.atLowerCornerOf(local).add(buttonPoint(facing, i));
						ShipInteractionService.handle(player, new ShipInteractPayload(ship.getId(), ship.level().getGameTime(), local, facing, hit,
							InteractionHand.MAIN_HAND, ShipInteractPayload.Action.USE));
						helper.assertValueEqual(lampStates(lamps), onlyOff(i), "à bord, face " + facing + ", bouton " + (i + 1) + " : lampes");
						helper.assertValueEqual(panel.lastButton(), i, "à bord, face " + facing + " : bouton retenu");
						assertLit(helper, ship.getBlockState(local), i, "à bord, face " + facing + ", bouton " + (i + 1));
						lamps.get(i).setEnabled(true);
					}
					int presses = panel.presses();
					for (double[] pixel : OFF_BUTTON_PIXELS) {
						Vec3 hit = Vec3.atLowerCornerOf(local).add(modelPoint(facing, pixel[0], pixel[1]));
						ShipInteractionService.handle(player, new ShipInteractPayload(ship.getId(), ship.level().getGameTime(), local, facing, hit,
							InteractionHand.MAIN_HAND, ShipInteractPayload.Action.USE));
					}
					helper.assertValueEqual(panel.presses(), presses, "à bord, face " + facing + " : appuis hors des boutons acceptés");
					helper.assertValueEqual(lampStates(lamps), onlyOff(-1), "à bord, face " + facing + " : lampes après les appuis hors des boutons");
				}
			} finally {
				ConstructionTests.remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Droits inchangés : un joueur qui ne peut pas régler le panneau (protection) est refusé, rien ne part ; « utilisable par
	 * tous » posé, son appui ne lance que la liste du bouton visé.
	 */
	@GameTest(maxTicks = 20)
	public void rightsUnchangedForTheAimedButton(GameTestHelper helper) {
		WorldRig rig = worldRig(helper, Direction.NORTH);
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 1, 1), uniqueName("stranger"));
		DENY_USE.add(stranger.getUUID());
		helper.runAfterDelay(3, () -> {
			try {
				GridContext context = rig.panel().gridContext();
				Vec3 second = buttonPoint(Direction.NORTH, 1);
				helper.assertValueEqual(rig.panel().press(stranger, context, second.x, second.y, second.z), ButtonPanelBlockEntity.Press.DENIED,
					"protégé : refusé");
				helper.assertValueEqual(lampStates(rig.lamps()), onlyOff(-1), "rien exécuté");
				rig.panel().setAnyone(true);
				helper.assertValueEqual(rig.panel().press(stranger, context, second.x, second.y, second.z), ButtonPanelBlockEntity.Press.DONE,
					"utilisable par tous");
				helper.assertValueEqual(lampStates(rig.lamps()), onlyOff(1), "seule la liste du bouton 2");
			} finally {
				DENY_USE.remove(stranger.getUUID());
				ConstructionTests.remove(helper, stranger);
			}
			helper.succeed();
		});
	}

	/** Le bouton allumé s'éteint après {@value ButtonPanelBlockEntity#PRESSED_TICKS} ticks ; le dernier appui reste noté. */
	@GameTest(maxTicks = 40)
	public void pressedButtonLightsAlone(GameTestHelper helper) {
		WorldRig rig = worldRig(helper, Direction.WEST);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("lit"));
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				click(helper, player, rig.panelPos(), buttonPoint(Direction.WEST, 2), Direction.WEST);
				assertLit(helper, helper.getBlockState(rig.panelPos()), 2, "bouton 3");
			})
			.thenExecuteAfter(ButtonPanelBlockEntity.PRESSED_TICKS + 1, () -> {
				BlockState state = helper.getBlockState(rig.panelPos());
				helper.assertTrue(!state.getValue(ButtonPanelBlock.PRESSED), "éteint après l'appui");
				helper.assertValueEqual(state.getValue(ButtonPanelBlock.BUTTON), 2, "dernier bouton gardé");
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Libellés de l'indication de visée ({@link ButtonLabels}) : rendus au joueur à portée, pour un panneau du monde ou de
	 * vaisseau ; rien de trop loin, ni pour un autre bloc ; débit borné.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void labelsAreSentToNearbyPlayers(GameTestHelper helper) {
		WorldRig rig = worldRig(helper, Direction.NORTH);
		rig.panel().setLabel(1, "Sas");
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(1, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), facing(Direction.SOUTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 5, 1));
		ship.setAnchored(true);
		ButtonPanelBlockEntity shipPanel = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), ButtonPanelBlockEntity.class);
		shipPanel.setLabel(3, "Hangar");
		ServerPlayer near = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 2, 1), uniqueName("near"));
		helper.runAfterDelay(2, () -> {
			try {
				BlockPos world = helper.absolutePos(rig.panelPos());
				helper.assertValueEqual(ButtonLabels.onRequest(near, ButtonLabelsPayload.request(ButtonLabelsPayload.WORLD, world)),
					List.of("", "Sas", "", ""), "panneau du monde");
				helper.assertTrue(ButtonLabels.onRequest(near, ButtonLabelsPayload.request(ButtonLabelsPayload.WORLD, world.below())) == null,
					"case vide : pas un panneau");
				Vec3 front = ship.getTransform().toWorld(new Vec3(0.5, 1.5, 2.5));
				near.snapTo(front.x, front.y - near.getEyeHeight(), front.z, 0.0F, 0.0F);
				helper.assertValueEqual(ButtonLabels.onRequest(near, ButtonLabelsPayload.request(ship.getId(), new BlockPos(0, 1, 0))),
					List.of("", "", "", "Hangar"), "panneau de vaisseau");
				near.snapTo(front.x + 40.0, front.y, front.z, 0.0F, 0.0F);
				helper.assertTrue(ButtonLabels.onRequest(near, ButtonLabelsPayload.request(ship.getId(), new BlockPos(0, 1, 0))) == null,
					"trop loin");
				near.snapTo(front.x, front.y - near.getEyeHeight(), front.z, 0.0F, 0.0F);
				int answered = 0;
				for (int i = 0; i < 3 * ButtonLabels.PER_SECOND; i++) {
					if (ButtonLabels.onRequest(near, ButtonLabelsPayload.request(ship.getId(), new BlockPos(0, 1, 0))) != null) {
						answered++;
					}
				}
				helper.assertTrue(answered < ButtonLabels.PER_SECOND, "débit borné : " + answered + " réponses dans la seconde");
			} finally {
				RateLimits.forget(near);
				ConstructionTests.remove(helper, near);
				ship.discard();
			}
			helper.succeed();
		});
	}
}
