package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.remote.ClientCameraView;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.remote.RemoteHud;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.payload.RemoteRequestPayload;
import com.spacecraft.network.payload.RemoteViewPayload;
import com.spacecraft.remote.AntennaLink;
import com.spacecraft.remote.RemoteEnd;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.camera.CameraViewEnd;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.Locale;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Corps du pilote distant, côté client, drone à 40 m (revue du lot 4, I-1 et I-5) : le corps est dans le rayon des chunks du client,
 * qui le simule pour de bon (contrairement au drone à 306 m de {@link RemoteViewClientGameTest}).
 * <ul>
 *   <li>I-4 : la main (pioche tenue) est masquée au point commun des rendus de la main, vanilla et Iris, pendant la vue seulement.</li>
 *   <li>I-5, corps à pied : 40 ticks de ZQSD et Espace, le drone vole ; le corps ne bouge pas (position du serveur), la session tient
 *       et ne finit pas par {@link RemoteEnd#BODY_MOVED}.</li>
 *   <li>I-1, corps assis à un siège du monde : Maj tenu plusieurs ticks rend la main ; le {@code END} arrive pendant que Maj est tenu,
 *       une répétition du clavier le repose : le corps reste assis, pendant et après. Maj lâché puis appuyé de nouveau : il se lève (le
 *       masque est levé).</li>
 *   <li>I-1, accroupi en mode « basculer » : l'appui qui rend la main bascule Maj ; après le {@code END}, le corps reste assis, même
 *       si Maj reste tenu et que les répétitions du clavier l'ont laissé basculé.</li>
 *   <li>Caméra du drone ouverte depuis la session, Maj tenu avec les répétitions du clavier ({@link #repeatShift}) : la caméra se
 *       ferme, la session continue, y compris quand une répétition attend encore au relâchement ; Maj lâché puis appuyé de nouveau
 *       rend la main ({@link #cameraFromSession}, en mode tenu puis en mode « basculer »).</li>
 *   <li>Maj tenu depuis avant la session (corps accroupi) : ni ses répétitions ni son relâchement ne rendent la main
 *       ({@link #shiftHeldThroughStart}).</li>
 *   <li>Mineurs : distance du panneau mesurée par le serveur, relevés à l'œil du drone, panneau sous une barre de boss
 *       ({@link #readings}) ; changement de drone sans vue du corps ({@link #switchDrones}).</li>
 * </ul>
 */
public class RemoteViewBodyClientGameTest implements FabricClientGameTest {
	/** Le drone est construit à ce z (le corps reste en z = 6) : 40 m. */
	private static final int DRONE_Z = -34;
	/** Second drone, hors de la distance de vue du client (306 m), pour le changement de drone (revue du lot 4, SWITCHED). */
	private static final int FAR_Z = -300;
	private static final BlockPos BODY = new BlockPos(0, -57, 6);
	/** Siège du monde du corps, sur une dalle d'armure posée sur l'herbe. */
	private static final BlockPos SEAT = new BlockPos(3, -59, 6);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.options.setCameraType(CameraType.FIRST_PERSON);
		});
		boolean toggleBefore = context.computeOnClient(minecraft -> minecraft.options.toggleCrouch().get());
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamemode creative @a");
			server.runCommand("tp @a 0 -57 " + (DRONE_Z + 8) + " 180 10");
			context.waitTicks(20);
			buildDrone(server, DRONE_Z);
			// Caméra du drone proche (lentille au nord), pour la vue ouverte depuis la session.
			server.runCommand("setblock 1 -57 " + (DRONE_Z + 1) + " spacecraft:camera[orientation=north_up]");
			server.runCommand("setblock " + SEAT.getX() + " " + (SEAT.getY() - 1) + " " + SEAT.getZ() + " spacecraft:light_armor_block");
			server.runCommand("setblock " + SEAT.getX() + " " + SEAT.getY() + " " + SEAT.getZ() + " spacecraft:pilot_seat[facing=north]");
			context.waitTicks(5);
			server.runCommand("spacecraft ship assemble 0 -58 " + DRONE_Z);
			context.waitTicks(10);
			int droneId = server.computeOnServer(minecraftServer -> ShipManager.get(minecraftServer.overworld()).ships().iterator().next().getId());
			server.runCommand("forceload add -32 " + (FAR_Z - 32) + " 32 " + (FAR_Z + 32));
			context.waitTicks(40);
			buildDrone(server, FAR_Z);
			context.waitTicks(5);
			server.runCommand("spacecraft ship assemble 0 -58 " + FAR_Z);
			context.waitTicks(10);
			int farId = server.computeOnServer(minecraftServer -> {
				for (ShipEntity ship : ShipManager.get(minecraftServer.overworld()).ships()) {
					if (ship.getId() != droneId) {
						return ship.getId();
					}
				}
				throw new AssertionError("second drone non assemblé");
			});
			server.runCommand("tp @a " + BODY.getX() + " " + BODY.getY() + " " + BODY.getZ() + " 0 0");
			context.waitTicks(20);
			world.getConnection().waitForChunksRender();

			// I-5 : corps à pied, drone à 40 m ; I-4 : un objet en main.
			server.runCommand("item replace entity @a weapon.mainhand with minecraft:iron_pickaxe");
			int handsBefore = context.computeOnClient(minecraft -> ClientRemoteView.handsHidden);
			context.waitTicks(5);
			expect(context.computeOnClient(minecraft -> ClientRemoteView.handsHidden) == handsBefore, "main masquée hors session");
			take(context, server, droneId);
			ChunkPos bodyChunk = ChunkPos.containing(BODY);
			expect(context.computeOnClient(minecraft -> minecraft.level.hasChunk(bodyChunk.x(), bodyChunk.z())),
				"le chunk du corps doit rester chargé chez le client (drone à 40 m)");
			int handsAtTake = context.computeOnClient(minecraft -> ClientRemoteView.handsHidden);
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
			Vec3 clientBody = context.computeOnClient(minecraft -> minecraft.player.position());
			log(String.format(Locale.ROOT, "drone à 40 m, 40 ticks de ZQSD : corps déplacé de %.4f m (client à %.4f m du serveur), drone de %.2f m",
				bodyAfter.distanceTo(bodyBefore), clientBody.distanceTo(bodyAfter), droneAfter.distanceTo(droneBefore)));
			int handsHidden = context.computeOnClient(minecraft -> ClientRemoteView.handsHidden) - handsAtTake;
			log("main masquée dans " + handsHidden + " images en 40 ticks de vue déportée");
			expect(handsHidden > 0, "la main n'est jamais passée par ItemInHandRenderer#submitHandsWithItems pendant la vue");
			expect(bodyAfter.distanceTo(bodyBefore) < 0.01, "le corps a bougé pendant la vue déportée : " + bodyBefore + " → " + bodyAfter);
			expect(droneAfter.distanceTo(droneBefore) > 0.5, "le drone n'a pas bougé : " + droneBefore + " → " + droneAfter);
			expect(server.computeOnServer(minecraftServer -> RemoteSessions.hasSession(player(minecraftServer))), "session perdue en vol");
			expect(context.computeOnClient(minecraft -> ClientRemoteView.hasSession() && ClientRemoteView.lastEnd() == null),
				"la session ne doit pas finir (BODY_MOVED : " + context.computeOnClient(minecraft -> ClientRemoteView.lastEnd()) + ")");
			readings(context, server, droneId);
			toolbars(context, server, droneId);
			// Revue du lot 5 (reste du lot 4) : E n'ouvre pas l'inventaire en session.
			context.getInput().pressKey(options -> options.keyInventory);
			context.waitTicks(3);
			expect(!context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof AbstractContainerScreen<?>),
				"E a ouvert l'inventaire en session");
			context.getInput().pressKey(options -> options.keyShift);
			context.waitFor(minecraft -> !ClientRemoteView.hasSession(), 60);
			expect(context.computeOnClient(minecraft -> ClientRemoteView.lastEnd()) == RemoteEnd.RELEASED, "fin à pied : main rendue");
			context.waitTicks(2);
			int handsAfterEnd = context.computeOnClient(minecraft -> ClientRemoteView.handsHidden);
			context.waitTicks(8);
			expect(context.computeOnClient(minecraft -> ClientRemoteView.handsHidden) == handsAfterEnd, "main encore masquée après la session");

			// I-1 : corps assis, Maj tenu pendant la fin de session (et répété par le clavier).
			sit(context, server);
			take(context, server, droneId);
			context.getInput().holdKey(options -> options.keyShift);
			context.waitFor(minecraft -> !ClientRemoteView.hasSession(), 60);
			expect(context.computeOnClient(minecraft -> ClientRemoteView.lastEnd()) == RemoteEnd.RELEASED, "Maj : main rendue");
			for (int tick = 0; tick < 12; tick++) {
				if (tick % 3 == 0) {
					repeatShift(context);
				}
				context.waitTick();
				expect(seated(server), "Maj tenu après la fin de session : le corps s'est levé (tick " + tick + ")");
			}
			context.getInput().releaseKey(options -> options.keyShift);
			context.waitTicks(5);
			expect(seated(server), "Maj lâché : le corps doit rester assis");
			// Nouvel appui tenu (un appui bref, plus court qu'un tick, ne lève personne, en vanilla non plus).
			context.getInput().holdKey(options -> options.keyShift);
			context.waitTicks(5);
			context.getInput().releaseKey(options -> options.keyShift);
			expect(!seated(server), "nouvel appui de Maj hors session : le corps doit se lever (masque levé)");
			context.waitTicks(5);

			// I-1 : accroupi en mode « basculer » : l'appui qui rend la main ne laisse pas Maj basculé.
			context.runOnClient(minecraft -> minecraft.options.toggleCrouch().set(true));
			// Délai de remontée après la descente (WorldSeats.BOARDING_COOLDOWN_TICKS).
			context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
			sit(context, server);
			for (boolean screen : new boolean[] {false, true}) {
				String with = screen ? ", écran ouvert" : "";
				take(context, server, droneId);
				context.getInput().holdKey(options -> options.keyShift);
				context.waitFor(minecraft -> !ClientRemoteView.hasSession(), 60);
				// Maj encore tenu : chaque répétition du clavier inverse la touche basculée ; trois la laissent enfoncée au relâchement.
				for (int repeat = 0; repeat < 3; repeat++) {
					repeatShift(context);
					context.waitTicks(2);
					expect(seated(server), "accroupi basculé, Maj tenu : le corps s'est levé (répétition " + repeat + ")");
				}
				if (screen) {
					// Un écran s'ouvre pendant que Maj est tenu : vanilla lève la bascule, et la reposera à la fermeture.
					context.runOnClient(minecraft -> minecraft.gui.setScreen(new ChatScreen("", false)));
					context.waitTicks(2);
				}
				context.getInput().releaseKey(options -> options.keyShift);
				if (screen) {
					context.waitTicks(3);
					context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
				}
				context.waitTicks(10);
				expect(seated(server), "accroupi basculé" + with + " : le corps doit rester assis après la fin de session");
				expect(!context.computeOnClient(minecraft -> minecraft.options.keyShift.isDown()), "Maj basculé encore enfoncé après la fin" + with);
			}
			context.getInput().pressKey(options -> options.keyShift);
			context.waitTicks(5);
			expect(!seated(server), "appui suivant en mode « basculer » : le corps doit se lever");
			log("Maj tenu, répété ou basculé pendant la fin de session : le corps reste assis ; l'appui suivant le lève");
			context.runOnClient(minecraft -> {
				minecraft.options.toggleCrouch().set(false);
				// L'appui qui a levé le joueur a laissé la touche basculée : relâchée avec le retour au mode tenu.
				minecraft.options.keyShift.setDown(false);
			});
			context.waitTicks(10);
			cameraFromSession(context, server, droneId, false);
			cameraFromSession(context, server, droneId, true);
			shiftHeldThroughStart(context, server, droneId);
			switchDrones(context, server, droneId, farId);
		} finally {
			context.runOnClient(minecraft -> minecraft.options.toggleCrouch().set(toggleBefore));
		}
	}

	/** Prise en main du drone par le paquet du client (côté serveur), attendue des deux côtés, drone reçu. */
	private static void take(ClientGameTestContext context, TestServerContext server, int droneId) {
		boolean accepted = server.computeOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			ShipEntity ship = drone(minecraftServer, droneId);
			RateLimits.forget(player);
			return RemoteServerHandlers.onRequest(player, RemoteRequestPayload.take(droneId, ship.seats().firstRemoteControl()));
		});
		expect(accepted, "prise en main refusée");
		context.waitFor(minecraft -> ClientRemoteView.hasSession() && ClientRemoteView.drone() != null
			&& ClientRemoteView.drone().getClientExtension() instanceof ClientShipState, 400);
		expect(server.computeOnServer(minecraftServer -> RemoteSessions.hasSession(player(minecraftServer))), "session côté serveur");
		context.waitTicks(5);
	}

	/**
	 * Revue du lot 4, mineurs : le panneau montre la distance du corps à l'antenne mesurée par le serveur ; les relevés qui suivent la
	 * vue partent de l'œil du drone ; le panneau passe sous une barre de boss.
	 */
	private static void readings(ClientGameTestContext context, TestServerContext server, int droneId) {
		// Drone arrêté par ses amortisseurs, contrôle périodique passé.
		context.waitTicks(40);
		double serverDistance = server.computeOnServer(minecraftServer -> {
			AntennaLink.Coverage coverage = AntennaLink.coverage(drone(minecraftServer, droneId).blockEntityHost().context(),
				player(minecraftServer).position());
			return coverage == null ? -1.0 : coverage.distance();
		});
		double shown = context.computeOnClient(minecraft -> (double) ClientRemoteView.distance());
		log(String.format(Locale.ROOT, "distance à l'antenne : serveur %.2f m, panneau %.2f m", serverDistance, shown));
		expect(serverDistance > 0.0 && Math.abs(shown - serverDistance) <= RemoteViewPayload.DISTANCE_STEP + 0.5,
			"distance du panneau " + shown + " ≠ mesure du serveur " + serverDistance);
		String view = context.computeOnClient(minecraft -> {
			Vec3 point = ClientRemoteView.viewPoint(minecraft.player.position());
			Vec3 camera = minecraft.gameRenderer.mainCamera().position();
			if (point.distanceTo(camera) > 0.5) {
				return "point de vue " + point + " loin de la caméra " + camera;
			}
			return point.distanceTo(minecraft.player.position()) < 20.0 ? "point de vue au corps : " + point : null;
		});
		expect(view == null, view);
		int top = context.computeOnClient(minecraft -> RemoteHud.lastTop);
		server.runCommand("bossbar add spacecraft:remote_test \"Test\"");
		server.runCommand("bossbar set spacecraft:remote_test players @a");
		context.waitTicks(5);
		int below = context.computeOnClient(minecraft -> RemoteHud.lastTop);
		int bossBottom = context.computeOnClient(minecraft -> RemoteHud.bossBottom(minecraft, minecraft.getWindow().getGuiScaledHeight()));
		server.runCommand("bossbar remove spacecraft:remote_test");
		log("panneau du drone : haut à " + top + " px sans barre de boss, à " + below + " px avec (bas de la barre : " + bossBottom + " px)");
		expect(bossBottom > 0 && below > bossBottom && top < below, "panneau sous la barre de boss : " + top + " → " + below + ", barre " + bossBottom);
	}

	/**
	 * Six barres de la commande à distance (0.4.0) : Ctrl + 2 en session, barres vides, montre la barre 2 du drone ; réglée, le chiffre 1
	 * la déclenche. L'emplacement de Minecraft du corps ne change pas.
	 */
	private static void toolbars(ClientGameTestContext context, TestServerContext server, int droneId) {
		int slot = context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
		int triggers = context.computeOnClient(minecraft -> ClientToolbar.triggers);
		context.getInput().holdControl();
		context.getInput().pressKey(options -> options.keyHotbarSlots[1]);
		context.getInput().releaseControl();
		context.waitTicks(2);
		expect(context.computeOnClient(minecraft -> ClientToolbar.bar()) == 1, "Ctrl + 2 en session : barre 2 du drone");
		Shots.take(context, "remote_barre_2_vide");
		server.runOnServer(minecraftServer -> {
			ShipEntity ship = drone(minecraftServer, droneId);
			CockpitBlockEntity remote = (CockpitBlockEntity) ship.blockEntityHost().get(ship.seats().firstRemoteControl());
			remote.setActionList(1, ActionList.EMPTY.with(0, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle"))));
		});
		context.waitFor(minecraft -> ClientToolbar.active(), 40);
		expect(context.computeOnClient(minecraft -> ClientToolbar.bar()) == 1, "régler la barre ne change pas celle qui est affichée");
		boolean dampeners = server.computeOnServer(minecraftServer -> drone(minecraftServer, droneId).control().dampeners());
		context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
		context.waitTicks(5);
		expect(context.computeOnClient(minecraft -> ClientToolbar.triggers) == triggers + 1
			&& server.computeOnServer(minecraftServer -> drone(minecraftServer, droneId).control().dampeners()) != dampeners,
			"1 en session : amortisseurs du drone basculés par sa barre 2");
		expect(context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot()) == slot, "emplacement du corps inchangé");
		Shots.take(context, "remote_barre_2");
		// Amortisseurs remis comme avant.
		context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
		context.waitTicks(5);
	}

	/**
	 * Répétition du clavier pour Maj tenu, comme {@code KeyboardHandler#keyPress} pour toute action autre qu'un relâchement (appui ou
	 * répétition, sans écran ouvert) : touche reposée et un appui compté.
	 */
	private static void repeatShift(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			InputConstants.Key key = KeyMappingHelper.getBoundKeyOf(minecraft.options.keyShift);
			KeyMapping.set(key, true);
			KeyMapping.click(key);
		});
	}

	/**
	 * Caméra du drone ouverte depuis la session ({@code ]}), corps à pied, accroupi en mode tenu ou « basculer » ({@code toggle}). Maj
	 * tenu une seconde, avec les répétitions du clavier : la caméra se ferme et la session continue (un appui de Maj ne sort que d'un
	 * niveau), même quand une répétition attend encore au moment du relâchement, y compris sous un écran ouvert entre-temps. Maj lâché,
	 * puis appuyé de nouveau : main rendue.
	 */
	private static void cameraFromSession(ClientGameTestContext context, TestServerContext server, int droneId, boolean toggle) {
		String mode = toggle ? "basculer" : "tenu";
		context.runOnClient(minecraft -> minecraft.options.toggleCrouch().set(toggle));
		server.runCommand("tp @a " + BODY.getX() + " " + BODY.getY() + " " + BODY.getZ() + " 0 0");
		context.waitTicks(20);
		take(context, server, droneId);
		context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
		context.waitFor(minecraft -> ClientCameraView.isActive(), 60);
		context.waitTicks(5);
		expect(server.computeOnServer(minecraftServer -> CameraViews.originOf(player(minecraftServer)) == CameraViews.Origin.REMOTE),
			"la vue de caméra doit être ouverte depuis la session");
		context.getInput().holdKey(options -> options.keyShift);
		context.waitFor(minecraft -> !ClientCameraView.isActive(), 60);
		expect(context.computeOnClient(minecraft -> ClientCameraView.lastEnd()) == CameraViewEnd.EXITED, "Maj : caméra fermée");
		for (int tick = 0; tick < 20; tick++) {
			if (tick % 2 == 0) {
				repeatShift(context);
			}
			context.waitTick();
			expect(context.computeOnClient(minecraft -> ClientRemoteView.hasSession()),
				"mode " + mode + ", Maj tenu pour fermer la caméra : la main a aussi été rendue (tick " + tick + ")");
		}
		expect(server.computeOnServer(minecraftServer -> RemoteSessions.hasSession(player(minecraftServer))),
			"mode " + mode + ", Maj tenu pour fermer la caméra : session perdue côté serveur");
		// Une dernière répétition, encore en attente au relâchement (aucun tick entre les deux) : elle ne compte pas non plus.
		repeatShift(context);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(5);
		expect(context.computeOnClient(minecraft -> ClientRemoteView.hasSession()),
			"mode " + mode + ", Maj lâché : la session doit continuer (fin : " + context.computeOnClient(minecraft -> ClientRemoteView.lastEnd()) + ")");
		expect(!context.computeOnClient(minecraft -> minecraft.options.keyShift.isDown()), "mode " + mode + ", Maj lâché : touche restée enfoncée");
		// Même geste, mais un écran s'ouvre pendant que Maj est tenu, une répétition en attente ; Maj est lâché sous l'écran.
		context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
		context.waitFor(minecraft -> ClientCameraView.isActive(), 60);
		context.waitTicks(5);
		context.getInput().holdKey(options -> options.keyShift);
		context.waitFor(minecraft -> !ClientCameraView.isActive(), 60);
		context.waitTicks(2);
		repeatShift(context);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new ChatScreen("", false)));
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(3);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(5);
		expect(context.computeOnClient(minecraft -> ClientRemoteView.hasSession()),
			"mode " + mode + ", Maj lâché sous un écran : la session doit continuer (fin : " + context.computeOnClient(minecraft -> ClientRemoteView.lastEnd()) + ")");
		expect(!context.computeOnClient(minecraft -> minecraft.options.keyShift.isDown()), "mode " + mode + ", Maj lâché sous un écran : touche restée enfoncée");
		context.getInput().pressKey(options -> options.keyShift);
		context.waitFor(minecraft -> !ClientRemoteView.hasSession(), 60);
		expect(context.computeOnClient(minecraft -> ClientRemoteView.lastEnd()) == RemoteEnd.RELEASED, "nouvel appui de Maj : main rendue");
		context.waitTicks(5);
		expect(!context.computeOnClient(minecraft -> minecraft.options.keyShift.isDown()), "mode " + mode + ", main rendue : touche restée enfoncée");
		context.runOnClient(minecraft -> minecraft.options.toggleCrouch().set(false));
		log("caméra ouverte depuis la session, Maj tenu (mode " + mode + ") : la caméra se ferme, la session continue ; l'appui suivant rend la main");
	}

	/**
	 * Maj tenu depuis avant la session (corps accroupi, à pied) : ni ses répétitions ni son relâchement ne rendent la main, puisqu'il
	 * n'a pas été appuyé pendant la vue. L'appui suivant la rend.
	 */
	private static void shiftHeldThroughStart(ClientGameTestContext context, TestServerContext server, int droneId) {
		server.runCommand("tp @a " + BODY.getX() + " " + BODY.getY() + " " + BODY.getZ() + " 0 0");
		context.waitTicks(20);
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		take(context, server, droneId);
		for (int tick = 0; tick < 10; tick++) {
			if (tick % 2 == 0) {
				repeatShift(context);
			}
			context.waitTick();
			expect(context.computeOnClient(minecraft -> ClientRemoteView.hasSession()),
				"Maj tenu depuis avant la session : la main a été rendue (tick " + tick + ")");
		}
		repeatShift(context);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(5);
		expect(context.computeOnClient(minecraft -> ClientRemoteView.hasSession()), "Maj tenu depuis avant la session, puis lâché : la session doit continuer");
		context.getInput().pressKey(options -> options.keyShift);
		context.waitFor(minecraft -> !ClientRemoteView.hasSession(), 60);
		expect(context.computeOnClient(minecraft -> ClientRemoteView.lastEnd()) == RemoteEnd.RELEASED, "appui suivant : main rendue");
		log("Maj tenu depuis avant la session : la session tient jusqu'à l'appui suivant");
		context.waitTicks(5);
	}

	/**
	 * Revue du lot 4, SWITCHED : en session sur le drone proche, prise en main du drone lointain, que le client n'a pas encore reçu.
	 * Jusqu'à son arrivée, la caméra garde la dernière image du drone précédent (jamais la vue du corps), puis passe au nouveau.
	 */
	private static void switchDrones(ClientGameTestContext context, TestServerContext server, int nearId, int farId) {
		server.runCommand("tp @a " + BODY.getX() + " " + BODY.getY() + " " + BODY.getZ() + " 0 0");
		context.waitTicks(20);
		take(context, server, nearId);
		expect(context.computeOnClient(minecraft -> minecraft.level.getEntity(farId) == null), "le drone lointain est déjà chez le client");
		boolean accepted = server.computeOnServer(minecraftServer -> {
			ServerPlayer player = player(minecraftServer);
			RateLimits.forget(player);
			return RemoteServerHandlers.onRequest(player, RemoteRequestPayload.take(farId, drone(minecraftServer, farId).seats().firstRemoteControl()));
		});
		expect(accepted, "changement de drone refusé");
		int bodyView = 0;
		int waited = 0;
		while (waited < 400 && !context.computeOnClient(minecraft -> ClientRemoteView.droneId() == farId && ClientRemoteView.drone() != null)) {
			context.waitTick();
			waited++;
			if (context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position().distanceTo(minecraft.player.getEyePosition()) < 5.0)) {
				bodyView++;
			}
		}
		log("changement de drone : nouveau drone reçu en " + waited + " ticks, vue du corps pendant " + bodyView + " ticks");
		expect(waited < 400, "drone lointain jamais reçu");
		expect(context.computeOnClient(minecraft -> ClientRemoteView.lastEnd()) == null, "la session doit continuer sur le nouveau drone");
		expect(bodyView == 0, "vue du corps montrée pendant " + bodyView + " ticks au changement de drone");
		context.waitTicks(5);
		expect(context.computeOnClient(minecraft -> {
			Vec3 camera = minecraft.gameRenderer.mainCamera().position();
			return camera.distanceTo(ClientRemoteView.drone().position()) < 5.0;
		}), "caméra pas passée au nouveau drone");
		context.getInput().pressKey(options -> options.keyShift);
		context.waitFor(minecraft -> !ClientRemoteView.hasSession(), 60);
	}

	/** Corps assis au siège du monde (clic droit validé côté serveur), vu des deux côtés. */
	private static void sit(ClientGameTestContext context, TestServerContext server) {
		String result = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			ServerPlayer player = player(minecraftServer);
			RateLimits.forget(player);
			player.teleportTo(SEAT.getX() + 0.5, SEAT.getY(), SEAT.getZ() + 1.5);
			BlockState state = level.getBlockState(SEAT);
			InteractionResult used = ((SEBlock) state.getBlock()).useInGrid(StaticGridManager.get(level).contextAt(SEAT), state, SEAT, player,
				new BlockHitResult(Vec3.atCenterOf(SEAT), Direction.UP, SEAT, false));
			return player.getVehicle() instanceof WorldSeatEntity ? null : "pas assis : " + used + ", monture " + player.getVehicle();
		});
		expect(result == null, result);
		context.waitFor(minecraft -> minecraft.player.getVehicle() instanceof WorldSeatEntity, 40);
		context.waitTicks(5);
	}

	private static boolean seated(TestServerContext server) {
		return server.computeOnServer(minecraftServer -> player(minecraftServer).getVehicle() instanceof WorldSeatEntity);
	}

	/**
	 * Drone au sol plat, en {@code z} : plancher 3×5 d'armure lourde, commande à distance à l'avant (regard au nord), antenne
	 * à côté, propulseurs sur les 6 directions, gyroscope, batterie chargée (comme {@link RemoteViewClientGameTest}).
	 */
	private static void buildDrone(TestServerContext server, int z) {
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

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[RemoteViewBodyTest] {}", message);
	}
}
