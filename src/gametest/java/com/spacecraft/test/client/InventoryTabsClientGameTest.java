package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.gps.ClientGps;
import com.spacecraft.client.gps.ClientPersonalGps;
import com.spacecraft.client.gps.GpsScreen;
import com.spacecraft.client.group.ClientGroup;
import com.spacecraft.client.group.GroupScreen;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.mixin.AbstractContainerScreenAccessor;
import com.spacecraft.client.tabs.InventoryTabBar;
import com.spacecraft.client.tabs.InventoryTabs;
import com.spacecraft.client.tabs.RowList;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.group.GroupService;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Onglets « Inventaire | GPS | Groupe » de l'inventaire vanilla (docs/SOCIAL_DESIGN.md §1), par de vrais clics et de vraies
 * touches (captures {@code onglets_*} dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>survie : barre au-dessus du panneau ({@code onglets_01}) ; deux bûches posées dans la grille 2 × 2 et des diamants
 *       tenus au curseur, clic sur « GPS » : écran GPS ({@code onglets_02}), tout est rendu à l'inventaire, sans perte ni
 *       duplication (inventaires du serveur et du client comparés, rien au sol) ; « Groupe » ({@code onglets_03}),
 *       « Inventaire » : retour ;</li>
 *   <li>clic gauche et droit sur l'onglet déjà choisi, objet tenu : rien n'est jeté ;</li>
 *   <li>livre de recettes ouvert : la barre suit le panneau ({@code onglets_04}) et marche toujours ; refermé ;</li>
 *   <li>E, I et Échap ferment l'écran GPS ; le raccourci (non assigné) n'est pris par rien ;</li>
 *   <li>assis au poste d'un vaisseau : I puis l'onglet GPS ; avance tenue écran ouvert : aucune commande au vaisseau ;</li>
 *   <li>créatif : barre au-dessus des onglets créatifs ({@code onglets_05}), aller-retour ;</li>
 *   <li>petite fenêtre, grande échelle : barre dans l'écran ({@code onglets_06}), toujours cliquable ; écrans Groupe et GPS
 *       ({@code onglets_06b}, {@code onglets_06c}).</li>
 * </ul>
 *
 * <p>Style du terminal de grille (écrans GPS et Groupe) : la barre est au même endroit sur l'inventaire et sur les deux
 * écrans ; les libellés des boutons et sous-onglets tiennent sans être coupés, en anglais puis en français
 * ({@link #french} : captures {@code onglets_12} à {@code onglets_16}) ; confirmation au même style ({@code onglets_09c}).
 */
public class InventoryTabsClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos DECK = new BlockPos(6, FLOOR_Y, -6);
	/** Emplacements du menu de l'inventaire : grille 2 × 2 (1 à 4), barre d'outils (36 à 44). */
	private static final int CRAFT_A = 1;
	private static final int CRAFT_B = 4;
	private static final int HOTBAR_0 = 36;
	private static final int HOTBAR_1 = 37;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 180 10");
			context.waitTicks(10);

			survivalRoundTrip(context, server);
			selectedTabKeepsHeldItem(context, server);
			recipeBook(context);
			keys(context);
			seated(context, server, world);
			creative(context, server);
			groupScreen(context);
			gpsScreen(context);
			french(context, server);
			smallWindow(context, server);
		} finally {
			language(context, "en_us");
			context.runOnClient(minecraft -> {
				minecraft.options.guiScale().set(0);
				minecraft.resizeGui();
			});
			context.getInput().resizeWindow(854, 480);
		}
	}

	// --- Survie : aller-retour, grille 2 × 2 et objet tenu ------------------------------------------------------------

	private static void survivalRoundTrip(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("clear @a");
		server.runCommand("item replace entity @a hotbar.0 with minecraft:oak_log 16");
		server.runCommand("item replace entity @a hotbar.1 with minecraft:diamond 5");
		context.waitTicks(5);
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(3);
		InventoryTabBar.Anchor expected = context.computeOnClient(minecraft -> {
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) minecraft.gui.screen();
			return new InventoryTabBar.Anchor(panel.spacecraft$leftPos() + panel.spacecraft$imageWidth() / 2, panel.spacecraft$topPos(), true);
		});
		int[] gps = tabCenter(context, InventoryTabs.Tab.GPS);
		if (gps[1] >= expected.lineY() || gps[1] < expected.lineY() - InventoryTabBar.RISE || Math.abs(gps[0] - expected.centerX()) > 1) {
			throw new AssertionError("Onglet GPS mal placé : " + gps[0] + ", " + gps[1] + " pour un panneau centré en " + expected.centerX()
				+ " et haut " + expected.lineY());
		}
		shot(context, "onglets_01_inventaire");

		// Deux bûches dans la grille 2 × 2 (clics droits), diamants au curseur.
		clickSlot(context, HOTBAR_0, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		clickSlot(context, CRAFT_A, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
		clickSlot(context, CRAFT_B, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
		clickSlot(context, HOTBAR_1, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		String before = context.computeOnClient(minecraft -> census(minecraft.player));
		if (!before.equals("bûches 16 (grille 2, curseur 0), diamants 5 (curseur 5)")) {
			throw new AssertionError("Préparation : " + before);
		}

		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		context.waitTicks(5);
		shot(context, "onglets_02_gps");
		samePlace(context, gps, "GPS");
		labelsFit(context, "GPS vide");
		String expectedCensus = "bûches 16 (grille 0, curseur 0), diamants 5 (curseur 0)";
		String serverSide = server.computeOnServer(minecraftServer -> census(player(minecraftServer)));
		String clientSide = context.computeOnClient(minecraft -> census(minecraft.player));
		int dropped = server.computeOnServer(InventoryTabsClientGameTest::droppedNearPlayer);
		SpaceCraft.LOGGER.info("[InventoryTabsTest] après l'onglet GPS : serveur {} ; client {} ; au sol {}", serverSide, clientSide, dropped);
		if (!serverSide.equals(expectedCensus) || !clientSide.equals(expectedCensus) || dropped != 0) {
			throw new AssertionError("Grille et objet tenu mal rendus : serveur « " + serverSide + " », client « " + clientSide + " », au sol "
				+ dropped);
		}
		boolean menuClosed = context.computeOnClient(minecraft -> minecraft.player.containerMenu == minecraft.player.inventoryMenu);
		boolean serverMenuClosed = server.computeOnServer(minecraftServer -> player(minecraftServer).containerMenu == player(minecraftServer).inventoryMenu);
		if (!menuClosed || !serverMenuClosed) {
			throw new AssertionError("Menu resté ouvert : client " + !menuClosed + ", serveur " + !serverMenuClosed);
		}

		clickTab(context, InventoryTabs.Tab.GROUP, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GroupScreen.class);
		context.waitTicks(3);
		shot(context, "onglets_03_groupe");
		samePlace(context, gps, "Groupe");
		labelsFit(context, "Groupe sans groupe");
		clickTab(context, InventoryTabs.Tab.INVENTORY, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(3);
		closeScreen(context);
	}

	/** Clic gauche puis droit sur l'onglet déjà choisi, des diamants tenus : rien n'est jeté, l'écran reste. */
	private static void selectedTabKeepsHeldItem(ClientGameTestContext context, TestServerContext server) {
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(3);
		clickSlot(context, HOTBAR_1, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		int held = context.computeOnClient(minecraft -> minecraft.player.containerMenu.getCarried().getCount());
		clickTab(context, InventoryTabs.Tab.INVENTORY, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		clickTab(context, InventoryTabs.Tab.INVENTORY, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
		context.waitTicks(5);
		String state = context.computeOnClient(minecraft -> (minecraft.gui.screen() instanceof InventoryScreen ? "inventaire" : String.valueOf(minecraft.gui.screen()))
			+ ", curseur " + minecraft.player.containerMenu.getCarried().getCount());
		int dropped = server.computeOnServer(InventoryTabsClientGameTest::droppedNearPlayer);
		if (held <= 0 || !state.equals("inventaire, curseur " + held) || dropped != 0) {
			throw new AssertionError("Onglet choisi, objet tenu : " + state + ", au sol " + dropped);
		}
		clickSlot(context, HOTBAR_1, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		closeScreen(context);
	}

	// --- Livre de recettes ---------------------------------------------------------------------------------------------

	private static void recipeBook(ClientGameTestContext context) {
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(3);
		int closedX = tabCenter(context, InventoryTabs.Tab.GPS)[0];
		double[] button = context.computeOnClient(minecraft -> {
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) minecraft.gui.screen();
			return new double[] {panel.spacecraft$leftPos() + 114, minecraft.gui.screen().height / 2.0 - 13};
		});
		click(context, button[0], button[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		int[] open = tabCenter(context, InventoryTabs.Tab.GPS);
		int leftPos = context.computeOnClient(minecraft -> ((AbstractContainerScreenAccessor) minecraft.gui.screen()).spacecraft$leftPos());
		shot(context, "onglets_04_livre_de_recettes");
		if (open[0] == closedX || Math.abs(open[0] - (leftPos + 88)) > 1) {
			throw new AssertionError("La barre ne suit pas le panneau : " + closedX + " → " + open[0] + " (panneau en " + leftPos + ")");
		}
		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		clickTab(context, InventoryTabs.Tab.INVENTORY, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(3);
		button = context.computeOnClient(minecraft -> {
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) minecraft.gui.screen();
			return new double[] {panel.spacecraft$leftPos() + 114, minecraft.gui.screen().height / 2.0 - 13};
		});
		click(context, button[0], button[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		int back = tabCenter(context, InventoryTabs.Tab.GPS)[0];
		if (back != closedX) {
			throw new AssertionError("Livre refermé : barre en " + back + " au lieu de " + closedX);
		}
		closeScreen(context);
	}

	// --- Touches ---------------------------------------------------------------------------------------------------------

	private static void keys(ClientGameTestContext context) {
		String conflicts = context.computeOnClient(minecraft -> {
			StringBuilder found = new StringBuilder();
			if (!ModKeyMappings.GPS_SCREEN.isUnbound() || !ModKeyMappings.GROUP_SCREEN.isUnbound()) {
				found.append("raccourcis assignés par défaut ");
			}
			return found.toString();
		});
		if (!conflicts.isEmpty()) {
			throw new AssertionError(conflicts);
		}
		for (String key : List.of("E", "I", "Échap")) {
			context.getInput().pressKey(options -> options.keyInventory);
			context.waitForScreen(InventoryScreen.class);
			context.waitTicks(2);
			clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
			context.waitForScreen(GpsScreen.class);
			context.waitTicks(2);
			switch (key) {
				case "E" -> context.getInput().pressKey(options -> options.keyInventory);
				case "I" -> context.getInput().pressKey(ModKeyMappings.INVENTORY);
				default -> context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
			}
			context.waitTicks(3);
			Screen screen = context.computeOnClient(minecraft -> minecraft.gui.screen());
			if (screen != null) {
				throw new AssertionError("La touche " + key + " n'a pas fermé l'écran GPS : " + screen);
			}
		}
	}

	// --- Au poste de pilotage --------------------------------------------------------------------------------------------

	private static void seated(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("fill " + pos(DECK) + " " + pos(DECK.offset(2, 0, 2)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(DECK.offset(1, 1, 1)) + " spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock " + pos(DECK.offset(2, 1, 1)) + " spacecraft:battery");
		server.runCommand("setblock " + pos(DECK.offset(0, 1, 1)) + " spacecraft:atmospheric_thruster[orientation=south_up]");
		context.waitTicks(2);
		server.runCommand("spacecraft ship assemble " + pos(DECK));
		server.runCommand("spacecraft ship anchor nearest on");
		context.waitTicks(10);
		String seated = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ship(minecraftServer);
			if (ship == null || ship.blockEntityHost() == null) {
				return "pas de vaisseau";
			}
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				if (blockEntity instanceof CockpitBlockEntity cockpit) {
					return ship.trySeat(player(minecraftServer), cockpit.gridPos()).toString();
				}
			}
			return "pas de poste";
		});
		SpaceCraft.LOGGER.info("[InventoryTabsTest] assis au poste : {}", seated);
		context.waitFor(minecraft -> minecraft.player.getVehicle() instanceof ShipEntity, 100);
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		// Avance tenue sans écran : le vaisseau reçoit la commande (contrôle du témoin).
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(4);
		boolean commanded = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ship(minecraftServer);
			return ship != null && !ship.control().inputAt(minecraftServer.overworld().getGameTime()).isZero();
		});
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(4);
		context.getInput().pressKey(ModKeyMappings.INVENTORY);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(2);
		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(6);
		boolean idle = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ship(minecraftServer);
			return ship != null && ship.control().inputAt(minecraftServer.overworld().getGameTime()).isZero();
		});
		context.getInput().releaseKey(options -> options.keyUp);
		boolean stillSeated = context.computeOnClient(minecraft -> minecraft.player.getVehicle() instanceof ShipEntity);
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitTicks(3);
		SpaceCraft.LOGGER.info("[InventoryTabsTest] au poste : commande sans écran {}, nulle écran ouvert {}, assis {}", commanded, idle, stillSeated);
		if (!commanded || !idle || !stillSeated) {
			throw new AssertionError("Au poste : commande sans écran " + commanded + ", nulle avec l'écran GPS " + idle + ", toujours assis "
				+ stillSeated);
		}
		context.getInput().pressKey(options -> options.keyShift);
		context.waitTicks(5);
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 180 10");
		context.waitTicks(5);
	}

	// --- Créatif -----------------------------------------------------------------------------------------------------------

	private static void creative(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		context.waitTicks(5);
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(CreativeModeInventoryScreen.class);
		context.waitTicks(3);
		int[] gps = tabCenter(context, InventoryTabs.Tab.GPS);
		int creativeTop = context.computeOnClient(minecraft -> ((AbstractContainerScreenAccessor) minecraft.gui.screen()).spacecraft$topPos());
		shot(context, "onglets_05_creatif");
		if (gps[1] >= creativeTop - InventoryTabBar.RISE) {
			throw new AssertionError("Créatif : barre (" + gps[1] + ") sur les onglets créatifs (haut " + (creativeTop - InventoryTabBar.RISE) + ")");
		}
		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		context.waitTicks(2);
		clickTab(context, InventoryTabs.Tab.INVENTORY, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(CreativeModeInventoryScreen.class);
		context.waitTicks(2);
		closeScreen(context);
		server.runCommand("gamemode survival @a");
		context.waitTicks(5);
	}

	// --- Écran « Groupe » ----------------------------------------------------------------------------------------------------

	/**
	 * Écran « Groupe » en solo, par de vrais clics : nom saisi, « Créer » ({@code onglets_09}), l'état revient du serveur ;
	 * « Dissoudre », confirmation : plus de groupe.
	 */
	private static void groupScreen(ClientGameTestContext context) {
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(2);
		clickTab(context, InventoryTabs.Tab.GROUP, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GroupScreen.class);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof GroupScreen screen && screen.nameBox() != null, 100);
		double[] box = context.computeOnClient(minecraft -> {
			var nameBox = ((GroupScreen) minecraft.gui.screen()).nameBox();
			return new double[] {nameBox.getX() + 10, nameBox.getY() + nameBox.getHeight() / 2.0};
		});
		click(context, box[0], box[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.getInput().typeChars("Pionniers");
		context.waitTicks(2);
		// Une lettre tapée dans le champ ne ferme rien (E est la touche d'inventaire).
		context.getInput().typeChars("e");
		context.getInput().pressKey(GLFW.GLFW_KEY_E);
		context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		context.waitTicks(2);
		boolean stillOpen = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof GroupScreen);
		if (!stillOpen) {
			throw new AssertionError("Une lettre tapée dans le champ du nom a fermé l'écran « Groupe »");
		}
		clickButton(context, "create");
		context.waitFor(minecraft -> ClientGroup.state().group().isPresent(), 100);
		context.waitTicks(5);
		String name = context.computeOnClient(minecraft -> ClientGroup.state().group().get().name());
		shot(context, "onglets_09_groupe_cree");
		if (!name.startsWith("Pionniers")) {
			throw new AssertionError("Groupe créé sous le nom « " + name + " »");
		}
		labelsFit(context, "Groupe du chef, Inviter");
		clickButton(context, "side_sent");
		context.waitTicks(2);
		labelsFit(context, "Groupe du chef, Attente");
		clickButton(context, "side_banned");
		context.waitTicks(2);
		shot(context, "onglets_09b_groupe_bannis");
		labelsFit(context, "Groupe du chef, Bannis");
		clickButton(context, "dissolve");
		context.waitForScreen(ConfirmScreen.class);
		context.waitTicks(2);
		shot(context, "onglets_09c_confirmation");
		context.clickScreenButton("gui.yes");
		context.waitFor(minecraft -> ClientGroup.state().group().isEmpty(), 100);
		context.waitForScreen(GroupScreen.class);
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitTicks(3);
	}

	// --- Écran « GPS » et HUD -------------------------------------------------------------------------------------------------

	/**
	 * Écran « GPS » en solo, par de vrais clics : « + Ici » (point à la position du joueur, {@code onglets_10}) ; « Coller » d'un
	 * point au format de Space Engineers avec sa couleur, devant le joueur ; « Copier » le rend au même format ; une lettre tapée
	 * dans le nom ne ferme rien ; écran fermé, le point est au HUD, pastille ronde rouge et libellé « Base · … »
	 * ({@code onglets_11}).
	 */
	private static void gpsScreen(ClientGameTestContext context) {
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(2);
		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		context.waitTicks(3);
		clickGpsButton(context, "add_here");
		context.waitFor(minecraft -> ClientPersonalGps.state().points().size() == 1, 100);
		context.waitTicks(3);
		String here = context.computeOnClient(minecraft -> {
			PersonalGps point = ClientPersonalGps.state().points().getFirst();
			return point.name() + " " + point.dimension().identifier() + " " + point.position().distanceTo(minecraft.player.position());
		});
		shot(context, "onglets_10_gps_ici");
		if (!here.startsWith("Point 1 minecraft:overworld")) {
			throw new AssertionError("Point « ici » : " + here);
		}
		labelsFit(context, "GPS, point choisi");

		context.runOnClient(minecraft -> minecraft.keyboardHandler.setClipboard("Rendez-vous : GPS:Base:0.5:-58:-20:#FFFF5555:"));
		clickGpsButton(context, "paste");
		context.waitFor(minecraft -> ClientPersonalGps.state().points().size() == 2, 100);
		context.waitTicks(3);
		String base = context.computeOnClient(minecraft -> ClientPersonalGps.state().points().stream().filter(point -> point.name().equals("Base"))
			.map(point -> point.position() + " " + Integer.toHexString(point.color())).findFirst().orElse("absent"));
		if (!base.equals("(0.5, -58.0, -20.0) ff5555")) {
			throw new AssertionError("Point collé : " + base);
		}
		// Le point collé est choisi : « Copier » le rend au format de Space Engineers.
		context.runOnClient(minecraft -> minecraft.keyboardHandler.setClipboard(""));
		clickGpsButton(context, "copy");
		String copied = context.computeOnClient(minecraft -> minecraft.keyboardHandler.getClipboard());
		if (!copied.equals("GPS:Base:0.5:-58:-20:#FFFF5555:")) {
			throw new AssertionError("Copie : « " + copied + " »");
		}
		double[] box = context.computeOnClient(minecraft -> {
			var nameBox = ((GpsScreen) minecraft.gui.screen()).nameBox();
			return new double[] {nameBox.getX() + nameBox.getWidth() - 4, nameBox.getY() + nameBox.getHeight() / 2.0};
		});
		click(context, box[0], box[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.getInput().pressKey(GLFW.GLFW_KEY_E);
		context.getInput().pressKey(ModKeyMappings.INVENTORY);
		context.waitTicks(2);
		boolean open = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof GpsScreen);
		if (!open) {
			throw new AssertionError("E ou I dans le nom d'un point a fermé l'écran « GPS »");
		}
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		context.waitFor(minecraft -> ClientGps.markers().stream().anyMatch(marker -> marker.kind() == GpsMarkersPayload.MarkerKind.PERSONAL
			&& marker.label().equals("Base") && marker.color() == 0xFF5555), 100);
		context.waitTicks(5);
		shot(context, "onglets_11_gps_hud");
	}

	// --- En français ---------------------------------------------------------------------------------------------------------

	/**
	 * Interface en français (traductions seules rechargées), à l'interface la plus étroite (640 × 480 à l'échelle 2 : 320 × 240,
	 * panneau de 312 pixels) : écran GPS, un point choisi par un clic ({@code onglets_12}), nouveau point, « Reçus »
	 * ({@code onglets_13}) ; écran Groupe sans groupe ({@code onglets_14}), groupe créé, vue du chef ({@code onglets_15}) et ses
	 * trois sous-onglets, confirmation de la dissolution ({@code onglets_16}). Les libellés des boutons et sous-onglets tiennent
	 * partout.
	 */
	private static void french(ClientGameTestContext context, TestServerContext server) {
		language(context, "fr_fr");
		context.getInput().resizeWindow(640, 480);
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(2);
			minecraft.resizeGui();
		});
		context.waitTicks(3);
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(2);
		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof GpsScreen screen && !screen.pointList().items().isEmpty(), 100);
		context.waitTicks(2);
		double[] row = context.computeOnClient(minecraft -> {
			RowList<PersonalGps> list = ((GpsScreen) minecraft.gui.screen()).pointList();
			return new double[] {list.x() + 40, list.rowY(list.items().getFirst()) + RowList.ROW / 2.0};
		});
		click(context, row[0], row[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		shot(context, "onglets_12_gps_fr");
		labelsFit(context, "GPS en français, point choisi");
		clickGpsButton(context, "add_coords");
		context.waitTicks(2);
		labelsFit(context, "GPS en français, nouveau point");
		clickGpsButton(context, "tab_received");
		context.waitTicks(3);
		shot(context, "onglets_13_gps_recus_fr");
		labelsFit(context, "GPS en français, reçus");

		clickTab(context, InventoryTabs.Tab.GROUP, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GroupScreen.class);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof GroupScreen screen && screen.nameBox() != null, 100);
		context.waitTicks(2);
		shot(context, "onglets_14_groupe_fr");
		labelsFit(context, "Groupe en français, sans groupe");
		server.runOnServer(minecraftServer -> GroupService.resetLimits(player(minecraftServer).getUUID()));
		double[] box = context.computeOnClient(minecraft -> {
			var nameBox = ((GroupScreen) minecraft.gui.screen()).nameBox();
			return new double[] {nameBox.getX() + 10, nameBox.getY() + nameBox.getHeight() / 2.0};
		});
		click(context, box[0], box[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.getInput().typeChars("Pionniers");
		context.waitTicks(2);
		clickButton(context, "create");
		context.waitFor(minecraft -> ClientGroup.state().group().isPresent(), 100);
		context.waitTicks(5);
		shot(context, "onglets_15_groupe_chef_fr");
		labelsFit(context, "Groupe en français, Inviter");
		clickButton(context, "side_sent");
		context.waitTicks(2);
		labelsFit(context, "Groupe en français, Attente");
		clickButton(context, "side_banned");
		context.waitTicks(2);
		labelsFit(context, "Groupe en français, Bannis");
		clickButton(context, "dissolve");
		context.waitForScreen(ConfirmScreen.class);
		context.waitTicks(2);
		shot(context, "onglets_16_confirmation_fr");
		context.clickScreenButton("gui.yes");
		context.waitFor(minecraft -> ClientGroup.state().group().isEmpty(), 100);
		context.waitForScreen(GroupScreen.class);
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		language(context, "en_us");
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(0);
			minecraft.resizeGui();
		});
		context.getInput().resizeWindow(854, 480);
		context.waitTicks(3);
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

	/** Onglet GPS de la barre au même endroit que sur l'inventaire : la barre ne saute pas en changeant d'onglet. */
	private static void samePlace(ClientGameTestContext context, int[] onInventory, String where) {
		int[] here = tabCenter(context, InventoryTabs.Tab.GPS);
		if (here[0] != onInventory[0] || here[1] != onInventory[1]) {
			throw new AssertionError(where + " : onglet GPS en " + here[0] + ", " + here[1] + " au lieu de " + onInventory[0] + ", " + onInventory[1]
				+ " sur l'inventaire");
		}
	}

	/** Boutons et sous-onglets de l'écran GPS ou Groupe : aucun libellé coupé (il doit tenir dans le bouton, marges comprises). */
	private static void labelsFit(ClientGameTestContext context, String where) {
		context.waitFor(minecraft -> !buttonsOf(minecraft.gui.screen()).isEmpty(), 100);
		String clipped = context.computeOnClient(minecraft -> {
			StringBuilder found = new StringBuilder();
			for (Button button : buttonsOf(minecraft.gui.screen())) {
				String label = button.getMessage().getString();
				int room = button.getWidth() - 4;
				if (minecraft.font.width(label) > room) {
					found.append("« ").append(label).append(" » (").append(minecraft.font.width(label)).append(" > ").append(room).append(") ");
				}
			}
			return found.toString();
		});
		if (!clipped.isEmpty()) {
			throw new AssertionError(where + " : libellés coupés " + clipped);
		}
	}

	private static List<Button> buttonsOf(Screen screen) {
		return screen instanceof GpsScreen gps ? gps.buttons() : screen instanceof GroupScreen group ? group.buttons() : List.of();
	}

	/** Clic au centre d'un bouton de l'écran « GPS » ({@code gui.spacecraft.gps_screen.<key>}). */
	private static void clickGpsButton(ClientGameTestContext context, String key) {
		double[] at = context.computeOnClient(minecraft -> {
			var button = minecraft.gui.screen() instanceof GpsScreen screen ? screen.button(key) : null;
			if (button == null) {
				throw new AssertionError("Bouton « " + key + " » absent de " + minecraft.gui.screen());
			}
			return new double[] {button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0};
		});
		click(context, at[0], at[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
	}

	/** Clic au centre d'un bouton de l'écran « Groupe » ({@code gui.spacecraft.group_screen.<key>}). */
	private static void clickButton(ClientGameTestContext context, String key) {
		double[] at = context.computeOnClient(minecraft -> {
			var button = minecraft.gui.screen() instanceof GroupScreen screen ? screen.button(key) : null;
			if (button == null) {
				throw new AssertionError("Bouton « " + key + " » absent de " + minecraft.gui.screen());
			}
			return new double[] {button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0};
		});
		click(context, at[0], at[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
	}

	// --- Petite fenêtre, grande échelle ------------------------------------------------------------------------------------

	/**
	 * Fenêtre étroite à l'échelle 2 (interface de 360 × 240, la plus petite hauteur que permet l'échelle automatique) : barre
	 * dans l'écran et cliquable ; livre de recettes ouvert en mode étroit (il recouvre le panneau, vanilla ne dessine plus les
	 * widgets) : barre inerte ; créatif : barre bornée en haut de l'écran, au-dessus des onglets créatifs.
	 */
	private static void smallWindow(ClientGameTestContext context, TestServerContext server) {
		context.getInput().resizeWindow(720, 480);
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(2);
			minecraft.resizeGui();
		});
		context.waitTicks(3);
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(3);
		int[] gps = tabCenter(context, InventoryTabs.Tab.GPS);
		shot(context, "onglets_06_petite_fenetre");
		if (gps[1] < 0) {
			throw new AssertionError("Petite fenêtre : onglet hors de l'écran (" + gps[1] + ")");
		}
		clickTab(context, InventoryTabs.Tab.GROUP, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GroupScreen.class);
		context.waitTicks(3);
		shot(context, "onglets_06b_groupe_petite_fenetre");
		samePlace(context, gps, "Groupe, petite fenêtre");
		labelsFit(context, "Groupe, petite fenêtre");
		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		context.waitTicks(3);
		shot(context, "onglets_06c_gps_petite_fenetre");
		samePlace(context, gps, "GPS, petite fenêtre");
		labelsFit(context, "GPS, petite fenêtre");
		clickTab(context, InventoryTabs.Tab.INVENTORY, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(InventoryScreen.class);
		context.waitTicks(3);
		double[] button = context.computeOnClient(minecraft -> {
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) minecraft.gui.screen();
			return new double[] {panel.spacecraft$leftPos() + 114, minecraft.gui.screen().height / 2.0 - 13};
		});
		int[] hidden = tabCenter(context, InventoryTabs.Tab.GPS);
		click(context, button[0], button[1], GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(5);
		shot(context, "onglets_07_livre_etroit");
		click(context, hidden[0] + 0.5, hidden[1] + 0.5, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
		boolean stayed = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof InventoryScreen);
		if (!stayed) {
			throw new AssertionError("Livre étroit ouvert : la barre cachée a pris un clic");
		}
		// Échap referme d'abord le livre étroit (vanilla) : la barre revient et reprend les clics.
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitTicks(3);
		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		context.waitTicks(2);

		server.runCommand("gamemode creative @a");
		context.waitTicks(5);
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(CreativeModeInventoryScreen.class);
		context.waitTicks(3);
		gps = tabCenter(context, InventoryTabs.Tab.GPS);
		int creativeTop = context.computeOnClient(minecraft -> ((AbstractContainerScreenAccessor) minecraft.gui.screen()).spacecraft$topPos());
		shot(context, "onglets_08_creatif_petite_fenetre");
		if (gps[1] < 0 || gps[1] >= creativeTop - InventoryTabBar.RISE) {
			throw new AssertionError("Créatif, petite fenêtre : onglet en " + gps[1] + " (onglets créatifs en " + (creativeTop - InventoryTabBar.RISE) + ")");
		}
		clickTab(context, InventoryTabs.Tab.GPS, GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitForScreen(GpsScreen.class);
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitTicks(3);
		server.runCommand("gamemode survival @a");
	}

	// --- Outils ------------------------------------------------------------------------------------------------------------

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static ShipEntity ship(MinecraftServer server) {
		return ShipManager.get(server.overworld()).nearest(Vec3.atCenterOf(DECK), 8.0).orElse(null);
	}

	/** Bûches et diamants du joueur : inventaire, grille 2 × 2 et curseur (même chaîne côté serveur et client). */
	private static String census(Player player) {
		InventoryMenu menu = player.inventoryMenu;
		int gridLogs = 0;
		for (int slot = InventoryMenu.CRAFT_SLOT_START; slot < InventoryMenu.CRAFT_SLOT_END; slot++) {
			if (menu.getSlot(slot).getItem().is(Items.OAK_LOG)) {
				gridLogs += menu.getSlot(slot).getItem().getCount();
			}
		}
		int carriedLogs = carried(player, Items.OAK_LOG);
		int carriedDiamonds = carried(player, Items.DIAMOND);
		Inventory inventory = player.getInventory();
		return "bûches " + (inventory.countItem(Items.OAK_LOG) + gridLogs + carriedLogs) + " (grille " + gridLogs + ", curseur " + carriedLogs
			+ "), diamants " + (inventory.countItem(Items.DIAMOND) + carriedDiamonds) + " (curseur " + carriedDiamonds + ")";
	}

	private static int carried(Player player, Item item) {
		return player.containerMenu.getCarried().is(item) ? player.containerMenu.getCarried().getCount() : 0;
	}

	private static int droppedNearPlayer(MinecraftServer server) {
		ServerLevel level = server.overworld();
		return level.getEntitiesOfClass(ItemEntity.class, player(server).getBoundingBox().inflate(16.0)).size();
	}

	private static int[] tabCenter(ClientGameTestContext context, InventoryTabs.Tab tab) {
		return context.computeOnClient(minecraft -> {
			InventoryTabBar bar = InventoryTabs.barOf(minecraft.gui.screen());
			if (bar == null) {
				throw new AssertionError("Pas de barre d'onglets sur " + minecraft.gui.screen());
			}
			return bar.tabCenter(tab);
		});
	}

	private static void clickTab(ClientGameTestContext context, InventoryTabs.Tab tab, int button) {
		int[] center = tabCenter(context, tab);
		click(context, center[0] + 0.5, center[1] + 0.5, button);
	}

	/** Clic au centre d'un emplacement du menu de l'écran de conteneur courant. */
	private static void clickSlot(ClientGameTestContext context, int index, int button) {
		double[] at = context.computeOnClient(minecraft -> {
			AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) minecraft.gui.screen();
			AbstractContainerScreenAccessor panel = (AbstractContainerScreenAccessor) screen;
			var slot = screen.getMenu().getSlot(index);
			return new double[] {panel.spacecraft$leftPos() + slot.x + 8.5, panel.spacecraft$topPos() + slot.y + 8.5};
		});
		click(context, at[0], at[1], button);
	}

	/** Clic au point de l'interface (coordonnées mises à l'échelle). */
	private static void click(ClientGameTestContext context, double guiX, double guiY, int button) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(button);
		context.waitTicks(2);
	}

	/** Capture sans les notifications (recettes, progrès) qui couvriraient la barre. */
	private static void shot(ClientGameTestContext context, String name) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTick();
		Shots.take(context, name);
	}

	private static void closeScreen(ClientGameTestContext context) {
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		context.waitTicks(2);
	}
}
