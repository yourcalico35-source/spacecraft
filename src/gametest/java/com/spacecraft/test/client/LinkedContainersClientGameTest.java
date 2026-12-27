package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.linked.LinkedContainersClient;
import com.spacecraft.client.linked.LinkedContainersPanel;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.menu.linked.LinkedPanelLayout;
import com.spacecraft.network.payload.LinkedContainersPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import java.util.List;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

/**
 * Conteneurs reliés, en vrai jeu : clic droit sur un conteneur, vrais clics et vraie molette dans le panneau (captures dans
 * build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>six conteneurs nommés et remplis : {@code coffres_01_panneau}, infobulle {@code coffres_02_infobulle} ;</li>
 *   <li>pile prise dans l'un, passage à un autre par le panneau : la souris n'a pas bougé, la pile est au curseur
 *       ({@code coffres_03_pile_portee}), et se pose dans l'autre ; ni un clic dans le panneau ou au bord de la fenêtre, ni un appui dans la
 *       fenêtre relâché sur le panneau ne la jettent ; plus loin, le jeu la jette toujours ;</li>
 *   <li>Échap juste après un clic sur une ligne, avant la réponse du serveur : aucun écran ne reste ;</li>
 *   <li>grand conteneur : les lignes ne bougent pas ({@code coffres_04_grand}) ;</li>
 *   <li>vingt-six conteneurs : molette, défilement gardé en changeant de conteneur, barre tirée ({@code coffres_05_liste_longue}) ;</li>
 *   <li>conteneur cassé juste avant le clic : « n'est plus relié » se lit, même à l'échelle 4 ({@code coffres_09_plus_relie}) ;</li>
 *   <li>plus de 128 conteneurs : dernière ligne « et N autres » ({@code coffres_10_autres}, {@code coffres_11_autres_etroit}) ;</li>
 *   <li>échelles 1 à 4 ({@code coffres_06_echelle_1}…) et fenêtre étroite, réduite aux icônes ({@code coffres_07_etroit},
 *       {@code coffres_08_etroit_ouvert}).</li>
 * </ul>
 */
