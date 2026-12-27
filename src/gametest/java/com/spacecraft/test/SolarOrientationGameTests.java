package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.power.SolarPanelBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipPlaceContext;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.solar.SolarExposure;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Panneaux solaires orientables (FACING_ROLL_DESIGN, annexe « Panneaux solaires ») : 24 orientations, face active = image du dessus
 * du modèle. Soleil imposé à (0,6 ; 0,8 ; 0) par l'environnement {@code solar_forced} pour les mesures d'éclairement.
 * <ul>
 *   <li>(a) Espace (tranche jouée par le Nether) : un panneau statique par face active, et un panneau relu d'un ancien état
 *       (palette sans {@code orientation}) : dessus 0,8, est 0,6, les autres 0, l'ancien comme le dessus et comme l'appel direct ;
 *       un panneau réorienté sur place garde sa block entity et suit sa nouvelle face aussitôt.</li>
 *   <li>(b) Vaisseau dans l'espace (même tranche) tourné autour de z : la face locale est pointée sur le soleil (1, production
 *       crête), l'ouest à 0 ; un demi-tour inverse les deux.</li>
 *   <li>(c) Overworld, ciel ouvert : est / dessus = 0,75 (même ciel, même météo) ; ouest et bas à 0.</li>
 *   <li>(d) Anciens états (stockage de vaisseau, codec des états des chunks, {@code NbtUtils}) : relus à l'état par défaut du
 *       palier, face active vers le haut ; journal du nombre d'états.</li>
 *   <li>(e) Anciens plans (v1 sans {@code version}, v2) : panneaux figés au lacet et au basculement, aucun conflit avec les
 *       panneaux construits depuis leur projection ; un plan v3 les tourne ; un plan v2 tourne toujours le roulis.</li>
 *   <li>(f) Désassemblage d'un ancien panneau basculé ou en lacet : il garde la direction qu'il avait à bord.</li>
 *   <li>(g) Pose : à la main, l'ancien bloc se tourne toujours vers le haut (monde et vaisseau), et l'objet pose le nouveau panneau, dos au
 *       support ; à l'outil, les 24 orientations du nouveau ; pipette sur l'un et sur l'autre.</li>
 *   <li>(h) Lacet et miroir vanilla, attendus codés en dur.</li>
 *   <li>(i) Soleil sous l'horizon (environnement {@code solar_below_horizon}, (0,96 ; −0,28 ; 0)) : dans l'espace, sans horizon,
 *       le bas et l'est le voient ; sur une planète (overworld), ni le bas, ni l'est, ni un panneau d'un vaisseau à l'envers.</li>
 *   <li>(j) Panneau recouvert, overworld : la case lue pour le ciel est la voisine par la face active (règle P1). Un bloc plein
 *       contre la face donne 0, du verre laisse passer, un bloc à côté ne change rien (dessus et est) ; de même à bord d'un
 *       vaisseau aligné, avec un bloc du monde contre la face.</li>
 * </ul>
 */
public class SolarOrientationGameTests {
	private static final String SOLAR = "spacecraft-test:solar_forced";
	/** Même soleil que {@link #SOLAR}, et le Nether joue une tranche de l'espace (dans le vrai Nether, un panneau ne donne rien). */
	private static final String SOLAR_SPACE = "spacecraft-test:earth_shadow";
	/** Soleil sous l'horizon, (0,96 ; −0,28 ; 0) : {@link SettingEnvironment#BELOW_HORIZON_SUN}. */
	private static final String BELOW_HORIZON = "spacecraft-test:solar_below_horizon";
	/** Même soleil que {@link #BELOW_HORIZON}, et le Nether joue une tranche de l'espace. */
	private static final String BELOW_HORIZON_SPACE = "spacecraft-test:solar_below_horizon_space";
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Soleil imposé par {@code solar_forced} : (0,6 ; 0,8 ; 0), 53° au-dessus de l'horizon est. */
	private static final double SUN_ELEVATION = Math.atan2(0.8, 0.6);
	/** Orientation représentative de chaque face active (quart de tour le plus simple du modèle). */
	static final Map<Direction, ShapeOrientation> BY_FACE = Map.of(
		Direction.UP, ShapeOrientation.NORTH_UP,
		Direction.DOWN, ShapeOrientation.NORTH_DOWN,
		Direction.NORTH, ShapeOrientation.DOWN_NORTH,
		Direction.SOUTH, ShapeOrientation.UP_SOUTH,
		Direction.EAST, ShapeOrientation.DOWN_EAST,
		Direction.WEST, ShapeOrientation.DOWN_WEST);

	private static List<Block> panels() {
		return List.of(ModBlocks.SOLAR_PANEL, ModBlocks.ADVANCED_SOLAR_PANEL);
	}

	private static Set<String> names(List<Block> blocks) {
		return blocks.stream().map(block -> BuiltInRegistries.BLOCK.getKey(block).toString()).collect(Collectors.toSet());
	}

	/** État de panneau à l'orientation {@code orientation}. */
	static BlockState panel(Block block, ShapeOrientation orientation) {
		return block.defaultBlockState().setValue(SolarPanelBlock.ORIENTATION, orientation);
	}

	/** Retire {@code orientation} des entrées de palette des panneaux (NBT d'avant l'orientation). */
	private static int removeOrientation(Tag tag) {
		return OldFacingSaveGameTests.removeProperty(tag, names(panels()), "orientation");
	}

	/** Panneau relu d'une entrée de palette de chunk écrite avant l'orientation ({@code BlockState.CODEC}). */
	private static BlockState oldChunkState(GameTestHelper helper, BlockState state) {
		CompoundTag old = (CompoundTag) BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
		helper.assertValueEqual(removeOrientation(old), 1, "entrée de chunk réécrite sans orientation");
		return BlockState.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
	}

	private static SolarPanelBlockEntity entity(ServerLevel level, BlockPos pos) {
		return level.getBlockEntity(pos) instanceof SolarPanelBlockEntity panel ? panel : null;
	}

	private static String format(double value) {
		return String.format(Locale.ROOT, "%.6f", value);
	}

	// --- (a) Espace : une face active par panneau ----------------------------------------------------------------

