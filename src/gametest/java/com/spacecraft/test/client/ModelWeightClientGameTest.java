package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipRenderStats;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.Footprints;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Poids des modèles à l'image : ce que coûtent cent blocs du même modèle, et un vaisseau d'environ 300 cases, posés dans le monde puis à
 * bord d'un vaisseau, immobile puis en mouvement. Banc de mesure, sans verdict : il ne tourne que nommé ({@code -PclientTests=ModelWeight}).
 *
 * <p>Chaque tour mesure la scène vide, le mur posé, le mur à bord immobile, le mur à bord en mouvement, au même endroit et sous le même
 * regard. Le chiffre retenu est l'écart avec la moyenne des deux scènes vides qui encadrent le tour (médiane des tours) : la charge de la
 * machine, qui change d'une minute à l'autre, s'y annule. À bord, chaque face est réécrite par le processeur à chaque image
 * ({@code ShipMeshSubmitter}) ; dans le monde, la carte graphique la relit dans le maillage du chunk.
 *
 * <p>Propriétés de la JVM ({@code -PclientJvmArgs}) :
 * <ul>
 *   <li>{@code spacecraft.bench.models} : cas à mesurer, séparés par des points-virgules (tous par défaut) ;</li>
 *   <li>{@code spacecraft.bench.oldPack} : dossier d'un pack de ressources aux modèles d'une ancienne version. Les mêmes cas sont mesurés
 *       une seconde fois avec lui, les blocs qui ont changé de taille étant remplacés par leur ancien bloc ;</li>
 *   <li>{@code spacecraft.bench.rounds} : nombre de tours (3).</li>
 * </ul>
 * Résultats au journal ({@code [ModelWeight]}) et dans {@code build/model_weight.csv}.
 */