public class LinkedContainersClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos FIRST = new BlockPos(-2, FLOOR_Y, -3);
	/** Deuxième rangée, reliée par un tube à la première pendant le test de la longue liste. */
	private static final BlockPos STORE = new BlockPos(-2, FLOOR_Y, -5);
	private static final int STORE_COUNT = 20;
	/** Entrepôt de plus, contre la deuxième rangée : il porte le réseau au-delà de 128 conteneurs. */
	private static final BlockPos ANNEX = new BlockPos(-6, FLOOR_Y, -6);
	private static final int ANNEX_COUNT = 120;

	/** Case de « Lingots » prise par un autre objet que les lingots. */
	private static final int OTHER_SLOT = 20;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		String language = context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected());
		BuildRotationClientGameTest.setLanguage(context, "fr_fr");
		context.getInput().resizeWindow(1280, 720);
		guiScale(context, 3);
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runOnServer(LinkedContainersClientGameTest::build);
			server.runCommand("tp @a -1.5 " + FLOOR_Y + " -0.6 180 35");
			context.waitTicks(30);
			world.getConnection().waitForChunksRender();
			openWithRightClick(context);
			panel(context);
			carried(context, server);
			ghost(context, server);
			large(context, server);
			longList(context, server);
			gone(context, server);
			scales(context);
			crowded(context, server);
			outside(context, server);
		} finally {
			guiScale(context, 0);
			context.getInput().resizeWindow(854, 480);
			BuildRotationClientGameTest.setLanguage(context, language);
		}
	}

	// --- Décor ---------------------------------------------------------------------------------------------------------

	private static void build(MinecraftServer server) {
		ServerLevel level = server.overworld();
		cargo(level, 0, ModBlocks.SMALL_CARGO_CONTAINER, "Minerai de fer", Items.RAW_IRON, 21);
		cargo(level, 1, ModBlocks.SMALL_CARGO_CONTAINER, "Lingots", Items.IRON_INGOT, 9).setItem(OTHER_SLOT, new ItemStack(Items.DIRT, 5));
		cargo(level, 2, ModBlocks.SMALL_CARGO_CONTAINER, "Composants d'armes et propulsion", ModItems.COMPUTER, 27);
		cargo(level, 3, ModBlocks.LARGE_CARGO_CONTAINER, "Réserve", Items.COBBLESTONE, 12);
		cargo(level, 4, ModBlocks.SMALL_CARGO_CONTAINER, "Nourriture", Items.BREAD, 3);
		cargo(level, 5, ModBlocks.SMALL_CARGO_CONTAINER, "", Items.AIR, 0);
	}

	private static CargoContainerBlockEntity cargo(ServerLevel level, int index, Block block, String name, Item item, int slots) {
		return cargo(level, FIRST.east(index), block, name, item, slots);
	}

	private static CargoContainerBlockEntity cargo(ServerLevel level, BlockPos pos, Block block, String name, Item item, int slots) {
		level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
		CargoContainerBlockEntity cargo = (CargoContainerBlockEntity) level.getBlockEntity(pos);
		cargo.setCustomName(name);
		for (int slot = 0; slot < slots; slot++) {
			cargo.setItem(slot, new ItemStack(item, item.getDefaultMaxStackSize()));
		}
		return cargo;
	}

	// --- Étapes --------------------------------------------------------------------------------------------------------

	/** Vrai clic droit sur le conteneur visé : le deuxième de la rangée. */
	private static void openWithRightClick(ClientGameTestContext context) {
		context.getInput().lookAt(FIRST.east(1));
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		waitOpened(context, "Lingots");
	}

	private static void panel(ClientGameTestContext context) {
		cursorOff(context);
		expect(names(context), List.of("Composants d'armes et propulsion", "Lingots", "Minerai de fer", "Nourriture",
			"Petit conteneur cargo", "Réserve"), "liste, dans l'ordre alphabétique");
		shot(context, "coffres_01_panneau");
		cursorTo(context, row(context, "Composants d'armes et propulsion"));
		context.waitTicks(3);
		shot(context, "coffres_02_infobulle");
	}

	/** Pile prise dans « Lingots », portée dans « Nourriture » par le panneau, posée ; rien de jeté, la souris reste où elle est. */
	private static void carried(ClientGameTestContext context, TestServerContext server) {
		click(context, slot(context, 0), GLFW.GLFW_MOUSE_BUTTON_LEFT);
		expectState(context, server, "Lingots", 64, "pile prise");
		// En-tête, ligne déjà ouverte, bouton droit : avalés, la pile n'est pas jetée.
		double[] header = context.computeOnClient(minecraft -> toWindow(minecraft, layout(minecraft).x() + 20.0, layout(minecraft).y() + 6.0));
		click(context, header, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		click(context, row(context, "Lingots"), GLFW.GLFW_MOUSE_BUTTON_LEFT);
		click(context, row(context, "Réserve"), GLFW.GLFW_MOUSE_BUTTON_RIGHT);
		expectState(context, server, "Lingots", 64, "clics dans le panneau sans changer de conteneur");
		// Relâché hors de la fenêtre après un appui dans le panneau.
		context.getInput().setCursorPos(header[0], header[1]);
		context.waitTicks(2);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		double[] outside = context.computeOnClient(minecraft -> toWindow(minecraft, minecraft.getWindow().getGuiScaledWidth() - 4.0, 4.0));
		context.getInput().setCursorPos(outside[0], outside[1]);
		context.waitTicks(2);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		expectState(context, server, "Lingots", 64, "appui dans le panneau, relâché dehors");
		// Les pixels entre le panneau et la fenêtre.
		double[] gap = context.computeOnClient(minecraft -> {
			LinkedPanelLayout layout = layout(minecraft);
			return toWindow(minecraft, layout.x() + layout.width() + LinkedPanelLayout.MARGIN / 2.0, layout.listY() + 30.0);
		});
		click(context, gap, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		expectState(context, server, "Lingots", 64, "clic entre le panneau et la fenêtre");
		click(context, gap, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
		expectState(context, server, "Lingots", 64, "clic droit entre le panneau et la fenêtre");
		// Appui dans la fenêtre sur une case prise par un autre objet, puis relâché sur le panneau, et au bord.
		for (double[] end : new double[][] {row(context, "Réserve"), gap}) {
			drag(context, slot(context, OTHER_SLOT), end);
			expectState(context, server, "Lingots", 64, "appui dans la fenêtre, relâché à sa gauche");
		}

		double[] food = row(context, "Nourriture");
		click(context, food, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		waitOpened(context, "Nourriture");
		String cursor = context.computeOnClient(minecraft -> Math.round(minecraft.mouseHandler.xpos()) + ", " + Math.round(minecraft.mouseHandler.ypos())
			+ (minecraft.mouseHandler.isMouseGrabbed() ? ", capturée" : ""));
		expect(cursor, Math.round(food[0]) + ", " + Math.round(food[1]), "souris après le passage");
		expectState(context, server, "Nourriture", 64, "pile portée dans l'autre conteneur");
		shot(context, "coffres_03_pile_portee");
		click(context, slot(context, 13), GLFW.GLFW_MOUSE_BUTTON_LEFT);
		expectState(context, server, "Nourriture", 0, "pile posée");
		int stored = server.computeOnServer(minecraftServer -> player(minecraftServer).containerMenu.getSlot(13).getItem().getCount());
		expect(stored, 64, "lingots dans la case 13 de « Nourriture »");
	}

	/**
	 * Clic sur une ligne puis Échap dans la même image : le serveur ouvre l'autre conteneur, puis reçoit la fermeture du premier. Des deux
	 * côtés, plus rien n'est ouvert ; un clic droit rouvre ensuite un écran qui répond.
	 */
	private static void ghost(ClientGameTestContext context, TestServerContext server) {
		int before = context.computeOnClient(minecraft -> screen(minecraft).getMenu().containerId);
		cursorTo(context, row(context, "Réserve"));
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.getInput().holdKey(GLFW.GLFW_KEY_ESCAPE);
		expect(context.computeOnClient(minecraft -> minecraft.gui.screen() == null), true, "Échap ferme l'écran avant la réponse");
		context.getInput().releaseKey(GLFW.GLFW_KEY_ESCAPE);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(10);
		String shown = context.computeOnClient(minecraft -> String.valueOf(minecraft.gui.screen()));
		boolean serverClosed = server.computeOnServer(minecraftServer -> player(minecraftServer).containerMenu == player(minecraftServer).inventoryMenu);
		SpaceCraft.LOGGER.info("Conteneurs reliés, clic puis Échap : écran du client {}, menu du serveur fermé {}", shown, serverClosed);
		expect(shown, "null", "aucun écran fantôme");
		expect(serverClosed, true, "menu fermé sur le serveur");
		context.getInput().pressKey(options -> options.keyUse);
		waitOpened(context, "Lingots");
		int after = context.computeOnClient(minecraft -> screen(minecraft).getMenu().containerId);
		expect(after - before, 2, "un menu a bien été ouvert puis refermé entre les deux");
	}

	/** Du petit au grand conteneur : la fenêtre grandit, les lignes du panneau restent sous le curseur. */
	private static void large(ClientGameTestContext context, TestServerContext server) {
		LinkedPanelLayout before = context.computeOnClient(LinkedContainersClientGameTest::layout);
		click(context, row(context, "Réserve"), GLFW.GLFW_MOUSE_BUTTON_LEFT);
		waitOpened(context, "Réserve");
		expect(context.computeOnClient(LinkedContainersClientGameTest::layout), before, "panneau au même endroit");
		expectState(context, server, "Réserve", 0, "grand conteneur");
		cursorOff(context);
		shot(context, "coffres_04_grand");
	}

	/** Vingt conteneurs de plus : la liste se met à jour écran ouvert, défile à la molette et à la barre, et garde sa position. */
	private static void longList(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			Item[] items = {Items.IRON_INGOT, Items.GOLD_INGOT, Items.REDSTONE, Items.COAL, Items.GLASS, Items.DIAMOND, Items.COPPER_INGOT};
			for (int i = 0; i < STORE_COUNT; i++) {
				cargo(level, STORE.offset(i % 5, i / 5, 0), ModBlocks.SMALL_CARGO_CONTAINER, "Stock " + (i + 1), items[i % items.length], 1 + i * 26 / 19);
			}
			level.setBlock(FIRST.north(), ModBlocks.CONVEYOR_TUBE.defaultBlockState(), Block.UPDATE_ALL);
		});
		context.waitFor(minecraft -> list(minecraft) != null && list(minecraft).entries().size() == 6 + STORE_COUNT, 100);
		List<String> names = names(context);
		expect(names.subList(6, 9), List.of("Stock 1", "Stock 2", "Stock 3"), "ordre naturel");
		expect(names.getLast(), "Stock 20", "dernier");
		int before = scroll(context);
		double[] middle = context.computeOnClient(minecraft -> toWindow(minecraft, layout(minecraft).listX() + 30.0, layout(minecraft).listY() + 70.0));
		cursorTo(context, middle);
		context.getInput().scroll(-3.0);
		context.waitTicks(2);
		expect(scroll(context), before + 3 * LinkedContainersClient.WHEEL_ROWS, "trois crans de molette");
		int kept = scroll(context);
		String target = names.get(kept + 3);
		click(context, row(context, target), GLFW.GLFW_MOUSE_BUTTON_LEFT);
		waitOpened(context, target);
		expect(scroll(context), kept, "défilement gardé");
		context.waitTicks(3);
		shot(context, "coffres_05_liste_longue");
		context.getInput().scroll(-50.0);
		context.waitTicks(2);
		expect(scroll(context), 6 + STORE_COUNT - LinkedPanelLayout.MAX_ROWS, "bas de la liste");
		context.getInput().scroll(50.0);
		context.waitTicks(2);
		expect(scroll(context), 0, "haut de la liste");
		// Barre tirée jusqu'en bas.
		double[][] bar = context.computeOnClient(minecraft -> {
			LinkedPanelLayout layout = layout(minecraft);
			return new double[][] {toWindow(minecraft, layout.scrollbarX() + 2.0, layout.listY() + 4.0),
				toWindow(minecraft, layout.scrollbarX() + 2.0, layout.listY() + layout.scrollbarHeight() + 20.0)};
		});
		cursorTo(context, bar[0]);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		cursorTo(context, bar[1]);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		expect(scroll(context), 6 + STORE_COUNT - LinkedPanelLayout.MAX_ROWS, "barre tirée en bas");
	}

	/** Conteneur cassé juste avant qu'on clique sur sa ligne, dans la plus grande fenêtre et à la plus grande échelle : le joueur est prévenu. */
	private static void gone(ClientGameTestContext context, TestServerContext server) {
		context.getInput().resizeWindow(1920, 1080);
		guiScale(context, 4);
		cursorTo(context, context.computeOnClient(minecraft -> toWindow(minecraft, layout(minecraft).listX() + 30.0, layout(minecraft).listY() + 30.0)));
		context.getInput().scroll(50.0);
		context.waitTicks(2);
		click(context, row(context, "Réserve"), GLFW.GLFW_MOUSE_BUTTON_LEFT);
		waitOpened(context, "Réserve");
		BlockPos target = context.computeOnClient(minecraft -> list(minecraft).entries().stream()
			.filter(entry -> entry.name().getString().equals("Stock 2")).findFirst().orElseThrow().pos());
		// La liste vient de changer : la suivante ne partira pas avant une seconde, le joueur clique donc sur une ligne périmée.
		int used = context.computeOnClient(minecraft -> list(minecraft).entries().getFirst().used());
		server.runOnServer(minecraftServer -> ((CargoContainerBlockEntity) minecraftServer.overworld().getBlockEntity(FIRST.east(2))).setItem(26, ItemStack.EMPTY));
		context.waitFor(minecraft -> list(minecraft).entries().getFirst().used() != used, 60);
		double[] row = row(context, "Stock 2");
		server.runOnServer(minecraftServer -> minecraftServer.overworld().setBlock(target, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL));
		click(context, row, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		expect(names(context).contains("Stock 2"), false, "ligne retirée");
		expect(context.computeOnClient(minecraft -> LinkedContainersClient.gone(screen(minecraft).getMenu().containerId)), true, "joueur prévenu");
		shot(context, "coffres_09_plus_relie");
		server.runOnServer(minecraftServer -> cargo(minecraftServer.overworld(), target, ModBlocks.SMALL_CARGO_CONTAINER, "Stock 2", Items.GOLD_INGOT, 2));
		context.waitFor(minecraft -> list(minecraft).entries().size() == 6 + STORE_COUNT, 100);
		context.waitFor(minecraft -> !LinkedContainersClient.gone(screen(minecraft).getMenu().containerId), 100);
	}

	/** Au-delà de 128 conteneurs, la dernière ligne compte les autres ; elle ne s'ouvre pas. */
	private static void crowded(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			for (int i = 0; i < ANNEX_COUNT; i++) {
				cargo(minecraftServer.overworld(), ANNEX.offset(i % 12, 0, -(i / 12)), ModBlocks.SMALL_CARGO_CONTAINER, "Annexe " + (i + 1), Items.COBBLESTONE, 2);
			}
		});
		int omitted = 6 + STORE_COUNT + ANNEX_COUNT - LinkedContainersPayload.MAX_ENTRIES;
		context.waitFor(minecraft -> list(minecraft) != null && list(minecraft).entries().size() == LinkedContainersPayload.MAX_ENTRIES
			&& list(minecraft).omitted() == omitted, 200);
		int open = context.computeOnClient(minecraft -> screen(minecraft).getMenu().containerId);
		for (boolean wide : new boolean[] {true, false}) {
			context.getInput().resizeWindow(wide ? 1280 : 960, 720);
			guiScale(context, 3);
			expect(context.computeOnClient(minecraft -> layout(minecraft).wide()), wide, "largeur du panneau");
			cursorTo(context, lastRow(context));
			context.getInput().scroll(-200.0);
			context.waitTicks(2);
			click(context, lastRow(context), GLFW.GLFW_MOUSE_BUTTON_LEFT);
			expect(context.computeOnClient(minecraft -> screen(minecraft).getMenu().containerId), open, "la dernière ligne n'ouvre rien");
			expect(scroll(context), LinkedContainersPayload.MAX_ENTRIES + 1 - context.computeOnClient(minecraft -> layout(minecraft).rows()), "bas de la liste");
			shot(context, wide ? "coffres_10_autres" : "coffres_11_autres_etroit");
		}
	}

	private static double[] lastRow(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			LinkedPanelLayout layout = layout(minecraft);
			return toWindow(minecraft, layout.listX() + 9.0, layout.listY() + (layout.rows() - 1) * LinkedPanelLayout.ROW + 9.0);
		});
	}

	/** Loin du panneau et de la fenêtre, rien n'a changé : un clic y jette la pile, comme dans le jeu. */
	private static void outside(ClientGameTestContext context, TestServerContext server) {
		int slot = context.computeOnClient(minecraft -> screen(minecraft).getMenu().slots.stream().filter(Slot::hasItem).findFirst().orElseThrow().index);
		click(context, slot(context, slot), GLFW.GLFW_MOUSE_BUTTON_LEFT);
		expect(context.computeOnClient(minecraft -> !minecraft.player.containerMenu.getCarried().isEmpty()), true, "pile prise");
		int before = server.computeOnServer(LinkedContainersClientGameTest::thrown);
		click(context, new double[] {2.0, 2.0}, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		expect(context.computeOnClient(minecraft -> minecraft.player.containerMenu.getCarried().isEmpty()), true, "pile jetée");
		expect(server.computeOnServer(LinkedContainersClientGameTest::thrown), before + 1, "pile au sol");
	}

	private static void scales(ClientGameTestContext context) {
		context.getInput().resizeWindow(1920, 1080);
		for (int scale = 1; scale <= 4; scale++) {
			guiScale(context, scale);
			cursorOff(context);
			String at = "échelle " + scale;
			expect(context.computeOnClient(minecraft -> layout(minecraft) != null && layout(minecraft).wide()), true, at + " : panneau large");
			shot(context, "coffres_06_echelle_" + scale);
		}
		context.getInput().resizeWindow(960, 720);
		guiScale(context, 3);
		expect(context.computeOnClient(minecraft -> layout(minecraft) != null && !layout(minecraft).wide()), true, "320 px : icônes seules");
		cursorTo(context, context.computeOnClient(minecraft -> toWindow(minecraft, layout(minecraft).listX() + 9.0, layout(minecraft).listY() + 9.0)));
		context.getInput().scroll(50.0);
		context.waitTicks(2);
		String first = names(context).getFirst();
		cursorTo(context, row(context, first));
		context.waitTicks(3);
		shot(context, "coffres_07_etroit");
		click(context, row(context, first), GLFW.GLFW_MOUSE_BUTTON_LEFT);
		waitOpened(context, first);
		cursorOff(context);
		shot(context, "coffres_08_etroit_ouvert");
	}

	// --- Lecture --------------------------------------------------------------------------------------------------------

	private static AbstractContainerScreen<?> screen(Minecraft minecraft) {
		if (minecraft.gui.screen() instanceof AbstractContainerScreen<?> screen) {
			return screen;
		}
		throw new AssertionError("Écran de conteneur attendu : " + minecraft.gui.screen());
	}

	private static LinkedPanelLayout layout(Minecraft minecraft) {
		return LinkedContainersPanel.layout(screen(minecraft)).orElse(null);
	}

	private static LinkedContainersPayload list(Minecraft minecraft) {
		return minecraft.gui.screen() instanceof AbstractContainerScreen<?> screen ? LinkedContainersClient.list(screen.getMenu().containerId) : null;
	}

	private static List<String> names(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> list(minecraft).entries().stream().map(entry -> entry.name().getString()).toList());
	}

	private static int scroll(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> LinkedContainersClient.scroll(layout(minecraft)));
	}

	/** Centre de la ligne de ce nom, en pixels de la fenêtre ; elle doit être visible. */
	private static double[] row(ClientGameTestContext context, String name) {
		int index = names(context).indexOf(name);
		return context.computeOnClient(minecraft -> {
			LinkedPanelLayout layout = layout(minecraft);
			int row = index - LinkedContainersClient.scroll(layout);
			if (index < 0 || row < 0 || row >= layout.rows()) {
				throw new AssertionError("Ligne « " + name + " » pas à l'écran : " + index + ", " + layout);
			}
			return toWindow(minecraft, layout.listX() + 9.0, layout.listY() + row * LinkedPanelLayout.ROW + 9.0);
		});
	}

	private static double[] slot(ClientGameTestContext context, int index) {
		return context.computeOnClient(minecraft -> {
			AbstractContainerScreenAccessor window = (AbstractContainerScreenAccessor) screen(minecraft);
			Slot slot = screen(minecraft).getMenu().getSlot(index);
			return toWindow(minecraft, window.spacecraft$leftPos() + slot.x + 8.0, window.spacecraft$topPos() + slot.y + 8.0);
		});
	}

	private static double[] toWindow(Minecraft minecraft, double guiX, double guiY) {
		return new double[] {guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	// --- Gestes ---------------------------------------------------------------------------------------------------------

	private static void cursorTo(ClientGameTestContext context, double[] at) {
		context.getInput().setCursorPos(at[0], at[1]);
		context.waitTicks(2);
	}

	/** Curseur dans un coin, hors du panneau et de la fenêtre. */
	private static void cursorOff(ClientGameTestContext context) {
		cursorTo(context, new double[] {2.0, 2.0});
	}

	private static void click(ClientGameTestContext context, double[] at, int button) {
		cursorTo(context, at);
		context.getInput().holdMouse(button);
		context.waitTicks(1);
		context.getInput().releaseMouse(button);
		context.waitTicks(3);
	}

	/** Appui au bouton gauche en {@code from}, relâché en {@code to}. */
	private static void drag(ClientGameTestContext context, double[] from, double[] to) {
		cursorTo(context, from);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(1);
		cursorTo(context, to);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
	}

	/** Attend l'écran et la liste du conteneur de ce nom. */
	private static void waitOpened(ClientGameTestContext context, String name) {
		context.waitFor(minecraft -> {
			LinkedContainersPayload list = list(minecraft);
			return list != null && list.entries().stream().anyMatch(entry -> entry.blockId() == list.current() && entry.name().getString().equals(name));
		}, 60);
		context.waitTicks(2);
	}

	private static void guiScale(ClientGameTestContext context, int scale) {
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(scale);
			minecraft.resizeGui();
		});
		context.waitTicks(2);
	}

	private static void shot(ClientGameTestContext context, String name) {
		Shots.take(context, name);
	}

	// --- Vérifications ---------------------------------------------------------------------------------------------------

	/** Conteneur ouvert et pile au curseur, des deux côtés ; rien de jeté au sol. */
	private static void expectState(ClientGameTestContext context, TestServerContext server, String name, int carried, String step) {
		context.waitTicks(2);
		Function<Integer, String> state = count -> "« " + name + " », " + count + " portés";
		int client = context.computeOnClient(minecraft -> minecraft.player.containerMenu.getCarried().getCount());
		String open = context.computeOnClient(minecraft -> {
			LinkedContainersPayload list = list(minecraft);
			return list.entries().stream().filter(entry -> entry.blockId() == list.current()).findFirst().orElseThrow().name().getString();
		});
		int held = server.computeOnServer(minecraftServer -> player(minecraftServer).containerMenu.getCarried().getCount());
		int thrown = server.computeOnServer(LinkedContainersClientGameTest::thrown);
		SpaceCraft.LOGGER.info("Conteneurs reliés, {} : « {} », {} portés (client {}), {} jetés", step, open, held, client, thrown);
		expect("« " + open + " », " + client + " portés", state.apply(carried), step + " (client)");
		expect(held, carried, step + " (serveur)");
		expect(thrown, 0, step + " : objets jetés");
	}

	private static int thrown(MinecraftServer server) {
		ServerPlayer player = player(server);
		return player.level().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(16.0)).size();
	}

	private static void expect(Object actual, Object expected, String what) {
		if (!expected.equals(actual)) {
			throw new AssertionError(what + " : attendu " + expected + ", obtenu " + actual);
		}
	}
}
