package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.client.gps.ClientPersonalGps;
import com.spacecraft.client.gps.GpsScreen;
import com.spacecraft.client.gps.GpsShareScreen;
import com.spacecraft.client.group.ClientGroup;
import com.spacecraft.client.group.GroupScreen;
import com.spacecraft.client.tabs.InventoryTabBar;
import com.spacecraft.client.tabs.InventoryTabs;
import com.spacecraft.client.tabs.RowList;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.gps.personal.GpsShares;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.group.Group;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.group.GroupService;
import com.spacecraft.network.payload.GpsPointCreatePayload;
import com.spacecraft.network.payload.GpsShareSendPayload;
import com.spacecraft.network.payload.GroupActionPayload;
import com.spacecraft.test.TestPlayers;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Groupes et points GPS personnels sur un vrai serveur dédié (docs/SOCIAL_DESIGN.md ; protection active, joueur réel non
 * opérateur ; « Alice », joueur factice en ligne côté serveur), par de vrais clics :
 * <ol>
 *   <li>Alice crée « Pionniers » et invite le joueur : message cliquable « [Accepter] [Refuser] » ({@code social_01}),
 *       pastille sur l'onglet « Groupe » ({@code social_02}) ;</li>
 *   <li>onglet « Groupe », « Accepter » : membre du groupe ({@code social_03}) ;</li>
 *   <li>le cargo d'Alice s'ouvre au joueur ({@code social_04}) ; Alice l'exclut : l'écran du cargo se ferme
 *       ({@code social_05}) ;</li>
 *   <li>réinvité, le joueur accepte par la commande du lien (aucun écran de confirmation) ;</li>
 *   <li>Alice partage un point au groupe : pastille sur l'onglet « GPS », « Reçus », « Garder » ({@code social_06},
 *       {@code social_07}) ; le joueur partage un point à Alice ({@code social_08}) : il arrive dans sa boîte.</li>
 * </ol>
 */
