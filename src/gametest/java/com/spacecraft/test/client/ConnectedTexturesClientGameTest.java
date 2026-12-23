package com.spacecraft.test.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.connected.ConnectedCells;
import com.spacecraft.client.render.connected.ConnectedModel;
import com.spacecraft.client.render.ship.ShipLayerMesh;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ConnectedTiles;
import com.spacecraft.content.block.armor.shape.ShapeConnections;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeQuads;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.joml.Matrix4f;
import org.joml.Quaterniond;

/**
 * Textures connectées des armures et de la vitre (ARMOR_SHAPES_DESIGN, « Textures connectées »), captures {@code connected_*} :
 * <ol>
 *   <li>modèles chargés : raccordés aux paliers complet et endommagé, ordinaires ailleurs ; sans contexte (objet, aperçu, fissures), la
 *       texture habituelle à bordure complète ; modèle remplacé par un pack : le sien, sans raccord, et une seule ligne au journal ;</li>
 *   <li>une même scène ({@link #scene}) à cheval sur des limites de chunk et de section, dans le monde puis à bord, immobile et tournée :
 *       chaque quad porte la tuile et les UV que donne la règle appliquée aux blocs de la scène ({@link #expected}) ;</li>
 *   <li>pose, casse, palier d'un bloc voisin : dans le monde, l'image est celle d'un terrain entièrement refait ; à bord, le maillage est
 *       celui de la règle et d'une reconstruction complète ;</li>
 *   <li>rechargement des ressources : cache reparti d'un neuf, même image ; cache partagé entre fils ;</li>
 *   <li>coût du maillage de 5 000 blocs, avec et sans raccord, dans le même lancement (≤ {@value #MAX_COST_RATIO} pour des cubes et pour
 *       une coque, ≤ {@value #MAX_RANDOM_COST_RATIO} pour des formes au hasard).</li>
 * </ol>
 */
