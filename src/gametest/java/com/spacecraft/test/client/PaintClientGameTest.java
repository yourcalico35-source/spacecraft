package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.client.paint.ClientWorldPaint;
import com.spacecraft.client.paint.PaintGunScreen;
import com.spacecraft.client.preview.PreviewMeshes;
import com.spacecraft.client.render.connected.ConnectedCells;
import com.spacecraft.client.render.connected.ConnectedModel;
import com.spacecraft.client.render.connected.PaintView;
import com.spacecraft.client.render.connected.PaintedPart;
import com.spacecraft.client.render.ship.ShipLayerMesh;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipMeshSubmitter;
import com.spacecraft.client.render.ship.ShipRenderState;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.item.PaintGunItem;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.paint.PaintGunSettings;
import com.spacecraft.paint.Paintable;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.feature.CustomFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Peinture des blocs vue par le client (docs/PAINT_DESIGN.md), captures {@code paint_*} :
 * <ol>
 *   <li>une même scène ({@link #scene}) dans le monde puis à bord, immobile et tournée : les seize finitions, raccords entre blocs peints
 *       pareil, pentes et coins, vitres dans leurs douze formes, néon isolé, blocs endommagés ; peintures du client égales à celles du
 *       serveur ; chaque forme de vitre, dans chaque orientation, prend ses tuiles à teinter ({@link #paintedGlass}) ;</li>
 *   <li>un bloc repeint, effacé, dans le monde et à bord : l'image est celle d'un rendu entièrement refait ;</li>
 *   <li>un vaisseau assemblé sur un sol peint d'une autre couleur : chacun garde la sienne ;</li>
 *   <li>réouverture du monde : tout revient ;</li>
 *   <li>pistolet en main, écran de réglage (réglage reçu par le serveur à la fermeture), aperçu 3D d'un plan peint ;</li>
 *   <li>coût du maillage de 5 000 blocs peints, comparé aux mêmes blocs non peints (mesure, sans borne).</li>
 * </ol>
 */
public class PaintClientGameTest implements FabricClientGameTest {
	private static final String TAG = "[PaintClientTest]";
	private static final BlockPos WORLD_SCENE = new BlockPos(5, -56, 40);
	private static final BlockPos SHIP_SCENE = new BlockPos(5, 0, 40);
	private static final int PIXEL_TOLERANCE = 2;
	private static final int ORANGE = 0xD9480F;
	/** Tours mesurés du coût du maillage. */
	private static final int COST_RUNS = 60;
	/** Quads gardés au plus par les finitions : 1 024 faces de 10 quads ({@code PaintTileset}). */
	private static final int MAX_PAINT_QUADS = 10_240;
	private static final int BLUE = 0x2456B8;
	private static final int GREEN = 0x3E8E41;
	private static final BlockState LIGHT = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	private static final BlockState HEAVY = ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState();
	private static final BlockState WINDOW = ModBlocks.WINDOW_BLOCK.defaultBlockState();
	/** Bloc du mur bicolore, repeint puis effacé. */
	private static final BlockPos CHANGED = new BlockPos(35, 2, 0);

	/** Bloc de la scène et sa peinture. */
	private record Cell(BlockState state, int paint) {
	}

	private record View(String name, Vec3 eye, Vec3 target) {
	}

	private static final View WALL_VIEW = new View("couleurs", new Vec3(37.5, 3.0, 7.5), new Vec3(37.5, 2.5, 0.5));
	private static final List<View> VIEWS = List.of(
		new View("finitions_a", new Vec3(8.0, 4.0, 9.5), new Vec3(8.0, 3.5, 0.5)),
		new View("finitions_b", new Vec3(24.0, 4.0, 9.5), new Vec3(24.0, 3.5, 0.5)),
		WALL_VIEW,
		new View("coque", new Vec3(42.5, 7.0, 9.5), new Vec3(48.5, 1.4, 0.5)),
		new View("coque_neon", new Vec3(53.0, 7.0, 9.5), new Vec3(58.5, 1.4, 0.5)),
		new View("vitres", new Vec3(68.0, 3.2, 7.0), new Vec3(68.0, 2.6, 0.5)),
		new View("isoles", new Vec3(77.0, 2.6, 6.0), new Vec3(77.0, 1.2, 0.5)),
		new View("formes_vitre_a", new Vec3(88.5, 4.0, 7.0), new Vec3(88.5, 0.6, 0.5)),
		new View("formes_vitre_b", new Vec3(100.5, 4.0, 7.0), new Vec3(100.5, 0.6, 0.5)));

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		TestWorldSave save;
		try {
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				TestServerContext server = world.getServer();
				world.getConnection().waitForChunksRender();
				server.runCommand("time set noon");
				server.runCommand("weather clear");
				server.runCommand("gamerule advance_time false");
				server.runCommand("gamerule random_tick_speed 0");
				server.runCommand("gamemode spectator @a");
				context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
				worldScene(context, world, server);
				shipScene(context, world, server);
				paintedFloor(context, world, server);
				meshCost(context, world, server);
				context.runOnClient(PaintClientGameTest::paintedGlass);
				quadBudget(context);
				context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
				gunAndScreen(context, world, server);
				blueprintPreview(context, server);
				save = world.getWorldSave();
			}
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			try (TestSingleplayerContext world = save.open()) {
				world.getConnection().waitForChunksRender();
				look(context, world, world.getServer(), Vec3.atLowerCornerOf(WORLD_SCENE), WALL_VIEW);
				checkWorld(context, scene(), "monde rouvert");
				capture(context, "paint_90_monde_rouvert");
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private static void fail(String message) {
		throw new AssertionError(TAG + " " + message);
	}

	// --- Scène ---------------------------------------------------------------------------------------------------------------

	private static BlockState facing(ArmorMaterial material, ArmorShape shape, Direction... fullFaces) {
		return ArmorShapesClientGameTest.shape(material, shape, ArmorShapesClientGameTest.withFullFaces(shape, fullFaces));
	}

	/**
	 * De gauche à droite : les seize finitions en orange (panneaux de 3 × 3, deux rangées) ; mur bicolore (couleurs voisines, armure légère
	 * et lourde peintes pareil, blocs non peints au milieu) ; deux coques à toit de pentes et de coins, chrome puis néon ; vitres teintées
	 * et pentes en vitre ; cubes isolés et endommagés ; les douze formes en vitre, teintées. Un rail de pierre relie le tout (un seul
	 * vaisseau).
	 */
	private static Map<BlockPos, Cell> scene() {
		Map<BlockPos, Cell> blocks = new HashMap<>();
		for (int x = 0; x <= 106; x++) {
			blocks.put(new BlockPos(x, -1, 0), new Cell(Blocks.POLISHED_ANDESITE.defaultBlockState(), Paint.NONE));
		}
		PaintFinish[] finishes = PaintFinish.values();
		for (int i = 0; i < 16; i++) {
			for (int x = 0; x < 3; x++) {
				for (int y = 0; y < 3; y++) {
					blocks.put(new BlockPos(4 * (i / 2) + x, 4 * (i % 2) + y, 0), new Cell(LIGHT, Paint.of(ORANGE, finishes[i])));
				}
			}
			blocks.put(new BlockPos(4 * (i / 2) + 1, 3, 0), new Cell(LIGHT, Paint.NONE));
		}
		for (int x = 33; x <= 41; x++) {
			for (int y = 0; y < 6; y++) {
				int paint = x == 37 && y == 3 ? Paint.NONE : x < 37 ? Paint.of(BLUE, y < 3 ? PaintFinish.STANDARD : PaintFinish.POLISHED)
					: Paint.of(GREEN, y < 3 ? PaintFinish.STANDARD : PaintFinish.POLISHED);
				blocks.put(new BlockPos(x, y, 0), new Cell(x % 4 < 2 ? LIGHT : HEAVY, paint));
			}
		}
		hull(blocks, 45, Paint.of(0xB8C4D0, PaintFinish.CHROME));
		hull(blocks, 55, Paint.of(0x20C8FF, PaintFinish.NEON));
		int[] tints = {Paint.of(0xE03030, PaintFinish.STANDARD), Paint.of(0x30C050, PaintFinish.STANDARD), Paint.NONE};
		for (int x = 0; x < 9; x++) {
			for (int y = 0; y < 5; y++) {
				blocks.put(new BlockPos(64 + x, y, 0), new Cell(WINDOW, tints[x / 3]));
			}
			blocks.put(new BlockPos(64 + x, 5, 0), new Cell(facing(ArmorMaterial.WINDOW, ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.NORTH), tints[x / 3]));
		}
		blocks.put(new BlockPos(74, 0, 0), new Cell(LIGHT, Paint.of(ORANGE, PaintFinish.NEON)));
		blocks.put(new BlockPos(76, 0, 0), new Cell(LIGHT, Paint.of(BLUE, PaintFinish.CHROME)));
		blocks.put(new BlockPos(78, 0, 0), new Cell(LIGHT.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED), Paint.of(ORANGE, PaintFinish.STANDARD)));
		blocks.put(new BlockPos(79, 0, 0), new Cell(LIGHT.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED), Paint.of(ORANGE, PaintFinish.CARBON)));
		blocks.put(new BlockPos(80, 0, 0), new Cell(WINDOW.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED), tints[0]));
		for (ArmorShape shape : ArmorShape.values()) {
			// Demandée avec une finition, comme au pistolet : la vitre n'en garde que la couleur.
			blocks.put(new BlockPos(83 + 2 * shape.ordinal(), 0, 0), new Cell(ModBlocks.armorShape(ArmorMaterial.WINDOW, shape).defaultBlockState(),
				Paint.of(shape.ordinal() % 2 == 0 ? 0xE03030 : 0x30C050, PaintFinish.CHROME)));
		}
		return blocks;
	}

	/** Caisson de 7 × 3 × 7 centré sur z = 0, bords du toit en pentes et en coins, armure lourde et légère mêlées. */
	private static void hull(Map<BlockPos, Cell> blocks, int x0, int paint) {
		for (int x = 0; x < 7; x++) {
			for (int z = 0; z < 7; z++) {
				boolean edgeX = x == 0 || x == 6;
				boolean edgeZ = z == 0 || z == 6;
				ArmorMaterial material = x % 2 == 0 ? ArmorMaterial.HEAVY : ArmorMaterial.LIGHT;
				BlockState cube = x % 2 == 0 ? HEAVY : LIGHT;
				blocks.put(new BlockPos(x0 + x, 0, z - 3), new Cell(cube, paint));
				if (edgeX || edgeZ) {
					blocks.put(new BlockPos(x0 + x, 1, z - 3), new Cell(cube, paint));
				}
				BlockState roof = cube;
				if (edgeX && edgeZ) {
					roof = ArmorShapesClientGameTest.shape(material, ArmorShape.CORNER, ArmorShapesClientGameTest.containing(ArmorShape.CORNER,
						x == 0 ? 0.9 : 0.1, 0.1, z == 0 ? 0.9 : 0.1, true));
				} else if (edgeX) {
					roof = facing(material, ArmorShape.SLOPE_1X1, Direction.DOWN, x == 0 ? Direction.EAST : Direction.WEST);
				} else if (edgeZ) {
					roof = facing(material, ArmorShape.SLOPE_1X1, Direction.DOWN, z == 0 ? Direction.SOUTH : Direction.NORTH);
				}
				blocks.put(new BlockPos(x0 + x, 2, z - 3), new Cell(roof, paint));
			}
		}
	}

	private static void look(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Vec3 origin, View view) {
		Vec3 eye = origin.add(view.eye());
		Vec3 target = origin.add(view.target());
		ArmorShapesClientGameTest.aim(context, world, server, eye.x, eye.y, eye.z, target.x, target.y, target.z);
	}

	private static Path capture(ClientGameTestContext context, String name) {
		if (FabricLoader.getInstance().isModLoaded("sodium")) {
			return Shots.take(context, name);
		}
		ShipMeshes.awaitSettled(context, 20);
		return context.takeScreenshot(TestScreenshotOptions.of(name).withSize(1280, 720));
	}

	/** Peinture gardée par le bloc : la couleur seule sur une vitre. */
	private static int kept(Cell cell) {
		return Paintable.fit(cell.state(), cell.paint());
	}

	// --- Monde ---------------------------------------------------------------------------------------------------------------

	private static void checkWorld(ClientGameTestContext context, Map<BlockPos, Cell> scene, String where) {
		int painted = context.computeOnClient(minecraft -> {
			int count = 0;
			for (Map.Entry<BlockPos, Cell> entry : scene.entrySet()) {
				int paint = ClientWorldPaint.get(WORLD_SCENE.offset(entry.getKey()));
				if (paint != kept(entry.getValue())) {
					fail(where + ", " + entry.getKey() + " : " + Integer.toHexString(paint) + " au lieu de " + Integer.toHexString(kept(entry.getValue())));
				}
				count += Paint.isPainted(paint) ? 1 : 0;
			}
			return count;
		});
		SpaceCraft.LOGGER.info("{} {} : {} blocs peints, conformes au serveur", TAG, where, painted);
	}

	private static void paintWorld(TestServerContext server, BlockPos origin, Map<BlockPos, Integer> paints) {
		server.runOnServer(s -> WorldPaintStore.setAll(s.overworld(), new ArrayList<>(paints.entrySet()), entry -> origin.offset(entry.getKey()),
			Map.Entry::getValue));
	}

	private static void worldScene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, Cell> scene = scene();
		Map<BlockPos, BlockState> placed = new HashMap<>();
		Map<BlockPos, Integer> paints = new HashMap<>();
		scene.forEach((pos, cell) -> {
			placed.put(WORLD_SCENE.offset(pos), cell.state());
			if (Paint.isPainted(cell.paint())) {
				paints.put(pos, kept(cell));
			}
		});
		Vec3 origin = Vec3.atLowerCornerOf(WORLD_SCENE);
		look(context, world, server, origin, new View("tout", new Vec3(40.0, 12.0, 34.0), new Vec3(40.0, 0.0, 0.0)));
		ArmorShapesClientGameTest.set(server, placed);
		context.waitTicks(5);
		// Peints après la pose : c'est le paquet de peinture seul qui fait refaire les sections.
		paintWorld(server, WORLD_SCENE, paints);
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		checkWorld(context, scene, "monde");
		capture(context, "paint_00_monde");
		for (int i = 0; i < VIEWS.size(); i++) {
			look(context, world, server, origin, VIEWS.get(i));
			capture(context, String.format(Locale.ROOT, "paint_%02d_monde_%s", 1 + i, VIEWS.get(i).name()));
		}

		// Un bloc repeint, puis effacé, puis rendu à sa couleur : l'image suit, voisins compris.
		look(context, world, server, origin, WALL_VIEW);
		Path last = capture(context, "paint_10_avant");
		for (int paint : new int[] {Paint.of(ORANGE, PaintFinish.STANDARD), Paint.NONE, scene.get(CHANGED).paint()}) {
			paintWorld(server, WORLD_SCENE, Map.of(CHANGED, paint));
			// La file de maillage vide n'attend pas une section en cours : l'image est reprise jusqu'à ce qu'elle change, puis une fois posée.
			int waited = 0;
			do {
				context.waitTicks(4);
				waited += 4;
				world.getConnection().waitForChunksRender();
			} while (ShipMeshes.compare(last, capture(context, "paint_11_change"), PIXEL_TOLERANCE).pixels() == 0 && waited < 100);
			context.waitTicks(10);
			Path updated = capture(context, "paint_11_change");
			SpaceCraft.LOGGER.info("{} bloc repeint dans le monde : visible en {} ticks au plus", TAG, waited);
			context.runOnClient(minecraft -> minecraft.levelExtractor.allChanged());
			ShipMeshes.Difference stale = null;
			for (int attempt = 0; attempt < 15 && (stale == null || stale.pixels() != 0); attempt++) {
				context.waitTicks(attempt == 0 ? 20 : 10);
				world.getConnection().waitForChunksRender();
				stale = ShipMeshes.compare(updated, capture(context, "paint_12_refait"), PIXEL_TOLERANCE);
			}
			ShipMeshes.Difference seen = ShipMeshes.compare(last, updated, PIXEL_TOLERANCE);
			if (stale.pixels() != 0 || seen.pixels() == 0) {
				fail("bloc repeint dans le monde : " + stale.pixels() + " pixels en retard, " + seen.pixels() + " changés");
			}
			last = updated;
		}
	}

	// --- Vaisseau --------------------------------------------------------------------------------------------------------------

	private static ShipEntity ship(Minecraft minecraft) {
		return ShipManager.get(minecraft.level).ships().iterator().next();
	}

	private static ShipMesh mesh(Minecraft minecraft) {
		return ((ClientShipState) ship(minecraft).getClientExtension()).mesh();
	}

	private static ShipEntity serverShip(MinecraftServer server) {
		return ShipManager.get(server.overworld()).ships().iterator().next();
	}

	private static void shipLook(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, View view) {
		Vec3[] points = context.computeOnClient(minecraft -> new Vec3[] {ship(minecraft).getTransform().toWorld(view.eye()),
			ship(minecraft).getTransform().toWorld(view.target())});
		look(context, world, server, Vec3.ZERO, new View(view.name(), points[0], points[1]));
	}

	private static void awaitShip(ClientGameTestContext context) {
		context.waitFor(minecraft -> !ShipManager.get(minecraft.level).ships().isEmpty(), 200);
		context.waitTicks(10);
		context.waitFor(minecraft -> mesh(minecraft).isSettled(), 200);
	}

	private static void discardShips(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(s -> ShipManager.get(s.overworld()).ships().forEach(ShipEntity::discard));
		context.waitFor(minecraft -> ShipManager.get(minecraft.level).ships().isEmpty(), 100);
	}

	private static void shipScene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, Cell> scene = scene();
		look(context, world, server, Vec3.atLowerCornerOf(SHIP_SCENE), new View("tout", new Vec3(40.0, 12.0, 34.0), new Vec3(40.0, 0.0, 0.0)));
		server.runOnServer(s -> {
			ShipBlockStorage storage = new ShipBlockStorage();
			scene.forEach((pos, cell) -> storage.setBlockState(pos, cell.state()));
			scene.forEach((pos, cell) -> storage.setPaint(pos, kept(cell)));
			s.overworld().addFreshEntity(ShipEntity.create(s.overworld(), storage, SHIP_SCENE));
		});
		awaitShip(context);
		context.runOnClient(minecraft -> scene.forEach((pos, cell) -> {
			if (ship(minecraft).getPaint(pos) != kept(cell)) {
				fail("à bord, " + pos + " : " + Integer.toHexString(ship(minecraft).getPaint(pos)));
			}
		}));
		for (int i = 0; i < VIEWS.size(); i++) {
			shipLook(context, world, server, VIEWS.get(i));
			capture(context, String.format(Locale.ROOT, "paint_%02d_vaisseau_%s", 21 + i, VIEWS.get(i).name()));
		}
		server.runOnServer(s -> serverShip(s).setPose(serverShip(s).getTransform().position(),
			new Quaterniond().rotationYXZ(Math.toRadians(35.0), Math.toRadians(20.0), Math.toRadians(15.0))));
		context.waitTicks(10);
		for (int i = 0; i < VIEWS.size(); i++) {
			shipLook(context, world, server, VIEWS.get(i));
			capture(context, String.format(Locale.ROOT, "paint_%02d_vaisseau_tourne_%s", 31 + i, VIEWS.get(i).name()));
		}

		context.runOnClient(PaintClientGameTest::checkLayerOrder);

		// Un bloc repeint à bord : seules ses sections sont refaites, et l'image est celle d'un maillage entièrement refait.
		shipLook(context, world, server, WALL_VIEW);
		Path last = capture(context, "paint_40_vaisseau_avant");
		for (int paint : new int[] {Paint.of(ORANGE, PaintFinish.STANDARD), Paint.NONE}) {
			server.runOnServer(s -> serverShip(s).setPaint(CHANGED, paint));
			context.waitFor(minecraft -> ship(minecraft).getPaint(CHANGED) == paint, 100);
			context.waitFor(minecraft -> mesh(minecraft).isSettled(), 100);
			Path updated = capture(context, "paint_41_vaisseau_change");
			context.runOnClient(minecraft -> {
				mesh(minecraft).markAllDirty(ship(minecraft).getStorage());
				if (mesh(minecraft).rebuild(ship(minecraft), minecraft.level, Long.MAX_VALUE) == 0L) {
					fail("rien n'a été refait : comparaison sans valeur");
				}
			});
			ShipMeshes.Difference stale = ShipMeshes.compare(updated, capture(context, "paint_42_vaisseau_refait"), PIXEL_TOLERANCE);
			ShipMeshes.Difference seen = ShipMeshes.compare(last, updated, PIXEL_TOLERANCE);
			if (stale.pixels() != 0 || seen.pixels() == 0) {
				fail("bloc repeint à bord : " + stale.pixels() + " pixels en retard, " + seen.pixels() + " changés");
			}
			last = updated;
		}
		discardShips(context, server);
	}

	/** Les reflets sont dessinés après la base, quel que soit l'ordre de la table de vanilla : à un rang plus élevé. */
	private static void checkLayerOrder(Minecraft minecraft) {
		List<ShipRenderState.VisibleSection> sections = mesh(minecraft).sections().stream()
			.map(section -> new ShipRenderState.VisibleSection(section, LightCoordsUtil.FULL_BRIGHT)).toList();
		SubmitNodeStorage storage = new SubmitNodeStorage();
		ShipMeshSubmitter.submitSections(sections, new float[ShipLayerMesh.SHADE_COUNT], new PoseStack(), storage, (nanos, quads) -> {
		});
		Map<RenderType, Integer> orders = new HashMap<>();
		storage.getSubmitsPerOrder().forEach((order, collection) -> collection.solid.sortInto((submit, strict) ->
			orders.put(((CustomFeatureRenderer.Submit) submit).renderType(), order)));
		Integer solid = orders.get(RenderTypes.solidMovingBlock());
		Integer cutout = orders.get(RenderTypes.cutoutMovingBlock());
		if (solid == null || cutout == null || cutout <= solid) {
			fail("reflets dessinés sans ordre après la base : " + orders);
		}
	}

	/** Vaisseau bleu assemblé au-dessus d'un sol orange, puis écarté : la peinture part avec les blocs du vaisseau, pas celle du sol. */
	private static void paintedFloor(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos floor = new BlockPos(120, -58, 40);
		Map<BlockPos, BlockState> placed = new HashMap<>();
		Map<BlockPos, Integer> paints = new HashMap<>();
		for (int x = 0; x < 7; x++) {
			for (int z = 0; z < 7; z++) {
				placed.put(floor.offset(x, 0, z), LIGHT);
				paints.put(new BlockPos(x, 0, z), Paint.of(ORANGE, PaintFinish.HAZARD));
				if (x > 1 && x < 5 && z > 1 && z < 5) {
					placed.put(floor.offset(x, 2, z), LIGHT);
					paints.put(new BlockPos(x, 2, z), Paint.of(BLUE, PaintFinish.GLOSSY));
				}
			}
		}
		View view = new View("sol", new Vec3(-2.5, 6.5, 11.0), new Vec3(3.5, 0.8, 3.0));
		look(context, world, server, Vec3.atLowerCornerOf(floor), view);
		ArmorShapesClientGameTest.set(server, placed);
		paintWorld(server, floor, paints);
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		capture(context, "paint_50_sol_avant_assemblage");
		server.runOnServer(s -> {
			ShipOperationResult result = ShipAssembler.assemble(s.overworld(), floor.offset(3, 2, 3));
			if (!result.success()) {
				fail("assemblage refusé : " + result.message().getString());
			}
			result.ship().setPose(result.ship().getTransform().position(), new Quaterniond().rotationY(0.6));
		});
		awaitShip(context);
		capture(context, "paint_51_sol_vaisseau_assemble");
		context.runOnClient(minecraft -> {
			if (Paint.isPainted(ClientWorldPaint.get(floor.offset(3, 2, 3))) || ClientWorldPaint.get(floor.offset(3, 0, 3)) != Paint.of(ORANGE, PaintFinish.HAZARD)) {
				fail("sol après l'assemblage : " + Integer.toHexString(ClientWorldPaint.get(floor.offset(3, 0, 3))));
			}
		});
		discardShips(context, server);
	}

	// --- Coût ------------------------------------------------------------------------------------------------------------------

	/**
	 * Maillage complet de 5 000 blocs : non peints, une couleur, une finition à reflets, une couleur différente par bloc. Les quatre se
	 * suivent à chaque tour, sur le même vaisseau, et le rapport est la médiane des rapports de chaque tour : toutes les mesures d'un tour
	 * subissent la même charge de la machine.
	 */
	private static void meshCost(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		StringBuilder report = new StringBuilder();
		String[] names = {"non peint", "une couleur", "chrome", "une couleur par bloc"};
		for (ArmorShapesClientGameTest.Layout layout : ArmorShapesClientGameTest.Layout.values()) {
			ArmorShapesClientGameTest.view(context, world, server, 240.5, -20.0, 40.5, 212.0, -36.0, 12.0);
			server.runOnServer(s -> s.overworld().addFreshEntity(ShipEntity.create(s.overworld(), ArmorShapesClientGameTest.bigShip(layout),
				new BlockPos(200, -40, 0))));
			awaitShip(context);
			List<BlockPos> all = new ArrayList<>();
			double[][] millis = new double[names.length][COST_RUNS];
			double[][] ratios = new double[names.length][COST_RUNS];
			int[] quads = new int[names.length];
			context.runOnClient(minecraft -> ship(minecraft).getStorage().forEachBlock((x, y, z, state) -> all.add(new BlockPos(x, y, z))));
			// Un passage par image : la fenêtre continue de répondre.
			for (int i = -20; i < COST_RUNS; i++) {
				int run = i;
				context.runOnClient(minecraft -> {
					ShipBlockStorage storage = ship(minecraft).getStorage();
					for (int kind = 0; kind < names.length; kind++) {
						for (int block = 0; block < all.size(); block++) {
							storage.setPaint(all.get(block), switch (kind) {
								case 0 -> Paint.NONE;
								case 1 -> Paint.of(BLUE, PaintFinish.STANDARD);
								case 2 -> Paint.of(BLUE, PaintFinish.CHROME);
								default -> Paint.of(block * 997, PaintFinish.STANDARD);
							});
						}
						mesh(minecraft).markAllDirty(storage);
						long nanos = mesh(minecraft).rebuild(ship(minecraft), minecraft.level, Long.MAX_VALUE);
						if (nanos == 0L) {
							fail("rien n'a été refait : mesure sans valeur");
						}
						if (run >= 0) {
							millis[kind][run] = nanos / 1.0e6;
							ratios[kind][run] = millis[kind][run] / millis[0][run];
						}
						quads[kind] = mesh(minecraft).sections().stream().mapToInt(ShipSectionMesh::quadCount).sum();
					}
				});
			}
			for (int kind = 0; kind < names.length; kind++) {
				Arrays.sort(millis[kind]);
				Arrays.sort(ratios[kind]);
				report.append(String.format(Locale.ROOT, "%n  %s, %s : médiane %.2f ms (%.2f fois), %d quads", layout, names[kind],
					millis[kind][COST_RUNS / 2], ratios[kind][COST_RUNS / 2], quads[kind]));
			}
			discardShips(context, server);
		}
		SpaceCraft.LOGGER.info("{} coût du maillage de 5 000 blocs :{}", TAG, report);
	}

	// --- Budget de quads ---------------------------------------------------------------------------------------------------------

	/** Un volume de blocs d'une seule peinture, vu comme par un maillage. */
	private record Volume(ShipBlockStorage storage, int paint) implements BlockAndTintGetter, PaintView {
		@Override
		public int paint(BlockPos pos) {
			return paint;
		}

		@Override
		public boolean painted() {
			return Paint.isPainted(paint);
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			return storage.getBlockState(pos);
		}

		@Override
		public FluidState getFluidState(BlockPos pos) {
			return EMPTY.getFluidState(pos);
		}

		@Override
		public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
			return null;
		}

		@Override
		public CardinalLighting cardinalLighting() {
			return EMPTY.cardinalLighting();
		}

		@Override
		public LevelLightEngine getLightEngine() {
			return EMPTY.getLightEngine();
		}

		@Override
		public int getBlockTint(BlockPos pos, ColorResolver color) {
			return -1;
		}

		@Override
		public int getHeight() {
			return EMPTY.getHeight();
		}

		@Override
		public int getMinY() {
			return EMPTY.getMinY();
		}
	}

	/**
	 * Budget des modèles (docs/models/GUIDE_STYLE.md §8) : toutes les formes et orientations de chaque matériau, dans des voisinages au
	 * hasard, nues puis sous les 16 finitions. Le total reste sous le plafond, et peindre ne garde que les faces récentes. Une peinture par
	 * volume : mêmes raccords que nus, donc aucune tuile de plus.
	 */
	private static void quadBudget(ClientGameTestContext context) {
		Map<Identifier, List<BlockState>> materials = context.computeOnClient(minecraft -> {
			Map<Identifier, List<BlockState>> byTiles = new TreeMap<>();
			for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
				if (minecraft.getModelManager().getBlockStateModelSet().get(state) instanceof ConnectedModel connected) {
					byTiles.computeIfAbsent(connected.tiles(), tiles -> new ArrayList<>()).add(state);
				}
			}
			return byTiles;
		});
		List<Integer> paints = Arrays.stream(PaintFinish.values()).map(finish -> Paint.of(BLUE, finish)).toList();
		materials.values().forEach(states -> resolveVolumes(context, states, List.of(Paint.NONE)));
		int bare = context.computeOnClient(minecraft -> MultiCellBudget.countNow(minecraft, Double.NaN, new String[0]).cachedQuads());
		materials.values().forEach(states -> resolveVolumes(context, states, paints));
		int painted = MultiCellBudget.sceneCheck(context, "peinture").cachedQuads();
		SpaceCraft.LOGGER.info("{} quads gardés en mémoire : {} blocs nus, {} après les 16 finitions", TAG, bare, painted);
		if (painted - bare > MAX_PAINT_QUADS) {
			fail("la peinture garde " + (painted - bare) + " quads en mémoire, plus de " + MAX_PAINT_QUADS);
		}
	}

	/**
	 * Cube et formes en vitre, complets ou endommagés, dans toutes leurs orientations : peint, le bloc garde ses faces et les prend dans les
	 * tuiles neutres, faites pour la teinte ; nu, il reste bleu.
	 */
	private static void paintedGlass(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		BlockPos pos = new BlockPos(8, 8, 8);
		int states = 0;
		for (Block block : ModBlocks.ARMOR) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				if (!Paintable.isGlass(state) || !BuildStage.isOperational(state)) {
					continue;
				}
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(pos, state);
				String stage = BuildStage.isComplete(state) ? "" : "_damaged";
				int bare = glassQuads(models, storage, state, pos, Paint.NONE, "window_block" + stage);
				int painted = glassQuads(models, storage, state, pos, Paint.of(BLUE, PaintFinish.STANDARD), "window_block_painted" + stage);
				if (bare == 0 || painted != bare) {
					fail(state + " : " + painted + " quads peints, " + bare + " nus");
				}
				states++;
			}
		}
		// Le cube, et 24 orientations par forme, à deux paliers : complet et endommagé.
		if (states < 2 * (1 + 24 * ArmorShape.values().length)) {
			fail("états de vitre vérifiés : " + states);
		}
		SpaceCraft.LOGGER.info("{} vitres : {} états peints avec leurs tuiles neutres", TAG, states);
	}

	/** Nombre de quads du bloc seul sous {@code paint}, tous pris dans les tuiles {@code tiles}. */
	private static int glassQuads(BlockStateModelSet models, ShipBlockStorage storage, BlockState state, BlockPos pos, int paint, String tiles) {
		if (!(models.get(state) instanceof ConnectedModel model)) {
			throw new AssertionError(TAG + " " + state + " : modèle sans raccord, donc sans peinture");
		}
		BlockStateModelPart part = model.resolve(ConnectedCells.section(new Volume(storage, paint), BlockPos.ZERO), pos, state);
		int count = 0;
		for (int side = 0; side < 7; side++) {
			for (BakedQuad quad : part.getQuads(side == 6 ? null : Direction.values()[side])) {
				String sprite = quad.materialInfo().sprite().contents().name().getPath();
				int color = part instanceof PaintedPart painted ? painted.color(quad) : -1;
				if (!sprite.matches("block/connected/" + tiles + "_[0-9]+") || color != (Paint.isPainted(paint) ? 0xFF000000 | BLUE : -1)) {
					fail(state + " : tuile " + sprite + " au lieu de " + tiles + ", couleur " + Integer.toHexString(color));
				}
				count++;
			}
		}
		return count;
	}

	/** Choisit les quads de huit volumes de 16³, moitié cubes, moitié états au hasard d'un même matériau, sous chacune des peintures. */
	private static void resolveVolumes(ClientGameTestContext context, List<BlockState> states, List<Integer> paints) {
		BlockState cube = states.stream().filter(state -> state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)).findFirst()
			.orElseThrow();
		Random random = new Random(2026_12_23L);
		for (int volume = 0; volume < 8; volume++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			BlockPos.betweenClosed(0, 0, 0, 15, 15, 15).forEach(pos ->
				storage.setBlockState(pos.immutable(), random.nextBoolean() ? cube : states.get(random.nextInt(states.size()))));
			context.runOnClient(minecraft -> {
				BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
				for (int paint : paints) {
					ConnectedCells cells = ConnectedCells.section(new Volume(storage, paint), BlockPos.ZERO);
					BlockPos.betweenClosed(0, 0, 0, 15, 15, 15).forEach(pos -> {
						BlockState state = storage.getBlockState(pos);
						((ConnectedModel) models.get(state)).resolve(cells, pos, state);
					});
				}
			});
		}
	}

	// --- Pistolet et écran -------------------------------------------------------------------------------------------------------

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static void guiScale(ClientGameTestContext context, int scale) {
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(scale);
			minecraft.resizeGui();
		});
		context.waitTicks(2);
	}

	/** Dernière image réelle, survol et infobulles compris. */
	private static void frame(ClientGameTestContext context, String name) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTicks(2);
		Shots.takeFromFrame(context, name);
	}

	private static void openGun(ClientGameTestContext context) {
		context.getInput().pressKey(InputConstants.KEY_B);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof PaintGunScreen, 40);
		context.waitTicks(2);
	}

	private static void gunAndScreen(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		context.getInput().resizeWindow(1280, 720);
		server.runCommand("gamemode creative @a");
		Vec3 origin = Vec3.atLowerCornerOf(WORLD_SCENE);
		look(context, world, server, origin, new View("pistolet", new Vec3(35.5, 2.0, 4.0), new Vec3(35.5, 2.5, 1.0)));
		PaintGunSettings settings = new PaintGunSettings(ORANGE, PaintFinish.CHROME, BLUE, false);
		server.runOnServer(s -> {
			ItemStack gun = new ItemStack(ModItems.PAINT_GUN);
			gun.set(ModDataComponents.PAINT_GUN, settings);
			player(s).setItemInHand(InteractionHand.MAIN_HAND, gun);
		});
		context.waitFor(minecraft -> minecraft.player.getMainHandItem().getItem() instanceof PaintGunItem, 40);
		context.waitTicks(20);
		// Clic droit tenu sur le mur bleu : le bloc visé prend l'orange chromé, par le vrai chemin (cible annoncée, serveur, paquet).
		context.getInput().holdMouse(InputConstants.MOUSE_BUTTON_RIGHT);
		context.waitTicks(12);
		frame(context, "paint_60_pistolet");
		context.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_RIGHT);
		context.waitTicks(4);
		int painted = context.computeOnClient(minecraft -> (int) scene().keySet().stream()
			.filter(pos -> ClientWorldPaint.get(WORLD_SCENE.offset(pos)) == settings.paint()).count());
		if (painted == 0) {
			fail("aucun bloc peint au pistolet");
		}
		// La scène est rendue telle quelle pour la réouverture du monde.
		Map<BlockPos, Integer> paints = new HashMap<>();
		scene().forEach((pos, cell) -> paints.put(pos, cell.paint()));
		paintWorld(server, WORLD_SCENE, paints);

		for (int scale : new int[] {3, 2}) {
			guiScale(context, scale);
			openGun(context);
			frame(context, "paint_61_ecran_echelle" + scale);
			context.getInput().pressKey(InputConstants.KEY_ESCAPE);
			context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		}
		// Échange des couleurs et fermeture : le serveur reçoit le réglage.
		guiScale(context, 3);
		openGun(context);
		context.getInput().pressKey(InputConstants.KEY_X);
		frame(context, "paint_62_ecran_echange");
		context.getInput().pressKey(InputConstants.KEY_B);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		context.waitTicks(5);
		PaintGunSettings got = server.computeOnServer(s -> PaintGunItem.settings(player(s).getMainHandItem()));
		if (!got.equals(new PaintGunSettings(BLUE, PaintFinish.CHROME, ORANGE, false))) {
			fail("réglage reçu à la fermeture : " + got);
		}
		// Gomme et une finition par vignette, survolées ; pistolet perdu : l'écran se ferme.
		openGun(context);
		clickText(context, "gui.spacecraft.paint.eraser");
		frame(context, "paint_63_ecran_gomme");
		server.runOnServer(s -> player(s).setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY));
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		guiScale(context, 0);
	}

	/** Vrai clic au milieu du bouton qui porte ce texte. */
	private static void clickText(ClientGameTestContext context, String key) {
		double[] at = context.computeOnClient(minecraft -> {
			String text = Component.translatable(key).getString();
			for (var child : minecraft.gui.screen().children()) {
				if (child instanceof AbstractWidget widget && widget.getMessage().getString().equals(text)) {
					double scale = minecraft.getWindow().getGuiScale();
					return new double[] {(widget.getX() + widget.getWidth() / 2.0) * scale, (widget.getY() + widget.getHeight() / 2.0) * scale};
				}
			}
			throw new AssertionError(TAG + " bouton « " + text + " » absent");
		});
		context.getInput().setCursorPos(at[0], at[1]);
		context.waitTicks(2);
		context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	/** Aperçu 3D d'un plan peint, dans l'écran d'essai. */
	private static void blueprintPreview(ClientGameTestContext context, TestServerContext server) {
		context.getInput().resizeWindow(1920, 1080);
		guiScale(context, 3);
		UUID id = server.computeOnServer(s -> {
			ShipBlockStorage storage = new ShipBlockStorage();
			Map<BlockPos, Cell> blocks = new HashMap<>();
			hull(blocks, 0, Paint.of(ORANGE, PaintFinish.HAZARD));
			for (int x = 1; x < 6; x++) {
				blocks.put(new BlockPos(x, 3, 0), new Cell(WINDOW, Paint.of(0x30C050, PaintFinish.STANDARD)));
			}
			blocks.forEach((pos, cell) -> storage.setBlockState(pos, cell.state()));
			blocks.forEach((pos, cell) -> storage.setPaint(pos, cell.paint()));
			BlueprintData data = BlueprintData.capture(UUID.randomUUID(), "Coque peinte", null, "", System.currentTimeMillis(), storage, state -> false);
			if (!(BlueprintLibrary.get(s).save(data) instanceof BlueprintLibrary.SaveResult.Saved)) {
				fail("plan peint non enregistré");
			}
			ItemStack stack = new ItemStack(ModItems.BLUEPRINT);
			stack.set(ModDataComponents.BLUEPRINT, new BlueprintRef(data.id(), data.name(), data.blockCount()));
			player(s).setItemInHand(InteractionHand.MAIN_HAND, stack);
			return data.id();
		});
		context.waitTicks(5);
		server.runCommand("execute as @p run spacecraft blueprint preview");
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ContainerScreen && PreviewMeshes.ready(id) != null, 100);
		context.waitTicks(5);
		frame(context, "paint_70_apercu_plan");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(2);
		server.runOnServer(s -> {
			BlueprintLibrary.get(s).delete(id);
			player(s).setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
		});
		server.runCommand("gamemode spectator @a");
		guiScale(context, 0);
		context.getInput().resizeWindow(854, 480);
	}
}
