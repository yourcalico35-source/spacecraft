package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.client.screen.LargeCargoScreen;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.menu.LargeCargoMenu;
import com.spacecraft.registry.ModBlocks;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

/**
 * Écran du grand conteneur ({@link LargeCargoScreen}) avec de vraies entrées : contenu reçu par le client jusqu'au dernier emplacement,
 * défilement par la molette, les touches et la barre, bloqué pendant un glisser d'objets, clic sur un emplacement défilé, transferts
 * bornés d'un Maj + double-clic. Captures vide et plein, haut, milieu et bas, petite et grande interface, en français.
 */
public class LargeCargoClientGameTest implements FabricClientGameTest {
	private static final BlockPos MAIN = new BlockPos(0, -58, 6);
	private static final int SLOTS = LargeCargoMenu.CARGO_SLOTS;
	private static final Item[] KINDS = {Items.IRON_INGOT, Items.COBBLESTONE, Items.GOLD_INGOT, Items.OAK_LOG, Items.DIAMOND, Items.REDSTONE, Items.COAL,
		Items.EMERALD, Items.QUARTZ, Items.SAND, Items.COPPER_INGOT};

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		String language = context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected());
		int scale = context.computeOnClient(minecraft -> minecraft.options.guiScale().get());
		int[] window = context.computeOnClient(minecraft -> new int[]{minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight()});
		BuildRotationClientGameTest.setLanguage(context, "fr_fr");
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("gamemode survival @a");
			server.runCommand("tp @a 0.5 -58 2.5 0 0");
			context.waitTicks(10);
			captures(context, server);
			scrolling(context, server);
			clicks(context, server);
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.gui.setScreen(null);
				ModUiScale.setScreens(0);
				minecraft.options.guiScale().set(scale);
			});
			context.getInput().resizeWindow(window[0], window[1]);
			BuildRotationClientGameTest.setLanguage(context, language);
		}
	}

	// --- Aides --------------------------------------------------------------------------------------------------------

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	/** Pose un conteneur neuf, le remplit et l'ouvre ; inventaire du joueur vide. */
	private static void open(ClientGameTestContext context, TestServerContext server, Consumer<CargoContainerBlockEntity> content) {
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.closeContainer();
			player.getInventory().clearContent();
			if (s.overworld().getBlockEntity(MAIN) instanceof CargoContainerBlockEntity old) {
				old.clearContent();
			}
			s.overworld().setBlock(MAIN, ((FootprintEntityBlock) ModBlocks.LARGE_CARGO_CONTAINER_3X3X3).mainState(ShapeOrientation.NORTH_UP), Block.UPDATE_ALL);
			CargoContainerBlockEntity cargo = cargo(s.overworld().getBlockEntity(MAIN));
			content.accept(cargo);
			player.openMenu(cargo);
		});
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof LargeCargoScreen, 100);
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(4);
	}

	private static CargoContainerBlockEntity cargo(Object blockEntity) {
		if (blockEntity instanceof CargoContainerBlockEntity cargo && cargo.getContainerSize() == SLOTS) {
			return cargo;
		}
		throw new AssertionError("grand conteneur absent en " + MAIN.toShortString() + " : " + blockEntity);
	}

	/** Pile de l'emplacement {@code slot} du conteneur plein ; le dernier est nommé. */
	private static ItemStack stack(int slot) {
		ItemStack stack = new ItemStack(KINDS[slot * 7 % KINDS.length], 1 + slot * 13 % 64);
		if (slot == SLOTS - 1) {
			stack.set(DataComponents.CUSTOM_NAME, Component.literal("Dernier emplacement"));
		}
		return stack;
	}

	private static void fill(CargoContainerBlockEntity cargo) {
		for (int slot = 0; slot < SLOTS; slot++) {
			cargo.setItem(slot, stack(slot));
		}
	}

	private static int firstRow(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> ((LargeCargoScreen) minecraft.gui.screen()).getMenu().firstRow());
	}

	private static void expectRow(ClientGameTestContext context, int row, String what) {
		context.waitTicks(1);
		int found = firstRow(context);
		check(found == row, what + " : première rangée " + found + ", attendue " + row);
	}

	/** Souris au point {@code (x, y)} du panneau de l'écran (pixels d'interface). */
	private static void point(ClientGameTestContext context, double x, double y) {
		double[] at = context.computeOnClient(minecraft -> {
			AbstractContainerScreenAccessor screen = (AbstractContainerScreenAccessor) minecraft.gui.screen();
			Window window = minecraft.getWindow();
			double factor = (double) window.getScreenWidth() / window.getGuiScaledWidth();
			return new double[]{(screen.spacecraft$leftPos() + x) * factor, (screen.spacecraft$topPos() + y) * factor};
		});
		context.getInput().setCursorPos(at[0], at[1]);
		context.waitTicks(1);
	}

	/** Souris au centre de la case {@code column} de la rangée {@code row} de la fenêtre (6 et plus : inventaire du joueur). */
	private static void pointCell(ClientGameTestContext context, int column, int row) {
		int y = row < LargeCargoMenu.VISIBLE_ROWS ? LargeCargoMenu.SLOTS_Y + row * 18 : LargeCargoMenu.INVENTORY_Y + (row - LargeCargoMenu.VISIBLE_ROWS) * 18;
		point(context, LargeCargoMenu.SLOTS_X + column * 18 + 8, y + 8);
	}

	/** L'écran tient en entier dans la fenêtre. */
	private static void fits(ClientGameTestContext context, String what) {
		String wrong = context.computeOnClient(minecraft -> {
			AbstractContainerScreenAccessor screen = (AbstractContainerScreenAccessor) minecraft.gui.screen();
			Window window = minecraft.getWindow();
			int right = screen.spacecraft$leftPos() + LargeCargoMenu.WIDTH;
			int bottom = screen.spacecraft$topPos() + LargeCargoMenu.HEIGHT;
			return screen.spacecraft$leftPos() >= 0 && screen.spacecraft$topPos() >= 0 && right <= window.getGuiScaledWidth()
				&& bottom <= window.getGuiScaledHeight() ? "" : right + " × " + bottom + " dans " + window.getGuiScaledWidth() + " × " + window.getGuiScaledHeight();
		});
		check(wrong.isEmpty(), what + " : l'écran dépasse la fenêtre, " + wrong);
	}

	// --- Captures -----------------------------------------------------------------------------------------------------

	private static void captures(ClientGameTestContext context, TestServerContext server) {
		open(context, server, cargo -> {
		});
		fits(context, "vide");
		Shots.take(context, "grand_conteneur_01_vide_haut");
		context.getInput().pressKey(InputConstants.KEY_END);
		expectRow(context, LargeCargoMenu.MAX_FIRST_ROW, "touche Fin");
		Shots.take(context, "grand_conteneur_02_vide_bas");

		open(context, server, LargeCargoClientGameTest::fill);
		// Tout le contenu est arrivé chez le client, emplacement par emplacement.
		context.runOnClient(minecraft -> {
			LargeCargoMenu menu = ((LargeCargoScreen) minecraft.gui.screen()).getMenu();
			for (int slot = 0; slot < SLOTS; slot++) {
				check(ItemStack.matches(menu.slots.get(slot).getItem(), stack(slot)), "emplacement " + slot + " chez le client : " + menu.slots.get(slot).getItem());
			}
		});
		Shots.take(context, "grand_conteneur_03_plein_haut");
		for (int i = 0; i < 6; i++) {
			context.getInput().pressKey(InputConstants.KEY_PAGEDOWN);
		}
		expectRow(context, 36, "six pages");
		Shots.take(context, "grand_conteneur_04_plein_milieu");
		context.getInput().pressKey(InputConstants.KEY_END);
		pointCell(context, 8, 5);
		context.waitTicks(4);
		Shots.take(context, "grand_conteneur_05_plein_bas");

		// Tailles d'interface du mod : la plus petite, puis bien plus que ce que la fenêtre permet.
		context.getInput().setCursorPos(0.0, 0.0);
		for (int choice : new int[]{1, 2, 6}) {
			context.runOnClient(minecraft -> ModUiScale.setScreens(choice));
			context.waitTicks(4);
			fits(context, "taille " + choice);
			Shots.take(context, "grand_conteneur_06_taille_" + choice);
		}
		context.runOnClient(minecraft -> ModUiScale.setScreens(0));
		// Petite fenêtre : l'écran prend une échelle où il tient.
		int[] size = context.computeOnClient(minecraft -> new int[]{minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight()});
		context.getInput().resizeWindow(640, 480);
		context.waitTicks(6);
		fits(context, "fenêtre de 640 × 480");
		Shots.take(context, "grand_conteneur_07_petite_fenetre");
		context.getInput().resizeWindow(size[0], size[1]);
		context.waitTicks(6);
	}

	// --- Défilement ---------------------------------------------------------------------------------------------------

	private static void scrolling(ClientGameTestContext context, TestServerContext server) {
		open(context, server, LargeCargoClientGameTest::fill);
		pointCell(context, 4, 2);
		context.getInput().scroll(1.0);
		expectRow(context, 0, "molette vers le haut, déjà en haut");
		for (int i = 0; i < 3; i++) {
			context.getInput().scroll(-1.0);
		}
		expectRow(context, 3, "trois crans vers le bas");
		context.getInput().scroll(1.0);
		expectRow(context, 2, "un cran vers le haut");
		context.getInput().pressKey(InputConstants.KEY_DOWN);
		expectRow(context, 3, "flèche bas");
		context.getInput().pressKey(InputConstants.KEY_UP);
		expectRow(context, 2, "flèche haut");
		context.getInput().pressKey(InputConstants.KEY_PAGEUP);
		expectRow(context, 0, "page précédente, bornée");
		context.getInput().pressKey(InputConstants.KEY_END);
		context.getInput().pressKey(InputConstants.KEY_PAGEDOWN);
		expectRow(context, LargeCargoMenu.MAX_FIRST_ROW, "page suivante, bornée");
		context.getInput().pressKey(InputConstants.KEY_HOME);
		expectRow(context, 0, "touche Début");

		// Barre : clic au milieu, glisser jusqu'en bas puis bien au-delà, relâcher hors de la barre.
		double x = LargeCargoScreen.BAR_X + LargeCargoScreen.BAR_WIDTH / 2.0;
		point(context, x, LargeCargoScreen.BAR_Y + LargeCargoScreen.BAR_HEIGHT / 2.0);
		context.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(1);
		int middle = firstRow(context);
		check(middle >= 36 && middle <= 39, "clic au milieu de la barre : première rangée " + middle);
		point(context, x + 30.0, LargeCargoScreen.BAR_Y + LargeCargoScreen.BAR_HEIGHT + 60.0);
		expectRow(context, LargeCargoMenu.MAX_FIRST_ROW, "barre tirée au-delà du bas");
		context.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
		point(context, x, LargeCargoScreen.BAR_Y + 10.0);
		expectRow(context, LargeCargoMenu.MAX_FIRST_ROW, "barre relâchée : elle ne suit plus la souris");
		check(context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof LargeCargoScreen screen && screen.getMenu().getCarried().isEmpty()),
			"la barre n'a rien pris");
	}

	// --- Clics --------------------------------------------------------------------------------------------------------

	private static int count(ItemStack stack, Item item) {
		return stack.is(item) ? stack.getCount() : 0;
	}

	/** Objets du conteneur, puis du joueur (curseur compris), sur le serveur. */
	private static int[] counts(TestServerContext server, Item item) {
		return server.computeOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			CargoContainerBlockEntity cargo = cargo(s.overworld().getBlockEntity(MAIN));
			int[] counts = {0, count(player.containerMenu.getCarried(), item)};
			for (int slot = 0; slot < SLOTS; slot++) {
				counts[0] += count(cargo.getItem(slot), item);
			}
			for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
				counts[1] += count(player.getInventory().getItem(slot), item);
			}
			return counts;
		});
	}

	private static void clicks(ClientGameTestContext context, TestServerContext server) {
		// Le clic sur une case défilée prend le bon emplacement ; le glisser d'objets bloque le défilement.
		open(context, server, cargo -> cargo.setItem(SLOTS - 1, new ItemStack(Items.DIAMOND, 60)));
		context.getInput().pressKey(InputConstants.KEY_END);
		pointCell(context, 8, 5);
		context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		check(server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().containerMenu.getCarried().getCount()) == 60,
			"clic sur le dernier emplacement : pile pas au curseur");
		pointCell(context, 0, 0);
		context.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
		// La case de départ ne compte que si la souris y bouge, bouton enfoncé.
		point(context, LargeCargoMenu.SLOTS_X + 11, LargeCargoMenu.SLOTS_Y + 8);
		for (int column = 1; column < 6; column++) {
			pointCell(context, column, 0);
		}
		context.getInput().scroll(1.0);
		context.getInput().pressKey(InputConstants.KEY_HOME);
		expectRow(context, LargeCargoMenu.MAX_FIRST_ROW, "défilement pendant un glisser d'objets");
		context.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		String spread = server.computeOnServer(s -> {
			CargoContainerBlockEntity cargo = cargo(s.overworld().getBlockEntity(MAIN));
			StringBuilder counts = new StringBuilder();
			for (int column = 0; column < 7; column++) {
				counts.append(cargo.getItem(LargeCargoMenu.MAX_FIRST_ROW * LargeCargoMenu.COLUMNS + column).getCount()).append(' ');
			}
			return counts.toString().trim();
		});
		check(spread.equals("10 10 10 10 10 10 0"), "pile répartie sur six cases : " + spread);
		context.getInput().scroll(1.0);
		expectRow(context, LargeCargoMenu.MAX_FIRST_ROW - 1, "défilement après le glisser");

		// Maj + double-clic : 729 piles d'un objet, toutes emportées ; le serveur les déplace sur une seule demande.
		open(context, server, cargo -> {
			for (int slot = 0; slot < SLOTS; slot++) {
				cargo.setItem(slot, new ItemStack(Items.DIRT));
			}
		});
		sweep(context, server);
		int[] bounded = counts(server, Items.DIRT);
		check(bounded[0] + bounded[1] == SLOTS, "terre en tout : " + bounded[0] + " + " + bounded[1]);
		check(bounded[1] == SLOTS, "transferts d'un Maj + double-clic : " + bounded[1]);

		// Temps du monde figé (/tick freeze) : un second Maj + double-clic passe encore, sur des piles remises par le serveur.
		server.runCommand("tick freeze");
		for (int turn = 1; turn <= 2; turn++) {
			server.runOnServer(s -> {
				ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
				player.getInventory().clearContent();
				CargoContainerBlockEntity cargo = cargo(s.overworld().getBlockEntity(MAIN));
				for (int slot = 0; slot < SLOTS; slot++) {
					cargo.setItem(slot, new ItemStack(Items.DIRT));
				}
				player.containerMenu.broadcastChanges();
			});
			context.waitTicks(5);
			sweep(context, server);
			int[] frozen = counts(server, Items.DIRT);
			check(frozen[1] == SLOTS, "monde figé, balayage " + turn + " : " + frozen[1] + " piles déplacées");
		}
		server.runCommand("tick unfreeze");

		// Inventaire plein après 36 piles : les piles suivantes restent où elles sont ; rien ne se perd.
		open(context, server, cargo -> {
			for (int slot = 0; slot < SLOTS; slot++) {
				cargo.setItem(slot, new ItemStack(Items.DIRT, 64));
			}
		});
		sweep(context, server);
		int[] full = counts(server, Items.DIRT);
		check(full[0] + full[1] == SLOTS * 64 && full[1] == 36 * 64, "inventaire rempli : " + full[0] + " + " + full[1]);
		SpaceCraft.LOGGER.info("[GrandConteneur] Maj + double-clic : {} piles d'un objet déplacées, puis {} piles pleines", bounded[1], full[1] / 64);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
	}

	/**
	 * Maj + double-clic sur la première case, un objet au curseur (sans lui, vanilla ne balaie pas les autres cases) : événements donnés à
	 * l'écran, les clics simulés n'emportent pas la touche Maj.
	 */
	private static void sweep(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().containerMenu.setCarried(new ItemStack(Items.STICK)));
		context.waitFor(minecraft -> minecraft.player.containerMenu.getCarried().is(Items.STICK), 40);
		context.runOnClient(minecraft -> {
			LargeCargoScreen screen = (LargeCargoScreen) minecraft.gui.screen();
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) screen;
			MouseButtonEvent event = new MouseButtonEvent(panel.spacecraft$leftPos() + LargeCargoMenu.SLOTS_X + 8, panel.spacecraft$topPos() + LargeCargoMenu.SLOTS_Y + 8,
				new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.MOD_SHIFT));
			for (boolean doubleClick : new boolean[]{false, true}) {
				screen.mouseClicked(event, doubleClick);
				screen.mouseReleased(event);
			}
		});
		context.waitTicks(5);
	}
}
