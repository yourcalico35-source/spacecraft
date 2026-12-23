package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

/**
 * Casser oui, fouiller non (docs/OWNERSHIP.md) sur un vrai serveur dédié (connexion réseau, protection active en mode
 * automatique, joueur non opérateur) : un coffre vanilla et un cargo du mod posés par « Alice » (hors ligne), pleins.
 * <ol>
 *   <li>clic droit du joueur sur le coffre : aucun écran, aucun menu reçu, le couvercle reste fermé côté client, message
 *       « Ce conteneur appartient à Alice… » dans la barre d'action ({@code propriete_01_coffre_refuse}) ;</li>
 *   <li>même chose sur le cargo du mod ({@code propriete_02_cargo_refuse}) ;</li>
 *   <li>le joueur rejoint l'équipe d'Alice ({@code /team}) : le coffre et le cargo s'ouvrent ({@code propriete_03},
 *       {@code propriete_04}).</li>
 * </ol>
 */
public class OwnershipDedicatedClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos CHEST = new BlockPos(0, FLOOR_Y, -3);
	private static final BlockPos CARGO = new BlockPos(2, FLOOR_Y, -3);
	private static final UUID ALICE = UUID.fromString("6f1d0c8e-3b52-4c1a-9f0e-a11ce0000001");
	private static final String TEAM = "equipage_alice";
	/** Messages de barre d'action reçus par le client. */
	private static final List<String> OVERLAYS = new CopyOnWriteArrayList<>();
	private static boolean listening;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		if (!listening) {
			listening = true;
			ClientReceiveMessageEvents.GAME.register((Component message, boolean overlay) -> {
				if (overlay) {
					OVERLAYS.add(message.getString());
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
			server.runCommand("deop " + name);
			server.runCommand("setblock " + pos(CHEST) + " minecraft:chest[facing=south]");
			server.runCommand("setblock " + pos(CARGO) + " spacecraft:small_cargo_container");
			server.runCommand("tp @a 1.0 " + FLOOR_Y + " 0.5 180 30");
			context.waitTicks(10);
			server.runOnServer(s -> {
				ServerLevel level = s.overworld();
				if (!AccessRules.active(s)) {
					throw new AssertionError("Protection d'accès inactive sur le serveur dédié");
				}
				if (player(s).permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
					throw new AssertionError("Le joueur de test est opérateur : il aurait accès à tout");
				}
				if (!(level.getBlockEntity(CHEST) instanceof ChestBlockEntity chest)
					|| !(level.getBlockEntity(CARGO) instanceof CargoContainerBlockEntity cargo)) {
					throw new AssertionError("Coffre ou cargo absent");
				}
				// Alice a déjà joué sur ce serveur : son nom est dans le cache des profils (nom affiché et équipe du poseur d'un
				// bloc du mod, qui ne garde que son UUID).
				s.services().nameToIdCache().add(new NameAndId(ALICE, "Alice"));
				((Container) chest).setItem(0, new ItemStack(Items.DIAMOND, 5));
				ContainerOwnership.setOwner(chest, new BlockOwner(ALICE, "Alice"));
				cargo.setItem(0, new ItemStack(Items.EMERALD, 7));
				cargo.setPlacer(ALICE);
			});
			connection.waitForChunksRender();

			refused(context, CHEST, "propriete_01_coffre_refuse");
			refused(context, CARGO, "propriete_02_cargo_refuse");

			server.runCommand("team add " + TEAM);
			server.runCommand("team join " + TEAM + " " + name);
			server.runCommand("team join " + TEAM + " Alice");
			context.waitTicks(5);
			opened(context, CHEST, "propriete_03_coffre_allie");
			opened(context, CARGO, "propriete_04_cargo_allie");
			server.runCommand("team remove " + TEAM);

			boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null
				&& minecraft.level != null);
			if (!connected) {
				throw new AssertionError("Le client a été déconnecté du serveur dédié");
			}
		} finally {
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Clic droit refusé : ni écran ni menu côté client, couvercle fermé, refus nommant Alice dans la barre d'action. */
	private static void refused(ClientGameTestContext context, BlockPos target, String shot) {
		OVERLAYS.clear();
		context.getInput().lookAt(target);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(10);
		String state = context.computeOnClient(minecraft -> describe(minecraft, target));
		SpaceCraft.LOGGER.info("[OwnershipTest] {} : {} ; messages {}", shot, state, OVERLAYS);
		Shots.take(context, shot);
		if (!state.equals("fermé")) {
			throw new AssertionError(shot + " : " + state);
		}
		if (OVERLAYS.stream().noneMatch(message -> message.contains("Alice"))) {
			throw new AssertionError(shot + " : refus non affiché (" + OVERLAYS + ")");
		}
	}

	/** Clic droit permis (allié) : l'écran du conteneur s'ouvre ; refermé ensuite. */
	private static void opened(ClientGameTestContext context, BlockPos target, String shot) {
		context.getInput().lookAt(target);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitFor(minecraft -> minecraft.gui.screen() != null && minecraft.player.containerMenu != minecraft.player.inventoryMenu, 100);
		context.waitTicks(3);
		Shots.take(context, shot);
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(3);
	}

	/** « fermé » si aucun écran ni menu n'est ouvert et que le couvercle d'un coffre visé ne bouge pas ; sinon ce qui est ouvert. */
	private static String describe(Minecraft minecraft, BlockPos target) {
		if (minecraft.gui.screen() != null) {
			return "écran ouvert : " + minecraft.gui.screen().getClass().getSimpleName();
		}
		if (minecraft.player.containerMenu != minecraft.player.inventoryMenu) {
			return "menu ouvert : " + minecraft.player.containerMenu.getClass().getSimpleName();
		}
		if (minecraft.level.getBlockEntity(target) instanceof ChestBlockEntity chest && chest.getOpenNess(1.0F) > 0.0F) {
			return "couvercle ouvert : " + chest.getOpenNess(1.0F);
		}
		return "fermé";
	}
}
