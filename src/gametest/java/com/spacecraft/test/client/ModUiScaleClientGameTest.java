package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import com.spacecraft.SpaceCraft;
import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.preview.PreviewCamera;
import com.spacecraft.blueprint.preview.PreviewLayout;
import com.spacecraft.client.ClientSettings;
import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.gps.GpsScreen;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.hud.SuitHudElement;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.LogicConfirmScreen;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.client.options.ModOptionsScreen;
import com.spacecraft.client.preview.BlueprintPreviewClient;
import com.spacecraft.client.preview.PreviewMeshes;
import com.spacecraft.client.preview.PreviewPanel;
import com.spacecraft.client.remote.RemoteControlListScreen;
import com.spacecraft.client.screen.MachineScreen;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.Footprints;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.SubtitleOverlay;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.components.toasts.ToastManager;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Échelle des interfaces du mod ({@link ModUiScale}), fenêtre de 1920 × 1080, échelle de Minecraft 3 ; captures {@code echelle_*} dans
 * build/run/clientGameTest/screenshots :
 * <ul>
 *   <li>« Comme Minecraft » : un écran du mod suit l'échelle du jeu ;</li>
 *   <li>choix 1 à 4 : clic et molette au terminal, clic et glisser d'objets à l'assembleur, puis échelle du jeu à la fermeture ;
 *       aperçu 3D d'un plan : glisser, molette, à une autre échelle que le jeu ;</li>
 *   <li>derrière un écran du mod, le HUD, les notifications, les sous-titres et F3 restent à l'échelle du jeu, la barre rapide au
 *       pixel près ;</li>
 *   <li>fenêtre redimensionnée ou échelle du jeu changée, écran du mod ouvert ; passage à un écran de Minecraft, à l'onglet GPS,
 *       d'un écran du mod à un autre ;</li>
 *   <li>terminal trop large (1920 × 1200, échelle 5) : ramené à 4, sans changer le choix ; police Unicode ;</li>
 *   <li>dessin ou ouverture d'écran qui échoue, écran ouvert pendant le dessin : l'échelle ne reste jamais bloquée ;</li>
 *   <li>HUD du mod à 1, 2 et 4 : son panneau garde sa distance au réticule de Minecraft ;</li>
 *   <li>choix écrits dans {@code config/spacecraft-client.properties} sans perdre les autres clés, valeurs invalides ;</li>
 *   <li>bouton du menu Options, page des réglages, au clic, dans la fenêtre la plus basse (240 px d'interface).</li>
 * </ul>
 * Les réglages sont toujours remis par défaut à la fin.
 */
public class ModUiScaleClientGameTest implements FabricClientGameTest {
	private static final String TAG = "[ModUiScaleTest]";
	private static final int FLOOR_Y = -60;
	private static final int LAMPS = 24;
	private static final BlockPos FIRST_LAMP = new BlockPos(-12, FLOOR_Y, -3);
	private static final BlockPos ASSEMBLER = new BlockPos(0, FLOOR_Y, 5);
	/** Échelle de Minecraft du scénario : ni la plus petite ni la plus grande de la fenêtre (4). */
	private static final int GAME = 3;
	/** Clé étrangère du fichier des réglages : elle doit survivre à chaque écriture. */
	private static final String OTHER_KEY = "essai.autre_cle";
	/** Cases d'inventaire du joueur dans le menu : les 27 premières, puis la barre. */
	private static final int INVENTORY_SLOTS = 36;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		int gameBefore = context.computeOnClient(minecraft -> minecraft.options.guiScale().get());
		boolean subtitlesBefore = context.computeOnClient(minecraft -> minecraft.options.showSubtitles().get());
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			ModHud.setHidden(false);
			ClientSettings.write(Map.of(OTHER_KEY, "gardée"));
			minecraft.options.showSubtitles().set(true);
		});
		choose(context, 0, 0);
		UiScaleProbe.recording = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			for (int i = 0; i < LAMPS; i++) {
				BlockPos lamp = FIRST_LAMP.offset(i, 0, 0);
				server.runCommand("setblock " + lamp.getX() + " " + lamp.getY() + " " + lamp.getZ() + " spacecraft:interior_light");
			}
			server.runOnServer(minecraftServer -> minecraftServer.overworld().setBlock(ASSEMBLER,
				Footprints.mainState(ModBlocks.ASSEMBLER, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE), Block.UPDATE_ALL));
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 180 20");
			language(context, "fr_fr");
			window(context, 1920, 1080);
			game(context, GAME);
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();

			try {
				followsMinecraft(context);
				everyScale(context, server);
				preview(context, server);
				aroundModScreen(context, server);
				resizing(context);
				otherScreens(context);
				tooLarge(context, server);
				neverStuck(context);
				hud(context, server);
				persistence(context);
				optionsMenu(context);
				SpaceCraft.LOGGER.info("{} toutes les étapes sont passées", TAG);
			} catch (AssertionError | RuntimeException e) {
				// Le banc se fige parfois à la fermeture du monde : le résultat est écrit avant.
				SpaceCraft.LOGGER.error("{} échec", TAG, e);
				throw e;
			}
		} finally {
			UiScaleProbe.recording = false;
			context.runOnClient(minecraft -> {
				ModUiScale.setScreens(0);
				ModUiScale.setHud(0);
				minecraft.options.forceUnicodeFont().set(false);
				minecraft.options.showSubtitles().set(subtitlesBefore);
				minecraft.debugEntries.setOverlayVisible(false);
				minecraft.options.guiScale().set(gameBefore);
				minecraft.resizeGui();
			});
			language(context, "en_us");
			context.getInput().resizeWindow(854, 480);
			context.waitTicks(2);
		}
	}

	// --- Comme Minecraft --------------------------------------------------------------------------------------------------

	private static void followsMinecraft(ClientGameTestContext context) {
		for (int scale = 1; scale <= 4; scale++) {
			game(context, scale);
			openTerminal(context);
			expectScale(context, scale, "terminal, « Comme Minecraft », jeu à " + scale);
			expectDrawn(context, Hud.class, scale, "HUD, « Comme Minecraft »");
			expectDrawn(context, SuitHudElement.class, scale, "HUD du mod, « Comme Minecraft »");
			close(context, scale, "terminal fermé, « Comme Minecraft »");
		}
		game(context, GAME);
	}

	// --- Souris à chaque échelle ----------------------------------------------------------------------------------------------

	private static void everyScale(ClientGameTestContext context, TestServerContext server) {
		for (int scale = 1; scale <= 4; scale++) {
			choose(context, scale, 0);
			expectScale(context, GAME, "aucun écran, mod à " + scale);

			// Terminal : la ligne visée par le clic, puis la molette au-dessus de la liste.
			int containerId = openTerminal(context);
			expectScale(context, scale, "terminal, mod à " + scale);
			for (int row : new int[] {0, 4}) {
				long id = context.computeOnClient(minecraft -> shownRow(minecraft, containerId, row));
				int[] center = context.computeOnClient(minecraft -> terminal(minecraft).rowCenter(id));
				click(context, center[0], center[1]);
				long[] selection = context.computeOnClient(minecraft -> terminal(minecraft).selection());
				expect(selection.length == 1 && selection[0] == id, "clic sur la ligne " + row + " du terminal, mod à " + scale);
			}
			long first = context.computeOnClient(minecraft -> shownRow(minecraft, containerId, 0));
			context.getInput().scroll(-1);
			context.waitTicks(2);
			expect(context.computeOnClient(minecraft -> terminal(minecraft).rowCenter(first) == null), "molette sur la liste du terminal, mod à " + scale);
			frame(context, "echelle_01_terminal_mod" + scale + "_jeu3");
			close(context, GAME, "terminal fermé, mod à " + scale);

			inventorySlots(context, server, scale);
		}
	}

	/** Assembleur : une pile de quatre pierres prise d'un clic, répartie d'un glisser sur quatre cases. */
	private static void inventorySlots(ClientGameTestContext context, TestServerContext server, int scale) {
		server.runOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			player.getInventory().clearContent();
			player.getInventory().setItem(9, new ItemStack(Items.COBBLESTONE, 4));
		});
		openAssembler(context, server);
		expectScale(context, scale, "assembleur, mod à " + scale);
		context.waitFor(minecraft -> minecraft.player.getInventory().getItem(9).is(Items.COBBLESTONE), 40);
		double[] source = slot(context, 9);
		cursor(context, source[0], source[1]);
		context.waitTicks(3);
		frame(context, "echelle_02_assembleur_infobulle_mod" + scale + "_jeu3");
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		expect(context.computeOnClient(minecraft -> minecraft.player.containerMenu.getCarried().getCount()) == 4, "pile prise d'un clic, mod à " + scale);

		// Glisser : de la case 18 à la case 21 de l'inventaire (deuxième rangée).
		double[] from = slot(context, 18);
		cursor(context, from[0], from[1]);
		context.waitTicks(2);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		// La première case ne compte que si la souris y bouge bouton enfoncé (AbstractContainerScreen#mouseDragged).
		for (int index = 18; index <= 21; index++) {
			double[] over = slot(context, index);
			cursor(context, over[0] + 3.0, over[1]);
			context.waitTicks(2);
		}
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(4);
		String spread = server.computeOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			StringBuilder counts = new StringBuilder();
			for (int index = 18; index <= 21; index++) {
				counts.append(player.getInventory().getItem(index).getCount());
			}
			return counts + ", porté " + player.containerMenu.getCarried().getCount();
		});
		expect(spread.equals("1111, porté 0"), "glisser d'objets sur quatre cases, mod à " + scale + " : " + spread);
		close(context, GAME, "assembleur fermé, mod à " + scale);
	}

	// --- Aperçu 3D --------------------------------------------------------------------------------------------------------------

	/** Aperçu 3D d'un plan à droite d'un écran du mod à l'échelle 2, jeu à 3 : la vue tourne et zoome sous la souris. */
	private static void preview(ClientGameTestContext context, TestServerContext server) {
		choose(context, 2, 0);
		UUID plan = server.computeOnServer(minecraftServer -> {
			BlueprintData data = BlueprintData.capture(UUID.randomUUID(), "Navette d'essai", null, "", System.currentTimeMillis(), hull(), state -> false);
			if (!(BlueprintLibrary.get(minecraftServer).save(data) instanceof BlueprintLibrary.SaveResult.Saved)) {
				throw new AssertionError("plan d'essai non enregistré");
			}
			ItemStack stack = new ItemStack(ModItems.BLUEPRINT);
			stack.set(ModDataComponents.BLUEPRINT, new BlueprintRef(data.id(), "Navette d'essai", data.blockCount()));
			player(minecraftServer).getInventory().clearContent();
			player(minecraftServer).getInventory().setItem(9, stack);
			return data.id();
		});
		try {
			openAssembler(context, server);
			server.runOnServer(minecraftServer -> {
				ServerPlayer player = player(minecraftServer);
				int index = menuSlot(player.containerMenu.slots, 9);
				BlueprintMarketApi.Preview answer = BlueprintMarketApi.showPreview(player, index);
				if (answer != BlueprintMarketApi.Preview.SHOWN) {
					throw new AssertionError("aperçu refusé : " + answer);
				}
			});
			context.waitFor(minecraft -> BlueprintPreviewClient.plan(plan) != null && PreviewMeshes.ready(plan) != null && layout(minecraft) != null, 200);
			expectScale(context, 2, "assembleur avec aperçu 3D");
			double[] center = context.computeOnClient(minecraft -> {
				PreviewLayout layout = layout(minecraft);
				return new double[] {layout.viewX() + layout.viewSize() / 2.0, layout.viewY() + layout.viewSize() / 2.0};
			});
			cursor(context, center[0], center[1]);
			context.waitTicks(2);
			context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
			context.waitTicks(2);
			float before = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().yaw());
			// 60 pixels d'interface à l'échelle 2.
			context.getInput().moveCursor(120, 0);
			context.waitTicks(2);
			float turned = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().yaw()) - before;
			context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
			context.waitTicks(2);
			float wrapped = ((turned % 360.0F) + 540.0F) % 360.0F - 180.0F;
			expect(Math.abs(wrapped - 60 * PreviewCamera.DRAG_DEGREES_PER_PIXEL) <= 1.0F, "aperçu 3D tourné de " + wrapped + "° par 60 pixels d'interface");
			float zoom = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().zoom());
			context.getInput().scroll(1);
			context.waitTicks(2);
			float zoomed = context.computeOnClient(minecraft -> BlueprintPreviewClient.camera().zoom());
			expect(Math.abs(zoomed - zoom * PreviewCamera.ZOOM_STEP) <= 1.0e-3F, "molette sur l'aperçu 3D : zoom " + zoom + " → " + zoomed);
			frame(context, "echelle_03_apercu3d_mod2_jeu3");
			close(context, GAME, "assembleur avec aperçu fermé");
		} finally {
			server.runOnServer(minecraftServer -> {
				BlueprintLibrary.get(minecraftServer).delete(plan);
				player(minecraftServer).getInventory().clearContent();
			});
		}
	}

	private static ShipBlockStorage hull() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 7; x++) {
			for (int z = 0; z < 3; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				if (x > 1 && x < 6 && z == 1) {
					storage.setBlockState(new BlockPos(x, 1, z), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		return storage;
	}

	// --- Minecraft derrière un écran du mod ----------------------------------------------------------------------------------------

	private static void aroundModScreen(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		// Pile et outil usé : icône, quantité et barre d'usure comptent dans la comparaison. Le bloc en relief de la dernière case est à voir
		// sur la capture : Minecraft redessine ces icônes à l'échelle de l'écran ouvert, leurs pixels changent (limite connue).
		server.runOnServer(minecraftServer -> {
			ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
			worn.setDamageValue(worn.getMaxDamage() / 2);
			player(minecraftServer).getInventory().setItem(3, new ItemStack(Items.IRON_INGOT, 42));
			player(minecraftServer).getInventory().setItem(5, worn);
			player(minecraftServer).getInventory().setItem(8, new ItemStack(ModBlocks.ASSEMBLER));
		});
		context.waitTicks(5);
		// Témoin : barre rapide derrière le terminal à l'échelle du jeu.
		choose(context, 0, 0);
		openTerminal(context);
		int[] expected = hotbar(context, "echelle_04a_hud_derriere_mod3_jeu3");
		close(context, GAME, "terminal témoin fermé");
		int[][] seen = new int[5][];
		for (int scale : new int[] {1, 2, 4}) {
			choose(context, scale, 0);
			openTerminal(context);
			for (Class<?> element : List.of(Hud.class, ToastManager.class, SubtitleOverlay.class, DebugScreenOverlay.class, SuitHudElement.class)) {
				expectDrawn(context, element, GAME, element.getSimpleName() + " derrière un écran à " + scale);
			}
			seen[scale] = hotbar(context, "echelle_04b_hud_derriere_mod" + scale + "_jeu3");
			close(context, GAME, "terminal fermé");
		}
		for (int scale : new int[] {1, 2, 4}) {
			int different = 0;
			for (int i = 0; i < expected.length; i++) {
				boolean lastSlot = i % (182 * GAME) >= 162 * GAME;
				if (!lastSlot && distance(expected[i], seen[scale][i]) > 24) {
					different++;
				}
			}
			SpaceCraft.LOGGER.info("{} barre rapide derrière un écran à {} : {} pixels différents sur {}", TAG, scale, different, expected.length);
			expect(different <= expected.length / 200, "barre rapide déplacée derrière un écran à " + scale + " : " + different + " pixels sur " + expected.length);
		}
		// F3 ouvert, à l'œil.
		choose(context, 2, 0);
		context.runOnClient(minecraft -> minecraft.debugEntries.setOverlayVisible(true));
		openTerminal(context);
		frame(context, "echelle_05_f3_mod2_jeu3");
		context.runOnClient(minecraft -> minecraft.debugEntries.setOverlayVisible(false));
		close(context, GAME, "terminal et F3 fermés");
		server.runOnServer(minecraftServer -> player(minecraftServer).getInventory().clearContent());
	}

	/** Pixels de la barre rapide (182 × 22 pixels d'interface, centrée en bas) dans la capture {@code name}. */
	private static int[] hotbar(ClientGameTestContext context, String name) {
		cursor(context, 2, 2);
		Path file = frame(context, name);
		try (InputStream stream = Files.newInputStream(file); NativeImage image = NativeImage.read(stream)) {
			int width = 182 * GAME;
			int height = 22 * GAME;
			int x0 = (image.getWidth() - width) / 2;
			int y0 = image.getHeight() - height;
			int[] pixels = new int[width * height];
			for (int y = 0; y < height; y++) {
				for (int x = 0; x < width; x++) {
					pixels[y * width + x] = image.getPixel(x0 + x, y0 + y);
				}
			}
			return pixels;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static int distance(int a, int b) {
		int worst = 0;
		for (int shift = 0; shift <= 16; shift += 8) {
			worst = Math.max(worst, Math.abs((a >> shift & 0xFF) - (b >> shift & 0xFF)));
		}
		return worst;
	}

	// --- Fenêtre et échelle du jeu changées, écran ouvert -----------------------------------------------------------------------------

	private static void resizing(ClientGameTestContext context) {
		choose(context, 2, 0);
		openTerminal(context);
		window(context, 1600, 960);
		expectScale(context, 2, "terminal ouvert, fenêtre de 1600 × 960");
		game(context, 4);
		expectScale(context, 2, "terminal ouvert, jeu passé à 4");
		expectDrawn(context, Hud.class, 4, "HUD, jeu passé à 4 derrière le terminal");
		close(context, 4, "terminal fermé, jeu à 4");
		game(context, GAME);
		window(context, 1920, 1080);

		// Choix plus grand que la fenêtre : borné tant qu'elle est petite, puis de nouveau appliqué.
		choose(context, 3, 0);
		game(context, 1);
		openTerminal(context);
		expectScale(context, 3, "mod à 3 en 1920 × 1080");
		window(context, 854, 480);
		expectScale(context, 2, "mod à 3 en 854 × 480");
		expect(context.computeOnClient(minecraft -> ModUiScale.screens()) == 3, "choix gardé dans une petite fenêtre");
		window(context, 1920, 1080);
		expectScale(context, 3, "mod à 3, fenêtre agrandie");
		close(context, 1, "terminal fermé, jeu à 1");
		// Fenêtre redimensionnée sans écran : le jeu seul.
		window(context, 1280, 720);
		expectScale(context, 1, "aucun écran, 1280 × 720");
		window(context, 1920, 1080);
		game(context, GAME);
	}

	// --- D'un écran à l'autre -----------------------------------------------------------------------------------------------------

	private static void otherScreens(ClientGameTestContext context) {
		choose(context, 2, 0);
		openTerminal(context);
		show(context, minecraft -> new RemoteControlListScreen());
		expectScale(context, 2, "d'un écran du mod à un autre");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.waitTicks(2);
		expectScale(context, GAME, "de l'écran du mod à l'inventaire");
		show(context, minecraft -> new GpsScreen());
		expectScale(context, GAME, "onglet GPS");
		show(context, minecraft -> new LogicConfirmScreen(yes -> { }, Component.literal("Titre"), Component.literal("Message")));
		expectScale(context, 2, "confirmation du mod");
		show(context, minecraft -> new PauseScreen(true));
		expectScale(context, GAME, "menu pause");
		close(context, GAME, "retour au jeu");
	}

	// --- Panneau trop grand ---------------------------------------------------------------------------------------------------------

	private static void tooLarge(ClientGameTestContext context, TestServerContext server) {
		window(context, 1920, 1200);
		game(context, 0);
		choose(context, 0, 0);
		expectScale(context, 5, "1920 × 1200, échelle automatique");
		openTerminal(context);
		expectScale(context, 4, "terminal sans réglage en 1920 × 1200");
		expectInside(context, "terminal sans réglage en 1920 × 1200");
		frame(context, "echelle_06_terminal_1920x1200_auto");
		close(context, 5, "terminal fermé en 1920 × 1200");

		game(context, 2);
		choose(context, 5, 0);
		openTerminal(context);
		expectScale(context, 4, "terminal, mod à 5");
		expectInside(context, "terminal, mod à 5");
		expect(context.computeOnClient(minecraft -> ModUiScale.screens()) == 5 && "5".equals(settings().getProperty(ModUiScale.KEY_SCREENS)),
			"choix 5 gardé malgré le terminal réduit");
		close(context, 2, "terminal réduit fermé");
		openAssembler(context, server);
		expectScale(context, 5, "assembleur, mod à 5 : il tient");
		expectInside(context, "assembleur, mod à 5");
		close(context, 2, "assembleur fermé");

		// Police Unicode : échelles paires (le jeu passe de 5 à 6, le terminal tient à 4).
		choose(context, 0, 0);
		game(context, 0);
		context.runOnClient(minecraft -> minecraft.options.forceUnicodeFont().set(true));
		context.waitTicks(5);
		expectScale(context, 6, "police Unicode");
		openTerminal(context);
		expectScale(context, 4, "terminal, police Unicode");
		expectInside(context, "terminal, police Unicode");
		close(context, 6, "terminal fermé, police Unicode");
		context.runOnClient(minecraft -> minecraft.options.forceUnicodeFont().set(false));
		context.waitTicks(5);
		game(context, GAME);
		window(context, 1920, 1080);
	}

	// --- Jamais bloquée ----------------------------------------------------------------------------------------------------------------

	private static void neverStuck(ClientGameTestContext context) {
		choose(context, 2, 1);
		context.runOnClient(minecraft -> {
			Window window = minecraft.getWindow();
			GuiGraphicsExtractor graphics = new GuiGraphicsExtractor(minecraft, new GuiRenderState(), 0, 0);
			int[] inside = new int[2];
			// Élément du HUD qui échoue.
			try {
				ModUiScale.atHudScale(graphics, () -> {
					inside[0] = window.getGuiScale();
					throw new IllegalStateException("échec voulu");
				});
				throw new AssertionError("l'échec du dessin a été avalé");
			} catch (IllegalStateException e) {
				expect(inside[0] == 1 && window.getGuiScale() == GAME && graphics.pose().m00() == 1.0F, "échelle après un dessin qui échoue : "
					+ window.getGuiScale() + ", dessin " + graphics.pose().m00());
			}
			// Écran du mod ouvert pendant le dessin du HUD : c'est son échelle qui reste.
			ModUiScale.atHudScale(graphics, () -> minecraft.gui.setScreen(new ModOptionsScreen(null, minecraft.options)));
			expect(window.getGuiScale() == 2, "écran ouvert pendant le dessin du HUD : " + window.getGuiScale());
			// Refermé pendant le dessin d'un élément de Minecraft : c'est celle du jeu.
			ModUiScale.atMinecraftScale(graphics, () -> {
				inside[1] = window.getGuiScale();
				minecraft.gui.setScreen(null);
			});
			expect(inside[1] == GAME && window.getGuiScale() == GAME, "écran fermé pendant le dessin : " + inside[1] + ", " + window.getGuiScale());
			// Échelle du jeu changée pendant le dessin.
			ModUiScale.atHudScale(graphics, () -> minecraft.options.guiScale().set(2));
			expect(window.getGuiScale() == 2, "échelle du jeu changée pendant le dessin : " + window.getGuiScale());
			minecraft.options.guiScale().set(GAME);
			// Écran du mod dont l'ouverture échoue (message absent) : le prochain changement d'écran remet tout d'aplomb.
			boolean failed = false;
			try {
				minecraft.gui.setScreen(new LogicConfirmScreen(yes -> { }, Component.literal("Titre"), null));
			} catch (RuntimeException e) {
				failed = true;
			}
			expect(failed && window.getGuiScale() == 2, "écran qui échoue à l'ouverture : échec " + failed + ", échelle " + window.getGuiScale());
			minecraft.gui.setScreen(null);
			expect(window.getGuiScale() == GAME, "après l'écran en échec : " + window.getGuiScale());
		});
		context.waitTicks(2);
		expectScale(context, GAME, "retour au jeu après les échecs");
	}

	// --- HUD du mod ----------------------------------------------------------------------------------------------------------------------

	private static void hud(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(minecraftServer -> player(minecraftServer).getInventory().setItem(0, new ItemStack(ModItems.WELDER)));
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
		context.getInput().lookAt(FIRST_LAMP.offset(12, 0, 0));
		context.waitTicks(60);
		for (int scale : new int[] {0, 1, 2, 4}) {
			choose(context, 0, scale);
			int drawn = scale == 0 ? GAME : scale;
			expectScale(context, GAME, "aucun écran, HUD du mod à " + scale);
			expectDrawn(context, SuitHudElement.class, drawn, "HUD du mod à " + scale);
			expectDrawn(context, Hud.class, GAME, "HUD de Minecraft, HUD du mod à " + scale);
			Path file = frame(context, "echelle_07_hud" + scale + "_jeu3");
			// Panneau de construction : 14 pixels du jeu à droite du réticule, quelle que soit son échelle.
			int left = panelLeft(file);
			SpaceCraft.LOGGER.info("{} HUD du mod à {} : panneau de construction à {} pixels du réticule", TAG, scale, left);
			expect(Math.abs(left - 14 * GAME) <= 4, "panneau de construction, HUD à " + scale + " : à " + left + " pixels du centre (attendu " + 14 * GAME + ")");
		}
		longNames(context, server);
		// HUD du mod derrière un de ses écrans, trois échelles à la fois.
		choose(context, 2, 4);
		server.runCommand("gamemode creative @a");
		openTerminal(context);
		expectScale(context, 2, "terminal, HUD du mod à 4");
		expectDrawn(context, SuitHudElement.class, 4, "HUD du mod à 4 derrière un écran à 2");
		expectDrawn(context, Hud.class, GAME, "HUD de Minecraft derrière un écran à 2");
		frame(context, "echelle_08_mod2_hud4_jeu3");
		close(context, GAME, "terminal fermé, HUD du mod à 4");
		server.runOnServer(minecraftServer -> player(minecraftServer).getInventory().clearContent());
		choose(context, 0, 0);
	}

	/** Le plus long nom de bloc dans les deux panneaux de construction, à voir : entier, sur une ligne ou deux selon la place. */
	private static void longNames(ClientGameTestContext context, TestServerContext server) {
		Block longest = ModBlocks.armorShape(ArmorMaterial.HEAVY, ArmorShape.INV_CORNER_2X1_TIP);
		BlockPos lamp = FIRST_LAMP.offset(12, 0, 0);
		server.runOnServer(minecraftServer -> {
			ItemStack tool = new ItemStack(ModItems.CONSTRUCTION_TOOL);
			tool.set(ModDataComponents.CONSTRUCTION_SELECTION,
				new ConstructionSelection(BuiltInRegistries.BLOCK.getKey(longest), Optional.empty(), Optional.empty()));
			player(minecraftServer).getInventory().setItem(1, tool);
			minecraftServer.overworld().setBlock(lamp, longest.defaultBlockState(), Block.UPDATE_ALL);
		});
		for (int scale : new int[] {3, 4}) {
			choose(context, 0, scale);
			for (int slot = 0; slot <= 1; slot++) {
				int selected = slot;
				context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(selected));
				context.waitTicks(10);
				frame(context, "echelle_07b_nom_long_" + (slot == 0 ? "soudeuse" : "outil") + "_hud" + scale);
			}
		}
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
		server.runCommand("setblock " + lamp.getX() + " " + lamp.getY() + " " + lamp.getZ() + " spacecraft:interior_light");
	}

	/** Distance, en pixels de l'écran, du centre au bord gauche du panneau de construction (sa bordure grise opaque). */
	private static int panelLeft(Path file) {
		try (InputStream stream = Files.newInputStream(file); NativeImage image = NativeImage.read(stream)) {
			int cx = image.getWidth() / 2;
			int y = image.getHeight() / 2;
			for (int x = cx; x < image.getWidth(); x++) {
				if ((image.getPixel(x, y) & 0xFFFFFF) == 0x59616B) {
					return x - cx;
				}
			}
			throw new AssertionError("panneau de construction absent de " + file.getFileName());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	// --- Fichier des réglages ---------------------------------------------------------------------------------------------------------------

	private static void persistence(ClientGameTestContext context) {
		choose(context, 2, 4);
		Properties saved = settings();
		expect("2".equals(saved.getProperty(ModUiScale.KEY_SCREENS)) && "4".equals(saved.getProperty(ModUiScale.KEY_HUD)), "choix enregistrés : " + saved);
		expect("gardée".equals(saved.getProperty(OTHER_KEY)) && saved.getProperty("hudHidden") != null, "autres clés gardées : " + saved);
		// Relu comme au lancement : le fichier fait foi.
		reload(context, "1", "3", 1, 3);
		reload(context, "2", "4", 2, 4);
		for (String invalid : new String[] {"abc", "-3", "2.5", ""}) {
			reload(context, invalid, invalid, 0, 0);
		}
		context.runOnClient(minecraft -> {
			Path file = ClientSettings.file();
			try {
				Files.write(file, Files.readAllLines(file).stream().filter(line -> !line.startsWith("ui.")).toList());
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			ModUiScale.reload();
			expect(ModUiScale.screens() == 0 && ModUiScale.hud() == 0, "clés absentes : " + ModUiScale.screens() + ", " + ModUiScale.hud());
		});
		choose(context, 0, 0);
	}

	private static void reload(ClientGameTestContext context, String screens, String hud, int expectedScreens, int expectedHud) {
		context.runOnClient(minecraft -> {
			ClientSettings.write(Map.of(ModUiScale.KEY_SCREENS, screens, ModUiScale.KEY_HUD, hud));
			ModUiScale.reload();
			expect(ModUiScale.screens() == expectedScreens && ModUiScale.hud() == expectedHud,
				"« " + screens + " » et « " + hud + " » relus : " + ModUiScale.screens() + ", " + ModUiScale.hud());
		});
	}

	private static Properties settings() {
		return ClientSettings.read();
	}

	// --- Menu Options ---------------------------------------------------------------------------------------------------------------------------

	private static void optionsMenu(ClientGameTestContext context) {
		// La fenêtre la plus basse que Minecraft permet : 240 pixels d'interface.
		window(context, 854, 480);
		game(context, 2);
		show(context, minecraft -> new PauseScreen(true));
		show(context, minecraft -> new OptionsScreen(minecraft.gui.screen(), minecraft.options, true));
		expectScale(context, 2, "menu Options");
		String overlap = context.computeOnClient(ModUiScaleClientGameTest::overlaps);
		expect(overlap.isEmpty(), "menu Options en 427 × 240 : " + overlap);
		frame(context, "echelle_09_options_854x480");
		// Police Unicode en 1280 × 720 : échelle paire, 180 pixels d'interface de haut. Minecraft y serre déjà sa page ; le bouton du mod ne
		// doit pas la remonter : « Graphismes... » et « Contrôles... », où l'on règle la taille et les touches, restent cliquables.
		context.runOnClient(minecraft -> minecraft.options.forceUnicodeFont().set(true));
		window(context, 1280, 720);
		game(context, 0);
		context.waitTicks(5);
		expectScale(context, 4, "menu Options, police Unicode en 1280 × 720");
		for (String key : new String[] {"options.video", "options.controls", "options.spacecraft.button", "gui.done"}) {
			expectClickable(context, key);
		}
		frame(context, "echelle_09b_options_unicode_1280x720");
		context.runOnClient(minecraft -> minecraft.options.forceUnicodeFont().set(false));
		window(context, 1920, 1080);
		game(context, GAME);
		context.waitTicks(5);
		frame(context, "echelle_10_options_1920x1080");

		clickWidget(context, "options.spacecraft.button");
		context.waitForScreen(ModOptionsScreen.class);
		expectScale(context, GAME, "page des réglages, « Comme Minecraft »");
		// Un clic : de « Comme Minecraft » à 1, la page change d'échelle aussitôt ; un second clic, au nouvel endroit du bouton : 2.
		clickWidget(context, "options.spacecraft.screen_scale");
		expectScale(context, 1, "page des réglages, mod à 1");
		clickWidget(context, "options.spacecraft.screen_scale");
		expectScale(context, 2, "page des réglages, mod à 2");
		clickWidget(context, "options.spacecraft.hud_scale");
		expectScale(context, 2, "page des réglages, HUD à 1");
		expect("2".equals(settings().getProperty(ModUiScale.KEY_SCREENS)) && "1".equals(settings().getProperty(ModUiScale.KEY_HUD)),
			"choix faits au clic enregistrés : " + settings());
		hoverWidget(context, "options.spacecraft.screen_scale");
		context.waitTicks(20);
		frame(context, "echelle_11_reglages_mod2");
		clickWidget(context, "gui.done");
		context.waitForScreen(OptionsScreen.class);
		expectScale(context, GAME, "retour au menu Options");
		expect(context.computeOnClient(ModUiScaleClientGameTest::overlaps).isEmpty(), "menu Options au retour");

		// Choix plus grand que la fenêtre : la page l'affiche sans le changer.
		choose(context, 9, 0);
		clickWidget(context, "options.spacecraft.button");
		context.waitForScreen(ModOptionsScreen.class);
		expectScale(context, 4, "page des réglages, choix 9");
		clickWidget(context, "gui.done");
		context.waitForScreen(OptionsScreen.class);
		expect(context.computeOnClient(minecraft -> ModUiScale.screens()) == 9 && "9".equals(settings().getProperty(ModUiScale.KEY_SCREENS)),
			"choix 9 gardé après un passage par la page");
		choose(context, 0, 0);
		clickWidget(context, "options.spacecraft.button");
		context.waitForScreen(ModOptionsScreen.class);
		hoverWidget(context, "options.spacecraft.hud_scale");
		context.waitTicks(20);
		frame(context, "echelle_12_reglages_defaut");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(2);
		expectScale(context, GAME, "menus fermés");
	}

	/** Le clic au centre de ce bouton est bien pour lui, pas pour un autre posé au même endroit. */
	private static void expectClickable(ClientGameTestContext context, String key) {
		context.runOnClient(minecraft -> {
			Screen screen = minecraft.gui.screen();
			String label = Language.getInstance().getOrDefault(key);
			AbstractWidget wanted = widgets(screen).stream().filter(widget -> widget.getMessage().getString().startsWith(label)).findFirst()
				.orElseThrow(() -> new AssertionError("bouton absent : « " + label + " »"));
			GuiEventListener hit = screen.getChildAt(wanted.getX() + wanted.getWidth() / 2.0, wanted.getY() + wanted.getHeight() / 2.0).orElse(null);
			expect(hit == wanted, "« " + label + " » couvert par « " + (hit instanceof AbstractWidget other ? other.getMessage().getString() : hit) + " »");
		});
	}

	/** Boutons du menu qui sortent de l'écran ou se chevauchent ; vide si tout va bien. */
	private static String overlaps(Minecraft minecraft) {
		Screen screen = minecraft.gui.screen();
		List<AbstractWidget> widgets = widgets(screen);
		StringBuilder found = new StringBuilder();
		for (int i = 0; i < widgets.size(); i++) {
			AbstractWidget a = widgets.get(i);
			if (a.getX() < 0 || a.getY() < 0 || a.getRight() > screen.width || a.getBottom() > screen.height) {
				found.append(a.getMessage().getString()).append(" sort de l'écran ; ");
			}
			for (int j = i + 1; j < widgets.size(); j++) {
				AbstractWidget b = widgets.get(j);
				if (a.getX() < b.getRight() && b.getX() < a.getRight() && a.getY() < b.getBottom() && b.getY() < a.getBottom()) {
					found.append(a.getMessage().getString()).append(" sur ").append(b.getMessage().getString()).append(" ; ");
				}
			}
		}
		return found.toString();
	}

	// --- Aides ------------------------------------------------------------------------------------------------------------------------------------

	private static void choose(ClientGameTestContext context, int screens, int hud) {
		context.runOnClient(minecraft -> {
			ModUiScale.setScreens(screens);
			ModUiScale.setHud(hud);
		});
		context.waitTicks(2);
	}

	/** Échelle de l'interface dans les options de Minecraft. */
	private static void game(ClientGameTestContext context, int scale) {
		context.runOnClient(minecraft -> minecraft.options.guiScale().set(scale));
		context.waitTicks(2);
	}

	private static void window(ClientGameTestContext context, int width, int height) {
		context.getInput().resizeWindow(width, height);
		context.waitTicks(3);
	}

	/** Ouvre un écran, créé sur le fil du jeu. */
	private static void show(ClientGameTestContext context, Function<Minecraft, Screen> screen) {
		context.runOnClient(minecraft -> minecraft.gui.setScreen(screen.apply(minecraft)));
		context.waitTicks(3);
	}

	/** Terminal ouvert par la touche K sur la lampe en face ; numéro de son conteneur, liste reçue. */
	private static int openTerminal(ClientGameTestContext context) {
		context.getInput().lookAt(FIRST_LAMP.offset(12, 0, 0));
		context.waitTicks(2);
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).size() == LAMPS, 100);
		context.waitTicks(2);
		return containerId;
	}

	private static void openAssembler(ClientGameTestContext context, TestServerContext server) {
		boolean opened = server.computeOnServer(minecraftServer -> minecraftServer.overworld().getBlockEntity(ASSEMBLER) instanceof MenuProvider provider
			&& player(minecraftServer).openMenu(provider).isPresent());
		expect(opened, "menu de l'assembleur refusé");
		context.waitForScreen(MachineScreen.class);
		context.waitTicks(3);
	}

	/** Écran fermé par Échap : l'échelle est celle du jeu, dans la fenêtre comme pour son HUD. */
	private static void close(ClientGameTestContext context, int expected, String where) {
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		context.waitTicks(2);
		expectScale(context, expected, where);
		expectDrawn(context, Hud.class, expected, where);
	}

	private static TerminalScreen terminal(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof TerminalScreen screen)) {
			throw new AssertionError("terminal fermé : " + minecraft.gui.screen());
		}
		return screen;
	}

	/** Bloc affiché à la ligne {@code row} de la liste du terminal (les lignes ont 1 pixel d'écart au moins, dans l'ordre). */
	private static long shownRow(Minecraft minecraft, int containerId, int row) {
		TerminalScreen screen = terminal(minecraft);
		List<long[]> rows = new ArrayList<>();
		ClientTerminal.view(containerId).entries().forEach(entry -> {
			int[] center = screen.rowCenter(entry.blockId());
			if (center != null) {
				rows.add(new long[] {center[1], entry.blockId()});
			}
		});
		rows.sort((a, b) -> Long.compare(a[0], b[0]));
		return rows.get(row)[1];
	}

	private static @Nullable PreviewLayout layout(Minecraft minecraft) {
		return minecraft.gui.screen() instanceof AbstractContainerScreen<?> screen ? PreviewPanel.layout(screen).orElse(null) : null;
	}

	/** Case du menu qui montre l'emplacement {@code index} de l'inventaire du joueur. */
	private static int menuSlot(List<Slot> slots, int index) {
		for (int i = slots.size() - INVENTORY_SLOTS; i < slots.size(); i++) {
			if (slots.get(i).getContainerSlot() == index) {
				return i;
			}
		}
		throw new AssertionError("emplacement absent du menu : " + index);
	}

	/** Centre, en pixels d'interface, de la case qui montre l'emplacement {@code index} de l'inventaire du joueur. */
	private static double[] slot(ClientGameTestContext context, int index) {
		return context.computeOnClient(minecraft -> {
			AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) minecraft.gui.screen();
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) screen;
			Slot slot = screen.getMenu().getSlot(menuSlot(screen.getMenu().slots, index));
			return new double[] {panel.spacecraft$leftPos() + slot.x + 8.0, panel.spacecraft$topPos() + slot.y + 8.0};
		});
	}

	/**
	 * Curseur au point ({@code guiX}, {@code guiY}) de l'écran ouvert, d'après la taille que l'écran a reçue ({@code Screen#width}), pas
	 * d'après la fenêtre : si les deux divergeaient, le clic tomberait à côté, comme pour un joueur.
	 */
	private static void cursor(ClientGameTestContext context, double guiX, double guiY) {
		double[] point = context.computeOnClient(minecraft -> {
			Window window = minecraft.getWindow();
			Screen screen = minecraft.gui.screen();
			return new double[] {guiX * window.getScreenWidth() / screen.width, guiY * window.getScreenHeight() / screen.height};
		});
		context.getInput().setCursorPos(point[0], point[1]);
		context.waitTick();
	}

	private static void click(ClientGameTestContext context, double guiX, double guiY) {
		cursor(context, guiX, guiY);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
	}

	private static void hoverWidget(ClientGameTestContext context, String key) {
		double[] center = context.computeOnClient(minecraft -> {
			String label = Language.getInstance().getOrDefault(key);
			for (AbstractWidget widget : widgets(minecraft.gui.screen())) {
				if (widget.getMessage().getString().startsWith(label)) {
					return new double[] {widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0};
				}
			}
			throw new AssertionError("bouton absent : « " + label + " »");
		});
		cursor(context, center[0], center[1]);
	}

	/** Vrai clic de souris au centre du bouton dont le libellé commence par la traduction de {@code key}. */
	private static void clickWidget(ClientGameTestContext context, String key) {
		hoverWidget(context, key);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
	}

	/** Boutons d'un écran, ceux de ses listes compris. */
	private static List<AbstractWidget> widgets(ContainerEventHandler parent) {
		List<AbstractWidget> found = new ArrayList<>();
		for (GuiEventListener child : parent.children()) {
			if (child instanceof ContainerEventHandler container) {
				found.addAll(widgets(container));
			} else if (child instanceof AbstractWidget widget) {
				found.add(widget);
			}
		}
		return found;
	}

	/** Langue du client, sans recharger les ressources : seules les traductions (comme au rechargement vanilla). */
	private static void language(ClientGameTestContext context, String code) {
		context.runOnClient(minecraft -> {
			if (!minecraft.getLanguageManager().getSelected().equals(code)) {
				minecraft.getLanguageManager().setSelected(code);
				minecraft.getLanguageManager().onResourceManagerReload(minecraft.getResourceManager());
			}
		});
		context.waitTick();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Capture de la dernière image réelle (survol et infobulles compris), notifications retirées. */
	private static Path frame(ClientGameTestContext context, String name) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTicks(2);
		return Shots.takeFromFrame(context, name);
	}

	/** L'échelle de la fenêtre, et la taille que l'écran ouvert a reçue. */
	private static void expectScale(ClientGameTestContext context, int expected, String where) {
		String state = context.computeOnClient(minecraft -> {
			Window window = minecraft.getWindow();
			Screen screen = minecraft.gui.screen();
			return "échelle " + window.getGuiScale() + (screen == null || screen.width == Math.ceilDiv(window.getWidth(), expected)
				&& screen.height == Math.ceilDiv(window.getHeight(), expected) ? "" : ", écran de " + screen.width + " × " + screen.height);
		});
		expect(state.equals("échelle " + expected), where + " : " + state + ", attendu échelle " + expected);
	}

	/** Échelle à laquelle {@code element} est vraiment dessiné à la prochaine image, et largeur d'interface qu'il lit. */
	private static void expectDrawn(ClientGameTestContext context, Class<?> element, int expected, String where) {
		context.runOnClient(minecraft -> UiScaleProbe.clear());
		context.waitFor(minecraft -> UiScaleProbe.of(element) != null, 40);
		UiScaleProbe.Sample sample = UiScaleProbe.of(element);
		int width = context.computeOnClient(minecraft -> Math.ceilDiv(minecraft.getWindow().getWidth(), expected));
		expect(sample.scale() == expected && Math.abs(sample.drawn() - expected) < 1.0e-3F && sample.width() == width,
			where + " : " + element.getSimpleName() + " dessiné ainsi : " + sample + ", attendu échelle " + expected + ", largeur " + width);
	}

	/** Le panneau de l'écran de conteneur ouvert est en entier dans la fenêtre. */
	private static void expectInside(ClientGameTestContext context, String where) {
		String box = context.computeOnClient(minecraft -> {
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) minecraft.gui.screen();
			Window window = minecraft.getWindow();
			int x0 = panel.spacecraft$leftPos() * window.getGuiScale();
			int y0 = panel.spacecraft$topPos() * window.getGuiScale();
			int x1 = x0 + panel.spacecraft$imageWidth() * window.getGuiScale();
			int y1 = y0 + panel.spacecraft$imageHeight() * window.getGuiScale();
			return x0 >= 0 && y0 >= 0 && x1 <= window.getWidth() && y1 <= window.getHeight() ? "" : x0 + ", " + y0 + " à " + x1 + ", " + y1;
		});
		expect(box.isEmpty(), where + " : panneau hors de la fenêtre (" + box + ")");
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
