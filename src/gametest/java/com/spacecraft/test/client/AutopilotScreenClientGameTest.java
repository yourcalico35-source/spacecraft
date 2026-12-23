package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.remote.RemoteControlScreen;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.remote.autopilot.AutopilotData;
import com.spacecraft.remote.autopilot.AutopilotMode;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Écran de la commande à distance (REMOTE_CONTROL_DESIGN, lot 5 ; captures dans build/run/clientGameTest/screenshots) : un drone
 * assemblé devant le joueur, deux points GPS personnels dans son carnet. L'écran s'ouvre ; « Ajouter » prend le point GPS choisi
 * (le serveur le relit dans le carnet par son identifiant), un point tapé au format GPS est ajouté par Entrée : deux points
 * ({@code remote_06}). Un clic sur « Engager » : le pilote automatique part vers le premier, état « point 1 sur 2 » ({@code remote_07}).
 *
 * <p>Lot 7 : un bloc d'armure d'un autre équipage, assemblé à 30 m devant le drone, est verrouillé (comme par une caméra) : l'écran
 * affiche « Cible : Vaisseau, 30 m », sans son nom, et « Attaquer » s'allume ({@code remote_08}). Un clic sur « Attaquer » engage le
 * mode cible, « Attaque : Vaisseau… » ({@code remote_09}) ; un clic sur « Couper » le rend.
 */
public class AutopilotScreenClientGameTest implements FabricClientGameTest {
	private static final int DRONE_Z = -10;
	private static final BlockPos CONTROL = new BlockPos(0, -57, DRONE_Z - 2);
	/** Cible du lot 7 : un bloc posé au sol, 30 m devant la commande, assemblé puis donné à un autre équipage. */
	private static final BlockPos TARGET = new BlockPos(0, -60, CONTROL.getZ() - 30);
	private static final String TARGET_NAME = "Croiseur-Secret";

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
			server.runCommand("gamemode creative @a");
			buildDrone(server);
			context.waitTicks(5);
			server.runCommand("spacecraft ship assemble 0 -58 " + DRONE_Z);
			context.waitTicks(10);
			server.runCommand("spacecraft ship assemble " + TARGET.getX() + " " + TARGET.getY() + " " + TARGET.getZ());
			context.waitTicks(10);
			server.runCommand("tp @a 0.5 -60 " + (DRONE_Z - 4.5) + " 0 -12");
			server.runOnServer(minecraftServer -> {
				ServerPlayer player = player(minecraftServer);
				PersonalGpsData book = PersonalGpsData.get(minecraftServer);
				book.add(player.getUUID(), gps("Base Alpha", new Vec3(40.5, -20.0, -60.5)));
				book.add(player.getUUID(), gps("Relais Nord", new Vec3(0.5, 10.0, -300.5)));
				PersonalGpsService.send(player);
			});
			context.waitTicks(20);
			world.getConnection().waitForChunksRender();

			boolean opened = server.computeOnServer(minecraftServer -> {
				RemoteControlBlockEntity remote = remote(minecraftServer);
				return remote != null && player(minecraftServer).openMenu(remote).isPresent();
			});
			expect(opened, "écran de la commande à distance non ouvert");
			context.waitForScreen(RemoteControlScreen.class);
			int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
			context.waitFor(minecraft -> ClientBlockScreens.state(containerId) != null, 100);
			context.runOnClient(minecraft -> ClientBlockScreens.send(containerId, RemoteControlBlockEntity.FIELD_SPEED, new ConfigValue.Num(2.0)));

			// Point GPS choisi (le premier par nom), puis point tapé au format GPS, validé par Entrée.
			clickAt(context, minecraft -> screen(minecraft).addGpsButtonCenter());
			context.waitFor(minecraft -> screen(minecraft).shownPoints() == 1, 100);
			clickAt(context, minecraft -> screen(minecraft).typedBoxCenter());
			context.getInput().typeChars("GPS:Avant-poste:120:-30:-80:");
			context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
			context.waitFor(minecraft -> screen(minecraft).shownPoints() == 2, 100);
			String points = server.computeOnServer(minecraftServer -> {
				AutopilotData data = remote(minecraftServer).autopilot();
				return data.points().stream().map(point -> point.name() + "@" + point.position()).toList() + " " + data.speed() + " m/s";
			});
			log("parcours réglé à l'écran : " + points);
			expect(points.equals("[Base Alpha@(40.5, -20.0, -60.5), Avant-poste@(120.0, -30.0, -80.0)] 2.0 m/s"), "parcours : " + points);
			context.waitTicks(3);
			Shots.take(context, "remote_06_autopilote");

			clickAt(context, minecraft -> screen(minecraft).engageButtonCenter());
			context.waitFor(minecraft -> screen(minecraft).shownEngaged(), 100);
			expect(server.computeOnServer(minecraftServer -> {
				RemoteControlBlockEntity remote = remote(minecraftServer);
				ShipEntity ship = remote.ship();
				return remote.autopilot().engaged() && ship != null && ship.control().autopilotEngaged();
			}), "pilote automatique engagé côté serveur");
			context.waitTicks(10);
			Shots.take(context, "remote_07_autopilote_engage");

			clickAt(context, minecraft -> screen(minecraft).engageButtonCenter());
			context.waitFor(minecraft -> !screen(minecraft).shownEngaged(), 100);