public class ConnectedTexturesClientGameTest implements FabricClientGameTest {
	/** Limites de section au milieu de la scène : x = 16, 32, 64, 80 ; y = −48 (entre les rangées 1 et 2) ; z = 32 (derrière la rangée 0). */
	private static final BlockPos WORLD_SCENE = new BlockPos(5, -50, 32);
	private static final BlockPos SHIP_SCENE = new BlockPos(5, 0, 32);
	/** Maillage avec les raccords, en fois le maillage sans : cubes et coque de formes. */
	private static final double MAX_COST_RATIO = 1.25;
	/**
	 * Même borne pour les formes au hasard, relevée de 1,25 à 1,35 avec l'accord de l'utilisateur (2026-12-22) : le même code y donne de
	 * 1,16 à 1,29 selon le lancement, et ce cas (40 % de formes tirées au sort, tournées au hasard) est plus dur qu'une vraie coque.
	 */
	private static final double MAX_RANDOM_COST_RATIO = 1.35;
	/** Paires de mesures (avec, puis sans raccord) retenues après l'échauffement. */
	private static final int COST_RUNS = 100;
	private static final int PIXEL_TOLERANCE = 2;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamerule random_tick_speed 0");
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));

			loadedModels(context);
			replacedModels(context);
			worldScene(context, world, server);
			worldUpdates(context, world, server);
			shipScene(context, world, server);
			sharedCache(context, world, server);
			meshCost(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private static void fail(String message) {
		throw new AssertionError("[ConnectedTexturesTest] " + message);
	}

	private static List<Block> blocks(ArmorMaterial material) {
		List<Block> blocks = new ArrayList<>(List.of(ModBlocks.armorBlock(material)));
		for (ArmorShape shape : ArmorShape.values()) {
			blocks.add(ModBlocks.armorShape(material, shape));
		}
		return blocks;
	}

	// --- Modèles chargés -------------------------------------------------------------------------------------------------

	private static void loadedModels(ClientGameTestContext context) {
		String report = context.computeOnClient(minecraft -> {
			BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
			int connected = 0;
			for (ArmorMaterial material : ArmorMaterial.values()) {
				for (Block block : blocks(material)) {
					for (BlockState state : block.getStateDefinition().getPossibleStates()) {
						BlockStateModel model = models.get(state);
						boolean wanted = BuildStage.isOperational(state);
						if (wanted != model instanceof ConnectedModel) {
							fail(state + " : modèle " + model.getClass().getName());
						}
						if (!(model instanceof ConnectedModel tiles)) {
							continue;
						}
						connected++;
						String texture = material.texture() + (BuildStage.isComplete(state) ? "" : "_damaged");
						if (!tiles.tiles().equals(SpaceCraft.id("block/connected/" + texture))) {
							fail(state + " : tuiles " + tiles.tiles());
						}
						checkWithoutContext(tiles, state, texture);
					}
				}
			}
			for (BlockState state : ModBlocks.LIGHT_ARMOR_SLOPE.getStateDefinition().getPossibleStates()) {
				if (models.get(state) instanceof ConnectedModel) {
					fail("l'ancienne pente ne se raccorde pas : " + state);
				}
			}
			return connected + " états raccordés";
		});
		SpaceCraft.LOGGER.info("[ConnectedTexturesTest] modèles : {}", report);
	}

	/** Sans niveau ni position (objet, aperçu, hologramme) ou hors monde (fissures, bloc présenté) : la texture habituelle seule. */
	private static void checkWithoutContext(ConnectedModel model, BlockState state, String texture) {
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(0L), parts);
		int quads = 0;
		for (BlockStateModelPart part : parts) {
			for (int face = 0; face <= 6; face++) {
				for (BakedQuad quad : part.getQuads(face == 6 ? null : Direction.values()[face])) {
					quads++;
					if (!quad.materialInfo().sprite().contents().name().equals(SpaceCraft.id("block/" + texture))) {
						fail(state + " sans contexte : " + quad.materialInfo().sprite().contents().name());
					}
				}
			}
		}
		List<String> gaps = EmittedQuads.compare(EmittedQuads.emit(new SingleVariant(model.base()), state, direction -> false),
			EmittedQuads.emit(model, state, direction -> false));
		if (parts.size() != 1 || quads == 0 || !gaps.isEmpty()) {
			fail(state + " sans contexte : " + parts.size() + " parts, " + quads + " quads, écarts hors monde " + gaps);
		}
	}

	/** Un modèle remplacé par le pack de test : son parent, sa texture, et le motif attendu au journal. */
	private record Replaced(String parent, String texture, String reason) {
	}

	/** Modèles du palier complet, par bloc : même géométrie avec une autre texture (vanilla, puis d'un autre matériau), puis autre géométrie. */
	private static final Map<String, Replaced> REPLACED = Map.of(
		"heavy_armor_slope_1x1", new Replaced("spacecraft:block/template_armor_slope_1x1", "minecraft:block/gold_block", "texture différente"),
		"light_armor_block", new Replaced("minecraft:block/cube_all", "spacecraft:block/heavy_armor_block", "texture différente"),
		"heavy_armor_corner", new Replaced("minecraft:block/cube_all", "spacecraft:block/heavy_armor_block", "géométrie différente"));

	/**
	 * Pack de ressources qui remplace des modèles sans fournir de tuiles : ses modèles s'affichent, sans raccord, tous les autres se
	 * raccordent toujours ; une ligne au journal par modèle, pas une par orientation. Sans le pack, tout redevient comme avant.
	 */
	private static void replacedModels(ClientGameTestContext context) {
		String folder = "connected_test_pack";
		Path pack = context.computeOnClient(minecraft -> minecraft.getResourcePackDirectory().resolve(folder));
		List<String> lines = new CopyOnWriteArrayList<>();
		String name = SpaceCraft.LOGGER.getName();
		// Posé sur la configuration qui sert déjà le journal du mod (voir L2EquivalenceClientGameTest#fallback).
		LoggerConfig config = ((Logger) LogManager.getLogger(name)).getContext().getConfiguration().getLoggerConfig(name);
		AbstractAppender appender = new AbstractAppender("spacecraft-connected-pack", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				String message = event.getMessage().getFormattedMessage();
				if (name.equals(event.getLoggerName()) && message.startsWith("Textures connectées :")) {
					lines.add(message);
				}
			}
		};
		appender.start();
		config.addAppender(appender, null, null);
		try {
			writePack(pack);
			context.runOnClient(minecraft -> {
				minecraft.getResourcePackRepository().reload();
				if (!minecraft.getResourcePackRepository().addPack("file/" + folder)) {
					fail("pack de test introuvable : " + minecraft.getResourcePackRepository().getAvailableIds());
				}
			});
			MultiCellBudget.reload(context);
			int plain = context.computeOnClient(minecraft -> {
				BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
				int count = 0;
				for (ArmorMaterial material : ArmorMaterial.values()) {
					for (Block block : blocks(material)) {
						Replaced replaced = REPLACED.get(BuiltInRegistries.BLOCK.getKey(block).getPath());
						for (BlockState state : block.getStateDefinition().getPossibleStates()) {
							boolean own = replaced != null && BuildStage.isComplete(state);
							if (models.get(state) instanceof ConnectedModel != (BuildStage.isOperational(state) && !own)) {
								fail("avec le pack, " + state + " : modèle " + models.get(state).getClass().getName());
							}
							if (own) {
								count++;
								List<BlockStateModelPart> parts = new ArrayList<>();
								models.get(state).collectParts(RandomSource.create(0L), parts);
								String texture = parts.getFirst().particleMaterial().sprite().contents().name().toString();
								if (!texture.equals(replaced.texture())) {
									fail("avec le pack, " + state + " : texture " + texture);
								}
							}
						}
					}
				}
				return count;
			});
			for (Map.Entry<String, Replaced> entry : REPLACED.entrySet()) {
				long count = lines.stream().filter(line -> line.contains("spacecraft:block/" + entry.getKey() + " ")
					&& line.contains(entry.getValue().reason())).count();
				if (count != 1) {
					fail("modèle " + entry.getKey() + " remplacé : " + count + " lignes au journal au lieu d'une : " + lines);
				}
			}
			if (lines.size() != REPLACED.size()) {
				fail("modèles remplacés : " + lines.size() + " lignes au journal au lieu de " + REPLACED.size() + " : " + lines);
			}
			SpaceCraft.LOGGER.info("[ConnectedTexturesTest] pack : {} modèles remplacés, {} états sans raccord, {} lignes au journal", REPLACED.size(), plain,
				lines.size());
		} catch (IOException e) {
			throw new AssertionError("[ConnectedTexturesTest] pack de test : " + e, e);
		} finally {
			config.removeAppender(appender.getName());
			appender.stop();
			context.runOnClient(minecraft -> minecraft.getResourcePackRepository().removePack("file/" + folder));
			MultiCellBudget.reload(context);
			deletePack(pack);
		}
		loadedModels(context);
	}

	private static void writePack(Path pack) throws IOException {
		Path models = Files.createDirectories(pack.resolve("assets/spacecraft/models/block"));
		Files.writeString(pack.resolve("pack.mcmeta"), String.format(Locale.ROOT, "{\"pack\": {\"description\": \"test\", \"min_format\": %1$d, \"max_format\": %1$d}}",
			SharedConstants.RESOURCE_PACK_FORMAT_MAJOR));
		for (Map.Entry<String, Replaced> entry : REPLACED.entrySet()) {
			Files.writeString(models.resolve(entry.getKey() + ".json"), String.format(Locale.ROOT, "{\"parent\": \"%s\", \"textures\": {\"all\": \"%s\"}}",
				entry.getValue().parent(), entry.getValue().texture()));
		}
	}

	/** Efface les seuls fichiers écrits par {@link #writePack}, puis leurs dossiers. */
	private static void deletePack(Path pack) {
		try {
			for (String model : REPLACED.keySet()) {
				Files.deleteIfExists(pack.resolve("assets/spacecraft/models/block/" + model + ".json"));
			}
			Files.deleteIfExists(pack.resolve("pack.mcmeta"));
			for (String folder : new String[] {"assets/spacecraft/models/block", "assets/spacecraft/models", "assets/spacecraft", "assets", ""}) {
				Files.deleteIfExists(pack.resolve(folder));
			}
		} catch (IOException e) {
			throw new AssertionError("[ConnectedTexturesTest] pack de test à effacer : " + e, e);
		}
	}

	// --- Scène ------------------------------------------------------------------------------------------------------------

	private static final BlockState LIGHT = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	private static final BlockState HEAVY = ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState();
	private static final BlockState WINDOW = ModBlocks.WINDOW_BLOCK.defaultBlockState();
	/** Case du mur d'armure lourde qui touche quatre sections (x = 32, y = −48 dans le monde). */
	private static final BlockPos WALL_BLOCK = new BlockPos(27, 2, 0);
	/** Marche du milieu de la grande rampe (x = 64, y = −49, z = 31 dans le monde). */
	private static final BlockPos RAMP_BLOCK = new BlockPos(59, 1, -1);
	/**
	 * Case du toit de la coque dont l'arête verticale est, à bord, celle de quatre sections (x = 48, z = 0) ; et la case du toit qui ne la
	 * touche que par cette arête : son coin de tuile dépend d'un bloc d'une section qui ne touche la sienne que par une arête.
	 */
	private static final BlockPos ROOF_BLOCK = new BlockPos(47, 2, -1);
	private static final BlockPos ROOF_DIAGONAL = new BlockPos(48, 2, 0);

	private static BlockState facing(ArmorMaterial material, ArmorShape shape, Direction... fullFaces) {
		return ArmorShapesClientGameTest.shape(material, shape, ArmorShapesClientGameTest.withFullFaces(shape, fullFaces));
	}

	/**
	 * De gauche à droite : trois formes en L (celles de la planche de référence) ; mur lourd et léger percé de trous ; baie vitrée dans un
	 * cadre lourd ; coque lourde à toit de pentes et de coins, avec un nez en pentes 2×1 ; deux rampes en escalier, légère et en vitre ; mur
	 * léger aux quatre paliers. Un rail de pierre relie le tout (un seul vaisseau).
	 */
	private static Map<BlockPos, BlockState> scene() {
		Map<BlockPos, BlockState> blocks = new HashMap<>();
		for (int x = 0; x <= 79; x++) {
			blocks.put(new BlockPos(x, -1, 0), Blocks.POLISHED_ANDESITE.defaultBlockState());
		}
		BlockState[] cubes = {LIGHT, HEAVY, WINDOW};
		for (int m = 0; m < 3; m++) {
			for (int x = 0; x < 6; x++) {
				for (int y = 0; y < 4; y++) {
					if (x < 4 || y < 2) {
						blocks.put(new BlockPos(7 * m + x, y, 0), cubes[m]);
					}
				}
			}
		}
		for (int x = 23; x <= 34; x++) {
			for (int y = 0; y < 6; y++) {
				blocks.put(new BlockPos(x, y, 0), x < 30 ? HEAVY : LIGHT);
			}
		}
		// Trous : un seul bloc, puis deux trous qui se touchent par un coin.
		blocks.remove(new BlockPos(25, 4, 0));
		blocks.remove(new BlockPos(32, 2, 0));
		blocks.remove(new BlockPos(33, 3, 0));
		for (int x = 37; x <= 44; x++) {
			for (int y = 0; y < 6; y++) {
				boolean frame = x == 37 || x == 44 || y == 0 || y == 5;
				blocks.put(new BlockPos(x, y, 0), frame ? HEAVY : WINDOW);
			}
		}
		hull(blocks, 46, 7);
		for (int x = 0; x < 3; x++) {
			for (int step = 0; step < 4; step++) {
				for (int m = 0; m < 2; m++) {
					int at = 58 + 5 * m + x;
					ArmorMaterial material = m == 0 ? ArmorMaterial.LIGHT : ArmorMaterial.WINDOW;
					blocks.put(new BlockPos(at, step, -step), facing(material, ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.NORTH));
					for (int below = 0; below < step; below++) {
						blocks.put(new BlockPos(at, below, -step), m == 0 ? LIGHT : HEAVY);
					}
				}
			}
		}
		for (int x = 69; x <= 79; x++) {
			for (int y = 0; y < 3; y++) {
				blocks.put(new BlockPos(x, y, 0), x < 75 ? LIGHT : HEAVY);
			}
		}
		blocks.put(new BlockPos(70, 1, 0), LIGHT.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		blocks.put(new BlockPos(72, 1, 0), LIGHT.setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		blocks.put(new BlockPos(73, 0, 0), LIGHT.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		blocks.put(new BlockPos(76, 1, 0), HEAVY.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		blocks.put(new BlockPos(78, 1, 0), HEAVY.setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		return blocks;
	}

	/** Caisson lourd de {@code size} × 3 × {@code size}, centré sur z = 0 : bords du toit en pentes et en coins ; devant, un nez en pentes 2×1. */
	private static void hull(Map<BlockPos, BlockState> blocks, int x0, int size) {
		int last = size - 1;
		int z0 = -size / 2;
		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				boolean edgeX = x == 0 || x == last;
				boolean edgeZ = z == 0 || z == last;
				blocks.put(new BlockPos(x0 + x, 0, z0 + z), HEAVY);
				if (edgeX || edgeZ) {
					blocks.put(new BlockPos(x0 + x, 1, z0 + z), HEAVY);
				}
				BlockState roof = HEAVY;
				if (edgeX && edgeZ) {
					roof = ArmorShapesClientGameTest.shape(ArmorMaterial.HEAVY, ArmorShape.CORNER, ArmorShapesClientGameTest.containing(ArmorShape.CORNER,
						x == 0 ? 0.9 : 0.1, 0.1, z == 0 ? 0.9 : 0.1, true));
				} else if (edgeX) {
					roof = facing(ArmorMaterial.HEAVY, ArmorShape.SLOPE_1X1, Direction.DOWN, x == 0 ? Direction.EAST : Direction.WEST);
				} else if (edgeZ) {
					roof = facing(ArmorMaterial.HEAVY, ArmorShape.SLOPE_1X1, Direction.DOWN, z == 0 ? Direction.SOUTH : Direction.NORTH);
				}
				blocks.put(new BlockPos(x0 + x, 2, z0 + z), roof);
			}
			// Nez : base puis pointe, dos au nord, trois de large de chaque côté d'un cube.
			if (x != size / 2) {
				blocks.put(new BlockPos(x0 + x, 0, z0 + size), ArmorShapesClientGameTest.shape(ArmorMaterial.HEAVY, ArmorShape.SLOPE_2X1_BASE, ShapeOrientation.NORTH_UP));
				blocks.put(new BlockPos(x0 + x, 0, z0 + size + 1), ArmorShapesClientGameTest.shape(ArmorMaterial.HEAVY, ArmorShape.SLOPE_2X1_TIP,
					ShapeOrientation.NORTH_UP));
			}
		}
	}

	/** Vues de la scène, dans son repère : nom, œil, point visé. */
	private record View(String name, Vec3 eye, Vec3 target) {
	}

	private static final View WALL_VIEW = new View("mur", new Vec3(29.0, 3.0, 8.5), new Vec3(29.0, 2.9, 0.5));
	private static final View ROOF_VIEW = new View("coque_dessus", new Vec3(49.5, 10.0, 5.0), new Vec3(49.5, 2.0, 0.4));
	private static final View RAMP_VIEW = new View("rampes", new Vec3(62.0, 6.5, 4.5), new Vec3(61.8, 1.6, -1.5));
	private static final List<View> VIEWS = List.of(
		new View("l_leger", new Vec3(3.0, 2.0, 4.6), new Vec3(3.0, 2.0, 0.5)),
		new View("l_lourd", new Vec3(10.0, 2.0, 4.6), new Vec3(10.0, 2.0, 0.5)),
		new View("l_vitre", new Vec3(17.0, 2.0, 4.6), new Vec3(17.0, 2.0, 0.5)),
		WALL_VIEW,
		new View("baie_vitree", new Vec3(41.0, 3.2, 6.8), new Vec3(41.0, 3.0, 0.5)),
		new View("coque", new Vec3(44.5, 6.2, 9.0), new Vec3(49.5, 1.2, 1.0)),
		ROOF_VIEW,
		RAMP_VIEW,
		new View("paliers", new Vec3(74.5, 1.6, 7.0), new Vec3(74.5, 1.5, 0.5)));

	private static void look(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Vec3 eye, Vec3 target) {
		ArmorShapesClientGameTest.aim(context, world, server, eye.x, eye.y, eye.z, target.x, target.y, target.z);
	}

	private static Path capture(ClientGameTestContext context, String name) {
		if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) {
			return Shots.take(context, name);
		}
		ShipMeshes.awaitSettled(context, 20);
		return context.takeScreenshot(net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions.of(name).withSize(1280, 720));
	}

	// --- Règle attendue ---------------------------------------------------------------------------------------------------

	private static ArmorMaterial material(BlockState state) {
		if (!BuildStage.isConstructible(state) || !BuildStage.isOperational(state)) {
			return null;
		}
		for (ArmorMaterial material : ArmorMaterial.values()) {
			if (state.is(ModBlocks.armorBlock(material)) || state.getBlock() instanceof ArmorShapeBlock block && block.material() == material) {
				return material;
			}
		}
		return null;
	}

	private static int geometry(BlockState state) {
		return state.getBlock() instanceof ArmorShapeBlock block ? ShapeConnections.geometry(block.shape(), ArmorShapeBlock.orientation(state))
			: ShapeConnections.CUBE;
	}

	/** Quads attendus du bloc : sommets (repère de {@code pos}), texture de la tuile et UV dans la tuile, une ligne par quad. */
	private static void expected(Function<BlockPos, BlockState> blocks, BlockPos pos, List<String> into) {
		BlockState state = blocks.apply(pos);
		ArmorMaterial material = material(state);
		if (material == null) {
			return;
		}
		int geometry = geometry(state);
		for (int face = 0; face < ShapeConnections.faceCount(geometry); face++) {
			Direction side = ShapeConnections.boundary(geometry, face);
			if (side != null && !Block.shouldRenderFace(state, blocks.apply(pos.relative(side)), side)) {
				continue;
			}
			int tile = ConnectedTiles.index(ShapeConnections.mask(geometry, face, (dx, dy, dz) -> {
				BlockState neighbor = blocks.apply(pos.offset(dx, dy, dz));
				return material(neighbor) == material ? geometry(neighbor) : ShapeConnections.NONE;
			}));
			String sprite = String.format(Locale.ROOT, "block/connected/%s%s_%02d", material.texture(), BuildStage.isComplete(state) ? "" : "_damaged", tile);
			int polygon = ShapeConnections.polygon(geometry, face);
			for (double[][] quad : ShapeConnections.polygonQuads(polygon)) {
				String[] vertices = new String[4];
				for (int v = 0; v < 4; v++) {
					double[] uv = ShapeQuads.uv(quad[v], ShapeConnections.polygonDirection(polygon));
					vertices[v] = vertex(pos.getX() + quad[v][0], pos.getY() + quad[v][1], pos.getZ() + quad[v][2], uv[0], uv[1]);
				}
				into.add(line(sprite, vertices));
			}
		}
	}

	private static String vertex(double x, double y, double z, double u, double v) {
		return Math.round(x * 64) + " " + Math.round(y * 64) + " " + Math.round(z * 64) + " @ " + Math.round(u * 32) + " " + Math.round(v * 32);
	}

	private static String line(String sprite, String[] vertices) {
		Arrays.sort(vertices);
		return String.join(" | ", vertices) + " : " + sprite;
	}

	/** Retrouve la tuile d'un quad par ses UV d'atlas. */
	private record TileFinder(Map<String, TextureAtlasSprite> tiles) {
		static TileFinder of(Minecraft minecraft) {
			Map<String, TextureAtlasSprite> tiles = new LinkedHashMap<>();
			BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
			for (BlockState cube : new BlockState[] {LIGHT, HEAVY, WINDOW}) {
				for (BuildStage stage : new BuildStage[] {BuildStage.COMPLETE, BuildStage.DAMAGED}) {
					ConnectedModel model = (ConnectedModel) models.get(cube.setValue(BuildStage.PROPERTY, stage));
					for (int tile = 0; tile < ConnectedTiles.COUNT; tile++) {
						TextureAtlasSprite sprite = model.tileSprite(tile);
						tiles.put(sprite.contents().name().getPath(), sprite);
					}
				}
			}
			if (tiles.size() != 6 * ConnectedTiles.COUNT) {
				fail("tuiles dans l'atlas : " + tiles.size());
			}
			return new TileFinder(tiles);
		}

		/** Ligne du quad (sommets x, y, z, u, v), ou null si sa texture n'est pas une tuile. */
		String line(double[][] quad) {
			double u = 0.0;
			double v = 0.0;
			for (double[] vertex : quad) {
				u += vertex[3] / 4.0;
				v += vertex[4] / 4.0;
			}
			for (Map.Entry<String, TextureAtlasSprite> entry : tiles.entrySet()) {
				TextureAtlasSprite sprite = entry.getValue();
				if (u > sprite.getU0() && u < sprite.getU1() && v > sprite.getV0() && v < sprite.getV1()) {
					String[] vertices = new String[4];
					for (int i = 0; i < 4; i++) {
						vertices[i] = vertex(quad[i][0], quad[i][1], quad[i][2], (quad[i][3] - sprite.getU0()) / (sprite.getU1() - sprite.getU0()),
							(quad[i][4] - sprite.getV0()) / (sprite.getV1() - sprite.getV0()));
					}
					return ConnectedTexturesClientGameTest.line(entry.getKey(), vertices);
				}
			}
			return null;
		}
	}

	private static int compare(String where, List<String> wanted, List<String> got) {
		wanted.sort(null);
		got.sort(null);
		if (!wanted.equals(got)) {
			List<String> missing = new ArrayList<>(wanted);
			got.forEach(missing::remove);
			List<String> extra = new ArrayList<>(got);
			wanted.forEach(extra::remove);
			fail(where + " : " + wanted.size() + " quads attendus, " + got.size() + " obtenus ; manquants " + missing.stream().limit(4).toList()
				+ " ; en trop " + extra.stream().limit(4).toList());
		}
		return wanted.size();
	}

	// --- Monde ------------------------------------------------------------------------------------------------------------

	private static void worldScene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, BlockState> placed = new HashMap<>();
		scene().forEach((pos, state) -> placed.put(WORLD_SCENE.offset(pos), state));
		Vec3 origin = Vec3.atLowerCornerOf(WORLD_SCENE);
		look(context, world, server, origin.add(40.0, 10.0, 30.0), origin.add(40.0, 0.0, 0.0));
		ArmorShapesClientGameTest.set(server, placed);
		for (int i = 0; i < VIEWS.size(); i++) {
			View view = VIEWS.get(i);
			look(context, world, server, origin.add(view.eye()), origin.add(view.target()));
			capture(context, String.format("connected_%02d_monde_%s", 1 + i, view.name()));
		}
		int quads = context.computeOnClient(minecraft -> {
			TileFinder finder = TileFinder.of(minecraft);
			List<String> wanted = new ArrayList<>();
			List<String> got = new ArrayList<>();
			BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
			for (BlockPos pos : placed.keySet()) {
				expected(minecraft.level::getBlockState, pos, wanted);
				BlockState state = minecraft.level.getBlockState(pos);
				if (!state.equals(placed.get(pos))) {
					fail("scène du monde, " + pos + " : " + state);
				}
				// Le chemin des chunks (Indigo ou Sodium) : même appel, même test des faces cachées.
				QuadEmitter emitter = Renderer.get().quadEmitter(quad -> {
					double[][] vertices = new double[4][];
					for (int v = 0; v < 4; v++) {
						vertices[v] = new double[] {pos.getX() + quad.x(v), pos.getY() + quad.y(v), pos.getZ() + quad.z(v), quad.u(v), quad.v(v)};
					}
					String line = finder.line(vertices);
					if (line != null) {
						got.add(line);
					}
				});
				models.get(state).emitQuads(emitter, minecraft.level, pos, state, RandomSource.create(0L),
					side -> side != null && !Block.shouldRenderFace(state, minecraft.level.getBlockState(pos.relative(side)), side));
			}
			return compare("scène du monde", wanted, got);
		});
		SpaceCraft.LOGGER.info("[ConnectedTexturesTest] scène du monde : {} quads, tuiles et UV conformes à la règle", quads);
	}

	/** Une modification d'un bloc : nom, case, nouvel état. */
	private record Change(String name, BlockPos pos, BlockState state) {
		View view() {
			return pos == RAMP_BLOCK ? RAMP_VIEW : pos == ROOF_BLOCK ? ROOF_VIEW : WALL_VIEW;
		}
	}

	private static List<Change> changes() {
		BlockState slope = facing(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.NORTH);
		return List.of(new Change("casse", WALL_BLOCK, Blocks.AIR.defaultBlockState()),
			new Change("pose_partiel", WALL_BLOCK, HEAVY.setValue(BuildStage.PROPERTY, BuildStage.PARTIAL)),
			new Change("soudure", WALL_BLOCK, HEAVY),
			new Change("degats", WALL_BLOCK, HEAVY.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED)),
			new Change("autre_materiau", WALL_BLOCK, LIGHT),
			new Change("rampe_casse", RAMP_BLOCK, Blocks.AIR.defaultBlockState()),
			new Change("rampe_pose", RAMP_BLOCK, slope),
			new Change("arete_de_sections_materiau", ROOF_BLOCK, LIGHT),
			new Change("arete_de_sections_casse", ROOF_BLOCK, Blocks.AIR.defaultBlockState()));
	}

	/**
	 * La scène met bien à l'épreuve l'arête de quatre sections : changer {@link #ROOF_BLOCK} change la tuile de {@link #ROOF_DIAGONAL}, dont
	 * la section diffère de la sienne sur deux axes. Sans cela, les changements « arete_de_sections » ne protégeraient plus rien.
	 */
	private static void checkSectionEdge() {
		SectionPos changed = SectionPos.of(ROOF_BLOCK);
		SectionPos seen = SectionPos.of(ROOF_DIAGONAL);
		if (changed.x() == seen.x() || changed.z() == seen.z()) {
			fail("arête de sections : " + changed + " et " + seen);
		}
		Map<BlockPos, BlockState> blocks = scene();
		List<String> before = new ArrayList<>();
		expected(pos -> blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState()), ROOF_DIAGONAL, before);
		blocks.put(ROOF_BLOCK, LIGHT);
		List<String> after = new ArrayList<>();
		expected(pos -> blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState()), ROOF_DIAGONAL, after);
		if (before.isEmpty() || before.equals(after)) {
			fail("arête de sections : la tuile de " + ROOF_DIAGONAL + " ne dépend pas de " + ROOF_BLOCK + " : " + before);
		}
	}

	/** Chaque changement met à jour les voisins : l'image, quelques ticks après, est celle du terrain entièrement refait. */
	private static void worldUpdates(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 origin = Vec3.atLowerCornerOf(WORLD_SCENE);
		Path last = null;
		BlockPos at = null;
		for (Change change : changes()) {
			if (change.pos() != at) {
				at = change.pos();
				look(context, world, server, origin.add(change.view().eye()), origin.add(change.view().target()));
				last = capture(context, "connected_20_avant_" + change.name());
			}
			ArmorShapesClientGameTest.set(server, Map.of(WORLD_SCENE.offset(change.pos()), change.state()));
			context.waitTicks(4);
			world.getConnection().waitForChunksRender();
			Path updated = capture(context, "connected_21_" + change.name());
			context.runOnClient(minecraft -> minecraft.levelExtractor.allChanged());
			// Terrain vidé puis refait en entier. Sodium recharge le lointain en plusieurs fois : la référence est la première image complète ;
			// un voisin en retard resterait différent de toutes.
			ShipMeshes.Difference stale = null;
			for (int attempt = 0; attempt < 15 && (stale == null || stale.pixels() != 0); attempt++) {
				context.waitTicks(attempt == 0 ? 20 : 10);
				world.getConnection().waitForChunksRender();
				Path rebuilt = capture(context, "connected_22_refait_" + change.name());
				stale = ShipMeshes.compare(updated, rebuilt, PIXEL_TOLERANCE);
			}
			ShipMeshes.Difference seen = ShipMeshes.compare(last, updated, PIXEL_TOLERANCE);
			SpaceCraft.LOGGER.info("[ConnectedTexturesTest] {} dans le monde : {} pixels changés, {} pixels en retard sur un terrain refait", change.name(),
				seen.pixels(), stale.pixels());
			if (stale.pixels() != 0 || seen.pixels() == 0) {
				fail(change.name() + " dans le monde : " + stale.pixels() + " pixels en retard, " + seen.pixels() + " changés");
			}
			last = updated;
		}
	}

	// --- Vaisseau ----------------------------------------------------------------------------------------------------------

	private static ShipEntity ship(Minecraft minecraft) {
		return ShipManager.get(minecraft.level).ships().iterator().next();
	}

	private static ShipMesh mesh(Minecraft minecraft) {
		return ((ClientShipState) ship(minecraft).getClientExtension()).mesh();
	}

	/** Quads (sommets x, y, z, u, v) d'une couche, lus par la sortie de contour, qui les donne tels quels. */
	private static List<double[][]> quads(ShipLayerMesh layer) {
		List<double[]> vertices = new ArrayList<>();
		VertexConsumer consumer = (VertexConsumer) Proxy.newProxyInstance(VertexConsumer.class.getClassLoader(), new Class<?>[] {VertexConsumer.class},
			(proxy, method, args) -> {
				if (method.getName().equals("addVertex")) {
					vertices.add(new double[] {(float) args[0], (float) args[1], (float) args[2], 0.0, 0.0});
				} else if (method.getName().equals("setUv")) {
					vertices.getLast()[3] = (float) args[0];
					vertices.getLast()[4] = (float) args[1];
				}
				return proxy;
			});
		layer.emitOutline(new Matrix4f(), consumer, 0);
		List<double[][]> quads = new ArrayList<>();
		for (int i = 0; i < vertices.size(); i += 4) {
			quads.add(vertices.subList(i, i + 4).toArray(new double[4][]));
		}
		return quads;
	}

	/** Le maillage installé porte exactement les quads de la règle appliquée au contenu du vaisseau ; renvoie leur nombre. */
	private static int checkShip(ClientGameTestContext context, String where) {
		return context.computeOnClient(minecraft -> {
			TileFinder finder = TileFinder.of(minecraft);
			ShipBlockStorage storage = ship(minecraft).getStorage();
			List<String> wanted = new ArrayList<>();
			storage.forEachBlock((x, y, z, state) -> expected(pos -> storage.getBlockState(pos.getX(), pos.getY(), pos.getZ()), new BlockPos(x, y, z), wanted));
			List<String> got = new ArrayList<>();
			for (ShipSectionMesh section : mesh(minecraft).sections()) {
				for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
					if (section.layer(layer) != null) {
						for (double[][] quad : quads(section.layer(layer))) {
							String line = finder.line(quad);
							if (line != null) {
								got.add(line);
							}
						}
					}
				}
			}
			return compare(where, wanted, got);
		});
	}

	private static void shipScene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 origin = Vec3.atLowerCornerOf(SHIP_SCENE);
		look(context, world, server, origin.add(40.0, 10.0, 30.0), origin.add(40.0, 0.0, 0.0));
		server.runOnServer(s -> {
			ShipBlockStorage storage = new ShipBlockStorage();
			scene().forEach(storage::setBlockState);
			s.overworld().addFreshEntity(ShipEntity.create(s.overworld(), storage, SHIP_SCENE));
		});
		context.waitFor(minecraft -> !ShipManager.get(minecraft.level).ships().isEmpty(), 200);
		context.waitTicks(10);
		context.waitFor(minecraft -> mesh(minecraft).isSettled(), 200);
		int quads = checkShip(context, "scène à bord");
		int plain = withPlainModels(context, minecraft -> {
			mesh(minecraft).rebuild(ship(minecraft), minecraft.level, Long.MAX_VALUE);
			return mesh(minecraft).sections().stream().mapToInt(ShipSectionMesh::quadCount).sum();
		});
		int total = context.computeOnClient(minecraft -> {
			mesh(minecraft).rebuild(ship(minecraft), minecraft.level, Long.MAX_VALUE);
			return mesh(minecraft).sections().stream().mapToInt(ShipSectionMesh::quadCount).sum();
		});
		SpaceCraft.LOGGER.info("[ConnectedTexturesTest] scène à bord : {} quads de tuiles conformes à la règle ; {} quads en tout, {} sans raccord", quads,
			total, plain);
		if (total != plain) {
			fail("quads à bord : " + total + " avec raccord, " + plain + " sans");
		}
		shipViews(context, world, server, "immobile", 30);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationYXZ(Math.toRadians(35.0), Math.toRadians(20.0), Math.toRadians(15.0)));
		});
		context.waitTicks(10);
		shipViews(context, world, server, "tourne", 40);

		// Changements d'un bloc, vaisseau toujours tourné, vu en entier par le joueur.
		checkSectionEdge();
		for (Change change : changes()) {
			server.runOnServer(s -> ShipManager.get(s.overworld()).ships().iterator().next().setBlockState(change.pos(), change.state()));
			context.waitFor(minecraft -> ship(minecraft).getStorage().getBlockState(change.pos()).equals(change.state()), 100);
			shipLook(context, world, server, change.view());
			context.waitFor(minecraft -> mesh(minecraft).isSettled(), 100);
			int updated = checkShip(context, change.name() + " à bord");
			capture(context, "connected_50_vaisseau_" + change.name());
			SpaceCraft.LOGGER.info("[ConnectedTexturesTest] {} à bord : {} quads de tuiles conformes", change.name(), updated);
		}
		resourceReload(context, world, server);
		server.runOnServer(s -> ShipManager.get(s.overworld()).ships().forEach(ShipEntity::discard));
		context.waitTicks(5);
	}

	private static void shipLook(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, View view) {
		Vec3[] points = context.computeOnClient(minecraft -> new Vec3[] {ship(minecraft).getTransform().toWorld(view.eye()),
			ship(minecraft).getTransform().toWorld(view.target())});
		look(context, world, server, points[0], points[1]);
	}

	/** Mêmes vues que dans le monde, prises dans le repère du vaisseau. */
	private static void shipViews(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, String pose, int first) {
		for (int i = 0; i < VIEWS.size(); i++) {
			shipLook(context, world, server, VIEWS.get(i));
			capture(context, String.format("connected_%02d_vaisseau_%s_%s", first + i, pose, VIEWS.get(i).name()));
		}
	}

	/** F3 + T : nouveaux modèles, nouveau cache, nouveaux sprites ; le vaisseau est remaillé dessus et l'image ne change pas. */
	private static void resourceReload(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		shipLook(context, world, server, WALL_VIEW);
		Path before = capture(context, "connected_60_avant_rechargement");
		ConnectedModel old = context.computeOnClient(minecraft -> (ConnectedModel) minecraft.getModelManager().getBlockStateModelSet().get(HEAVY));
		MultiCellBudget.reload(context);
		context.waitTicks(5);
		shipLook(context, world, server, WALL_VIEW);
		context.waitFor(minecraft -> mesh(minecraft).isSettled(), 200);
		context.runOnClient(minecraft -> {
			ConnectedModel fresh = (ConnectedModel) minecraft.getModelManager().getBlockStateModelSet().get(HEAVY);
			if (fresh == old || fresh.tilesetIdentity() == old.tilesetIdentity() || fresh.tileSprite(0) == old.tileSprite(0)) {
				fail("rechargement : ancien jeu de tuiles gardé");
			}
			fresh.forEachCachedQuad(quad -> {
				boolean known = false;
				for (int tile = 0; tile < ConnectedTiles.COUNT; tile++) {
					known |= quad.materialInfo().sprite() == fresh.tileSprite(tile);
				}
				if (!known) {
					fail("rechargement : quad d'un ancien sprite " + quad.materialInfo().sprite());
				}
			});
		});
		int quads = checkShip(context, "après rechargement");
		Path after = capture(context, "connected_61_apres_rechargement");
		ShipMeshes.Difference difference = ShipMeshes.compare(before, after, PIXEL_TOLERANCE);
		SpaceCraft.LOGGER.info("[ConnectedTexturesTest] rechargement : {} quads conformes, {} pixels différents", quads, difference.pixels());
		if (difference.pixels() != 0) {
			fail("rechargement : " + difference);
		}
	}

	// --- Cache ----------------------------------------------------------------------------------------------------------------

	/**
	 * Huit fils résolvent la même scène ensemble, sur un cache vide (vérifié au départ) : mêmes quads (mêmes objets) pour tous. La scène du
	 * monde est retirée avant le rechargement : ses chunks, s'ils se remaillaient, rempliraient le cache d'abord.
	 */
	private static void sharedCache(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, BlockState> removed = new HashMap<>();
		scene().keySet().forEach(pos -> removed.put(WORLD_SCENE.offset(pos), Blocks.AIR.defaultBlockState()));
		ArmorShapesClientGameTest.set(server, removed);
		context.waitFor(minecraft -> removed.keySet().stream().allMatch(pos -> minecraft.level.getBlockState(pos).isAir()), 200);
		world.getConnection().waitForChunksRender();
		MultiCellBudget.reload(context);
		world.getConnection().waitForChunksRender();
		String report = context.computeOnClient(minecraft -> {
			int[] cached = new int[1];
			for (BlockState cube : new BlockState[] {LIGHT, HEAVY, WINDOW}) {
				for (BuildStage stage : new BuildStage[] {BuildStage.COMPLETE, BuildStage.DAMAGED}) {
					((ConnectedModel) minecraft.getModelManager().getBlockStateModelSet().get(cube.setValue(BuildStage.PROPERTY, stage)))
						.forEachCachedQuad(quad -> cached[0]++);
				}
			}
			if (cached[0] != 0) {
				fail("cache partagé : " + cached[0] + " quads déjà cuits avant le départ des fils");
			}
			Map<BlockPos, BlockState> blocks = scene();
			BlockAndTintGetter getter = (BlockAndTintGetter) Proxy.newProxyInstance(BlockAndTintGetter.class.getClassLoader(),
				new Class<?>[] {BlockAndTintGetter.class}, (proxy, method, args) -> {
					if (method.getName().equals("getBlockState")) {
						return blocks.getOrDefault(((BlockPos) args[0]).immutable(), Blocks.AIR.defaultBlockState());
					}
					throw new UnsupportedOperationException("lecture inattendue pendant la résolution : " + method);
				});
			BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
			List<BlockPos> order = blocks.keySet().stream().filter(pos -> models.get(blocks.get(pos)) instanceof ConnectedModel).sorted().toList();
			int threads = 8;
			CyclicBarrier start = new CyclicBarrier(threads);
			Callable<List<BakedQuad>> task = () -> {
				start.await();
				List<BakedQuad> quads = new ArrayList<>();
				for (BlockPos pos : order) {
					BlockStateModelPart part = ((ConnectedModel) models.get(blocks.get(pos))).resolve(ConnectedCells.around(getter, pos), pos,
						blocks.get(pos));
					for (int face = 0; part != null && face <= 6; face++) {
						quads.addAll(part.getQuads(face == 6 ? null : Direction.values()[face]));
					}
				}
				return quads;
			};
			try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
				List<Future<List<BakedQuad>>> results = new ArrayList<>();
				for (int i = 0; i < threads; i++) {
					results.add(pool.submit(task));
				}
				List<BakedQuad> first = results.getFirst().get();
				for (Future<List<BakedQuad>> result : results) {
					List<BakedQuad> other = result.get();
					for (int i = 0; i < Math.max(first.size(), other.size()); i++) {
						if (first.size() != other.size() || first.get(i) != other.get(i)) {
							fail("cache partagé : deux fils n'ont pas le même quad " + i);
						}
					}
				}
				Map<BakedQuad, Boolean> distinct = new IdentityHashMap<>();
				first.forEach(quad -> distinct.put(quad, true));
				return threads + " fils, " + order.size() + " blocs, " + first.size() + " quads, " + distinct.size() + " distincts";
			} catch (Exception e) {
				throw new AssertionError("[ConnectedTexturesTest] cache partagé : " + e, e);
			}
		});
		SpaceCraft.LOGGER.info("[ConnectedTexturesTest] cache partagé : {}", report);
	}

	// --- Coût -----------------------------------------------------------------------------------------------------------------

	/** Exécute sur le client avec les modèles d'avant les raccords : chaque modèle raccordé remplacé par sa variante vanilla. */
	private static <T> T withPlainModels(ClientGameTestContext context, Function<Minecraft, T> action) {
		return context.computeOnClient(minecraft -> {
			ModelManager manager = minecraft.getModelManager();
			BlockStateModelSet real = manager.getBlockStateModelSet();
			try {
				setModels(manager, plainModels(real));
				return action.apply(minecraft);
			} finally {
				setModels(manager, real);
			}
		});
	}

	private static BlockStateModelSet plainModels(BlockStateModelSet real) {
		Map<BlockState, BlockStateModel> plain = new IdentityHashMap<>();
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			BlockStateModel model = real.get(state);
			plain.put(state, model instanceof ConnectedModel connected ? new SingleVariant(connected.base()) : model);
		}
		return new BlockStateModelSet(plain, real.missingModel());
	}

	private static void setModels(ModelManager manager, BlockStateModelSet models) {
		try {
			Field field = ModelManager.class.getDeclaredField("blockStateModelSet");
			field.setAccessible(true);
			field.set(manager, models);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError("jeu de modèles du client inaccessible", e);
		}
	}

	/**
	 * Maillage complet de 5 000 blocs, modèles raccordés et modèles d'avant en alternance. Jugé sur la médiane des rapports de chaque paire,
	 * comme toute comparaison de deux mesures (voir {@code CostLots}) : les deux mesures d'une paire subissent la même charge de la machine.
	 * Le rapport des deux meilleurs temps, lui, varie de 1,14 à 1,34 pour le même code.
	 */
	private static void meshCost(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		StringBuilder report = new StringBuilder();
		List<String> exceeded = new ArrayList<>();
		for (ArmorShapesClientGameTest.Layout layout : ArmorShapesClientGameTest.Layout.values()) {
			ArmorShapesClientGameTest.view(context, world, server, 240.5, -20.0, 40.5, 212.0, -36.0, 12.0);
			server.runOnServer(s -> s.overworld().addFreshEntity(ShipEntity.create(s.overworld(), ArmorShapesClientGameTest.bigShip(layout),
				new BlockPos(200, -40, 0))));
			context.waitFor(minecraft -> !ShipManager.get(minecraft.level).ships().isEmpty(), 200);
			context.waitTicks(20);
			context.waitFor(minecraft -> mesh(minecraft).isSettled(), 200);
			double[] result = context.computeOnClient(minecraft -> {
				ModelManager manager = minecraft.getModelManager();
				BlockStateModelSet[] sets = {manager.getBlockStateModelSet(), null};
				sets[1] = plainModels(sets[0]);
				long[][] runs = new long[2][COST_RUNS];
				int[] quads = new int[2];
				try {
					for (int run = -60; run < COST_RUNS; run++) {
						for (int set = 0; set < 2; set++) {
							// Changer de jeu de modèles vaut un rechargement : tout le vaisseau est refait.
							setModels(manager, sets[set]);
							mesh(minecraft).rebuild(ship(minecraft), minecraft.level, Long.MAX_VALUE);
							if (run >= 0) {
								runs[set][run] = mesh(minecraft).lastBuildNanos();
							}
							quads[set] = mesh(minecraft).sections().stream().mapToInt(ShipSectionMesh::quadCount).sum();
						}
					}
				} finally {
					setModels(manager, sets[0]);
				}
				double[] pairs = new double[COST_RUNS];
				for (int run = 0; run < COST_RUNS; run++) {
					pairs[run] = (double) runs[0][run] / runs[1][run];
				}
				Arrays.sort(pairs);
				Arrays.sort(runs[0]);
				Arrays.sort(runs[1]);
				int middle = COST_RUNS / 2;
				return new double[] {runs[0][0] / 1.0e6, runs[0][middle] / 1.0e6, quads[0], runs[1][0] / 1.0e6, runs[1][middle] / 1.0e6, quads[1], pairs[middle]};
			});
			double ratio = result[6];
			double max = layout == ArmorShapesClientGameTest.Layout.RANDOM ? MAX_RANDOM_COST_RATIO : MAX_COST_RATIO;
			if (ratio > max) {
				exceeded.add(String.format(Locale.ROOT, "%s %.3f fois (borne %.2f)", layout, ratio, max));
			}
			report.append(String.format(Locale.ROOT, "%n  %s : %.2f ms (médiane %.2f), %d quads ; sans raccord %.2f ms (médiane %.2f), %d quads ; rapport médian des paires %.3f (borne %.2f)",
				layout, result[0], result[1], (int) result[2], result[3], result[4], (int) result[5], ratio, max));
			if (result[2] != result[5] || result[2] == 0) {
				fail(layout + " : " + result[2] + " quads avec raccord, " + result[5] + " sans");
			}
			server.runOnServer(s -> ShipManager.get(s.overworld()).ships().forEach(ShipEntity::discard));
			context.waitTicks(5);
		}
		SpaceCraft.LOGGER.info("[ConnectedTexturesTest] maillage complet de 5 000 blocs :{}", report);
		if (!exceeded.isEmpty()) {
			fail("maillage plus long avec les raccords : " + String.join(", ", exceeded) + " :" + report);
		}
	}
}
