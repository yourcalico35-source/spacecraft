package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.remote.CameraHud;
import com.spacecraft.client.remote.ClientCameraView;
import com.spacecraft.client.remote.RemoteControlListScreen;
import com.spacecraft.content.block.logic.CameraBlock;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.network.payload.CameraViewPayload;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.camera.CameraDirectory;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraViews;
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
 * Caméra d'une station liée par antenne, de bout en bout côté client (REMOTE_CONTROL_DESIGN, complément D13, lot 6B ; captures dans
 * build/run/clientGameTest/screenshots) : station à {@value #STATION_DISTANCE} m au nord du corps (batterie chargée, antenne « Station
 * Alpha » de 2 km, caméra « Toit » lentille au nord), zone de la station chargée par le serveur. Debout, K sans bloc visé ouvre l'écran
 * des commandes à distance ; onglet « Caméras » : la caméra est listée, liée et chargée, avec sa distance sur la portée ; son bouton ouvre
 * la vue et ferme l'écran. La caméra du jeu se place à l'œil de la caméra de la station (une fois son chunk reçu ; « Liaison… » avant),
 * le panneau montre la liaison ; le corps ne bouge pas côté serveur. Maj ferme la vue : centre de suivi du serveur rendu au chunk du
 * corps, caméra du jeu revenue à l'œil du corps. Puis (revue du lot 6B, BL-1) la zone rendue, la station se décharge ; jointe et
 * regardée, elle n'est que chargée (aucun forceload) : figée, batterie immobile pendant 60 ticks, vue tenue sur son dernier état.
 */
