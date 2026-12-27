package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.logic.screen.ClientScreens;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logic.TextScreenBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.logic.screen.TextScreenBlockEntity;
import com.spacecraft.network.payload.ScreenPagesPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.script.ScreenPage;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Écrans des programmes dans le jeu (SCREENS_DESIGN, captures {@code ecran_NN_*} dans build/run/clientGameTest/screenshots) : les trois
 * tailles au mur, au sol et au plafond, de près et de biais ; titres accentués à toutes les places, couleurs, barres à 0, 50 et 100 % ; éteints,
 * abîmés, bandeaux ; la même image dans le monde et à bord ; vaisseau tourné et sous-grille d'un rotor ; police refaite (F3+T, option).
 */
public class TextScreenClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final List<Block> SCREENS = List.of(ModBlocks.SCREEN_1X1, ModBlocks.SCREEN_2X1, ModBlocks.SCREEN_3X2);
	private static final int PIXEL_TOLERANCE = 12;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		Shots.steadyBlockLight = true;
		String language = context.computeOnClient(minecraft -> minecraft.options.languageCode);
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			language(context, "fr_fr");
			wall(context, world, server);
			mounted(context, world, server);
			notices(context, world, server);
			aboard(context, world, server);
			subGrid(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			Shots.steadyBlockLight = false;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
			language(context, language);
		}
	}

	// --- Aides --------------------------------------------------------------------------------------------------

	private static void language(ClientGameTestContext context, String code) {
		if (context.computeOnClient(minecraft -> minecraft.options.languageCode.equals(code))) {
			return;
		}
		context.runOnClient(minecraft -> {
			minecraft.getLanguageManager().setSelected(code);
			minecraft.options.languageCode = code;
		});
		reload(context);
	}

	private static void reload(ClientGameTestContext context) {
		AtomicReference<CompletableFuture<Void>> reload = new AtomicReference<>();
		context.runOnClient(minecraft -> reload.set(minecraft.reloadResourcePacks()));
		context.waitFor(minecraft -> reload.get().isDone() && minecraft.gui.overlay() == null, 1200);
		context.waitTicks(3);
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	static ShapeOrientation orientation(Direction front, Direction up) {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			if (orientation.north() == front && orientation.up() == up) {
				return orientation;
			}
		}
		throw new AssertionError("aucune orientation : avant " + front + ", haut " + up);
	}

	private static void set(MinecraftServer server, BlockPos pos, BlockState state) {
		server.overworld().setBlock(pos, state, Block.UPDATE_ALL);
	}

	private static void set(MinecraftServer server, BlockPos pos, Block block) {
		set(server, pos, block.defaultBlockState());
	}

	static void battery(MinecraftServer server, BlockPos pos) {
		set(server, pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = (BatteryBlockEntity) server.overworld().getBlockEntity(pos);
		battery.setStored(battery.capacity());
	}

	static TextScreenBlockEntity screen(MinecraftServer server, Block block, BlockPos main, ShapeOrientation orientation) {
		set(server, main, ((FootprintEntityBlock) block).mainState(orientation));
		return (TextScreenBlockEntity) server.overworld().getBlockEntity(main);
	}

	private static ScreenPage.Text text(String text, int size, ScreenPage.Color color) {
		return new ScreenPage.Text(text, size, color);
	}

	private static ScreenPage.Text text(String text) {
		return text(text, 1, ScreenPage.Color.WHITE);
	}

	/** Stock de minerais : les huit rangées d'un 1×1. */
	static ScreenPage ores() {
		return new ScreenPage(List.of(text("Minerais", 2, ScreenPage.Color.WHITE), text("Fer : 1248"), text("Cuivre : 312"), text("Or : 64"),
			text("Nickel : 580"), text("Cobalt : 97"), text("Silicium : 2210")));
	}

	/** Capitale accentuée en grand sur la première ligne, barres vide, à moitié et pleine, jambages. */
	private static ScreenPage energy() {
		return new ScreenPage(List.of(text("Énergie", 2, ScreenPage.Color.CYAN), new ScreenPage.Bar(0, 1, ScreenPage.Color.RED),
			new ScreenPage.Bar(500, 1, ScreenPage.Color.YELLOW), new ScreenPage.Bar(1_000, 1, ScreenPage.Color.GREEN), text("Réglages pj : 100 %"),
			text("Une ligne bien trop longue pour tenir sur cet écran")));
	}

	/** Les 18 rangées d'un 3×2 : trois tailles, toutes les couleurs. */
	private static ScreenPage full() {
		List<ScreenPage.Line> lines = new ArrayList<>();
		lines.add(text("Écluse Ênord", 3, ScreenPage.Color.WHITE));
		lines.add(text("Pont supérieur", 2, ScreenPage.Color.CYAN));
		lines.add(new ScreenPage.Bar(730, 2, ScreenPage.Color.GREEN));
		for (ScreenPage.Color color : ScreenPage.Color.values()) {
			lines.add(text("Couleur " + color.id() + " : àâçéèêëîïôùûü ÀÇÉÈ", 1, color));
		}
		lines.add(new ScreenPage.Bar(250, 1, ScreenPage.Color.ORANGE));
		lines.add(text("Dix-huitième et dernière rangée"));
		lines.add(text("€ ° ² ← → ✔ 漢字 Жук"));
		return new ScreenPage(lines);
	}

	private static final List<ScreenPage> PAGES = List.of(ores(), energy(), full());

	/** Page à plusieurs sections, sans une rangée de libre : trois titres accentués, chacun contre la ligne ou la barre du dessus. */
	private static ScreenPage sections(boolean large) {
		int title = large ? 3 : 2;
		List<ScreenPage.Line> lines = new ArrayList<>();
		lines.add(text("Énergie", title, ScreenPage.Color.CYAN));
		lines.add(new ScreenPage.Bar(800, 1, ScreenPage.Color.GREEN));
		if (large) {
			lines.add(text("Réacteur chargé à 80 %, équipage prêt"));
			lines.add(text("Prêts, jusqu'à la façade (ç, g, p, j)"));
		}
		lines.add(text("État", title, ScreenPage.Color.YELLOW));
		lines.add(text("Ça va, plongeur prêt"));
		if (large) {
			lines.add(text("Dernière alerte : aucune"));
			lines.add(new ScreenPage.Bar(300, 2, ScreenPage.Color.ORANGE));
		}
		lines.add(text("Réglages", title, ScreenPage.Color.WHITE));
		if (large) {
			lines.add(text("Écluses Àéré", 2, ScreenPage.Color.GRAY));
		}
		return new ScreenPage(lines);
	}

	/** Attend que ces écrans aient leur page et leur dalle allumée côté client. */
	private static void awaitPages(ClientGameTestContext context, int shipId, List<BlockPos> screens) {
		context.waitFor(minecraft -> screens.stream().allMatch(pos -> ClientScreens.page(shipId, pos) != null && lit(minecraft, shipId, pos)), 200);
		context.waitTicks(3);
	}

	private static BlockState state(Minecraft minecraft, int shipId, BlockPos pos) {
		if (shipId == ScreenPagesPayload.WORLD) {
			return minecraft.level.getBlockState(pos);
		}
		ShipEntity ship = ShipManager.get(minecraft.level).byId(shipId);
		return ship == null ? Blocks.AIR.defaultBlockState() : ship.getStorage().getBlockState(pos);
	}

	private static boolean lit(Minecraft minecraft, int shipId, BlockPos pos) {
		return TextScreenBlock.isLit(state(minecraft, shipId, pos));
	}

	private static Vec3 center(BlockPos main, double x, double y) {
		return Vec3.atLowerCornerOf(main).add(x, y, 0.75);
	}

	private static void drawn(ClientGameTestContext context, int atLeast, String what) {
		int count = context.computeOnClient(minecraft -> ClientScreens.drawnScreens());
		check(count >= atLeast, what + " : " + count + " écrans dessinés, " + atLeast + " attendus");
	}

	// --- Au mur : tailles, texte, éteint, abîmé, police -------------------------------------------------------------

	private static final BlockPos WALL = new BlockPos(0, GROUND, 20);
	private static final List<BlockPos> ON_WALL = List.of(WALL.offset(1, 1, 0), WALL.offset(3, 1, 0), WALL.offset(7, 1, 0));

	/** Mur face au nord : l'ouest est à droite de l'image. */
	private static void wall(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		look(server, new Vec3(5.0, GROUND + 2.0, 13.0), new Vec3(5.0, GROUND + 2.0, 20.0));
		context.waitTicks(20);
		server.runOnServer(s -> {
			for (int x = -1; x <= 10; x++) {
				for (int y = 0; y <= 3; y++) {
					set(s, WALL.offset(x, y, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
				}
			}
			battery(s, WALL.offset(5, 0, 2));
			for (int i = 0; i < 3; i++) {
				screen(s, SCREENS.get(i), ON_WALL.get(i), ShapeOrientation.NORTH_UP).show(PAGES.get(i), 1L, "Essai");
			}
		});
		awaitPages(context, ScreenPagesPayload.WORLD, ON_WALL);
		context.runOnClient(minecraft -> {
			for (int i = 0; i < 3; i++) {
				check(PAGES.get(i).equals(ClientScreens.page(ScreenPagesPayload.WORLD, ON_WALL.get(i))), "page reçue différente : écran " + i);
			}
		});
		Vec3 wall = new Vec3(4.75, GROUND + 1.8, 20.75);
		look(server, wall.add(0.0, 0.0, -5.2), wall);
		shot(context, world, "ecran_01_trois_tailles");
		drawn(context, 3, "au mur");
		Vec3[] centers = {center(ON_WALL.get(0), 0.5, 0.5), center(ON_WALL.get(1), 1.0, 0.5), center(ON_WALL.get(2), 0.5, 1.0)};
		double[] distances = {0.95, 1.35, 1.9};
		String[] names = {"ecran_02_1x1_face", "ecran_03_2x1_accent", "ecran_04_3x2_plein"};
		for (int i = 0; i < 3; i++) {
			look(server, centers[i].add(0.0, 0.0, -distances[i]), centers[i]);
			shot(context, world, names[i]);
		}
		lastRow(context, server);
		String[] sections = {"ecran_20_sections_1x1", "ecran_21_sections_2x1", "ecran_22_sections_3x2"};
		for (int i = 0; i < 3; i++) {
			ScreenPage page = sections(i == 2);
			int rows = page.lines().stream().mapToInt(ScreenPage.Line::size).sum();
			check(rows == ((TextScreenBlock) SCREENS.get(i)).size().rows(), "page à sections : " + rows + " rangées");
			show(context, server, i, page);
			look(server, centers[i].add(0.0, 0.0, -distances[i]), centers[i]);
			shot(context, world, sections[i]);
			show(context, server, i, PAGES.get(i));
		}
		look(server, centers[2].add(-3.4, 0.6, -1.1), centers[2]);
		shot(context, world, "ecran_05_de_biais");
		look(server, centers[2].add(0.0, 0.0, -18.0), centers[2]);
		shot(context, world, "ecran_06_a_18_blocs");
		drawn(context, 3, "à 18 blocs");

		// De dos, puis hors de portée : rien à dessiner.
		look(server, centers[2].add(0.0, 0.0, 8.0), centers[2]);
		context.waitTicks(3);
		check(context.computeOnClient(minecraft -> ClientScreens.drawnScreens()) == 0, "écrans dessinés vus de dos");
		look(server, centers[2].add(0.0, 0.0, -36.0), centers[2]);
		context.waitTicks(3);
		check(context.computeOnClient(minecraft -> ClientScreens.drawnScreens()) == 0, "écrans dessinés à 36 blocs");

		fontReload(context, world, server, wall);

		look(server, wall.add(0.0, 0.0, -5.2), wall);
		server.runOnServer(s -> ON_WALL.forEach(main -> stage(s, main, BuildStage.DAMAGED)));
		context.waitTicks(10);
		shot(context, world, "ecran_08_abimes");
		drawn(context, 3, "abîmés mais fonctionnels");
		server.runOnServer(s -> ON_WALL.forEach(main -> {
			stage(s, main, BuildStage.COMPLETE);
			((TextScreenBlockEntity) s.overworld().getBlockEntity(main)).setEnabled(false);
		}));
		context.waitFor(minecraft -> ON_WALL.stream().noneMatch(pos -> lit(minecraft, ScreenPagesPayload.WORLD, pos)), 60);
		context.waitTicks(3);
		shot(context, world, "ecran_09_eteints");
		check(context.computeOnClient(minecraft -> ClientScreens.drawnScreens()) == 0, "écrans dessinés éteints");
		check(context.computeOnClient(minecraft -> ClientScreens.receivedCount()) >= 3, "pages oubliées à l'extinction");
	}

	/** La dernière des 18 rangées d'un 3×2 plein est dessinée : sans elle, il y a autant de glyphes de moins. */
	private static void lastRow(ClientGameTestContext context, TestServerContext server) {
		List<ScreenPage.Line> lines = full().lines();
		ScreenPage shorter = new ScreenPage(lines.subList(0, lines.size() - 1));
		int whole = context.computeOnClient(minecraft -> ClientScreens.drawnQuads());
		show(context, server, 2, shorter);
		int without = context.computeOnClient(minecraft -> ClientScreens.drawnQuads());
		show(context, server, 2, full());
		long expected = ((ScreenPage.Text) lines.getLast()).text().codePoints().filter(c -> c != ' ').count();
		check(whole - without == expected, "dernière rangée d'un 3×2 : " + (whole - without) + " glyphes, " + expected + " attendus");
	}

	/** Page montrée par l'écran {@code index} du mur, reçue et choisie côté client. */
	private static void show(ClientGameTestContext context, TestServerContext server, int index, ScreenPage page) {
		BlockPos main = ON_WALL.get(index);
		server.runOnServer(s -> ((TextScreenBlockEntity) s.overworld().getBlockEntity(main)).show(page, 1L, "Essai"));
		context.waitFor(minecraft -> page.equals(ClientScreens.page(ScreenPagesPayload.WORLD, main)), 40);
		context.waitTicks(3);
	}

	private static void stage(MinecraftServer server, BlockPos main, BuildStage stage) {
		BlockState state = server.overworld().getBlockState(main);
		for (BlockPos cell : FootprintBlock.cells(state, main)) {
			server.overworld().setBlock(cell, server.overworld().getBlockState(cell).setValue(BuildStage.PROPERTY, stage),
				Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
		}
	}

	/** Rechargement des ressources, puis option de police Unicode mise et retirée : la même image, jamais un glyphe d'une texture fermée. */
	private static void fontReload(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Vec3 wall) {
		look(server, wall.add(0.0, 0.0, -5.2), wall);
		context.waitTicks(10);
		shot(context, world, "ecran_07a_police");
		Path before = Shots.take(context, "ecran_07b_avant");
		int layouts = context.computeOnClient(minecraft -> ClientScreens.layoutsMade());
		reload(context);
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Path after = Shots.take(context, "ecran_07c_apres_f3t");
		check(context.computeOnClient(minecraft -> ClientScreens.layoutsMade()) >= layouts + 3, "pages gardées après le rechargement de la police");
		same(before, after, "après F3+T", 0.1);
		context.runOnClient(minecraft -> minecraft.options.forceUnicodeFont().set(true));
		context.waitTicks(5);
		Path unicode = Shots.take(context, "ecran_07d_police_unicode");
		check(ShipMeshes.compare(before, unicode, PIXEL_TOLERANCE).percent() > 0.1, "option de police sans effet sur les écrans");
		context.runOnClient(minecraft -> minecraft.options.forceUnicodeFont().set(false));
		context.waitTicks(5);
		same(before, Shots.take(context, "ecran_07e_police_normale"), "après l'option de police", 0.1);
	}

	private static void same(Path first, Path second, String what, double percent) {
		ShipMeshes.Difference difference = ShipMeshes.compare(first, second, PIXEL_TOLERANCE);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ScreenTest] image %s : %.4f %% des pixels différents (écart max %d)", what,
			difference.percent(), difference.maxDelta()));
		check(difference.percent() <= percent, "image différente " + what + " : " + difference);
	}

	// --- Sol et plafond ---------------------------------------------------------------------------------------------

	private static void mounted(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos floor = new BlockPos(30, GROUND, 20);
		look(server, Vec3.atCenterOf(floor).add(3.0, 4.0, -5.0), Vec3.atCenterOf(floor).add(3.0, 0.0, 1.0));
		context.waitTicks(20);
		// Haut de la page vers le sud (sol) : lue par un joueur venu du nord ; au plafond, haut vers le nord, lue en levant la tête vers le sud.
		ShapeOrientation up = orientation(Direction.UP, Direction.SOUTH);
		ShapeOrientation down = orientation(Direction.DOWN, Direction.NORTH);
		List<BlockPos> onFloor = List.of(floor.offset(0, 1, 0), floor.offset(3, 1, 0), floor.offset(6, 1, 0));
		List<BlockPos> onCeiling = List.of(floor.offset(0, 5, 0), floor.offset(3, 5, 0), floor.offset(6, 5, 0));
		server.runOnServer(s -> {
			for (int x = -2; x <= 9; x++) {
				for (int z = -2; z <= 2; z++) {
					set(s, floor.offset(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK);
					set(s, floor.offset(x, 6, z), ModBlocks.LIGHT_ARMOR_BLOCK);
				}
			}
			battery(s, floor.offset(-2, 1, 2));
			battery(s, floor.offset(-2, 7, 2));
			for (int i = 0; i < 3; i++) {
				screen(s, SCREENS.get(i), onFloor.get(i), up).show(PAGES.get(i), 2L, "");
				screen(s, SCREENS.get(i), onCeiling.get(i), down).show(PAGES.get(i), 2L, "");
			}
		});
		awaitPages(context, ScreenPagesPayload.WORLD, onFloor);
		awaitPages(context, ScreenPagesPayload.WORLD, onCeiling);
		Vec3 low = Vec3.atLowerCornerOf(floor).add(3.6, 1.2, 0.8);
		look(server, low.add(0.0, 3.1, -2.9), low);
		shot(context, world, "ecran_10_au_sol");
		drawn(context, 3, "au sol");
		Vec3 high = Vec3.atLowerCornerOf(floor).add(3.6, 5.8, 0.3);
		look(server, high.add(0.0, -3.1, -2.9), high);
		shot(context, world, "ecran_11_au_plafond");
		drawn(context, 3, "au plafond");
	}

	// --- Bandeaux ---------------------------------------------------------------------------------------------------

	/** Deux vrais programmes : l'un arrêté, l'autre en erreur, sur les trois tailles. */
	private static void notices(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos wall = new BlockPos(60, GROUND, 20);
		look(server, Vec3.atCenterOf(wall).add(4.0, 2.0, -7.0), Vec3.atCenterOf(wall).add(4.0, 2.0, 0.0));
		context.waitTicks(20);
		String source = """
			for e in group("%s") do
			  size(e, 2)
			  write(e, "Énergie")
			  size(e, 1)
			  color(e, "green")
			  bar(e, 0.8)
			  color(e, "white")
			  for i = 1, 20 do write(e, "Ligne", i, ": 100 %%") end
			end
			if arg() == "faux" then echo(1 / 0) end
			""";
		List<BlockPos> stopped = List.of(wall.offset(1, 1, 0), wall.offset(3, 1, 0), wall.offset(7, 1, 0));
		List<BlockPos> wrong = List.of(wall.offset(1, 4, 0), wall.offset(3, 4, 0), wall.offset(7, 4, 0));
		BlockPos[] programs = {wall.offset(2, 1, 2), wall.offset(4, 1, 2)};
		server.runOnServer(s -> {
			for (int x = -1; x <= 10; x++) {
				for (int y = 0; y <= 6; y++) {
					set(s, wall.offset(x, y, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
				}
			}
			battery(s, wall.offset(6, 1, 2));
			for (int i = 0; i < 3; i++) {
				screen(s, SCREENS.get(i), stopped.get(i), ShapeOrientation.NORTH_UP).addGroup("A");
				screen(s, SCREENS.get(i), wrong.get(i), ShapeOrientation.NORTH_UP).addGroup("B");
			}
			for (int i = 0; i < 2; i++) {
				set(s, programs[i], ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH));
				check(program(s, programs[i]).setSource(String.format(Locale.ROOT, source, i == 0 ? "A" : "B")) == null, "programme refusé");
			}
		});
		run(context, server, programs, new String[] {"", ""});
		awaitPages(context, ScreenPagesPayload.WORLD, stopped);
		awaitPages(context, ScreenPagesPayload.WORLD, wrong);
		Vec3 middle = new Vec3(64.75, GROUND + 3.4, 20.75);
		look(server, middle.add(0.0, 0.0, -6.4), middle);
		shot(context, world, "ecran_12_programmes_en_marche");
		run(context, server, programs, new String[] {null, "faux"});
		server.runOnServer(s -> program(s, programs[0]).setEnabled(false));
		context.waitFor(minecraft -> stopped.stream().allMatch(pos -> ClientScreens.notice(ScreenPagesPayload.WORLD, pos) == ScreenNotice.STOPPED)
			&& wrong.stream().allMatch(pos -> ClientScreens.notice(ScreenPagesPayload.WORLD, pos) == ScreenNotice.ERROR), 200);
		context.waitTicks(3);
		shot(context, world, "ecran_13_bandeaux");
		drawn(context, 6, "avec bandeau");
		Vec3 small = center(stopped.get(0), 1.6, 0.5);
		look(server, small.add(0.0, 0.0, -1.9), small);
		shot(context, world, "ecran_14_bandeau_arrete");
		Vec3 large = center(wrong.get(2), 0.5, 1.0);
		look(server, large.add(0.0, 0.0, -1.9), large);
		shot(context, world, "ecran_15_bandeau_erreur");
	}

	private static ProgrammableBlockEntity program(MinecraftServer server, BlockPos pos) {
		return (ProgrammableBlockEntity) server.overworld().getBlockEntity(pos);
	}

	/** Lance les programmes avec ces arguments (null : pas celui-là), dès qu'ils sont alimentés. */
	private static void run(ClientGameTestContext context, TestServerContext server, BlockPos[] programs, String[] arguments) {
		for (int i = 0; i < programs.length; i++) {
			if (arguments[i] == null) {
				continue;
			}
			BlockPos pos = programs[i];
			String argument = arguments[i];
			boolean started = false;
			for (int tick = 0; tick < 100 && !started; tick++) {
				context.waitTick();
				started = server.computeOnServer(s -> program(s, pos).requestRun(argument));
			}
			check(started, "programme jamais lancé en " + pos(pos));
		}
	}

	// --- À bord ------------------------------------------------------------------------------------------------------

	/** Un mur de trois écrans : la même image dans le monde et assemblé sur place ; puis le vaisseau tourné de travers. */
	private static void aboard(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos base = new BlockPos(90, GROUND + 6, 20);
		Vec3 middle = Vec3.atLowerCornerOf(base).add(4.75, 1.8, 0.75);
		look(server, middle.add(0.0, 0.0, -5.2), middle);
		context.waitTicks(20);
		List<BlockPos> mains = List.of(base.offset(1, 1, 0), base.offset(3, 1, 0), base.offset(7, 1, 0));
		server.runOnServer(s -> {
			for (int x = -1; x <= 10; x++) {
				for (int y = 0; y <= 3; y++) {
					set(s, base.offset(x, y, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
				}
			}
			battery(s, base.offset(5, 0, 2));
			for (int i = 0; i < 3; i++) {
				screen(s, SCREENS.get(i), mains.get(i), ShapeOrientation.NORTH_UP).show(PAGES.get(i), 3L, "");
			}
		});
		awaitPages(context, ScreenPagesPayload.WORLD, mains);
		context.waitTicks(20);
		shot(context, world, "ecran_16a_monde");
		Path inWorld = Shots.take(context, "ecran_16b_monde");
		int shipId = server.computeOnServer(s -> {
			ShipOperationResult result = ShipAssembler.assemble(s.overworld(), base.offset(0, 0, 1));
			check(result.success(), "assemblage refusé : " + result.message().getString());
			return result.ship().getId();
		});
		List<BlockPos> local = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
			return mains.stream().map(pos -> BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(pos)))).toList();
		});
		awaitPages(context, shipId, local);
		context.waitTicks(20);
		Path onBoard = Shots.take(context, "ecran_16c_a_bord");
		drawn(context, 3, "à bord");
		// Le texte est au même endroit au pixel près ; l'ombrage du mur diffère un peu entre un chunk et un vaisseau.
		ShipMeshes.Difference difference = ShipMeshes.compare(inWorld, onBoard, 40);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ScreenTest] monde et bord : %.4f %% des pixels différents de plus de 40 (écart max %d)",
			difference.percent(), difference.maxDelta()));
		check(difference.percent() <= 0.5, "image différente à bord : " + difference);
		Quaterniond tilt = new Quaterniond().rotationXYZ(Math.toRadians(-20.0), Math.toRadians(28.0), Math.toRadians(24.0));
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
			ship.setPose(ship.getTransform().position(), tilt);
		});
		context.waitTicks(30);
		look(server, middle.add(0.8, 0.6, -6.2), middle);
		shot(context, world, "ecran_17_vaisseau_tourne");
		drawn(context, 3, "vaisseau tourné");
		Vec3 wide = server.computeOnServer(s -> ShipManager.get(s.overworld()).byId(shipId).getTransform().toWorld(Vec3.atLowerCornerOf(local.get(1))
			.add(1.0, 0.5, 0.75)));
		Vec3 away = server.computeOnServer(s -> ShipManager.get(s.overworld()).byId(shipId).getTransform().toWorldDir(new Vec3(0.0, 0.0, -1.0)));
		look(server, wide.add(away.scale(1.5)), wide);
		shot(context, world, "ecran_18_vaisseau_tourne_pres");
		server.runOnServer(s -> ShipManager.get(s.overworld()).byId(shipId).discard());
		context.waitFor(minecraft -> local.stream().allMatch(pos -> ClientScreens.page(shipId, pos) == null), 60);
	}

	/** Tête de rotor (sous-grille) qui porte sa batterie et les trois écrans, arrêtée de biais. */
	private static void subGrid(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos rotor = new BlockPos(120, GROUND, 20);
		Vec3 target = Vec3.atCenterOf(rotor).add(0.0, 2.6, 0.0);
		look(server, target.add(0.0, 0.8, -7.0), target);
		context.waitTicks(20);
		server.runOnServer(s -> ShipJointClientGameTest.worldBase(s.overworld(), rotor, ModBlocks.ROTOR, Direction.UP));
		int head = ShipJointClientGameTest.awaitHead(context, server, rotor);
		List<BlockPos> mains = List.of(new BlockPos(3, 2, -1), new BlockPos(1, 1, -1), new BlockPos(-2, 1, -1));
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(head);
			for (int x = -4; x <= 4; x++) {
				for (int y = 0; y <= 3; y++) {
					if (x != 0 || y != 0) {
						ship.setBlockState(new BlockPos(x, y, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					}
				}
			}
			BlockPos power = new BlockPos(1, 1, 1);
			ship.setBlockState(power, ModBlocks.BATTERY.defaultBlockState());
			BatteryBlockEntity battery = (BatteryBlockEntity) ship.blockEntityHost().get(power);
			battery.setStored(battery.capacity());
			for (int i = 0; i < 3; i++) {
				FootprintEntityBlock block = (FootprintEntityBlock) SCREENS.get(i);
				BlockState state = block.mainState(ShapeOrientation.NORTH_UP);
				ship.setBlockState(mains.get(i), state);
				block.secondaryCells(state, mains.get(i)).forEach(cell -> ship.setBlockState(cell.pos(), cell.state()));
				SEBlockEntity screen = ship.blockEntityHost().get(mains.get(i));
				check(screen instanceof TextScreenBlockEntity, "écran absent de la sous-grille : " + screen);
				((TextScreenBlockEntity) screen).show(PAGES.get(i), 4L, "");
			}
		});
		awaitPages(context, head, mains);
		shot(context, world, "ecran_19_sous_grille");
		drawn(context, 3, "sur une sous-grille");
		server.runOnServer(s -> s.overworld().getEntitiesOfClass(ShipEntity.class, new AABB(rotor).inflate(8.0)).forEach(ShipEntity::discard));
		context.waitTicks(3);
	}
}
