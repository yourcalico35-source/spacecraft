package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.construction.ConstructionPaletteScreen;
import com.spacecraft.client.render.ship.ShipLayerMesh;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.WindowShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import com.spacecraft.content.block.armor.shape.ShapeQuads;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Formes en vitre blindée, côté client, captures dans {@code build/run/clientGameTest/screenshots} :
 * <ol>
 *   <li>couche de rendu de chaque état cuit : translucide aux paliers complet, partiel et endommagé, jamais au squelette ;</li>
 *   <li>les 12 formes devant un mur rayé ;</li>
 *   <li>une même scène dans le monde puis en vaisseau, immobile et tourné : verrière de cubes, pentes et coins ({@link #canopy}), armures
 *       collées derrière des vitres devant un mur magenta ({@link #behindGlass} : un trou montrerait du magenta), les quatre paliers ;</li>
 *   <li>à bord, nombre de quads translucides et opaques = règle de masquage exacte ({@link #expectedQuads}) ;</li>
 *   <li>aperçu de l'outil et palette dépliée sur les formes de la fenêtre.</li>
 * </ol>
 * La parité des modèles et de la géométrie est vérifiée par {@link ArmorShapesClientGameTest}, pour les trois matériaux.
 */
public class WindowShapesClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Scène du monde, à cheval sur deux chunks (x = 16). */
	private static final BlockPos WORLD_SCENE = new BlockPos(6, FLOOR_Y, 30);
	private static final BlockPos SHIP_SCENE = new BlockPos(100, FLOOR_Y + 12, 30);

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
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));

			renderLayers(context);
			swatches(context, world, server);
			worldScene(context, world, server);
			shipScene(context, world, server);
			ghostAndPalette(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	// --- Couches de rendu ---------------------------------------------------------------------------

	private static void renderLayers(ClientGameTestContext context) {
		String report = context.computeOnClient(minecraft -> {
			int glazed = 0;
			for (ArmorShape shape : ArmorShape.values()) {
				Block block = ModBlocks.armorShape(ArmorMaterial.WINDOW, shape);
				for (BlockState state : block.getStateDefinition().getPossibleStates()) {
					List<BlockStateModelPart> parts = new ArrayList<>();
					minecraft.getModelManager().getBlockStateModelSet().get(state).collectParts(RandomSource.create(0L), parts);
					boolean frame = BuildStage.of(state) == BuildStage.FRAME;
					int quads = 0;
					for (BlockStateModelPart part : parts) {
						for (int face = 0; face <= 6; face++) {
							for (BakedQuad quad : part.getQuads(face == 6 ? null : Direction.values()[face])) {
								quads++;
								if ((quad.materialInfo().layer() == ChunkSectionLayer.TRANSLUCENT) == frame) {
									throw new AssertionError(state + " : couche " + quad.materialInfo().layer());
								}
							}
						}
					}
					if (quads == 0) {
						throw new AssertionError(state + " : aucun quad");
					}
					glazed += frame ? 0 : quads;
				}
			}
			return glazed + " quads translucides cuits";
		});
		SpaceCraft.LOGGER.info("[WindowShapesTest] couches de rendu : {}", report);
	}

	// --- Scènes ---------------------------------------------------------------------------------------

	private static BlockState shape(ArmorMaterial material, ArmorShape shape, ShapeOrientation orientation) {
		return ArmorShapesClientGameTest.shape(material, shape, orientation);
	}

	private static BlockState facing(ArmorMaterial material, ArmorShape shape, Direction... fullFaces) {
		return shape(material, shape, ArmorShapesClientGameTest.withFullFaces(shape, fullFaces));
	}

	/** Les 12 formes en vitre, six par rangée, devant un mur rayé dont les rayures se lisent à travers le verre ; puis de près, moitié par moitié. */
	private static void swatches(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, BlockState> blocks = new HashMap<>();
		BlockPos origin = new BlockPos(0, FLOOR_Y, 0);
		for (int x = -1; x < 12; x++) {
			for (int y = 0; y < 4; y++) {
				blocks.put(origin.offset(x, y, -1), Blocks.CONCRETE.pick(Math.floorMod(x, 2) == 0 ? DyeColor.ORANGE : DyeColor.BLUE).defaultBlockState());
			}
		}
		for (ArmorShape shape : ArmorShape.values()) {
			int i = shape.ordinal();
			blocks.put(origin.offset(i % 6 * 2, i < 6 ? 2 : 0, 1), shape(ArmorMaterial.WINDOW, shape, ShapeOrientation.NORTH_UP));
		}
		Vec3 eye = new Vec3(5.5, FLOOR_Y + 3.6, 7.0);
		look(context, world, server, eye, new Vec3(5.5, FLOOR_Y + 1.5, 1.0));
		ArmorShapesClientGameTest.set(server, blocks);
		look(context, world, server, eye, new Vec3(5.5, FLOOR_Y + 1.5, 1.0));
		ArmorShapesClientGameTest.shot(context, "window_01_nuancier");
		look(context, world, server, new Vec3(3.5, FLOOR_Y + 3.2, 5.0), new Vec3(2.7, FLOOR_Y + 1.5, 1.0));
		ArmorShapesClientGameTest.shot(context, "window_02_nuancier_pres");
	}

	/**
	 * Verrière 6 × 3 × 7 : plancher d'armure, murs en cubes de vitre, couronne de pentes et de coins, toit en cubes. À l'intérieur, un cube
	 * d'armure et une pente d'armure plaqués contre les murs de verre, et de l'or au milieu.
	 */
	private static Map<BlockPos, BlockState> canopy() {
		Map<BlockPos, BlockState> blocks = new HashMap<>();
		int sx = 6, sz = 7;
		BlockState cube = ModBlocks.WINDOW_BLOCK.defaultBlockState();
		for (int x = 0; x < sx; x++) {
			for (int z = 0; z < sz; z++) {
				blocks.put(new BlockPos(x, 0, z), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				boolean edgeX = x == 0 || x == sx - 1;
				boolean edgeZ = z == 0 || z == sz - 1;
				Direction inX = x == 0 ? Direction.EAST : Direction.WEST;
				Direction inZ = z == 0 ? Direction.SOUTH : Direction.NORTH;
				if (edgeX || edgeZ) {
					blocks.put(new BlockPos(x, 1, z), cube);
				}
				BlockState roof = cube;
				if (edgeX && edgeZ) {
					roof = shape(ArmorMaterial.WINDOW, ArmorShape.CORNER, ArmorShapesClientGameTest.containing(ArmorShape.CORNER, x == 0 ? 0.9 : 0.1, 0.1,
						z == 0 ? 0.9 : 0.1, true));
				} else if (edgeX) {
					roof = facing(ArmorMaterial.WINDOW, ArmorShape.SLOPE_1X1, Direction.DOWN, inX);
				} else if (edgeZ) {
					roof = facing(ArmorMaterial.WINDOW, ArmorShape.SLOPE_1X1, Direction.DOWN, inZ);
				}
				blocks.put(new BlockPos(x, 2, z), roof);
			}
		}
		blocks.put(new BlockPos(1, 1, 3), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		blocks.put(new BlockPos(3, 1, 5), facing(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.SOUTH));
		blocks.put(new BlockPos(3, 1, 3), Blocks.GOLD_BLOCK.defaultBlockState());
		return blocks;
	}

	/**
	 * Cinq armures collées derrière cinq vitres (vues du sud), un mur magenta derrière : une face d'armure retirée à tort montrerait du
	 * magenta à travers le verre. De gauche à droite : pente derrière pente, pente derrière cube, cube derrière pente, demi-bloc derrière
	 * demi-bloc, coin inversé derrière coin inversé. Devant, les quatre paliers de la pente et du cube de vitre, côte à côte.
	 */
	private static Map<BlockPos, BlockState> behindGlass() {
		Map<BlockPos, BlockState> blocks = new HashMap<>();
		for (int x = 6; x < 17; x++) {
			for (int z = 0; z < 7; z++) {
				blocks.put(new BlockPos(x, 0, z), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
			}
			blocks.put(new BlockPos(x, 1, 0), Blocks.CONCRETE.pick(DyeColor.MAGENTA).defaultBlockState());
			blocks.put(new BlockPos(x, 2, 0), Blocks.CONCRETE.pick(DyeColor.MAGENTA).defaultBlockState());
		}
		BlockState armorSlope = facing(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.SOUTH);
		BlockState glassSlope = facing(ArmorMaterial.WINDOW, ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.NORTH);
		BlockState[][] pairs = {
			{armorSlope, glassSlope},
			{armorSlope, ModBlocks.WINDOW_BLOCK.defaultBlockState()},
			{ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), glassSlope},
			{shape(ArmorMaterial.LIGHT, ArmorShape.HALF_BLOCK, ShapeOrientation.NORTH_UP), shape(ArmorMaterial.WINDOW, ArmorShape.HALF_BLOCK, ShapeOrientation.NORTH_UP)},
			{facing(ArmorMaterial.LIGHT, ArmorShape.INV_CORNER, Direction.DOWN, Direction.SOUTH, Direction.EAST),
				facing(ArmorMaterial.WINDOW, ArmorShape.INV_CORNER, Direction.DOWN, Direction.NORTH, Direction.EAST)}};
		for (int i = 0; i < pairs.length; i++) {
			blocks.put(new BlockPos(7 + 2 * i, 1, 2), pairs[i][0]);
			blocks.put(new BlockPos(7 + 2 * i, 1, 3), pairs[i][1]);
		}
		for (BuildStage stage : BuildStage.values()) {
			int x = 7 + 2 * stage.ordinal();
			blocks.put(new BlockPos(x, 1, 5), glassSlope.setValue(BuildStage.PROPERTY, stage));
			blocks.put(new BlockPos(x + 1, 1, 5), ModBlocks.WINDOW_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, stage));
		}
		return blocks;
	}

	private static Map<BlockPos, BlockState> scene() {
		Map<BlockPos, BlockState> blocks = canopy();
		blocks.putAll(behindGlass());
		return blocks;
	}

	/** Vues de la scène, dans son repère : nom, œil, point visé. */
	private record View(String name, Vec3 eye, Vec3 target) {
	}

	private static final List<View> VIEWS = List.of(
		new View("verriere", new Vec3(-2.5, 5.0, 12.0), new Vec3(3.0, 1.5, 3.5)),
		new View("verriere_interieur", new Vec3(2.2, 1.9, 1.5), new Vec3(3.2, 1.6, 6.0)),
		new View("armure_derriere_vitre", new Vec3(12.0, 4.4, 6.6), new Vec3(12.0, 1.0, 2.6)),
		new View("armure_derriere_vitre_pres", new Vec3(9.0, 2.6, 4.9), new Vec3(8.6, 1.4, 2.5)),
		new View("paliers", new Vec3(11.0, 2.8, 8.0), new Vec3(11.0, 1.4, 5.0)));

	private static void worldScene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, BlockState> placed = new HashMap<>();
		scene().forEach((pos, state) -> placed.put(WORLD_SCENE.offset(pos), state));
		ArmorShapesClientGameTest.view(context, world, server, WORLD_SCENE.getX(), FLOOR_Y + 5.0, WORLD_SCENE.getZ() + 12.0, WORLD_SCENE.getX() + 8.0,
			FLOOR_Y + 1.0, WORLD_SCENE.getZ() + 3.0);
		ArmorShapesClientGameTest.set(server, placed);
		Vec3 origin = Vec3.atLowerCornerOf(WORLD_SCENE);
		for (int i = 0; i < VIEWS.size(); i++) {
			View view = VIEWS.get(i);
			look(context, world, server, origin.add(view.eye()), origin.add(view.target()));
			ArmorShapesClientGameTest.shot(context, String.format("window_%02d_monde_%s", 3 + i, view.name()));
		}
	}

	private static void look(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Vec3 eye, Vec3 target) {
		// tp pose les pieds : l'œil est 1,62 plus haut.
		ArmorShapesClientGameTest.aim(context, world, server, eye.x, eye.y, eye.z, target.x, target.y, target.z);
	}

	// --- Vaisseau -------------------------------------------------------------------------------------

	private static boolean glass(BlockState state) {
		return WindowShapeBlock.isGlass(state);
	}

	private static int profile(BlockState state, Direction direction) {
		return state.getBlock() instanceof ArmorShapeBlock ? ArmorShapeBlock.profile(state, direction) : ShapeProfiles.FULL;
	}

	/** Face posée de {@code state} cachée par {@code neighbor} : couverte par une armure finie, ou verre complet contre verre complet. */
	private static boolean hidden(BlockState state, BlockState neighbor, Direction side) {
		if (neighbor.isAir() || !ShapeProfiles.covers(profile(neighbor, side.getOpposite()), profile(state, side))) {
			return false;
		}
		return glass(neighbor) ? glass(state) && BuildStage.isComplete(state) && BuildStage.isComplete(neighbor) : BuildStage.isOperational(neighbor);
	}

	/** Quads attendus d'un vaisseau de cubes et de formes : {translucides, autres}. */
	private static int[] expectedQuads(ShipBlockStorage storage) {
		int[] total = new int[2];
		storage.forEachBlock((x, y, z, state) -> {
			if (state.isAir()) {
				return;
			}
			int layer = glass(state) && BuildStage.of(state) != BuildStage.FRAME ? 0 : 1;
			if (state.getBlock() instanceof ArmorShapeBlock block) {
				for (ShapeGeometry.Face face : block.geometry(state).faces()) {
					Direction side = face.boundary();
					if (side == null || !hidden(state, storage.getBlockState(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ()), side)) {
						total[layer] += ShapeQuads.quads(face.vertices(), face.nearestDirection()).size();
					}
				}
				return;
			}
			for (Direction side : Direction.values()) {
				if (!hidden(state, storage.getBlockState(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ()), side)) {
					total[layer]++;
				}
			}
		});
		return total;
	}

	private static void shipScene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		ArmorShapesClientGameTest.view(context, world, server, SHIP_SCENE.getX(), SHIP_SCENE.getY() + 5.0, SHIP_SCENE.getZ() + 14.0, SHIP_SCENE.getX() + 8.0,
			SHIP_SCENE.getY(), SHIP_SCENE.getZ() + 3.0);
		server.runOnServer(s -> {
			ShipBlockStorage storage = new ShipBlockStorage();
			scene().forEach(storage::setBlockState);
			s.overworld().addFreshEntity(ShipEntity.create(s.overworld(), storage, SHIP_SCENE));
		});
		context.waitFor(minecraft -> !ShipManager.get(minecraft.level).ships().isEmpty(), 200);
		context.waitTicks(10);
		shipViews(context, world, server, "immobile", 8);
		int[] quads = context.computeOnClient(minecraft -> {
			ShipEntity ship = ship(minecraft);
			int[] counts = new int[4];
			for (ShipSectionMesh section : ((ClientShipState) ship.getClientExtension()).mesh().sections()) {
				ShipLayerMesh translucent = section.layer(ChunkSectionLayer.TRANSLUCENT);
				int glazed = translucent == null ? 0 : translucent.quadCount();
				counts[0] += glazed;
				counts[1] += section.quadCount() - glazed;
			}
			int[] expected = expectedQuads(ship.getStorage());
			counts[2] = expected[0];
			counts[3] = expected[1];
			return counts;
		});
		SpaceCraft.LOGGER.info("[WindowShapesTest] scène en vaisseau : {} quads translucides ({} attendus), {} autres ({} attendus)", quads[0], quads[2],
			quads[1], quads[3]);
		if (quads[0] != quads[2] || quads[1] != quads[3] || quads[0] == 0) {
			throw new AssertionError("quads de la scène en vaisseau : " + quads[0] + " translucides et " + quads[1] + " autres maillés, " + quads[2] + " et "
				+ quads[3] + " attendus");
		}
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationYXZ(Math.toRadians(35.0), Math.toRadians(20.0), Math.toRadians(15.0)));
		});
		context.waitTicks(10);
		shipViews(context, world, server, "tourne", 13);
		server.runOnServer(s -> ShipManager.get(s.overworld()).ships().forEach(ShipEntity::discard));
		context.waitTicks(5);
	}

	private static ShipEntity ship(net.minecraft.client.Minecraft minecraft) {
		return ShipManager.get(minecraft.level).ships().iterator().next();
	}

	/** Mêmes vues que dans le monde, prises dans le repère du vaisseau. */
	private static void shipViews(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, String pose, int first) {
		for (int i = 0; i < VIEWS.size(); i++) {
			View view = VIEWS.get(i);
			Vec3[] points = context.computeOnClient(minecraft -> new Vec3[] {ship(minecraft).getTransform().toWorld(view.eye()),
				ship(minecraft).getTransform().toWorld(view.target())});
			look(context, world, server, points[0], points[1]);
			ArmorShapesClientGameTest.shot(context, String.format("window_%02d_vaisseau_%s_%s", first + i, pose, view.name()));
		}
	}

	// --- Outil ------------------------------------------------------------------------------------------

	/** Aperçu d'une pente en vitre orientée, puis palette ouverte sur ce bloc : les 12 formes se déplient sous la fenêtre. */
	private static void ghostAndPalette(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		server.runCommand("gamemode creative @a");
		Block slope = ModBlocks.armorShape(ArmorMaterial.WINDOW, ArmorShape.SLOPE_2X1_BASE);
		ShapeOrientation forced = ArmorShape.SLOPE_2X1_BASE.canonical(ShapeOrientation.WEST_UP);
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getAbilities().flying = true;
			player.onUpdateAbilities();
			if (!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(slope), (byte) -1, (byte) forced.ordinal())) {
				throw new AssertionError("pente en vitre refusée par l'outil de construction");
			}
		});
		look(context, world, server, new Vec3(-6.0, FLOOR_Y + 1.8, 10.5), new Vec3(-6.0, FLOOR_Y - 0.5, 8.0));
		context.waitTicks(60);
		Shots.take(context, "window_18_apercu");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new ConstructionPaletteScreen(InteractionHand.MAIN_HAND)));
		context.waitForScreen(ConstructionPaletteScreen.class);
		context.waitTicks(3);
		Shots.take(context, "window_19_palette");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(3);
	}
}
