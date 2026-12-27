package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.remote.RemoteControlListScreen;
import com.spacecraft.client.remote.RemoteFrame;
import com.spacecraft.client.remote.RemoteHud;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.Locale;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Commande à distance de bout en bout, côté client (REMOTE_CONTROL_DESIGN, lot 4, étape 9 ; captures dans
 * build/run/clientGameTest/screenshots) : un drone (commande à distance, antenne, batterie chargée, gyroscope, six propulseurs) est
 * assemblé à 300 m du joueur ; K sans bloc visé ouvre la liste des drones ; un clic sur la ligne prend les commandes. La caméra passe
 * à l'œil de la commande à distance, à plus de 250 m du corps, avec le panneau du drone. 40 ticks de ZQSD et Espace : le drone
 * bouge, le corps non (serveur). F5 : orbite autour du drone. Maj : fin de session des deux côtés, centre de suivi du serveur rendu
 * au chunk du corps. Budget du fournisseur de cadre : médiane ≤ {@value #FRAME_BUDGET_MICROS} µs par image en régime établi, jugée en
 * dernier (un dépassement ne cache pas la fin de session).
 */
public class RemoteViewClientGameTest implements FabricClientGameTest {
	/** Budget du fournisseur « vue déportée » par image (médiane), µs (référence : 11,6 µs pour l'orbite au poste). */
	static final double FRAME_BUDGET_MICROS = 15.0;
	/** Séries de 256 images avant la mesure, comme pour l'orbite au poste ({@link CameraOrbitClientGameTest}) : le JIT a fini. */
	private static final int WARMUP_ROUNDS = 24;
	/** Le drone est construit à ce z (le corps reste en z = 6) : 306 m. */
	private static final int DRONE_Z = -300;
	private static final BlockPos BODY = new BlockPos(0, -57, 6);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.options.setCameraType(CameraType.FIRST_PERSON);
		});
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamemode creative @a");
			// Zone du drone chargée par le serveur, le corps loin : la ligne est « chargée » (prise en main directe).
			server.runCommand("forceload add -32 " + (DRONE_Z - 32) + " 32 " + (DRONE_Z + 32));
			server.runCommand("tp @a 0 -57 " + (DRONE_Z + 8) + " 180 10");
			context.waitTicks(20);
			buildDrone(server);
			context.waitTicks(5);
			server.runCommand("spacecraft ship assemble 0 -58 " + DRONE_Z);
			context.waitTicks(10);
			int droneId = server.computeOnServer(minecraftServer -> {
				ShipEntity ship = ShipManager.get(minecraftServer.overworld()).ships().iterator().next();
				return ship.getId();
			});
			// Retour au corps, regard vers le ciel : K ne vise aucun bloc.
			server.runCommand("tp @a " + BODY.getX() + " " + BODY.getY() + " " + BODY.getZ() + " 0 -90");
			context.waitTicks(20);
			world.getConnection().waitForChunksRender();

			openList(context);
			Shots.take(context, "remote_01_liste");

			// Prise en main depuis la ligne.
			clickAt(context, minecraft -> {
				LogicButton button = ((RemoteControlListScreen) minecraft.gui.screen()).actionButton(0);
				return new double[] {button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0};
			});
			context.waitFor(minecraft -> ClientRemoteView.hasSession() && ClientRemoteView.drone() != null
				&& ClientRemoteView.drone().getClientExtension() instanceof ClientShipState, 400);
			expect(context.computeOnClient(minecraft -> minecraft.gui.screen() == null), "la session ouverte doit fermer la liste");
			expect(context.computeOnClient(minecraft -> ClientRemoteView.droneId()) == droneId, "drone de la session ≠ drone construit");
			expect(server.computeOnServer(minecraftServer -> RemoteSessions.hasSession(player(minecraftServer))), "session côté serveur");
			context.waitTicks(10);
			// Pendant la vue, le serveur ne charge autour du drone que son ticket (plafonné à ShipSettings.maxTicketRadius) : on attend le
			// rendu des chunks reçus, pas tous ceux de la distance de vue.
			world.getConnection().waitForChunksRender(false);
			context.runOnClient(minecraft -> RemoteFrame.resetStats());
			context.waitTicks(5);

			String eye = context.computeOnClient(minecraft -> {
				Vec3 camera = minecraft.gameRenderer.mainCamera().position();
				ShipEntity drone = ClientRemoteView.drone();
				Vector3d local = RemoteFrame.eyeLocal(ClientRemoteView.remotePos(), RemoteFrame.orientation(drone, ClientRemoteView.remotePos()),
					new Vector3d());
				Vector3d expected = ((ClientShipState) drone.getClientExtension()).renderTransform(1.0F).localToWorld(local, new Vector3d());
				double gap = camera.distanceTo(new Vec3(expected.x, expected.y, expected.z));
				double fromBody = camera.distanceTo(minecraft.player.position());
				if (gap > 0.5) {
					return "caméra " + camera + " loin de l'œil de la commande " + expected + " : " + gap + " m";
				}
				if (fromBody < 250.0) {
					return "caméra à " + fromBody + " m du corps seulement";
				}
				if (RemoteHud.drawn == 0) {
					return "panneau du drone jamais dessiné";
				}
				return null;
			});
			log("vue depuis le drone : " + (eye == null ? "caméra à l'œil de la commande, panneau dessiné" : eye));
			expect(eye == null, eye);
			Shots.take(context, "remote_02_vue_drone");

			// 40 ticks de ZQSD (avant) et Espace (monter) : le drone vole, le corps ne bouge pas.
			Vec3 bodyBefore = server.computeOnServer(minecraftServer -> player(minecraftServer).position());
			Vec3 droneBefore = server.computeOnServer(minecraftServer -> drone(minecraftServer, droneId).position());
			context.getInput().holdKey(options -> options.keyUp);
			context.getInput().holdKey(options -> options.keyJump);
			context.waitTicks(40);
			context.getInput().releaseKey(options -> options.keyUp);
			context.getInput().releaseKey(options -> options.keyJump);
			context.waitTicks(2);
			Vec3 bodyAfter = server.computeOnServer(minecraftServer -> player(minecraftServer).position());
			Vec3 droneAfter = server.computeOnServer(minecraftServer -> drone(minecraftServer, droneId).position());
			log(String.format(Locale.ROOT, "après 40 ticks de ZQSD : corps déplacé de %.4f m, drone de %.2f m", bodyAfter.distanceTo(bodyBefore),
				droneAfter.distanceTo(droneBefore)));
			expect(bodyAfter.distanceTo(bodyBefore) < 0.01, "le corps a bougé pendant la vue déportée : " + bodyBefore + " → " + bodyAfter);
			expect(droneAfter.distanceTo(droneBefore) > 0.5, "le drone n'a pas bougé : " + droneBefore + " → " + droneAfter);
			expect(server.computeOnServer(minecraftServer -> RemoteSessions.hasSession(player(minecraftServer))), "session perdue en vol");
			world.getConnection().waitForChunksRender(false);
			Shots.take(context, "remote_03_vol");

			// F5 : orbite autour du drone (cible véhicule).
			context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
			context.waitTicks(3);
			context.runOnClient(minecraft -> OrbitCamera.settle());
			context.waitTicks(3);
			String orbit = context.computeOnClient(minecraft -> {
				if (!OrbitCamera.isActive()) {
					return "caméra orbitale inactive";
				}
				if (OrbitCamera.targetShipId() != droneId || !OrbitCamera.isVehicle()) {
					return "cible de l'orbite : vaisseau " + OrbitCamera.targetShipId() + ", véhicule " + OrbitCamera.isVehicle();
				}
				Vec3 pivot = new Vec3(OrbitCamera.pivotX(), OrbitCamera.pivotY(), OrbitCamera.pivotZ());
				double toDrone = pivot.distanceTo(ClientRemoteView.drone().position());
				return toDrone > 6.0 ? "pivot de l'orbite à " + toDrone + " m du drone" : null;
			});
			log("F5 : " + (orbit == null ? "orbite autour du drone" : orbit));
			expect(orbit == null, orbit);
			world.getConnection().waitForChunksRender(false);
			Shots.take(context, "remote_04_orbite");
			context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
			context.waitTicks(3);

			RemoteFrame.Stats cold = context.computeOnClient(minecraft -> RemoteFrame.stats());
			for (int round = 0; round < WARMUP_ROUNDS; round++) {
				measure(context);
			}
			RemoteFrame.Stats stats = measure(context);
			double p50 = stats.p50Nanos() / 1000.0;
			log(String.format(Locale.ROOT, "fournisseur de cadre : premières images, médiane %.2f µs (%d) ; après %d séries de 256 : %d images, "
				+ "médiane %.2f µs, maximum %.2f µs (budget %.0f µs)", cold.p50Nanos() / 1000.0, cold.frames(), WARMUP_ROUNDS, stats.frames(), p50,
				stats.maxNanos() / 1000.0, FRAME_BUDGET_MICROS));

			// Maj : fin de session, caméra et centre de suivi rendus au corps.
			context.getInput().pressKey(options -> options.keyShift);
			context.waitFor(minecraft -> !ClientRemoteView.hasSession(), 60);
			context.waitTicks(5);
			expect(!server.computeOnServer(minecraftServer -> RemoteSessions.hasSession(player(minecraftServer))), "session encore ouverte côté serveur");
			ChunkPos bodyChunk = ChunkPos.containing(BODY);
			String center = waitForCenter(context, server, bodyChunk, 100);
			log("après Maj : " + (center == null ? "centre de suivi au chunk du corps " + bodyChunk : center));
			expect(center == null, center);
			world.getConnection().waitForChunksRender();
			String back = context.computeOnClient(minecraft -> {
				double gap = minecraft.gameRenderer.mainCamera().position().distanceTo(minecraft.player.getEyePosition(1.0F));
				return gap > 0.5 ? "caméra à " + gap + " m de l'œil du corps après la fin" : PilotView.isCommanding() ? "commande encore active" : null;
			});
			expect(back == null, back);
			Shots.take(context, "remote_05_retour");
			server.runCommand("forceload remove all");
			expect(p50 <= FRAME_BUDGET_MICROS, "fournisseur de cadre trop lent : médiane " + p50 + " µs > " + FRAME_BUDGET_MICROS + " µs");
		}
	}

	/** Durées du fournisseur de cadre sur 256 images neuves. */
	private static RemoteFrame.Stats measure(ClientGameTestContext context) {
		context.runOnClient(minecraft -> RemoteFrame.resetStats());
		context.waitFor(minecraft -> RemoteFrame.stats().frames() >= 256, 400);
		return context.computeOnClient(minecraft -> RemoteFrame.stats());
	}

	/** K sans bloc visé : écran des commandes à distance, liste reçue avec au moins une ligne chargée. */
	private static void openList(ClientGameTestContext context) {
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof RemoteControlListScreen, 40);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof RemoteControlListScreen screen && !screen.lines().isEmpty()
			&& screen.actionButton(0) != null, 100);
		String line = context.computeOnClient(minecraft -> {
			RemoteControlListScreen screen = (RemoteControlListScreen) minecraft.gui.screen();
			return screen.lines().getFirst().toString();
		});
		log("liste : " + line);
		expect(context.computeOnClient(minecraft -> ((RemoteControlListScreen) minecraft.gui.screen()).lines().getFirst().loaded()),
			"le drone de la zone chargée doit être « chargé » : " + line);
		context.waitTicks(2);
	}

	private static @Nullable String waitForCenter(ClientGameTestContext context, TestServerContext server, ChunkPos wanted,
		int ticks) {
		String last = null;
		for (int tick = 0; tick < ticks; tick++) {
			last = server.computeOnServer(minecraftServer -> {
				ServerPlayer player = player(minecraftServer);
				ChunkPos center = player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned positioned ? positioned.center() : null;
				if (RemoteView.hasView(player)) {
					return "vue déportée encore ouverte";
				}
				return wanted.equals(center) ? null : "centre de suivi " + center + " ≠ chunk du corps " + wanted;
			});
			if (last == null) {
				return null;
			}
			context.waitTick();
		}
		return last;
	}

	/**
	 * Drone au sol plat, en z = {@value #DRONE_Z} : plancher 3×5 d'armure lourde, commande à distance à l'avant (regard au nord), antenne
	 * à côté, propulseurs sur les 6 directions, gyroscope, batterie chargée.
	 */
	private static void buildDrone(TestServerContext server) {
		int z = DRONE_Z;
		server.runCommand("fill -1 -58 " + (z - 2) + " 1 -58 " + (z + 2) + " spacecraft:heavy_armor_block");
		server.runCommand("setblock 0 -57 " + (z - 2) + " spacecraft:remote_control[orientation=north_up]");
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
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static ShipEntity drone(MinecraftServer server, int id) {
		if (server.overworld().getEntity(id) instanceof ShipEntity ship) {
			return ship;
		}
		throw new AssertionError("drone " + id + " introuvable sur le serveur");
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
		SpaceCraft.LOGGER.info("[RemoteViewTest] {}", message);
	}
}