	/**
	 * Tranche de l'espace (jouée par le Nether), au-dessus du plafond de bedrock, soleil (0,6 ; 0,8 ; 0) : un panneau par face
	 * active, chacun dans sa rangée (z différents : les rayons, dans le plan x-y, ne croisent aucun autre panneau). Dessus 0,8, est
	 * 0,6, ouest, nord, sud et bas 0 ; un panneau relu d'un ancien état de chunk (sans {@code orientation}) vaut le dessus et l'appel
	 * direct ({@link SolarExposure#exposure}, face du dessus). Puis le panneau du dessus est réorienté sur place vers l'est : même
	 * block entity, nouvelle valeur en 2 ticks au plus (sans le changement de face, le prochain calcul du Nether attendrait jusqu'à
	 * 200 ticks).
	 */
	@GameTest(environment = SOLAR_SPACE, maxTicks = 4000)
	public void spacePanelsUseTheirActiveFace(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		record Panel(BlockPos pos, BlockState state, double expected, String name) {
		}
		BlockPos base = helper.absolutePos(new BlockPos(2, 0, 2)).atY(200);
		List<Panel> panels = new ArrayList<>();
		List<Direction> faces = List.of(Direction.UP, Direction.EAST, Direction.WEST, Direction.NORTH, Direction.SOUTH, Direction.DOWN);
		for (int i = 0; i < faces.size(); i++) {
			Direction face = faces.get(i);
			double expected = face == Direction.UP ? 0.8 : face == Direction.EAST ? 0.6 : 0.0;
			panels.add(new Panel(base.offset(0, 0, 2 * i), panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(face)), expected, "face " + face));
		}
		BlockState old = oldChunkState(helper, ModBlocks.SOLAR_PANEL.defaultBlockState());
		helper.assertTrue(old == ModBlocks.SOLAR_PANEL.defaultBlockState() && SolarPanelBlock.activeFace(old) == Direction.UP, "ancien état relu : " + old);
		Panel oldPanel = new Panel(base.offset(0, 0, 2 * faces.size()), old, 0.8, "ancien état");
		panels.add(oldPanel);
		Panel top = panels.getFirst();
		Set<ChunkPos> chunks = panels.stream().map(panel -> ChunkPos.containing(panel.pos())).collect(Collectors.toSet());
		// Forçage reposé à chaque attente : un test voisin du même lot a pu le lever en finissant (setChunkForced n'a pas de compteur).
		Runnable force = () -> chunks.forEach(chunk -> nether.setChunkForced(chunk.x(), chunk.z(), true));
		force.run();
		chunks.forEach(chunk -> nether.getChunk(chunk.x(), chunk.z()));
		SolarPanelBlockEntity[] reoriented = new SolarPanelBlockEntity[1];
		long[] reorientedAt = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				force.run();
				for (Panel panel : panels) {
					if (!nether.isPositionEntityTicking(panel.pos())) {
						OrbitGameTests.letLoadersWork();
						throw helper.assertionException("chunk du Nether pas encore prêt : " + panel.name());
					}
				}
			})
			.thenExecute(() -> panels.forEach(panel -> nether.setBlockAndUpdate(panel.pos(), panel.state())))
			// Les panneaux éclairés prouvent le premier calcul ; posés au même tick, les autres sont calculés avec eux.
			.thenWaitUntil(() -> {
				force.run();
				for (Panel panel : panels) {
					SolarPanelBlockEntity entity = entity(nether, panel.pos());
					helper.assertTrue(entity != null && Math.abs(entity.exposure() - panel.expected()) < 1.0e-6, panel.name() + " : attendu "
						+ panel.expected() + ", " + (entity == null ? "absent" : format(entity.exposure())));
				}
			})
			.thenExecuteAfter(5, () -> {
				for (Panel panel : panels) {
					helper.assertTrue(Math.abs(entity(nether, panel.pos()).exposure() - panel.expected()) < 1.0e-6, panel.name() + " : valeur gardée");
				}
				BlockPos pos = oldPanel.pos();
				double direct = SolarExposure.exposure(nether, Vec3.atCenterOf(pos).add(0.0, 0.5, 0.0), new Vec3(0.0, 1.0, 0.0), null, pos, Direction.UP);
				helper.assertTrue(Math.abs(direct - 0.8) < 1.0e-6 && Math.abs(entity(nether, pos).exposure() - direct) < 1.0e-6,
					"ancien état : appel direct " + format(direct) + ", block entity " + format(entity(nether, pos).exposure()));
				// Réorienté sur place vers l'est : même bloc, la block entity est gardée.
				reoriented[0] = entity(nether, top.pos());
				reorientedAt[0] = nether.getGameTime();
				nether.setBlockAndUpdate(top.pos(), panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(Direction.EAST)));
				helper.assertTrue(entity(nether, top.pos()) == reoriented[0], "block entity gardée par la réorientation");
			})
			.thenWaitUntil(() -> {
				force.run();
				helper.assertTrue(Math.abs(reoriented[0].exposure() - 0.6) < 1.0e-6, "réorienté vers l'est : " + format(reoriented[0].exposure()));
			})
			.thenExecute(() -> {
				long ticks = nether.getGameTime() - reorientedAt[0];
				helper.assertTrue(ticks <= 2, "recalcul après la réorientation en " + ticks + " ticks (changement de face non vu ?)");
				panels.forEach(panel -> nether.setBlockAndUpdate(panel.pos(), Blocks.AIR.defaultBlockState()));
				chunks.forEach(chunk -> nether.setChunkForced(chunk.x(), chunk.z(), false));
			})
			.thenSucceed();
	}

	// --- (b) Vaisseau tourné vers le soleil ----------------------------------------------------------------------

	private static double exposure(ShipEntity ship, BlockPos local) {
		SEBlockEntity entity = ship.blockEntityHost() == null ? null : ship.blockEntityHost().get(local);
		return entity instanceof SolarPanelBlockEntity panel ? panel.exposure() : -1.0;
	}

	/**
	 * Vaisseau dans une tranche de l'espace (jouée par le Nether), deux panneaux de base côte à côte (face locale est, face locale ouest), tourné autour de z de
	 * {@code atan2(0,8 ; 0,6)} : l'est local pointe exactement sur le soleil, éclairement 1 et production crête ; l'ouest à 0. Un
	 * demi-tour de plus autour de z les inverse (le recalcul suit la pose).
	 */
	@GameTest(environment = SOLAR_SPACE, maxTicks = 4000)
	public void shipPanelPointedAtTheSunGivesItsPeak(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		BlockPos east = BlockPos.ZERO;
		BlockPos west = new BlockPos(0, 0, 1);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(east, panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(Direction.EAST)));
		storage.setBlockState(west, panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(Direction.WEST)));
		BlockPos origin = helper.absolutePos(new BlockPos(2, 0, 2)).atY(200);
		Vec3 point = Vec3.atCenterOf(origin);
		OrbitGameTests.forceNether(nether, point, true);
		ShipEntity[] ship = new ShipEntity[1];
		double peak = BlockDefinitions.SOLAR_PANEL.maxOutputMW();
		helper.startSequence()
			.thenWaitUntil(() -> {
				OrbitGameTests.forceNether(nether, point, true);
				if (!nether.isPositionEntityTicking(origin)) {
					OrbitGameTests.letLoadersWork();
					throw helper.assertionException("chunk du Nether pas encore prêt");
				}
			})
			.thenExecute(() -> {
				ship[0] = ShipEntity.create(nether, storage, origin);
				helper.assertTrue(nether.addFreshEntity(ship[0]), "ajout du vaisseau");
				ship[0].setPose(ship[0].getTransform().position(), new Quaterniond().rotateZ(SUN_ELEVATION));
				Vec3 normal = ship[0].getTransform().toWorldDir(new Vec3(1.0, 0.0, 0.0));
				helper.assertTrue(normal.subtract(0.6, 0.8, 0.0).length() < 1.0e-9, "est local vers le soleil : " + normal);
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.forceNether(nether, point, true);
				helper.assertTrue(Math.abs(exposure(ship[0], east) - 1.0) < 1.0e-6, "est local pointé sur le soleil : " + format(exposure(ship[0], east)));
			})
			.thenExecuteAfter(5, () -> {
				SolarPanelBlockEntity panel = TopologyTests.hosted(helper, ship[0], east, SolarPanelBlockEntity.class);
				helper.assertTrue(Math.abs(panel.availableOutput() - peak) < 1.0e-6 * peak, "production crête : " + panel.availableOutput() + ", crête " + peak);
				helper.assertValueEqual(exposure(ship[0], west), 0.0, "ouest local, dos au soleil");
				ship[0].setPose(ship[0].getTransform().position(), new Quaterniond().rotateZ(SUN_ELEVATION + Math.PI));
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.forceNether(nether, point, true);
				helper.assertTrue(Math.abs(exposure(ship[0], west) - 1.0) < 1.0e-6 && exposure(ship[0], east) == 0.0,
					"demi-tour : ouest " + format(exposure(ship[0], west)) + ", est " + format(exposure(ship[0], east)));
			})
			.thenExecute(() -> {
				ship[0].discard();
				OrbitGameTests.forceNether(nether, point, false);
			})
			.thenSucceed();
	}

	// --- (c) Overworld -------------------------------------------------------------------------------------------

	/**
	 * Overworld à ciel ouvert, soleil (0,6 ; 0,8 ; 0) : la face est reçoit 0,6 / 0,8 = 0,75 de la face du dessus (même ciel, même
	 * météo, calculés au même tick) ; l'ouest et le bas rien : ils tournent le dos au soleil ({@code n·d < 0}).
	 */
	@GameTest(environment = SOLAR, skyAccess = true, maxTicks = 200)
	public void overworldEastFaceGetsThreeQuartersOfTheTop(GameTestHelper helper) {
		Map<Direction, BlockPos> positions = new LinkedHashMap<>();
		positions.put(Direction.UP, new BlockPos(1, 1, 1));
		// Case lue pour le ciel : la voisine par la face, (2, 1, 3), à ciel ouvert.
		positions.put(Direction.EAST, new BlockPos(1, 1, 3));
		positions.put(Direction.WEST, new BlockPos(5, 1, 5));
		positions.put(Direction.DOWN, new BlockPos(5, 2, 1));
		positions.forEach((face, pos) -> helper.setBlock(pos, panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(face))));
		helper.startSequence()
			.thenWaitUntil(() -> {
				double up = helper.getBlockEntity(positions.get(Direction.UP), SolarPanelBlockEntity.class).exposure();
				helper.assertTrue(up > 0.05, "dessus éclairé : " + format(up));
			})
			.thenExecuteAfter(1, () -> {
				double up = helper.getBlockEntity(positions.get(Direction.UP), SolarPanelBlockEntity.class).exposure();
				double east = helper.getBlockEntity(positions.get(Direction.EAST), SolarPanelBlockEntity.class).exposure();
				helper.assertTrue(Math.abs(east / up - 0.75) < 1.0e-6, "est / dessus : " + format(east) + " / " + format(up));
				helper.assertValueEqual(helper.getBlockEntity(positions.get(Direction.WEST), SolarPanelBlockEntity.class).exposure(), 0.0, "ouest");
				helper.assertValueEqual(helper.getBlockEntity(positions.get(Direction.DOWN), SolarPanelBlockEntity.class).exposure(), 0.0, "bas");
			})
			.thenSucceed();
	}

	// --- (d) Anciens états -----------------------------------------------------------------------------------------

	/**
	 * Panneaux d'avant l'orientation (2 panneaux × 4 paliers) : stockage de vaisseau, entrée de palette de chunk et
	 * {@code NbtUtils#readBlockState}, propriété {@code orientation} retirée comme l'écrivait main : relus à l'état par défaut du
	 * palier ({@code north_up}), face active vers le haut. Journal : états des panneaux et du registre, avant et après.
	 */
	@GameTest
	public void oldPanelStatesReadFaceUp(GameTestHelper helper) {
		List<Block> blocks = panels();
		ShipBlockStorage source = new ShipBlockStorage();
		for (int i = 0; i < blocks.size(); i++) {
			for (BuildStage stage : BuildStage.values()) {
				source.setBlockState(new BlockPos(i, 0, stage.ordinal()), blocks.get(i).defaultBlockState().setValue(BuildStage.PROPERTY, stage));
			}
		}
		Tag saved = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
		helper.assertValueEqual(removeOrientation(saved), blocks.size() * BuildStage.values().length, "entrées de palette réécrites");
		ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
		helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
		int checked = 0;
		for (int i = 0; i < blocks.size(); i++) {
			Block block = blocks.get(i);
			for (BuildStage stage : BuildStage.values()) {
				BlockState expected = block.defaultBlockState().setValue(BuildStage.PROPERTY, stage);
				String label = BuiltInRegistries.BLOCK.getKey(block).getPath() + " " + stage;
				helper.assertTrue(expected.getValue(SolarPanelBlock.ORIENTATION) == ShapeOrientation.NORTH_UP, "défaut north_up : " + label);
				BlockState ship = result.storage().getBlockState(i, 0, stage.ordinal());
				helper.assertTrue(ship == expected, "stockage de vaisseau, " + label + " : " + ship);
				BlockState chunk = oldChunkState(helper, expected);
				helper.assertTrue(chunk == expected, "palette de chunk, " + label + " : " + chunk);
				CompoundTag tag = NbtUtils.writeBlockState(expected);
				helper.assertValueEqual(removeOrientation(tag), 1, "NbtUtils réécrit, " + label);
				BlockState nbt = NbtUtils.readBlockState(BuiltInRegistries.BLOCK, tag);
				helper.assertTrue(nbt == expected, "NbtUtils, " + label + " : " + nbt);
				for (BlockState read : List.of(ship, chunk, nbt)) {
					helper.assertValueEqual(SolarPanelBlock.activeFace(read), Direction.UP, "face active, " + label);
				}
				checked++;
			}
		}
		helper.assertValueEqual(checked, 8, "états vérifiés");
		int panelStates = blocks.stream().mapToInt(block -> block.getStateDefinition().getPossibleStates().size()).sum();
		helper.assertValueEqual(panelStates, 2 * 4 * 24, "états des panneaux");
		int before = blocks.size() * BuildStage.values().length;
		int registry = Block.BLOCK_STATE_REGISTRY.size();
		SpaceCraft.LOGGER.info("[SolarOrientation] panneaux solaires : {} états (avant l'orientation : {}) ; registre des états : {} (avant : {})",
			panelStates, before, registry, registry - panelStates + before);
		helper.succeed();
	}

	// --- (e) Anciens plans -----------------------------------------------------------------------------------------

	/**
	 * Plan de deux panneaux capturé aujourd'hui (v3), et ses copies d'avant l'orientation, sans {@code orientation} dans la palette :
	 * v1 (sans {@code version}) et v2. Au lacet, au basculement et à leur composée, v1 et v2 gardent leurs panneaux tels quels (comme
	 * les panneaux construits depuis leur projection : aucun conflit), v3 les tourne ({@code north_up} composé, en conflit avec ces
	 * panneaux, et pas avec des panneaux tournés). Un capteur d'un plan v2 tourne toujours en entier (roulis compris), comme en v3.
	 */
	@GameTest
	public void oldBlueprintsKeepTheirPanelsAndNewOnesTurnThem(GameTestHelper helper) {
		ShipBlockStorage source = new ShipBlockStorage();
		source.setBlockState(new BlockPos(0, 0, 0), ModBlocks.SOLAR_PANEL.defaultBlockState());
		source.setBlockState(new BlockPos(2, 0, 0), ModBlocks.ADVANCED_SOLAR_PANEL.defaultBlockState());
		BlueprintData current = BlueprintData.capture(UUID.randomUUID(), "Panneaux", null, "", 0L, source, state -> false);
		helper.assertValueEqual(current.version(), 3, "plan capturé aujourd'hui : format 3");
		helper.assertValueEqual(BlueprintData.SOLAR_VERSION, 3, "format des panneaux orientés");
		CompoundTag saved = (CompoundTag) BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, current).getOrThrow();
		helper.assertValueEqual(saved.getIntOr("version", 0), 3, "marqueur écrit sur le disque");
		CompoundTag v1Tag = saved.copy();
		v1Tag.remove("version");
		helper.assertValueEqual(removeOrientation(v1Tag), 2, "plan v1 : palette sans orientation");
		CompoundTag v2Tag = saved.copy();
		v2Tag.putInt("version", 2);
		helper.assertValueEqual(removeOrientation(v2Tag), 2, "plan v2 : palette sans orientation");
		BlueprintData v1 = BlueprintData.CODEC.parse(NbtOps.INSTANCE, v1Tag).getOrThrow();
		BlueprintData v2 = BlueprintData.CODEC.parse(NbtOps.INSTANCE, v2Tag).getOrThrow();
		helper.assertValueEqual(v1.version(), BlueprintData.LEGACY_VERSION, "plan v1");
		helper.assertValueEqual(v2.version(), BlueprintData.ROLL_VERSION, "plan v2");
		Map<String, BlueprintData> old = Map.of("v1", v1, "v2", v2);
		AxisRotation yaw = AxisRotation.nearest(new Quaterniond().rotateY(Math.PI / 2.0));
		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotateX(Math.PI / 2.0));
		helper.assertTrue(yaw.isYawOnly() && tilt.apply(Direction.UP) == Direction.SOUTH, "lacet et basculement (90° autour de x)");
		ProjectionCompare.Rules rules = new ProjectionCompare.Rules(BlockState::isAir, state -> true, state -> !state.isAir(), 0L);
		for (AxisRotation rotation : List.of(yaw, tilt, yaw.compose(tilt))) {
			for (BlockPos pos : List.of(new BlockPos(0, 0, 0), new BlockPos(2, 0, 0))) {
				BlockState planned = current.getBlockState(pos);
				String label = planned.getBlock() + ", " + rotation;
				for (Map.Entry<String, BlueprintData> entry : old.entrySet()) {
					BlockState state = entry.getValue().getBlockState(pos);
					helper.assertTrue(state == planned, entry.getKey() + " relu face vers le haut : " + state);
					helper.assertTrue(entry.getValue().rotateState(state, rotation) == state, entry.getKey() + " : panneau figé, " + label);
				}
				helper.assertValueEqual(SolarPanelBlock.orientation(current.rotateState(planned, rotation)), ShapeOrientation.NORTH_UP.then(rotation),
					"v3 : panneau tourné, " + label);
			}
			BlueprintTransform transform = new BlueprintTransform(new BlockPos(1000, 100, 1000), rotation, BlockPos.ZERO);
			// Panneaux construits avant l'orientation depuis cette projection : tels quels ; et panneaux tournés.
			Map<BlockPos, BlockState> oldBuilt = new HashMap<>();
			Map<BlockPos, BlockState> turned = new HashMap<>();
			current.forEachBlock((x, y, z, state) -> {
				oldBuilt.put(transform.toGrid(x, y, z), state);
				turned.put(transform.toGrid(x, y, z), panel(state.getBlock(), ShapeOrientation.NORTH_UP.then(rotation)));
			});
			ProjectionCompare.Reader oldReader = pos -> oldBuilt.getOrDefault(pos, Blocks.AIR.defaultBlockState());
			ProjectionCompare.Reader turnedReader = pos -> turned.getOrDefault(pos, Blocks.AIR.defaultBlockState());
			for (Map.Entry<String, BlueprintData> entry : old.entrySet()) {
				ProjectionCompare.Report report = ProjectionCompare.compare(new ProjectedPlan(entry.getValue(), transform), oldReader, rules, null);
				helper.assertValueEqual(report.total(), 2, entry.getKey() + " : cases, " + rotation);
				helper.assertValueEqual(report.conflicts() + report.unrotatable(), 0, entry.getKey() + " tourné contre les anciens panneaux, " + rotation);
				helper.assertValueEqual(report.built() + report.weld(), 2, entry.getKey() + " : tout est construit, " + rotation);
			}
			ProjectionCompare.Report newPlan = ProjectionCompare.compare(new ProjectedPlan(current, transform), oldReader, rules, null);
			helper.assertValueEqual(newPlan.conflicts(), 2, "v3 tourné : panneaux en conflit avec les anciens, " + rotation);
			ProjectionCompare.Report newTurned = ProjectionCompare.compare(new ProjectedPlan(current, transform), turnedReader, rules, null);
			helper.assertValueEqual(newTurned.conflicts() + newTurned.unrotatable(), 0, "v3 contre des panneaux tournés, " + rotation);
		}

		// Un capteur face vers le haut d'un plan v2 tourne toujours en entier (roulis compris), comme en v3 ; en v1, face seule.
		ShipBlockStorage sensors = new ShipBlockStorage();
		BlockState sensor = ModBlocks.SENSOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP);
		sensors.setBlockState(BlockPos.ZERO, sensor);
		CompoundTag sensorTag = (CompoundTag) BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE,
			BlueprintData.capture(UUID.randomUUID(), "Capteur", null, "", 0L, sensors, state -> false)).getOrThrow();
		sensorTag.putInt("version", 2);
		BlueprintData sensorV2 = BlueprintData.CODEC.parse(NbtOps.INSTANCE, sensorTag).getOrThrow();
		BlockState planned = sensorV2.getBlockState(BlockPos.ZERO);
		helper.assertValueEqual(FacingRollBlock.orientation(planned), ShapeOrientation.UP_SOUTH, "capteur du plan v2");
		helper.assertValueEqual(FacingRollBlock.orientation(sensorV2.rotateState(planned, yaw)), ShapeOrientation.UP_SOUTH.then(yaw), "v2 : roulis tourné");
		// Codé en dur : le lacet envoie le sud (haut du modèle) à l'est ; un plan v1 garderait le roulis 0 (up_south).
		helper.assertValueEqual(FacingRollBlock.orientation(sensorV2.rotateState(planned, yaw)), ShapeOrientation.UP_EAST, "v2 : codé en dur");
		helper.succeed();
	}

	// --- (f) Désassemblage -----------------------------------------------------------------------------------------

	/**
	 * Ancien panneau (palette sans {@code orientation}) sur un vaisseau tourné puis désassemblé : il garde la direction qu'il avait à
	 * bord. Basculement de 90° autour de x : {@code north_up} → {@code up_south}, face active au sud ; lacet de 90° : face active
	 * toujours vers le haut, orientation tournée ({@code west_up}). Attendus codés en dur.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void disassemblyTurnsAnOldPanelWithTheShip(GameTestHelper helper) {
		record Case(String name, Quaterniond pose, ShapeOrientation expected, Direction face) {
		}
		// rotateX, pas rotationX : Quaterniond#rotationX de JOML 1.10.8 écrit (sin, 0, cos, 0), un demi-tour autour de (1, 0, 1).
		List<Case> cases = List.of(new Case("basculement", new Quaterniond().rotateX(Math.PI / 2.0), ShapeOrientation.UP_SOUTH, Direction.SOUTH),
			new Case("lacet", new Quaterniond().rotateY(Math.PI / 2.0), ShapeOrientation.WEST_UP, Direction.UP));
		BlockPos panelLocal = new BlockPos(1, 1, 1);
		for (Case entry : cases) {
			ShipBlockStorage source = new ShipBlockStorage();
			TopologyTests.box(source, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
			source.setBlockState(panelLocal, ModBlocks.ADVANCED_SOLAR_PANEL.defaultBlockState());
			Tag saved = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
			helper.assertValueEqual(removeOrientation(saved), 1, "palette sans orientation");
			ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
			helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
			ShipEntity ship = TopologyTests.spawn(helper, result.storage(), new BlockPos(1, 3, 1));
			ship.setPose(ship.getTransform().position(), entry.pose());
			AxisRotation rotation = AxisRotation.nearest(ship.getTransform().rotation());
			AABB area = ship.getWorldBounds().inflate(1.0);
			ShipOperationResult back = ShipDisassembler.disassemble(ship);
			helper.assertTrue(back.success(), entry.name() + " : désassemblage refusé : " + back.message().getString());
			BlockPos found = null;
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(area.minX, area.minY, area.minZ), BlockPos.containing(area.maxX, area.maxY, area.maxZ))) {
				if (helper.getLevel().getBlockState(pos).is(ModBlocks.ADVANCED_SOLAR_PANEL)) {
					found = pos.immutable();
				}
			}
			helper.assertTrue(found != null, entry.name() + " : panneau posé par le désassemblage");
			BlockState state = helper.getLevel().getBlockState(found);
			helper.assertValueEqual(SolarPanelBlock.orientation(state), ShapeOrientation.NORTH_UP.then(rotation), entry.name() + " : orientation composée");
			helper.assertValueEqual(SolarPanelBlock.orientation(state), entry.expected(), entry.name() + " : orientation codée en dur");
			helper.assertValueEqual(SolarPanelBlock.activeFace(state), entry.face(), entry.name() + " : face active");
			// Blocs posés retirés : le cas suivant se désassemble au même endroit.
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(area.minX, area.minY, area.minZ), BlockPos.containing(area.maxX, area.maxY, area.maxZ))) {
				if (SpaceCraft.MOD_ID.equals(BuiltInRegistries.BLOCK.getKey(helper.getLevel().getBlockState(pos).getBlock()).getNamespace())) {
					helper.getLevel().setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				}
			}
		}
		helper.succeed();
	}

	// --- (g) Pose ----------------------------------------------------------------------------------------------------

	private static void look(ServerPlayer player, Vec3 look) {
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

	/**
	 * Pose à la main, dans le monde ({@code BlockPlaceContext}) et à bord ({@code ShipPlaceContext}) : au sol, au plafond et sur
	 * les quatre murs, regards variés : toujours l'état par défaut de l'ancien bloc (face vers le haut, roulis nul). Une pose réelle avec
	 * l'objet (créatif, sur un mur, regard de biais) donne le nouveau panneau, cellules à l'opposé du mur.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void handPlacementKeepsTheFaceUp(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 4, 5));
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1));
		try {
			BlockPos support = helper.absolutePos(new BlockPos(2, 3, 2));
			List<Vec3> looks = List.of(new Vec3(0.0, -1.0, -0.3), new Vec3(0.0, 1.0, 0.4), new Vec3(1.0, 0.0, 0.0), new Vec3(-0.5, -0.2, 1.0),
				new Vec3(0.3, 0.1, -1.0));
			int checked = 0;
			for (Block block : panels()) {
				for (Direction face : Direction.values()) {
					for (Vec3 view : looks) {
						look(player, view);
						Vec3 offset = Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5);
						BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(support).add(offset), face, support, false);
						String label = BuiltInRegistries.BLOCK.getKey(block).getPath() + ", face " + face + ", regard " + view;
						BlockState world = block.getStateForPlacement(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(block), hit));
						helper.assertTrue(world == block.defaultBlockState(), "monde : " + label + " : " + world);
						ShipPlaceContext onBoard = new ShipPlaceContext(ship, player, InteractionHand.MAIN_HAND, new ItemStack(block), BlockPos.ZERO, face,
							new Vec3(0.5, 0.5, 0.5).add(offset), view);
						BlockState local = block.getStateForPlacement(onBoard);
						helper.assertTrue(local == block.defaultBlockState(), "à bord : " + label + " : " + local);
						checked++;
					}
				}
			}
			helper.assertValueEqual(checked, 2 * 6 * looks.size(), "poses vérifiées");

			// Pose réelle avec l'objet, contre la face est d'un bloc de pierre, regard de biais vers l'ouest.
			BlockPos wall = new BlockPos(3, 1, 3);
			helper.setBlock(wall, Blocks.STONE);
			for (Block block : panels()) {
				BlockPos target = wall.east();
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block));
				look(player, new Vec3(-1.0, -0.4, 0.3));
				BlockPos absolute = helper.absolutePos(wall);
				player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
					new BlockHitResult(Vec3.atCenterOf(absolute).add(0.5, 0.0, 0.0), Direction.EAST, absolute, false)));
				helper.assertBlockPresent(BlockSuccessors.successor(block), target);
				helper.assertValueEqual(FootprintBlock.orientation(helper.getBlockState(target)), ShapeOrientation.EAST_UP, "posé à la main contre un mur");
				helper.setBlock(target, Blocks.AIR);
			}
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Outil de construction : les 24 orientations imposées aux deux nouveaux panneaux sont gardées telles quelles (pas de forme canonique)
	 * et posées telles quelles, quel que soit le regard. Pipette : bloc et orientation copiés ; sur un ancien panneau, le nouveau, sans
	 * l'orientation, qui n'a pas le même sens.
	 */
	@GameTest(maxTicks = 20)
	public void toolImposesAnyOrientationAndPipetteCopiesIt(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos target = base.above();
		helper.setBlock(base, Blocks.STONE);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			look(player, new Vec3(0.0, -1.0, 0.3));
			BlockPos absoluteBase = helper.absolutePos(base);
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false);
			int placed = 0;
			for (Block legacy : panels()) {
				Block block = BlockSuccessors.successor(legacy);
				Identifier id = BuiltInRegistries.BLOCK.getKey(block);
				for (ShapeOrientation orientation : ShapeOrientation.values()) {
					helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, id, ConstructionSelectPayload.AUTO,
						(byte) orientation.ordinal()), "orientation refusée : " + id + " " + orientation);
					helper.assertValueEqual(ConstructionToolItem.selection(player.getMainHandItem()).orientation().orElseThrow(), orientation,
						"orientation gardée telle quelle : " + id);
					player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
					helper.assertBlockPresent(block, target);
					helper.assertValueEqual(FootprintBlock.orientation(helper.getBlockState(target)), orientation, "orientation posée : " + id);
					helper.setBlock(target, Blocks.AIR);
					placed++;
				}
			}
			helper.assertValueEqual(placed, 2 * 24, "poses à l'outil");

			// Pipette (accroupi + clic) sur des panneaux posés à des orientations quelconques : orientation copiée.
			BlockPos picked = new BlockPos(3, 4, 3);
			Map<Block, ShapeOrientation> pipetted = Map.of(ModBlocks.SOLAR_PANEL, ShapeOrientation.WEST_DOWN, ModBlocks.ADVANCED_SOLAR_PANEL,
				ShapeOrientation.UP_EAST);
			for (Map.Entry<Block, ShapeOrientation> entry : pipetted.entrySet()) {
				Block successor = BlockSuccessors.successor(entry.getKey());
				for (boolean old : List.of(true, false)) {
					if (old) {
						helper.setBlock(picked, panel(entry.getKey(), entry.getValue()));
					} else {
						Footprints.place(helper, successor, picked, entry.getValue());
					}
					BlockPos absolute = helper.absolutePos(picked);
					player.setShiftKeyDown(true);
					player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
						new BlockHitResult(Vec3.atCenterOf(absolute), Direction.UP, absolute, false)));
					player.setShiftKeyDown(false);
					helper.assertValueEqual(ConstructionToolItem.selectedBlock(player.getMainHandItem()), successor, "bloc copié");
					helper.assertValueEqual(ConstructionToolItem.selection(player.getMainHandItem()).orientation(),
						old ? Optional.empty() : Optional.of(entry.getValue()), "orientation copiée : " + entry.getKey() + (old ? ", ancien" : ", nouveau"));
					helper.setBlock(picked, Blocks.AIR);
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- (h) Lacet et miroir vanilla -------------------------------------------------------------------------------

	/**
	 * {@code BlockState#rotate} et {@code #mirror} (gabarits de structure) sur les deux panneaux, attendus codés en dur : lacet
	 * horaire de {@code north_up} → {@code east_up} ; miroir gauche-droite (nord ↔ sud) de {@code north_up} → {@code south_up} (même
	 * face active, dessus tourné d'un demi-tour) ; miroir avant-arrière (est ↔ ouest) de {@code north_up} : inchangé ; miroirs de
	 * {@code north_east} → {@code north_west} (avant-arrière) et {@code south_east} (gauche-droite) ; miroir gauche-droite de
	 * {@code up_south} → {@code up_north} ; palier gardé. Composition sur les 24 orientations, comme les matrices : miroir
	 * gauche-droite puis demi-tour = miroir avant-arrière, et chaque miroir appliqué deux fois rend l'état de départ.
	 */
	@GameTest
	public void vanillaRotateAndMirror(GameTestHelper helper) {
		int composed = 0;
		for (Block block : panels()) {
			String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
			BlockState up = block.defaultBlockState();
			helper.assertValueEqual(SolarPanelBlock.orientation(up.rotate(Rotation.CLOCKWISE_90)), ShapeOrientation.EAST_UP, "lacet horaire, " + name);
			helper.assertValueEqual(SolarPanelBlock.orientation(up.rotate(Rotation.CLOCKWISE_180)), ShapeOrientation.SOUTH_UP, "demi-tour, " + name);
			helper.assertTrue(up.rotate(Rotation.NONE) == up, "sans rotation, " + name);
			helper.assertTrue(up.mirror(Mirror.NONE) == up, "sans miroir, " + name);
			helper.assertValueEqual(SolarPanelBlock.orientation(up.mirror(Mirror.LEFT_RIGHT)), ShapeOrientation.SOUTH_UP, "miroir gauche-droite, " + name);
			helper.assertTrue(up.mirror(Mirror.FRONT_BACK) == up, "miroir avant-arrière d'un panneau north_up : inchangé, " + name);
			BlockState east = panel(block, ShapeOrientation.NORTH_EAST);
			helper.assertValueEqual(SolarPanelBlock.orientation(east.mirror(Mirror.FRONT_BACK)), ShapeOrientation.NORTH_WEST, "miroir avant-arrière, " + name);
			helper.assertValueEqual(SolarPanelBlock.orientation(east.mirror(Mirror.LEFT_RIGHT)), ShapeOrientation.SOUTH_EAST, "miroir gauche-droite, " + name);
			BlockState south = panel(block, ShapeOrientation.UP_SOUTH);
			helper.assertValueEqual(SolarPanelBlock.orientation(south.mirror(Mirror.LEFT_RIGHT)), ShapeOrientation.UP_NORTH, "miroir gauche-droite, " + name);
			BlockState damaged = up.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED);
			helper.assertValueEqual(BuildStage.of(damaged.rotate(Rotation.COUNTERCLOCKWISE_90)), BuildStage.DAMAGED, "palier gardé (lacet), " + name);
			helper.assertValueEqual(BuildStage.of(damaged.mirror(Mirror.LEFT_RIGHT)), BuildStage.DAMAGED, "palier gardé (miroir), " + name);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				BlockState state = panel(block, orientation);
				String label = name + " " + orientation;
				BlockState mirroredThenTurned = state.mirror(Mirror.LEFT_RIGHT).rotate(Rotation.CLOCKWISE_180);
				helper.assertTrue(mirroredThenTurned == state.mirror(Mirror.FRONT_BACK), "gauche-droite puis demi-tour = avant-arrière, " + label + " : "
					+ SolarPanelBlock.orientation(mirroredThenTurned) + " ≠ " + SolarPanelBlock.orientation(state.mirror(Mirror.FRONT_BACK)));
				helper.assertTrue(state.mirror(Mirror.LEFT_RIGHT).mirror(Mirror.LEFT_RIGHT) == state, "miroir gauche-droite deux fois, " + label);
				helper.assertTrue(state.mirror(Mirror.FRONT_BACK).mirror(Mirror.FRONT_BACK) == state, "miroir avant-arrière deux fois, " + label);
				composed++;
			}
		}
		helper.assertValueEqual(composed, 2 * 24, "compositions vérifiées");
		helper.succeed();
	}

	// --- (i) Soleil sous l'horizon ---------------------------------------------------------------------------------

	/**
	 * Tranche de l'espace (jouée par le Nether ; pas d'horizon), soleil (0,96 ; −0,28 ; 0) sous l'horizon est : un panneau par
	 * face, chacun dans sa rangée ; le bas reçoit 0,28, l'est 0,96, le dessus et l'ouest rien (dos au soleil). Posés à y = 230 :
	 * sur ses 256 blocs, le rayon descend de 72 blocs et reste au-dessus du plafond de bedrock. Valeurs gardées, et égales à l'appel
	 * direct ({@link SolarExposure#exposure}).
	 */
	@GameTest(environment = BELOW_HORIZON_SPACE, maxTicks = 4000)
	public void spaceBottomSeesTheSunBelowTheHorizon(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		record Panel(BlockPos pos, Direction face, double expected) {
		}
		BlockPos base = helper.absolutePos(new BlockPos(2, 0, 2)).atY(230);
		Map<Direction, Double> expected = new LinkedHashMap<>();
		expected.put(Direction.DOWN, 0.28);
		expected.put(Direction.EAST, 0.96);
		expected.put(Direction.UP, 0.0);
		expected.put(Direction.WEST, 0.0);
		List<Panel> panels = new ArrayList<>();
		expected.forEach((face, value) -> panels.add(new Panel(base.offset(0, 0, 2 * panels.size()), face, value)));
		Set<ChunkPos> chunks = panels.stream().map(panel -> ChunkPos.containing(panel.pos())).collect(Collectors.toSet());
		Runnable force = () -> chunks.forEach(chunk -> nether.setChunkForced(chunk.x(), chunk.z(), true));
		force.run();
		chunks.forEach(chunk -> nether.getChunk(chunk.x(), chunk.z()));
		helper.startSequence()
			.thenWaitUntil(() -> {
				force.run();
				for (Panel panel : panels) {
					if (!nether.isPositionEntityTicking(panel.pos())) {
						OrbitGameTests.letLoadersWork();
						throw helper.assertionException("chunk du Nether pas encore prêt : face " + panel.face());
					}
				}
			})
			.thenExecute(() -> panels.forEach(panel -> nether.setBlockAndUpdate(panel.pos(), panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(panel.face())))))
			// Le bas et l'est éclairés prouvent le premier calcul ; posés au même tick, les autres sont calculés avec eux.
			.thenWaitUntil(() -> {
				force.run();
				for (Panel panel : panels) {
					SolarPanelBlockEntity entity = entity(nether, panel.pos());
					helper.assertTrue(entity != null && Math.abs(entity.exposure() - panel.expected()) < 1.0e-6, "face " + panel.face() + " : attendu "
						+ panel.expected() + ", " + (entity == null ? "absent" : format(entity.exposure())));
				}
			})
			.thenExecuteAfter(5, () -> {
				for (Panel panel : panels) {
					Vec3 normal = panel.face().getUnitVec3();
					double direct = SolarExposure.exposure(nether, Vec3.atCenterOf(panel.pos()).add(normal.scale(0.5)), normal, null, panel.pos(), panel.face());
					double kept = entity(nether, panel.pos()).exposure();
					helper.assertTrue(Math.abs(direct - panel.expected()) < 1.0e-6 && Math.abs(kept - panel.expected()) < 1.0e-6, "face " + panel.face()
						+ " : appel direct " + format(direct) + ", block entity " + format(kept));
				}
				panels.forEach(panel -> nether.setBlockAndUpdate(panel.pos(), Blocks.AIR.defaultBlockState()));
				chunks.forEach(chunk -> nether.setChunkForced(chunk.x(), chunk.z(), false));
			})
			.thenSucceed();
	}

	/**
	 * Overworld à ciel ouvert (planète), soleil (0,96 ; −0,28 ; 0) sous l'horizon : rien pour le bas ni pour l'est, qui le verraient
	 * sans la règle d'horizon ({@code n·d} de 0,28 et 0,96, ciel devant eux : 1 pour l'est, 0,4 sous le panneau du bas). Appel
	 * direct, et block entity après son premier calcul (premier tick du panneau, puis tous les 20 ticks).
	 */
	@GameTest(environment = BELOW_HORIZON, skyAccess = true, maxTicks = 200)
	public void overworldPanelsGetNothingBelowTheHorizon(GameTestHelper helper) {
		Map<Direction, BlockPos> positions = new LinkedHashMap<>();
		// Case lue pour le ciel : la voisine par la face, (2, 1, 3), à ciel ouvert.
		positions.put(Direction.EAST, new BlockPos(1, 1, 3));
		// Case lue pour le ciel : (5, 3, 1), de l'air sous le panneau.
		positions.put(Direction.DOWN, new BlockPos(5, 4, 1));
		positions.forEach((face, pos) -> helper.setBlock(pos, panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(face))));
		helper.startSequence()
			.thenExecuteAfter(25, () -> positions.forEach((face, pos) -> {
				BlockPos absolute = helper.absolutePos(pos);
				Vec3 normal = face.getUnitVec3();
				double direct = SolarExposure.exposure(helper.getLevel(), Vec3.atCenterOf(absolute).add(normal.scale(0.5)), normal, null, absolute, face);
				double entity = helper.getBlockEntity(pos, SolarPanelBlockEntity.class).exposure();
				helper.assertTrue(direct == 0.0 && entity == 0.0, "face " + face + " sous l'horizon : appel direct " + format(direct) + ", block entity "
					+ format(entity));
			}))
			.thenSucceed();
	}

	/**
	 * Vaisseau à l'envers dans l'overworld (demi-tour autour de x), au-dessus de la structure : son panneau de face locale vers le
	 * haut regarde le bas du monde, vers le soleil (0,96 ; −0,28 ; 0) sous l'horizon ({@code n·d} = 0,28, ciel ouvert sous la
	 * coque), et ne reçoit rien sur une planète. Avant la règle, un vaisseau à l'envers produisait la nuit. Appel direct et block
	 * entity.
	 */
	@GameTest(environment = BELOW_HORIZON, skyAccess = true, maxTicks = 200)
	public void upsideDownShipGetsNothingBelowTheHorizon(GameTestHelper helper) {
		BlockPos local = BlockPos.ZERO;
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(local, ModBlocks.SOLAR_PANEL.defaultBlockState());
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(2, 4, 2)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotateX(Math.PI));
		Vec3 normal = ship.getTransform().toWorldDir(new Vec3(0.0, 1.0, 0.0));
		helper.assertTrue(normal.subtract(0.0, -1.0, 0.0).length() < 1.0e-9, "dessus local vers le bas du monde : " + normal);
		helper.startSequence()
			.thenExecuteAfter(25, () -> {
				Vec3 faceCenter = ship.getTransform().toWorld(Vec3.atCenterOf(local).add(0.0, 0.5, 0.0));
				double direct = SolarExposure.exposure(helper.getLevel(), faceCenter, normal, ship, local, Direction.UP);
				helper.assertTrue(direct == 0.0 && exposure(ship, local) == 0.0, "vaisseau à l'envers : appel direct " + format(direct)
					+ ", block entity " + format(exposure(ship, local)));
			})
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	// --- (j) Panneau recouvert -------------------------------------------------------------------------------------

	/** Panneau de la structure, sa face active, et le bloc posé près de lui ({@code block} et {@code state} null : aucun). */
	private record Covered(BlockPos panel, Direction face, BlockPos block, BlockState state) {
	}

	private static double exposure(GameTestHelper helper, Map<String, Covered> cases, String name) {
		return helper.getBlockEntity(cases.get(name).panel(), SolarPanelBlockEntity.class).exposure();
	}

	private static void expect(GameTestHelper helper, Map<String, Covered> cases, String name, double expected) {
		double value = exposure(helper, cases, name);
		helper.assertTrue(Math.abs(value - expected) < 1.0e-6, name + " : attendu " + format(expected) + ", " + format(value));
	}

	/**
	 * Overworld, soleil (0,6 ; 0,8 ; 0) : la case lue pour le ciel est la voisine du panneau par sa face active (règle P1),
	 * pour le dessus comme pour l'est. Un bloc plein (pierre) posé contre la face active l'éteint (lumière du ciel nulle dans
	 * un bloc opaque) ; du verre laisse passer, comme à découvert ; un bloc posé à côté du panneau, pas contre sa face active,
	 * ne change rien (pierre à l'est d'un panneau face vers le haut, pierre sur un panneau face à l'est). Sous un seul bloc de
	 * pierre posé 2 blocs au-dessus, il reste du diffus, moins qu'à découvert. Grille statique de l'overworld : tous les
	 * panneaux sont calculés au même tick ; la lumière du ciel suit la pose des blocs en quelques ticks, le recalcul vient
	 * tous les 20 ticks. Journal, sans attendu : toit à 2 blocs, dalle du bas et dalle du haut contre le dessus (lumière du
	 * ciel vanilla dans la case lue).
	 */
	@GameTest(environment = SOLAR, skyAccess = true, maxTicks = 200)
	public void overworldPanelCoveredByStoneGetsNothing(GameTestHelper helper) {
		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState glass = Blocks.GLASS.defaultBlockState();
		BlockState bottomSlab = Blocks.STONE_SLAB.defaultBlockState();
		BlockState topSlab = bottomSlab.setValue(SlabBlock.TYPE, SlabType.TOP);
		// Panneaux à y = 1, un bloc au plus chacun ; aucun bloc posé dans la colonne au-dessus de la case lue d'un autre panneau.
		Map<String, Covered> cases = new LinkedHashMap<>();
		cases.put("dessus à découvert", new Covered(new BlockPos(0, 1, 0), Direction.UP, null, null));
		cases.put("dessus sous du verre", new Covered(new BlockPos(2, 1, 0), Direction.UP, new BlockPos(2, 2, 0), glass));
		cases.put("dessus sous de la pierre", new Covered(new BlockPos(4, 1, 0), Direction.UP, new BlockPos(4, 2, 0), stone));
		cases.put("dessus, pierre à l'est", new Covered(new BlockPos(6, 1, 0), Direction.UP, new BlockPos(7, 1, 0), stone));
		cases.put("est à découvert", new Covered(new BlockPos(0, 1, 2), Direction.EAST, null, null));
		cases.put("est, verre contre la face", new Covered(new BlockPos(3, 1, 2), Direction.EAST, new BlockPos(4, 1, 2), glass));
		cases.put("est, pierre contre la face", new Covered(new BlockPos(6, 1, 2), Direction.EAST, new BlockPos(7, 1, 2), stone));
		cases.put("est, pierre dessus", new Covered(new BlockPos(0, 1, 4), Direction.EAST, new BlockPos(0, 2, 4), stone));
		cases.put("dessus, toit à 2 blocs", new Covered(new BlockPos(3, 1, 4), Direction.UP, new BlockPos(3, 3, 4), stone));
		cases.put("dessus sous une dalle du bas", new Covered(new BlockPos(5, 1, 4), Direction.UP, new BlockPos(5, 2, 4), bottomSlab));
		cases.put("dessus sous une dalle du haut", new Covered(new BlockPos(7, 1, 4), Direction.UP, new BlockPos(7, 2, 4), topSlab));
		cases.values().forEach(entry -> {
			helper.setBlock(entry.panel(), panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(entry.face())));
			if (entry.block() != null) {
				helper.setBlock(entry.block(), entry.state());
			}
		});
		Runnable check = () -> {
			double up = exposure(helper, cases, "dessus à découvert");
			double east = exposure(helper, cases, "est à découvert");
			helper.assertTrue(up > 0.05, "dessus à découvert éclairé : " + format(up));
			helper.assertTrue(Math.abs(east / up - 0.75) < 1.0e-6, "est / dessus à découvert : " + format(east) + " / " + format(up));
			expect(helper, cases, "dessus sous de la pierre", 0.0);
			expect(helper, cases, "est, pierre contre la face", 0.0);
			expect(helper, cases, "dessus sous du verre", up);
			expect(helper, cases, "est, verre contre la face", east);
			expect(helper, cases, "dessus, pierre à l'est", up);
			expect(helper, cases, "est, pierre dessus", east);
			double roof = exposure(helper, cases, "dessus, toit à 2 blocs");
			helper.assertTrue(roof > 0.0 && roof < up, "toit à 2 blocs : du diffus, moins qu'à découvert : " + format(roof) + " / " + format(up));
		};
		helper.startSequence()
			.thenWaitUntil(check)
			// Un recalcul de plus (20 ticks) : valeurs gardées.
			.thenExecuteAfter(21, () -> {
				check.run();
				double up = exposure(helper, cases, "dessus à découvert");
				StringBuilder journal = new StringBuilder();
				for (String name : List.of("dessus, toit à 2 blocs", "dessus sous une dalle du bas", "dessus sous une dalle du haut")) {
					Covered entry = cases.get(name);
					BlockPos read = helper.absolutePos(entry.panel().relative(entry.face()));
					journal.append(String.format(Locale.ROOT, " ; %s : %.4f du découvert (lumière du ciel %d)", name, exposure(helper, cases, name) / up,
						helper.getLevel().getBrightness(LightLayer.SKY, read)));
				}
				SpaceCraft.LOGGER.info("[SolarOrientation] panneaux recouverts, dessus à découvert {}{}", format(up), journal);
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau aligné sur la grille du monde (origine entière, sans rotation) dans l'overworld, soleil (0,6 ; 0,8 ; 0) : la
	 * case lue pour le ciel est la case du monde voisine de la face active, pour le dessus comme pour l'est. Un bloc de pierre
	 * du monde posé contre la face l'éteint ; le panneau voisin, sans bloc devant, est éclairé. Quatre panneaux d'un seul
	 * tenant (une rangée nord-sud) : les rayons de l'ombre propre, dans le plan x-y de chacun, ne croisent pas les autres.
	 * Block entity, puis appel direct.
	 */
	@GameTest(environment = SOLAR, skyAccess = true, maxTicks = 200)
	public void alignedShipPanelCoveredByWorldStoneGetsNothing(GameTestHelper helper) {
		record Panel(String name, BlockPos local, Direction face, boolean covered) {
		}
		List<Panel> panels = List.of(new Panel("dessus à découvert", new BlockPos(0, 0, 0), Direction.UP, false),
			new Panel("dessus sous de la pierre", new BlockPos(0, 0, 1), Direction.UP, true),
			new Panel("est à découvert", new BlockPos(0, 0, 2), Direction.EAST, false),
			new Panel("est, pierre contre la face", new BlockPos(0, 0, 3), Direction.EAST, true));
		BlockPos origin = new BlockPos(2, 3, 2);
		ShipBlockStorage storage = new ShipBlockStorage();
		for (Panel panel : panels) {
			storage.setBlockState(panel.local(), panel(ModBlocks.SOLAR_PANEL, BY_FACE.get(panel.face())));
			if (panel.covered()) {
				helper.setBlock(origin.offset(panel.local()).relative(panel.face()), Blocks.STONE);
			}
		}
		ServerLevel level = helper.getLevel();
		ShipEntity ship = ShipEntity.create(level, storage, helper.absolutePos(origin));
		helper.assertTrue(level.addFreshEntity(ship), "ajout du vaisseau");
		Vec3 corner = ship.getTransform().toWorld(Vec3.ZERO);
		helper.assertTrue(corner.distanceTo(Vec3.atLowerCornerOf(helper.absolutePos(origin))) < 1.0e-9, "vaisseau aligné : " + corner);
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (Panel panel : panels) {
					double value = exposure(ship, panel.local());
					helper.assertTrue(panel.covered() ? value == 0.0 : value > 0.05, panel.name() + " : " + format(value));
				}
			})
			.thenExecute(() -> {
				for (Panel panel : panels) {
					Vec3 local = panel.face().getUnitVec3();
					Vec3 normal = ship.getTransform().toWorldDir(local);
					Vec3 faceCenter = ship.getTransform().toWorld(Vec3.atCenterOf(panel.local()).add(local.scale(0.5)));
					double direct = SolarExposure.exposure(level, faceCenter, normal, ship, panel.local(), panel.face());
					helper.assertTrue(panel.covered() ? direct == 0.0 : direct > 0.05, panel.name() + " : appel direct " + format(direct));
				}
			})
			.thenExecute(ship::discard)
			.thenSucceed();
	}
}
