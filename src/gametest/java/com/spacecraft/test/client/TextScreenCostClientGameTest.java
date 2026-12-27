package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.logic.screen.ClientScreens;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.logic.screen.TextScreenBlockEntity;
import com.spacecraft.network.payload.ScreenPagesPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.script.ScreenPage;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Coût des écrans côté client (SCREENS_DESIGN §4, « Budgets ») : 50 écrans 1×1 avec l'exemple du README (environ 4 500 glyphes, trois appels
 * de dessin au plus, moins d'une milliseconde par image), puis 60 écrans 3×2 pleins (plafond de 8 000 glyphes, les plus proches dessinés).
 * Aucune page n'est remise en page tant qu'elle ne change pas. Temps mesuré autour du code des écrans, et image entière avec et sans eux.
 */
public class TextScreenCostClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final int MEASURE_TICKS = 100;

	/** Temps des écrans par image, et image entière (médiane, ms). */
	private record Cost(double screens, double frame, long frames) {
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			fifty(context, world, server);
			sixtyLarge(context, world, server);
			wallBehindThePlayer(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private static void fifty(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos wall = new BlockPos(0, GROUND, 20);
		Vec3 middle = new Vec3(5.0, GROUND + 2.5, 20.75);
		look(server, middle.add(0.0, 0.0, -8.0), middle);
		context.waitTicks(20);
		List<BlockPos> screens = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			screens.add(wall.offset(i % 10, i / 10, 0));
		}
		place(server, wall, 10, 5, ModBlocks.SCREEN_1X1, screens, TextScreenClientGameTest.ores());
		context.waitFor(minecraft -> ClientScreens.drawnScreens() == 50, 200);
		int[] drawn = context.computeOnClient(minecraft -> new int[] {ClientScreens.drawnQuads(), ClientScreens.drawnTypes(), ClientScreens.layoutsMade()});
		MultiCellClientGameTest.shot(context, world, "ecran_cout_50");
		Cost with = measure(context, world, "50 écrans");
		check(context.computeOnClient(minecraft -> ClientScreens.layoutsMade()) == drawn[2], "page inchangée remise en page");
		server.runOnServer(s -> screens.forEach(pos -> ((TextScreenBlockEntity) s.overworld().getBlockEntity(pos)).setEnabled(false)));
		context.waitFor(minecraft -> ClientScreens.drawnScreens() == 0, 60);
		Cost without = measure(context, world, "50 écrans éteints");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ScreenTest] 50 écrans, exemple du README : %d glyphes, %d appels de dessin, %.3f ms par image "
			+ "pour les écrans (cible 1 ms), image %.3f ms contre %.3f éteints (%d images)", drawn[0], drawn[1], with.screens, with.frame, without.frame,
			with.frames));
		check(drawn[0] >= 2_500 && drawn[0] <= 5_500, "glyphes de 50 écrans : " + drawn[0]);
		check(drawn[1] <= 3, "appels de dessin : " + drawn[1]);
		check(with.screens <= 1.0, "dessin trop lent : " + with.screens + " ms par image (cible 1 ms)");
	}

	private static void sixtyLarge(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos wall = new BlockPos(100, GROUND, 40);
		int columns = 10;
		int rows = 6;
		Vec3 middle = Vec3.atLowerCornerOf(wall).add(columns * 1.5, rows, 0.75);
		look(server, middle.add(0.0, 0.0, -14.0), middle);
		context.waitTicks(20);
		List<BlockPos> screens = new ArrayList<>();
		for (int i = 0; i < columns * rows; i++) {
			screens.add(wall.offset(1 + 3 * (i % columns), 2 * (i / columns), 0));
		}
		ScreenPage full = new ScreenPage(Collections.nCopies(ScreenPage.MAX_ROWS, new ScreenPage.Text("Une ligne presque aussi large que l'écran", 1,
			ScreenPage.Color.WHITE)));
		place(server, wall, 3 * columns, 2 * rows, ModBlocks.SCREEN_3X2, screens, full);
		context.waitFor(minecraft -> screens.stream().allMatch(pos -> ClientScreens.page(ScreenPagesPayload.WORLD, pos) != null)
			&& ClientScreens.drawnScreens() > 0, 400);
		context.waitTicks(10);
		int[] drawn = context.computeOnClient(minecraft -> new int[] {ClientScreens.drawnQuads(), ClientScreens.drawnScreens()});
		MultiCellClientGameTest.shot(context, world, "ecran_cout_60_grands");
		Cost cost = measure(context, world, "60 grands écrans");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ScreenTest] 60 écrans 3×2 pleins : %d dessinés, %d glyphes sur %d, %.3f ms par image pour les écrans, "
			+ "image %.3f ms", drawn[1], drawn[0], ClientScreens.MAX_QUADS, cost.screens, cost.frame));
		check(drawn[0] <= ClientScreens.MAX_QUADS, "plafond de glyphes dépassé : " + drawn[0]);
		check(drawn[1] < 60 && drawn[0] > ClientScreens.MAX_QUADS - 1_000, "plafond mal rempli : " + drawn[1] + " écrans, " + drawn[0] + " glyphes");
		// Tout contre un coin du mur, ce sont les écrans de ce coin qui sont dessinés.
		Vec3 corner = Vec3.atLowerCornerOf(screens.getLast()).add(0.5, 1.0, 0.75);
		look(server, corner.add(0.0, 0.0, -3.0), corner);
		context.waitTicks(10);
		MultiCellClientGameTest.shot(context, world, "ecran_cout_60_coin");
		check(context.computeOnClient(minecraft -> ClientScreens.isDrawn(ScreenPagesPayload.WORLD, screens.getLast())
			&& !ClientScreens.isDrawn(ScreenPagesPayload.WORLD, screens.getFirst())), "les écrans dessinés ne sont pas les plus proches");
	}

	/**
	 * Le même mur dans le dos du joueur, qui remplit à lui seul le plafond : les écrans devant lui, plus loin, dans le monde et à bord,
	 * passent d'abord. Vu de face par la caméra (F5), ce mur reprend la place.
	 */
	private static void wallBehindThePlayer(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos front = new BlockPos(112, GROUND + 6, 16);
		BlockPos aboard = front.offset(6, 0, 0);
		server.runOnServer(s -> {
			for (BlockPos pos : List.of(front, aboard)) {
				for (int x = 0; x < 2; x++) {
					s.overworld().setBlock(pos.offset(x, 0, -1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
				}
				TextScreenClientGameTest.battery(s, pos.offset(1, 0, -2));
				TextScreenClientGameTest.screen(s, ModBlocks.SCREEN_1X1, pos, TextScreenClientGameTest.orientation(Direction.SOUTH, Direction.UP))
					.show(TextScreenClientGameTest.ores(), 1L, "");
			}
		});
		Vec3 eye = new Vec3(115.5, GROUND + 6.5, 31.0);
		look(server, eye, eye.add(0.0, 0.0, -10.0));
		context.waitFor(minecraft -> ClientScreens.page(ScreenPagesPayload.WORLD, aboard) != null, 200);
		int shipId = server.computeOnServer(s -> {
			ShipOperationResult result = ShipAssembler.assemble(s.overworld(), aboard.offset(0, 0, -1));
			check(result.success(), "assemblage refusé : " + result.message().getString());
			return result.ship().getId();
		});
		BlockPos local = server.computeOnServer(s -> BlockPos.containing(ShipManager.get(s.overworld()).byId(shipId).getTransform()
			.toLocal(Vec3.atCenterOf(aboard))));
		context.waitFor(minecraft -> ClientScreens.page(ScreenPagesPayload.WORLD, front) != null && ClientScreens.page(shipId, local) != null, 200);
		context.waitTicks(20);
		MultiCellClientGameTest.shot(context, world, "ecran_cout_mur_dans_le_dos");
		check(context.computeOnClient(minecraft -> ClientScreens.isDrawn(ScreenPagesPayload.WORLD, front)), "écran du monde devant le joueur : pas dessiné");
		check(context.computeOnClient(minecraft -> ClientScreens.isDrawn(shipId, local)), "écran d'un vaisseau devant le joueur : pas dessiné");
		int quads = context.computeOnClient(minecraft -> ClientScreens.drawnQuads());
		check(quads > ClientScreens.MAX_QUADS - 1_000 && quads <= ClientScreens.MAX_QUADS, "le reste du plafond va aux écrans proches : " + quads);
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
		context.waitTicks(5);
		check(context.computeOnClient(minecraft -> !ClientScreens.isDrawn(ScreenPagesPayload.WORLD, front) && !ClientScreens.isDrawn(shipId, local)
			&& ClientScreens.drawnQuads() > ClientScreens.MAX_QUADS - 1_000), "F5 : le mur est devant la caméra, il passe d'abord");
	}

	private static void place(TestServerContext server, BlockPos wall, int width, int height, Block block, List<BlockPos> screens, ScreenPage page) {
		server.runOnServer(s -> {
			for (int x = 0; x < width; x++) {
				for (int y = 0; y < height; y++) {
					s.overworld().setBlock(wall.offset(x, y, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
				}
			}
			s.overworld().setBlock(wall.offset(0, 0, 2), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			TextScreenClientGameTest.battery(s, wall.offset(1, 0, 2));
			for (BlockPos pos : screens) {
				TextScreenClientGameTest.screen(s, block, pos, ShapeOrientation.NORTH_UP).show(page, 1L, "");
			}
		});
	}

	private static Cost measure(ClientGameTestContext context, TestSingleplayerContext world, String scenario) {
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		long[] start = context.computeOnClient(minecraft -> {
			FrameProbe.install();
			FrameProbe.arm();
			return new long[] {ClientScreens.renderNanos(), ClientScreens.renderFrames()};
		});
		context.waitTicks(MEASURE_TICKS);
		return context.computeOnClient(minecraft -> {
			long frames = ClientScreens.renderFrames() - start[1];
			double screens = (ClientScreens.renderNanos() - start[0]) / 1.0e6 / Math.max(1L, frames);
			return new Cost(screens, FrameProbe.disarm("écrans : " + scenario).p50, frames);
		});
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