			// Lot 7 : cible verrouillée (vaisseau d'un autre équipage), puis « Attaquer ».
			server.runOnServer(minecraftServer -> {
				ShipEntity target = target(minecraftServer);
				RemoteControlBlockEntity remote = remote(minecraftServer);
				expect(target != null && remote != null, "cible assemblée et commande trouvées");
				target.setOwner(UUID.randomUUID(), "Pirate");
				target.setCustomName(net.minecraft.network.chat.Component.literal(TARGET_NAME));
				remote.setTargetLock(TargetLock.ship(target.getUUID(), target.getWorldBounds().getCenter(), Level.OVERWORLD,
					minecraftServer.overworld().getGameTime()));
			});
			context.waitFor(minecraft -> "ship".equals(screen(minecraft).shownTargetKind()), 100);
			context.waitTicks(3);
			Shots.take(context, "remote_08_cible");

			clickAt(context, minecraft -> screen(minecraft).attackButtonCenter());
			context.waitFor(minecraft -> screen(minecraft).shownAttacking(), 100);
			expect(server.computeOnServer(minecraftServer -> {
				RemoteControlBlockEntity remote = remote(minecraftServer);
				return remote.autopilot().engaged() && remote.attacking() && remote.autopilot().mode() == AutopilotMode.TARGET;
			}), "mode cible engagé côté serveur");
			context.waitTicks(10);
			Shots.take(context, "remote_09_attaque");

			clickAt(context, minecraft -> screen(minecraft).engageButtonCenter());
			context.waitFor(minecraft -> !screen(minecraft).shownEngaged(), 100);
			context.runOnClient(minecraft -> minecraft.player.closeContainer());
			context.waitTicks(5);
		}
	}

	private static void buildDrone(TestServerContext server) {
		int z = DRONE_Z;
		server.runCommand("fill -1 -58 " + (z - 2) + " 1 -58 " + (z + 2) + " spacecraft:heavy_armor_block");
		server.runCommand("setblock " + CONTROL.getX() + " " + CONTROL.getY() + " " + CONTROL.getZ() + " spacecraft:remote_control[orientation=north_up]");
		server.runCommand("setblock 1 -57 " + (z - 2) + " spacecraft:antenna");
		server.runCommand("setblock 0 -57 " + (z + 2) + " spacecraft:atmospheric_thruster[orientation=south_up]");
		server.runCommand("setblock -1 -57 " + (z - 2) + " spacecraft:atmospheric_thruster[orientation=north_up]");
		server.runCommand("setblock 0 -58 " + z + " air");
		server.runCommand("setblock 0 -57 " + z + " spacecraft:atmospheric_thruster[orientation=down_north]");
		server.runCommand("setblock 0 -56 " + z + " spacecraft:atmospheric_thruster[orientation=up_north]");
		server.runCommand("setblock -2 -58 " + z + " spacecraft:atmospheric_thruster[orientation=west_up]");
		server.runCommand("setblock 2 -58 " + z + " spacecraft:atmospheric_thruster[orientation=east_up]");
		server.runCommand("setblock -1 -57 " + z + " spacecraft:gyroscope");
		server.runCommand("setblock 1 -57 " + z + " spacecraft:battery[orientation=south_up]");
		server.runOnServer(minecraftServer -> TestBatteries.at(minecraftServer.overworld(), new BlockPos(1, -57, z)).setStored(1.0));
		server.runCommand("setblock " + TARGET.getX() + " " + TARGET.getY() + " " + TARGET.getZ() + " spacecraft:heavy_armor_block");
	}

	/** Vaisseau cible du lot 7 : le seul vaisseau sans commande à distance. */
	private static @Nullable ShipEntity target(MinecraftServer server) {
		RemoteControlBlockEntity remote = remote(server);
		for (ShipEntity ship : ShipManager.get(server.overworld()).ships()) {
			if (remote == null || ship != remote.ship()) {
				return ship;
			}
		}
		return null;
	}

	private static PersonalGps gps(String name, Vec3 position) {
		return new PersonalGps(UUID.randomUUID(), name, "", Level.OVERWORLD, position, 0x75C9F1, true, 0L, Optional.empty(), Optional.empty());
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Commande à distance du drone (le seul vaisseau du monde). */
	private static @Nullable RemoteControlBlockEntity remote(MinecraftServer server) {
		for (ShipEntity ship : ShipManager.get(server.overworld()).ships()) {
			if (ship.blockEntityHost() == null) {
				continue;
			}
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				if (blockEntity instanceof RemoteControlBlockEntity remote) {
					return remote;
				}
			}
		}
		return null;
	}

	private static RemoteControlScreen screen(Minecraft minecraft) {
		if (minecraft.gui.screen() instanceof RemoteControlScreen screen) {
			return screen;
		}
		throw new AssertionError("écran de la commande à distance fermé : " + minecraft.gui.screen());
	}

	/** Clic gauche au point donné en coordonnées de l'interface. */
	private static void clickAt(ClientGameTestContext context, Function<Minecraft, double[]> point) {
		double[] window = context.computeOnClient(minecraft -> {
			double[] gui = point.apply(minecraft);
			return new double[] {gui[0] * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				gui[1] * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTick();
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[AutopilotScreenTest] {}", message);
	}
}