public class CameraViewLinkedClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Distance de la station au nord du corps (m). */
	private static final int STATION_DISTANCE = 600;
	private static final BlockPos BODY = new BlockPos(0, FLOOR_Y, 6);
	private static final BlockPos BATTERY = new BlockPos(0, FLOOR_Y, BODY.getZ() - STATION_DISTANCE);
	private static final BlockPos ANTENNA = BATTERY.above();
	private static final BlockPos CAMERA = BATTERY.east();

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
			// Zone de la station chargée par le serveur, loin de la distance de vue du corps.
			server.runCommand("forceload add -16 " + (BATTERY.getZ() - 16) + " 16 " + (BATTERY.getZ() + 16));
			context.waitTicks(10);
			buildStation(server);
			context.waitTicks(5);
			server.runCommand("tp @a " + BODY.getX() + " " + BODY.getY() + " " + BODY.getZ() + " 180 0");
			context.waitTicks(30);
			world.getConnection().waitForChunksRender();
			Vec3 body = server.computeOnServer(minecraftServer -> player(minecraftServer).position());

			// K sans bloc visé (regard vers le ciel), onglet « Caméras » : la caméra de la station, liée et chargée.
			server.runCommand("tp @a " + BODY.getX() + " " + BODY.getY() + " " + BODY.getZ() + " 180 -90");
			context.waitTicks(5);
			context.getInput().pressKey(ModKeyMappings.TERMINAL);
			context.waitFor(minecraft -> minecraft.gui.screen() instanceof RemoteControlListScreen, 40);
			context.runOnClient(minecraft -> ((RemoteControlListScreen) minecraft.gui.screen()).setTab(RemoteControlListScreen.Tab.CAMERAS));
			context.waitFor(minecraft -> minecraft.gui.screen() instanceof RemoteControlListScreen screen && !screen.cameraEntries().isEmpty()
				&& screen.actionButton(0) != null && screen.actionButton(0).visible, 100);
			String listed = context.computeOnClient(minecraft -> {
				CameraListPayload.Entry entry = ((RemoteControlListScreen) minecraft.gui.screen()).cameraEntries().getFirst();
				if (!(entry.ref() instanceof CameraRef.World ref) || !ref.pos().equals(CAMERA)) {
					return "caméra listée inattendue : " + entry;
				}
				if (entry.local() || !entry.loaded() || !"Toit".equals(entry.name()) || !"Station Alpha".equals(entry.construction())) {
					return "ligne de la caméra : " + entry;
				}
				return Math.abs(entry.distance() - STATION_DISTANCE) > 3 || entry.range() != 2000 ? "distance sur portée : " + entry : null;
			});
			log("onglet « Caméras » : " + (listed == null ? "« Toit — Station Alpha », liée et chargée, ~600 m / 2 km" : listed));
			expect(listed == null, listed);
			Shots.take(context, "camera_08_liste_liee");

			// Bouton de la ligne : la vue s'ouvre, l'écran se ferme.
			clickAt(context, minecraft -> {
				LogicButton button = ((RemoteControlListScreen) minecraft.gui.screen()).actionButton(0);
				return new double[] {button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0};
			});
			context.waitFor(minecraft -> ClientCameraView.isActive(), 60);
			expect(context.computeOnClient(minecraft -> minecraft.gui.screen() == null), "la vue ouverte doit fermer l'écran");
			expect(context.computeOnClient(minecraft -> ClientCameraView.linked()), "vue liée attendue côté client");
			expect(server.computeOnServer(minecraftServer -> CameraViews.isLinked(player(minecraftServer))), "vue liée côté serveur");
			// Chunk de la station reçu (suivi centré sur la caméra) : « Liaison… » jusque-là, puis l'œil de la caméra.
			context.waitFor(minecraft -> ClientCameraView.cameraKnown(), 400);
			world.getConnection().waitForChunksRender(false);
			context.waitTicks(5);
			String eye = context.computeOnClient(minecraft -> {
				if (minecraft.level == null || minecraft.player == null) {
					return "pas de niveau client";
				}
				Vector3d expected = CameraBlock.eyeLocal(CAMERA, CameraBlock.frame(minecraft.level.getBlockState(CAMERA)), new Vector3d());
				Vec3 camera = minecraft.gameRenderer.mainCamera().position();
				double gap = camera.distanceTo(new Vec3(expected.x, expected.y, expected.z));
				if (gap > 0.3) {
					return "caméra " + camera + " loin de l'œil " + expected + " : " + gap + " m";
				}
				if (camera.distanceTo(minecraft.player.position()) < STATION_DISTANCE - 10) {
					return "caméra trop près du corps";
				}
				CameraViewPayload.Link link = ClientCameraView.link();
				if (!"Station Alpha".equals(link.construction()) || link.range() != 2000 || Math.abs(link.distance() - STATION_DISTANCE) > 3.0F) {
					return "liaison montrée : " + link;
				}
				return CameraHud.drawn == 0 ? "panneau de la caméra jamais dessiné" : null;
			});
			log("vue liée : " + (eye == null ? "caméra du jeu à l'œil de « Toit », liaison « Station Alpha » ~600 m / 2 km" : eye));
			expect(eye == null, eye);
			Shots.take(context, "camera_09_vue_liee");
			String still = server.computeOnServer(minecraftServer -> {
				ServerPlayer player = player(minecraftServer);
				double moved = player.position().distanceTo(body);
				return moved > 0.05 ? "le corps a bougé de " + moved + " m pendant la vue" : null;
			});
			expect(still == null, still);

			// Maj : vue fermée, suivi rendu au corps, caméra du jeu à l'œil du corps.
			context.getInput().pressKey(options -> options.keyShift);
			context.waitFor(minecraft -> !ClientCameraView.isActive(), 60);
			context.waitTicks(5);
			expect(!server.computeOnServer(minecraftServer -> CameraViews.isViewing(player(minecraftServer))), "vue encore ouverte côté serveur");
			ChunkPos bodyChunk = ChunkPos.containing(BODY);
			String center = waitForCenter(context, server, bodyChunk, 100);
			log("après Maj : " + (center == null ? "centre de suivi au chunk du corps " + bodyChunk : center));
			expect(center == null, center);
			world.getConnection().waitForChunksRender();
			String back = context.computeOnClient(minecraft -> {
				double gap = minecraft.gameRenderer.mainCamera().position().distanceTo(minecraft.player.getEyePosition(1.0F));
				return gap > 0.5 ? "caméra à " + gap + " m de l'œil du corps après la fin" : null;
			});
			expect(back == null, back);

			// Revue du lot 6B, BL-1 : station seulement chargée, sans forceload qui la simule. Zone rendue, station déchargée ; « Joindre »
			// la charge (ticket de chargement seul), la vue liée la garde chargée : elle reste figée (batterie immobile, aucun bilan), et
			// la vue tient sur son dernier état.
			server.runCommand("forceload remove all");
			String unloaded = waitOnServer(context, server, minecraftServer -> minecraftServer.overworld().getChunkSource()
				.getChunkNow(BATTERY.getX() >> 4, BATTERY.getZ() >> 4) == null ? null : "station encore chargée", 600);
			log("forceload rendu : " + (unloaded == null ? "station déchargée" : unloaded));
			expect(unloaded == null, unloaded);
			int sentBefore = server.computeOnServer(minecraftServer -> CameraDirectory.sent());
			boolean joined = server.computeOnServer(minecraftServer -> RemoteServerHandlers.onCameraRequest(player(minecraftServer),
				CameraViewRequestPayload.join(new CameraRef.World(minecraftServer.overworld().dimension(), ANTENNA))));
			expect(joined, "jointure de la station refusée");
			String listedAgain = waitOnServer(context, server, minecraftServer -> CameraDirectory.sent() > sentBefore ? null
				: "liste pas encore renvoyée après la jointure", 400);
			expect(listedAgain == null, listedAgain);
			CameraViews.Outcome reopened = server.computeOnServer(minecraftServer -> CameraViews.enter(player(minecraftServer),
				new CameraRef.World(minecraftServer.overworld().dimension(), CAMERA)));
			expect(reopened.act(), "vue liée de la station jointe : " + reopened);
			context.waitFor(minecraft -> ClientCameraView.isActive() && ClientCameraView.cameraKnown(), 400);
			// Préparation finie (ticket de préparation rendu au plus tard au bout de 100 ticks) : seule la vue tient la station.
			String alone = waitOnServer(context, server, minecraftServer -> RemotePreload.isPending(player(minecraftServer))
				? "préparation encore en cours" : null, 200);
			expect(alone == null, alone);
			double[] frozen = server.computeOnServer(minecraftServer -> new double[] {TestBatteries.at(minecraftServer.overworld(), BATTERY).stored(),
				minecraftServer.overworld().getGameTime()});
			context.waitTicks(60);
			world.getConnection().waitForChunksRender(false);
			String frozenState = server.computeOnServer(minecraftServer -> {
				var level = minecraftServer.overworld();
				ServerPlayer player = player(minecraftServer);
				if (level.shouldTickBlocksAt(BATTERY)) {
					return "la station simule ses blocs";
				}
				double stored = TestBatteries.at(level, BATTERY).stored();
				if (stored != frozen[0]) {
					return "batterie de la station figée qui bouge : " + frozen[0] + " → " + stored + " MWh";
				}
				if (!(level.getBlockEntity(ANTENNA) instanceof TransmitterBlockEntity antenna) || !antenna.isActiveNow()) {
					return "antenne de la station figée inactive";
				}
				if (!(level.getBlockEntity(CAMERA) instanceof CameraBlockEntity camera) || !camera.isPowered()) {
					return "caméra de la station figée non alimentée";
				}
				return CameraViews.isLinked(player) ? null : "vue liée fermée sur la station figée";
			});
			log("station seulement chargée : " + (frozenState == null ? "figée (batterie à " + frozen[0] + " MWh pendant 60 ticks), vue tenue" : frozenState));
			expect(frozenState == null, frozenState);
			Shots.take(context, "camera_10_station_figee");
			server.runOnServer(minecraftServer -> CameraViews.exit(player(minecraftServer)));
			context.waitFor(minecraft -> !ClientCameraView.isActive(), 60);
			server.runCommand("forceload remove all");
		}
	}

	/** Attend jusqu'à {@code ticks} ticks que {@code check} (côté serveur) rende null ; sinon, son dernier message. */
	private static @Nullable String waitOnServer(ClientGameTestContext context, TestServerContext server,
		Function<MinecraftServer, @Nullable String> check, int ticks) {
		String last = null;
		for (int tick = 0; tick < ticks; tick++) {
			last = server.computeOnServer(check::apply);
			if (last == null) {
				return null;
			}
			context.waitTick();
		}
		return last;
	}

	/** Station : batterie chargée, antenne « Station Alpha » (2 km) au-dessus, caméra « Toit » à l'est, lentille au nord. */
	private static void buildStation(TestServerContext server) {
		server.runCommand("setblock " + BATTERY.getX() + " " + BATTERY.getY() + " " + BATTERY.getZ() + " spacecraft:battery");
		server.runCommand("setblock " + ANTENNA.getX() + " " + ANTENNA.getY() + " " + ANTENNA.getZ() + " spacecraft:antenna");
		server.runCommand("setblock " + CAMERA.getX() + " " + CAMERA.getY() + " " + CAMERA.getZ() + " spacecraft:camera[orientation=north_up]");
		server.runOnServer(minecraftServer -> {
			var level = minecraftServer.overworld();
			TestBatteries.at(level, BATTERY).setStored(1.0);
			if (!(level.getBlockEntity(ANTENNA) instanceof TransmitterBlockEntity antenna)) {
				throw new AssertionError("pas d'antenne en " + ANTENNA.toShortString());
			}
			antenna.configure(null, "Station Alpha", 2000, true);
			if (!(level.getBlockEntity(CAMERA) instanceof CameraBlockEntity camera)) {
				throw new AssertionError("pas de caméra en " + CAMERA.toShortString());
			}
			camera.setCustomName("Toit");
		});
	}

	private static @Nullable String waitForCenter(ClientGameTestContext context, TestServerContext server, ChunkPos wanted, int ticks) {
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

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static void expect(boolean condition, @Nullable String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[CameraViewLinkedTest] {}", message);
	}
}