public class SocialDedicatedClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos CARGO = new BlockPos(1, FLOOR_Y, -3);
	private static final UUID ALICE = UUID.fromString("6f1d0c8e-3b52-4c1a-9f0e-a11ce0000002");
	/** Messages de chat reçus par le client. */
	private static final List<String> CHAT = new CopyOnWriteArrayList<>();
	private static boolean listening;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		if (!listening) {
			listening = true;
			ClientReceiveMessageEvents.GAME.register((Component message, boolean overlay) -> {
				if (!overlay) {
					CHAT.add(message.getString());
				}
			});
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer();
				TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			String name = server.computeOnServer(s -> player(s).getScoreboardName());
			UUID self = server.computeOnServer(s -> player(s).getUUID());
			server.runCommand("deop " + name);
			server.runCommand("setblock " + pos(CARGO) + " spacecraft:small_cargo_container");
			server.runCommand("tp " + name + " 1.5 " + FLOOR_Y + " 0.5 180 30");
			context.waitTicks(10);
			ServerPlayer alice = server.computeOnServer(s -> {
				if (!AccessRules.active(s)) {
					throw new AssertionError("Protection d'accès inactive sur le serveur dédié");
				}
				ServerLevel level = s.overworld();
				ServerPlayer created = TestPlayers.online(s, level, new Vec3(4.5, FLOOR_Y, 2.5), new GameProfile(ALICE, "Alice"), GameType.SURVIVAL);
				if (level.getBlockEntity(CARGO) instanceof CargoContainerBlockEntity cargo) {
					cargo.setPlacer(ALICE, "Alice");
					cargo.setItem(0, new ItemStack(Items.EMERALD, 7));
				}
				return created;
			});
			connection.waitForChunksRender();

			// 1. Invitation : message cliquable et pastille.
			CHAT.clear();
			UUID group = server.computeOnServer(s -> {
				act(alice, GroupActionPayload.of(GroupActionPayload.Action.CREATE, "Pionniers"));
				Group created = GroupRegistry.get(s).book().groupOf(ALICE);
				act(alice, GroupActionPayload.of(GroupActionPayload.Action.INVITE, self));
				return created.id();
			});
			context.waitFor(minecraft -> ClientGroup.badge() == 1, 100);
			context.waitTicks(5);
			shot(context, "social_01_invitation");
			if (CHAT.stream().noneMatch(line -> line.contains("Alice") && line.contains("Pionniers"))) {
				throw new AssertionError("Invitation non reçue dans le chat : " + CHAT);
			}
			context.getInput().pressKey(options -> options.keyInventory);
			context.waitForScreen(InventoryScreen.class);
			context.waitTicks(3);
			shot(context, "social_02_pastille_groupe");

			// 2. Onglet « Groupe », « Accepter ».
			clickTab(context, InventoryTabs.Tab.GROUP);
			context.waitForScreen(GroupScreen.class);
			context.waitFor(minecraft -> minecraft.gui.screen() instanceof GroupScreen screen && screen.button("accept") != null
				&& screen.receivedList().selected() != null, 100);
			context.waitTicks(2);
			clickGroupButton(context, "accept");
			context.waitFor(minecraft -> ClientGroup.state().group().isPresent(), 100);
			context.waitTicks(5);
			shot(context, "social_03_groupe_rejoint");
			boolean member = server.computeOnServer(s -> GroupRegistry.get(s).book().groupOf(self) != null);
			if (!member) {
				throw new AssertionError("Le serveur ne compte pas le joueur dans le groupe d'Alice");
			}
			context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
			context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);

			// 3. Cargo d'Alice ouvert ; exclu, l'écran se ferme.
			context.getInput().lookAt(CARGO);
			context.waitTicks(2);
			context.getInput().pressKey(options -> options.keyUse);
			context.waitFor(minecraft -> minecraft.gui.screen() != null && minecraft.player.containerMenu != minecraft.player.inventoryMenu, 100);
			context.waitTicks(3);
			shot(context, "social_04_cargo_allie");
			server.runOnServer(s -> act(alice, GroupActionPayload.of(GroupActionPayload.Action.KICK, self)));
			context.waitFor(minecraft -> minecraft.gui.screen() == null && minecraft.player.containerMenu == minecraft.player.inventoryMenu, 60);
			context.waitTicks(3);
			shot(context, "social_05_exclu_ecran_ferme");

			// 4. Réinvité : acceptation par la commande du lien cliquable, sans écran de confirmation.
			server.runOnServer(s -> act(alice, GroupActionPayload.of(GroupActionPayload.Action.INVITE, self)));
			context.waitFor(minecraft -> ClientGroup.badge() == 1, 100);
			context.runOnClient(minecraft -> minecraft.player.connection.sendUnattendedCommand("spacecraft group accept " + group, null));
			context.waitTicks(10);
			boolean confirm = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof ConfirmScreen);
			boolean back = server.computeOnServer(s -> GroupRegistry.get(s).book().groupOf(self) != null);
			if (confirm || !back) {
				throw new AssertionError("Lien d'invitation : écran de confirmation " + confirm + ", membre " + back);
			}

			// 5. Partage d'Alice : pastille « GPS », « Reçus », « Garder ».
			server.runOnServer(s -> {
				PersonalGpsService.resetLimits(ALICE);
				PersonalGpsService.create(alice, new GpsPointCreatePayload(List.of(new GpsPointCreatePayload.Draft("Base d'Alice", "Hangar nord",
					0xFF5555, true, GpsPointCreatePayload.Mode.COORDS, 40.0, -58.0, -30.0))));
				PersonalGps point = PersonalGpsData.get(s).of(ALICE).points().iterator().next();
				GpsShares.resetLimits(ALICE);
				GpsShares.send(alice, new GpsShareSendPayload(point.id(), Optional.empty()));
			});
			context.waitFor(minecraft -> ClientPersonalGps.badge() == 1, 100);
			context.getInput().pressKey(options -> options.keyInventory);
			context.waitForScreen(InventoryScreen.class);
			context.waitTicks(3);
			clickTab(context, InventoryTabs.Tab.GPS);
			context.waitForScreen(GpsScreen.class);
			context.waitTicks(2);
			clickGpsButton(context, "tab_received");
			context.waitFor(minecraft -> minecraft.gui.screen() instanceof GpsScreen screen && screen.shareList().selected() != null, 60);
			context.waitTicks(3);
			shot(context, "social_06_point_recu");
			clickGpsButton(context, "keep");
			context.waitFor(minecraft -> ClientPersonalGps.state().points().stream().anyMatch(point -> point.name().equals("Base d'Alice")), 100);
			clickGpsButton(context, "tab_mine");
			context.waitTicks(5);
			shot(context, "social_07_point_garde");
			String kept = context.computeOnClient(minecraft -> ClientPersonalGps.state().points().stream()
				.filter(point -> point.name().equals("Base d'Alice")).map(point -> point.authorName().orElse("?") + " " + point.position())
				.findFirst().orElse("absent"));
			if (!kept.equals("Alice (40.0, -58.0, -30.0)")) {
				throw new AssertionError("Point gardé : " + kept);
			}

			// 6. Le joueur partage un point à Alice (membre précis).
			clickGpsButton(context, "add_here");
			context.waitFor(minecraft -> ClientPersonalGps.state().points().size() == 2, 100);
			context.waitTicks(3);
			clickGpsButton(context, "share");
			context.waitForScreen(GpsShareScreen.class);
			context.waitTicks(2);
			int[] aliceRow = context.computeOnClient(minecraft -> {
				RowList<GpsShareScreen.Target> targets = ((GpsShareScreen) minecraft.gui.screen()).targetList();
				GpsShareScreen.Target target = targets.items().stream().filter(item -> item.label().equals("Alice")).findFirst()
					.orElseThrow(() -> new AssertionError("Alice absente des destinataires : " + targets.items()));
				return new int[] {targets.x() + 20, targets.rowY(target) + RowList.ROW / 2};
			});
			click(context, aliceRow[0], aliceRow[1]);
			shot(context, "social_08_partage_a_alice");
			double[] button = context.computeOnClient(minecraft -> {
				Button share = ((GpsShareScreen) minecraft.gui.screen()).shareButton();
				return new double[] {share.getX() + share.getWidth() / 2.0, share.getY() + share.getHeight() / 2.0};
			});
			click(context, button[0], button[1]);
			context.waitForScreen(GpsScreen.class);
			context.waitTicks(10);
			String received = server.computeOnServer(s -> PersonalGpsData.get(s).of(ALICE).inbox().stream()
				.map(share -> share.senderName() + ":" + share.point().name()).toList().toString());
			SpaceCraft.LOGGER.info("[SocialTest] boîte d'Alice : {}", received);
			if (!received.contains(name + ":Point")) {
				throw new AssertionError("Partage du joueur absent de la boîte d'Alice : " + received);
			}
			context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
			context.waitTicks(3);
			server.runOnServer(s -> {
				Group current = GroupRegistry.get(s).book().groupOf(ALICE);
				if (current != null) {
					act(alice, GroupActionPayload.of(GroupActionPayload.Action.DISSOLVE));
				}
				s.getPlayerList().remove(alice);
			});
			boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null);
			if (!connected) {
				throw new AssertionError("Le client a été déconnecté du serveur dédié");
			}
		} finally {
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private static void act(ServerPlayer player, GroupActionPayload payload) {
		GroupService.resetLimits(player.getUUID());
		GroupService.handle(player, payload);
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	/** Joueur réel du serveur (pas Alice). */
	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().stream().filter(player -> !player.getUUID().equals(ALICE)).findFirst().orElseThrow();
	}

	private static void shot(ClientGameTestContext context, String name) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTick();
		Shots.take(context, name);
	}

	private static void clickTab(ClientGameTestContext context, InventoryTabs.Tab tab) {
		int[] center = context.computeOnClient(minecraft -> {
			InventoryTabBar bar = InventoryTabs.barOf(minecraft.gui.screen());
			if (bar == null) {
				throw new AssertionError("Pas de barre d'onglets sur " + minecraft.gui.screen());
			}
			return bar.tabCenter(tab);
		});
		click(context, center[0] + 0.5, center[1] + 0.5);
	}

	private static void clickGroupButton(ClientGameTestContext context, String key) {
		double[] at = context.computeOnClient(minecraft -> {
			Button button = minecraft.gui.screen() instanceof GroupScreen screen ? screen.button(key) : null;
			if (button == null) {
				throw new AssertionError("Bouton « " + key + " » absent de " + minecraft.gui.screen());
			}
			return new double[] {button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0};
		});
		click(context, at[0], at[1]);
	}

	private static void clickGpsButton(ClientGameTestContext context, String key) {
		double[] at = context.computeOnClient(minecraft -> {
			Button button = minecraft.gui.screen() instanceof GpsScreen screen ? screen.button(key) : null;
			if (button == null) {
				throw new AssertionError("Bouton « " + key + " » absent de " + minecraft.gui.screen());
			}
			return new double[] {button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0};
		});
		click(context, at[0], at[1]);
	}

	/** Clic gauche au point de l'interface (coordonnées mises à l'échelle). */
	private static void click(ClientGameTestContext context, double guiX, double guiY) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}
}