public class ModelWeightClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final BlockPos STAGE = new BlockPos(0, GROUND + 2, 40);
	private static final int SETTLE_TICKS = 10;
	private static final int MEASURE_TICKS = 40;
	private static final int MESH_RUNS = 5;
	private static final int ROUNDS = Integer.getInteger("spacecraft.bench.rounds", 3);

	/** Vaisseau promené par {@link #sway} : identifiant (0 : aucun), pose de repos. */
	private static volatile int swaying;
	private static Vector3d restPosition;
	private static Quaterniond restRotation;
	private static boolean swayRegistered;

	/** Où poser un bloc entier dont la boîte des cases commence en {@code min}. */
	private interface Grid {
		void put(Block block, BlockPos min);
	}

	/**
	 * Un cas : {@code size} est sa boîte (à partir de {@link #STAGE}), {@code now} la pose avec les blocs d'aujourd'hui, {@code before} avec
	 * ceux de l'ancienne version.
	 */
	private record Case(String name, int blocks, BlockPos size, Consumer<Grid> now, Consumer<Grid> before) {
	}

	/** Une mesure : image nette (p50, p99), carte graphique, faces émises et temps d'extraction et d'émission d'un vaisseau. */
	private record Frame(double p50, double p99, double gpu, double ship, long quads) {
		Frame minus(Frame a, Frame b) {
			return new Frame(p50 - (a.p50 + b.p50) / 2.0, p99 - (a.p99 + b.p99) / 2.0, gpu - (a.gpu + b.gpu) / 2.0, ship, quads);
		}

		static Frame median(List<Frame> frames) {
			return new Frame(middle(frames.stream().mapToDouble(Frame::p50)), middle(frames.stream().mapToDouble(Frame::p99)),
				middle(frames.stream().mapToDouble(Frame::gpu)), middle(frames.stream().mapToDouble(Frame::ship)), frames.getLast().quads);
		}

		private static double middle(java.util.stream.DoubleStream values) {
			double[] sorted = values.sorted().toArray();
			return sorted[sorted.length / 2];
		}
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.named(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		FrameProbe.install();
		registerSway();
		int savedLimit = context.computeOnClient(minecraft -> minecraft.options.framerateLimit().get());
		boolean savedVsync = context.computeOnClient(minecraft -> minecraft.options.enableVsync().get());
		InactivityFpsLimit savedInactivity = context.computeOnClient(minecraft -> minecraft.options.inactivityFpsLimit().get());
		double fadeIn = context.computeOnClient(minecraft -> minecraft.options.chunkSectionFadeInTime().get());
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, true);
			minecraft.options.chunkSectionFadeInTime().set(0.0);
			minecraft.options.framerateLimit().set(260);
			minecraft.options.enableVsync().set(false);
			minecraft.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
		});
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamerule spawn_mobs false");
			server.runCommand("gamemode spectator @a");
			world.getConnection().waitForChunksRender();
			List<Case> cases = selected();
			// Un tour pour rien d'abord : le client compile encore son code, et le premier cas en porterait le prix.
			measure(context, world, cases.getFirst(), "chauffe", cases.getFirst().now(), 1);
			for (Case one : cases) {
				measure(context, world, one, "actuel", one.now(), ROUNDS);
			}
			String oldPack = System.getProperty("spacecraft.bench.oldPack", "");
			if (!oldPack.isBlank()) {
				useOldPack(context, Path.of(oldPack));
				world.getConnection().waitForChunksRender();
				measure(context, world, cases.getFirst(), "chauffe", cases.getFirst().before(), 1);
				for (Case one : cases) {
					measure(context, world, one, "ancien", one.before(), ROUNDS);
				}
			}
		} finally {
			swaying = 0;
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.options.chunkSectionFadeInTime().set(fadeIn);
				minecraft.options.framerateLimit().set(savedLimit);
				minecraft.options.enableVsync().set(savedVsync);
				minecraft.options.inactivityFpsLimit().set(savedInactivity);
			});
		}
	}

	// --- Cas ------------------------------------------------------------------------------------------------

	private static List<Case> selected() {
		List<Case> all = new ArrayList<>();
		for (Block block : List.of(ModBlocks.GRAVITY_GENERATOR, ModBlocks.ASSEMBLER, ModBlocks.GYROSCOPE, ModBlocks.CONNECTOR, ModBlocks.SURVIVAL_KIT,
			ModBlocks.SMALL_CARGO_CONTAINER, ModBlocks.ATMOSPHERIC_THRUSTER, ModBlocks.ION_THRUSTER, ModBlocks.HYDROGEN_THRUSTER)) {
			all.add(wall(name(block), block, block, 10, 10, 1));
		}
		all.add(wall(name(ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1), ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1, ModBlocks.OXYGEN_HYDROGEN_GENERATOR, 20, 5, 1));
		all.add(new Case("vaisseau_mele", 1, new BlockPos(9, 4, 15), grid -> mixedShip(grid, true), grid -> mixedShip(grid, false)));
		all.add(new Case("coque_seule", 1, new BlockPos(9, 4, 15), ModelWeightClientGameTest::hull, ModelWeightClientGameTest::hull));
		// Jusqu'où aller avant que le bloc le plus chargé se voie : mur de 800, puis quatre murs l'un derrière l'autre.
		all.add(wall("gravity_generator_x400", ModBlocks.GRAVITY_GENERATOR, ModBlocks.GRAVITY_GENERATOR, 20, 20, 1));
		all.add(wall("gravity_generator_x1600", ModBlocks.GRAVITY_GENERATOR, ModBlocks.GRAVITY_GENERATOR, 20, 20, 4));
		String wanted = System.getProperty("spacecraft.bench.models", "");
		if (wanted.isBlank()) {
			return all;
		}
		List<String> names = Arrays.stream(wanted.split(";")).map(String::trim).toList();
		List<Case> chosen = all.stream().filter(one -> names.contains(one.name())).toList();
		if (chosen.size() != names.size()) {
			throw new AssertionError("cas inconnu dans " + names + " ; cas possibles : " + all.stream().map(Case::name).toList());
		}
		return chosen;
	}

	private static String name(Block block) {
		return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getPath();
	}

	/** Mur de {@code nx} × {@code ny} blocs jointifs, sur {@code nz} épaisseurs séparées d'une case ; façade vers le regard. */
	private static Case wall(String name, Block now, Block before, int nx, int ny, int nz) {
		int[] box = extent(now);
		return new Case(name, nx * ny * nz, new BlockPos(nx * box[0], ny * box[1], nz * (box[2] + 1) - 1), grid -> rows(grid, now, nx, ny, nz),
			grid -> rows(grid, before, nx, ny, nz));
	}

	private static void rows(Grid grid, Block block, int nx, int ny, int nz) {
		int[] box = extent(block);
		for (int z = 0; z < nz; z++) {
			for (int y = 0; y < ny; y++) {
				for (int x = 0; x < nx; x++) {
					grid.put(block, new BlockPos(x * box[0], y * box[1], z * (box[2] + 1)));
				}
			}
		}
	}

	private static int[] extent(Block block) {
		if (!(block instanceof FootprintEntityBlock)) {
			return new int[] {1, 1, 1};
		}
		int[] box = Footprints.footprint(block).bounds(ShapeOrientation.NORTH_UP);
		return new int[] {box[3] - box[0] + 1, box[4] - box[1] + 1, box[5] - box[2] + 1};
	}

	/** Coque fermée de 7 × 4 × 11 cases en armure légère, les propulseurs autour : x 1 à 7, z 0 à 10. */
	private static void hull(Grid grid) {
		for (int x = 1; x <= 7; x++) {
			for (int y = 0; y < 4; y++) {
				for (int z = 0; z < 11; z++) {
					if (x == 1 || x == 7 || y == 0 || y == 3 || z == 0 || z == 10) {
						grid.put(ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(x, y, z));
					}
				}
			}
		}
	}

	/**
	 * Vaisseau d'environ 300 cases : la coque de {@link #hull}, l'intérieur plein de machines (comptes d'un petit transporteur), seize petits
	 * propulseurs dehors. Rangé case par case, sans souci de fonctionner : seules ses faces comptent.
	 */
	private static void mixedShip(Grid grid, boolean now) {
		hull(grid);
		List<Block> inside = new ArrayList<>();
		add(inside, 1, ModBlocks.SMALL_REACTOR, now ? ModBlocks.MEDICAL_ROOM_2X1X2 : ModBlocks.MEDICAL_ROOM, ModBlocks.ASSEMBLER, ModBlocks.SURVIVAL_KIT,
			ModBlocks.GRAVITY_GENERATOR, ModBlocks.CONNECTOR, ModBlocks.CONVEYOR_SORTER, ModBlocks.PROGRAMMABLE_BLOCK, ModBlocks.TIMER_BLOCK,
			ModBlocks.REMOTE_CONTROL, ModBlocks.CAMERA);
		add(inside, 2, now ? ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1 : ModBlocks.OXYGEN_HYDROGEN_GENERATOR,
			now ? ModBlocks.OXYGEN_TANK_1X2X1 : ModBlocks.OXYGEN_TANK, now ? ModBlocks.HYDROGEN_TANK_1X2X1 : ModBlocks.HYDROGEN_TANK, ModBlocks.AIR_VENT,
			ModBlocks.GATLING_GUN, ModBlocks.SMALL_CARGO_CONTAINER);
		add(inside, 4, ModBlocks.GYROSCOPE, ModBlocks.BATTERY);
		add(inside, 12, ModBlocks.CONVEYOR_JUNCTION);
		boolean[][][] taken = new boolean[5][2][9];
		for (Block block : inside) {
			place(grid, block, taken);
		}
		List<Block> thrusters = List.of(ModBlocks.ATMOSPHERIC_THRUSTER, ModBlocks.ION_THRUSTER, ModBlocks.HYDROGEN_THRUSTER);
		for (int i = 0; i < 8; i++) {
			// Huit derrière, quatre sur chaque flanc.
			grid.put(thrusters.get(i % 3), new BlockPos(1 + i % 4 * 2, 1 + i / 4, 11));
			grid.put(thrusters.get(i % 3), new BlockPos(i / 4 * 8, 1 + i % 2, 2 + i % 4 / 2 * 4));
		}
	}

	private static void add(List<Block> list, int count, Block... blocks) {
		for (Block block : blocks) {
			for (int i = 0; i < count; i++) {
				list.add(block);
			}
		}
	}

	/** Premier emplacement libre de l'intérieur (5 × 2 × 9 cases à partir de (2, 1, 1)). */
	private static void place(Grid grid, Block block, boolean[][][] taken) {
		int[] box = extent(block);
		for (int z = 0; z + box[2] <= 9; z++) {
			for (int y = 0; y + box[1] <= 2; y++) {
				for (int x = 0; x + box[0] <= 5; x++) {
					if (free(taken, x, y, z, box, false)) {
						free(taken, x, y, z, box, true);
						grid.put(block, new BlockPos(2 + x, 1 + y, 1 + z));
						return;
					}
				}
			}
		}
		throw new AssertionError("plus de place à l'intérieur pour " + block);
	}

	private static boolean free(boolean[][][] taken, int x0, int y0, int z0, int[] box, boolean take) {
		for (int x = x0; x < x0 + box[0]; x++) {
			for (int y = y0; y < y0 + box[1]; y++) {
				for (int z = z0; z < z0 + box[2]; z++) {
					if (take) {
						taken[x][y][z] = true;
					} else if (taken[x][y][z]) {
						return false;
					}
				}
			}
		}
		return true;
	}

	private static BlockState oneCell(Block block) {
		BlockState state = block.defaultBlockState();
		if (state.hasProperty(BuildStage.PROPERTY)) {
			state = state.setValue(BuildStage.PROPERTY, BuildStage.COMPLETE);
		}
		return state.hasProperty(SEBlock.FACING) ? state.setValue(SEBlock.FACING, Direction.NORTH) : state;
	}

	private static Grid inWorld(ServerLevel level) {
		return (block, min) -> {
			BlockPos at = STAGE.offset(min);
			if (block instanceof FootprintEntityBlock) {
				level.setBlockAndUpdate(Footprints.mainAt(block, at, ShapeOrientation.NORTH_UP), Footprints.mainState(block, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE));
			} else {
				level.setBlockAndUpdate(at, oneCell(block));
			}
		};
	}

	private static Grid aboard(ShipBlockStorage storage) {
		return (block, min) -> {
			if (block instanceof FootprintEntityBlock) {
				Footprints.put(storage, block, Footprints.mainAt(block, min, ShapeOrientation.NORTH_UP), ShapeOrientation.NORTH_UP);
			} else {
				storage.setBlockState(min, oneCell(block));
			}
		};
	}

	// --- Mesure ---------------------------------------------------------------------------------------------

	private static void measure(ClientGameTestContext context, TestSingleplayerContext world, Case one, String version, Consumer<Grid> layout, int rounds) {
		TestServerContext server = world.getServer();
		BlockPos size = one.size();
		Vec3 center = Vec3.atLowerCornerOf(STAGE).add(size.getX() / 2.0, size.getY() / 2.0, size.getZ() / 2.0);
		double span = Math.max(size.getX(), size.getY() * 16.0 / 9.0);
		// Le vaisseau se regarde de trois quarts, un mur de face.
		boolean ship = one.blocks() == 1;
		Vec3 eye = ship ? center.add(-11.0, 6.0, -13.0) : center.add(0.0, 1.0, -size.getZ() / 2.0 - 2.0 - span * 0.6);
		look(server, eye, center);
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		List<Frame> placed = new ArrayList<>();
		List<Frame> still = new ArrayList<>();
		List<Frame> moving = new ArrayList<>();
		int[] drawn = {0, 0};
		double sections = Double.NaN;
		double mesh = Double.NaN;
		String scene = one.name() + " " + version;
		Frame empty = frame(context, world, scene + " vide");
		for (int round = 0; round < rounds; round++) {
			server.runOnServer(s -> layout.accept(inWorld(s.overworld())));
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			Frame wall = frame(context, world, scene + " monde");
			if (round == 0) {
				drawn = context.computeOnClient(minecraft -> drawnQuads(minecraft, size));
				Shots.take(context, "poids_" + one.name() + "_" + version);
				sections = sectionMesh(context, size);
			}
			server.runOnServer(s -> clear(s.overworld(), size));
			server.runCommand("kill @e[type=item]");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			int id = server.computeOnServer(s -> {
				ShipBlockStorage storage = new ShipBlockStorage();
				layout.accept(aboard(storage));
				ShipEntity entity = ShipEntity.create(s.overworld(), storage, STAGE);
				if (!s.overworld().addFreshEntity(entity)) {
					throw new AssertionError("vaisseau refusé : " + scene);
				}
				return entity.getId();
			});
			context.waitFor(minecraft -> clientShip(minecraft, id) != null && mesh(minecraft, id).isSettled() && mesh(minecraft, id).sections().size() > 0, 400);
			Frame rest = frame(context, world, scene + " bord");
			if (round == 0) {
				Shots.take(context, "poids_" + one.name() + "_" + version + "_bord");
				mesh = context.computeOnClient(minecraft -> shipMesh(minecraft, id));
				context.waitFor(minecraft -> mesh(minecraft, id).isSettled(), 400);
			}
			server.runOnServer(s -> sway(ShipManager.get(s.overworld()).byId(id)));
			Frame sway = frame(context, world, scene + " mouvement");
			server.runOnServer(s -> {
				swaying = 0;
				ShipManager.get(s.overworld()).byId(id).discard();
			});
			context.waitFor(minecraft -> clientShip(minecraft, id) == null, 200);
			Frame after = frame(context, world, scene + " vide");
			placed.add(wall.minus(empty, after));
			still.add(rest.minus(empty, after));
			moving.add(sway.minus(empty, after));
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ModelWeight] %s, tour %d : vide p50 %.3f / %.3f p99 %.2f / %.2f ; monde %.3f p99 %.2f ; "
				+ "bord %.3f p99 %.2f (vaisseau %.3f) ; mouvement %.3f p99 %.2f (vaisseau %.3f)", scene, round + 1, empty.p50, after.p50, empty.p99, after.p99,
				wall.p50, wall.p99, rest.p50, rest.p99, rest.ship, sway.p50, sway.p99, sway.ship));
			empty = after;
		}
		Frame inWorld = Frame.median(placed);
		Frame atRest = Frame.median(still);
		Frame underway = Frame.median(moving);
		write(String.format(Locale.ROOT, "%s;%s;%d;%d;%d;%d;%.3f;%.3f;%.2f;%.3f;%.2f;%.3f;%.2f;%.3f;%.3f;%.2f;%.3f;%.3f;%.2f;%.3f", one.name(), version, one.blocks(),
			drawn[1], drawn[0], atRest.quads, empty.p50, inWorld.p50, inWorld.p99, inWorld.gpu, sections, atRest.p50, atRest.p99, atRest.gpu, atRest.ship, mesh,
			underway.p50, underway.ship, underway.p99, underway.gpu));
	}

	/** Image nette, carte graphique et part du vaisseau, sur {@link #MEASURE_TICKS} ticks. */
	private static Frame frame(ClientGameTestContext context, TestSingleplayerContext world, String scenario) {
		context.waitTicks(SETTLE_TICKS);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> {
			ShipRenderStats.startRecording();
			RenderCostProbe.armGpu();
			FrameProbe.arm();
		});
		context.waitTicks(MEASURE_TICKS);
		return context.computeOnClient(minecraft -> {
			FrameProbe.Report report = FrameProbe.disarm("poids : " + scenario);
			double gpu = RenderCostProbe.disarmGpu();
			ShipRenderStats.Recording ships = ShipRenderStats.stopRecording();
			long[] cost = new long[ships.frames()];
			for (int i = 0; i < cost.length; i++) {
				cost[i] = ships.extract()[i] + ships.emit()[i];
			}
			Arrays.sort(cost);
			long[] quads = ships.quads().clone();
			Arrays.sort(quads);
			return new Frame(report.p50, report.p99, gpu, cost.length == 0 ? 0.0 : cost[cost.length / 2] / 1.0e6, quads.length == 0 ? 0L : quads[quads.length / 2]);
		});
	}

	/** {faces tracées, cases occupées} de la scène posée : faces sans cullface, plus celles que le voisin ne cache pas. */
	private static int[] drawnQuads(Minecraft minecraft, BlockPos size) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		List<BlockStateModelPart> parts = new ArrayList<>();
		int quads = 0;
		int cells = 0;
		for (BlockPos pos : BlockPos.betweenClosed(STAGE, STAGE.offset(size).offset(-1, -1, -1))) {
			BlockState state = minecraft.level.getBlockState(pos);
			if (state.isAir()) {
				continue;
			}
			cells++;
			parts.clear();
			models.get(state).collectParts(RandomSource.create(42L), parts);
			for (BlockStateModelPart part : parts) {
				quads += part.getQuads(null).size();
				for (Direction side : Direction.values()) {
					if (Block.shouldRenderFace(state, minecraft.level.getBlockState(pos.relative(side)), side)) {
						quads += part.getQuads(side).size();
					}
				}
			}
		}
		return new int[] {quads, cells};
	}

	/** Temps de maillage (ms, un fil) des sections de chunk de la scène, médiane de {@link #MESH_RUNS} passages ; NaN hors vanilla. */
	private static double sectionMesh(ClientGameTestContext context, BlockPos size) {
		Set<Long> keys = new LinkedHashSet<>();
		for (BlockPos pos : BlockPos.betweenClosed(STAGE, STAGE.offset(size).offset(-1, -1, -1))) {
			keys.add(SectionPos.asLong(pos));
		}
		context.runOnClient(minecraft -> RenderCostProbe.armSections());
		for (int run = 1; run <= MESH_RUNS; run++) {
			context.runOnClient(minecraft -> keys.forEach(key -> minecraft.level.setSectionDirtyWithNeighbors(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key))));
			for (int tick = 0; tick < 40; tick++) {
				context.waitTick();
				int least = keys.stream().mapToInt(RenderCostProbe::sectionRuns).min().orElse(0);
				if (least >= run) {
					break;
				}
			}
		}
		return RenderCostProbe.disarmSections(keys);
	}

	/** Maillage complet du vaisseau, meilleur de {@link #MESH_RUNS} (ms ; en jeu, il se fait sur un fil de fond). */
	private static double shipMesh(Minecraft minecraft, int id) {
		ShipEntity ship = clientShip(minecraft, id);
		ShipMesh mesh = mesh(minecraft, id);
		long best = Long.MAX_VALUE;
		for (int run = 0; run < MESH_RUNS; run++) {
			mesh.markAllDirty(ship.getStorage());
			mesh.rebuild(ship, minecraft.level, Long.MAX_VALUE);
			best = Math.min(best, mesh.lastBuildNanos());
		}
		return best / 1.0e6;
	}

	private static void clear(ServerLevel level, BlockPos size) {
		for (BlockPos pos : BlockPos.betweenClosed(STAGE, STAGE.offset(size).offset(-1, -1, -1))) {
			if (!level.getBlockState(pos).isAir()) {
				level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
			}
		}
	}

	private static ShipEntity clientShip(Minecraft minecraft, int id) {
		return minecraft.level == null ? null : ShipManager.get(minecraft.level).byId(id);
	}

	private static ShipMesh mesh(Minecraft minecraft, int id) {
		return ((ClientShipState) clientShip(minecraft, id).getClientExtension()).mesh();
	}

	// --- Mouvement, pack, résultats -------------------------------------------------------------------------

	private static void sway(ShipEntity ship) {
		restPosition = new Vector3d(ship.getTransform().position());
		restRotation = new Quaterniond(ship.getTransform().rotation());
		swaying = ship.getId();
	}

	/** Une fois par client : le vaisseau désigné va et vient d'un demi-bloc et tourne de 9° au plus, sans quitter le champ. */
	private static void registerSway() {
		if (swayRegistered) {
			return;
		}
		swayRegistered = true;
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			int id = swaying;
			if (id != 0 && ShipManager.get(server.overworld()).byId(id) instanceof ShipEntity ship && !ship.isRemoved()) {
				double t = server.getTickCount();
				ship.setPose(new Vector3d(restPosition).add(0.5 * Math.sin(t / 7.0), 0.3 * Math.sin(t / 5.0), 0.0),
					new Quaterniond(restRotation).rotateY(0.15 * Math.sin(t / 9.0)).rotateX(0.08 * Math.sin(t / 6.0)));
				ship.setVelocity(new Vector3d());
				ship.setAngularVelocity(new Vector3d());
			}
		});
	}

	/** Copie le pack {@code source} dans le dossier du jeu, le met au-dessus des ressources du mod et recharge. */
	private static void useOldPack(ClientGameTestContext context, Path source) {
		context.runOnClient(minecraft -> {
			Path target = minecraft.getResourcePackDirectory().resolve("ancienne_version");
			try (Stream<Path> files = Files.walk(source)) {
				for (Path file : files.toList()) {
					Path copy = target.resolve(source.relativize(file).toString());
					if (Files.isDirectory(file)) {
						Files.createDirectories(copy);
					} else {
						Files.copy(file, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
					}
				}
			} catch (IOException failure) {
				throw new UncheckedIOException(failure);
			}
			var packs = minecraft.getResourcePackRepository();
			packs.reload();
			List<String> ids = new ArrayList<>(packs.getSelectedIds());
			ids.add("file/ancienne_version");
			packs.setSelected(ids);
			if (!packs.getSelectedIds().contains("file/ancienne_version")) {
				throw new AssertionError("pack de l'ancienne version absent : " + packs.getAvailableIds());
			}
		});
		MultiCellBudget.reload(context);
		context.runOnClient(minecraft -> {
			if (!minecraft.getResourcePackRepository().getSelectedIds().contains("file/ancienne_version")) {
				throw new AssertionError("pack de l'ancienne version écarté au rechargement");
			}
		});
	}

	private static final String HEADER = "cas;version;blocs;cases;faces_monde;faces_bord;vide_p50;monde_dp50;monde_dp99;monde_dgpu;chunk_ms;bord_dp50;bord_dp99;bord_dgpu;"
		+ "vaisseau_ms;maillage_bord_ms;mouv_dp50;mouv_vaisseau_ms;mouv_dp99;mouv_dgpu";

	private static void write(String line) {
		SpaceCraft.LOGGER.info("[ModelWeight] {}", line);
		// Dossier du jeu : build/run/clientGameTest, vidé à chaque lancement.
		Path file = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("../../model_weight.csv").normalize();
		try {
			if (!Files.exists(file)) {
				Files.writeString(file, HEADER + System.lineSeparator(), StandardCharsets.UTF_8);
			}
			Files.writeString(file, line + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
		} catch (IOException failure) {
			throw new UncheckedIOException(failure);
		}
	}

	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}
}
