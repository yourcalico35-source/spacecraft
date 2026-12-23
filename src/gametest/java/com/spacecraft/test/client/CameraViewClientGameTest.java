package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.camera.CameraHalo;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.remote.CameraHud;
import com.spacecraft.client.remote.ClientCameraView;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logic.CameraBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.network.payload.CameraViewPayload;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.ViewAnchor;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Vue de caméra de bout en bout, côté client (REMOTE_CONTROL_DESIGN, lot 6 ; captures dans build/run/clientGameTest/screenshots) : un
 * vaisseau au sol (poste de pilotage, batterie chargée, caméra « Proue » vers le nord et « Poupe » vers le sud) et, à 27 m devant, un
 * cube cible assemblé. Assis au poste, {@code ]} ouvre « Poupe » (ordre des noms), puis « Proue » : la caméra du jeu est à l'œil de la
 * caméra, le panneau dessiné. Molette : zoom ×20 (champ de vision 70° → 3,5°). {@code R} verrouille le cube : cible annoncée,
 * entourée (halo). {@code [} revient à « Poupe », {@code ]} : « Proue », puis « Quille », caméra roulée d'un quart de tour (lentille à
 * l'ouest, haut de l'image au nord : avant et haut de la vue vérifiés, revue du lot 6, I-4) ; {@code ]} après la dernière : retour au
 * poste. F5 puis {@code ]} : la vue passe à la première personne ; Maj sort sans lever le joueur, la troisième personne revient. Maj
 * tenu une seconde pendant la fin de la vue : le joueur reste assis (revue du lot 6, I-4).
 *
 * <p>Appuis de Maj restés en attente (vanilla ne lit pas les appuis de cette touche, seulement son état) : celui d'avant le poste,
 * puis les répétitions du clavier d'un Maj tenu pour sortir ({@link #repeatShift}). Aucun ne referme la vue ouverte ensuite. Maj
 * lâché puis appuyé de nouveau, hors vue : le joueur se lève.
 */
public class CameraViewClientGameTest implements FabricClientGameTest {
	private static final int SHIP_Z = 0;
	private static final int TARGET_Z = -30;
	private static final int FLOOR_Y = -60;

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
			server.runCommand("tp @a 3 " + (FLOOR_Y + 1) + " 6 180 0");
			context.waitTicks(10);
			buildTarget(server);
			context.waitTicks(5);
			server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " " + TARGET_Z);
			context.waitTicks(5);
			buildShip(server);
			context.waitTicks(5);
			server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " " + SHIP_Z);
			context.waitTicks(10);
			String named = server.computeOnServer(CameraViewClientGameTest::nameCameras);
			expect(named == null, named);
			int targetId = server.computeOnServer(minecraftServer -> target(minecraftServer).getId());
			// Recharge de la caméra (100 m par tick) et premier bilan électrique.
			context.waitTicks(30);
			// Appui de Maj d'avant le poste (descente du siège précédent, accroupi) : il reste en attente et ne doit pas refermer la vue.
			context.getInput().pressKey(keys -> keys.keyShift);
			String seated = server.computeOnServer(minecraftServer -> {
				ShipEntity ship = own(minecraftServer);
				ServerPlayer player = player(minecraftServer);
				InteractionResult result = ship.trySeat(player, ship.seats().firstCockpit());
				return result == InteractionResult.SUCCESS ? null : "le joueur ne prend pas le poste : " + result;
			});
			expect(seated == null, seated);
			context.waitFor(minecraft -> ClientSeat.isSeated(), 40);
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();

			// ] : première caméra (ordre des noms : « Poupe » avant « Proue »).
			context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
			context.waitFor(minecraft -> ClientCameraView.isActive(), 40);
			context.waitTicks(3);
			expect(context.computeOnClient(minecraft -> ClientCameraView.isActive()), "un appui de Maj d'avant la vue l'a refermée (fin : "
				+ context.computeOnClient(minecraft -> ClientCameraView.lastEnd()) + ")");
			expectName(context, "Poupe");
			String eye = checkEye(context);
			log("« Poupe » : " + (eye == null ? "caméra du jeu à l'œil de la caméra, panneau dessiné" : eye));
			expect(eye == null, eye);
			expect(server.computeOnServer(minecraftServer -> CameraViews.isViewing(player(minecraftServer))
				&& RemoteView.anchorOf(player(minecraftServer), ViewAnchor.Kind.LOCAL_CAMERA) instanceof ViewAnchor.Camera), "vue ouverte côté serveur");
			Shots.take(context, "camera_01_poupe");

			context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
			context.waitFor(minecraft -> "Proue".equals(ClientCameraView.name()), 40);
			context.waitTicks(3);
			eye = checkEye(context);
			expect(eye == null, eye);
			float wide = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().getFov());
			float options = context.computeOnClient(minecraft -> (float) minecraft.options.fov().get().intValue());
			log(String.format(Locale.ROOT, "« Proue » : champ de vision %.2f° (réglage %.0f°)", wide, options));
			expect(Math.abs(wide - options) < 1.0F, "sans zoom, champ de vision " + wide + " ≠ " + options);
			Shots.take(context, "camera_02_proue");

			// R : verrouillage du cube cible.
			context.getInput().pressKey(ModKeyMappings.CAMERA_LOCK);
			context.waitFor(minecraft -> ClientCameraView.target().present(), 60);
			context.waitTicks(3);
			String lock = context.computeOnClient(minecraft -> {
				CameraViewPayload.Target target = ClientCameraView.target();
				if (target.kind() != CameraViewPayload.Target.SHIP || target.shipId() != targetId) {
					return "cible " + target + " ≠ cube " + targetId;
				}
				ShipEntity halo = CameraHalo.lockedShip();
				return halo == null || halo.getId() != targetId ? "halo absent sur la cible : " + halo : null;
			});
			log("verrou : " + (lock == null ? "cube verrouillé, entouré" : lock));
			expect(lock == null, lock);
			Shots.take(context, "camera_03_verrou");

			// Molette : neuf crans, ×20.
			for (int i = 0; i < ClientCameraView.ZOOM_STEPS - 1; i++) {
				context.getInput().scroll(1);
				context.waitTick();
			}
			context.waitTicks(2);
			float zoomed = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().getFov());
			log(String.format(Locale.ROOT, "zoom ×%.1f : champ de vision %.2f°", ClientCameraView.MAX_ZOOM, zoomed));
			expect(Math.abs(zoomed - options / ClientCameraView.MAX_ZOOM) < 0.2F, "zoomé, champ de vision " + zoomed + " ≠ "
				+ options / ClientCameraView.MAX_ZOOM);
			world.getConnection().waitForChunksRender(false);
			Shots.take(context, "camera_04_zoom");
			for (int i = 0; i < ClientCameraView.ZOOM_STEPS - 1; i++) {
				context.getInput().scroll(-1);
				context.waitTick();
			}
			context.waitTicks(2);
			expect(context.computeOnClient(minecraft -> ClientCameraView.zoomStep() == 0), "zoom rendu à ×1");

			// [ : précédente ; ] : « Proue », puis « Quille » (roulée) ; ] après la dernière : retour au poste.
			context.getInput().pressKey(ModKeyMappings.CAMERA_PREV);
			context.waitFor(minecraft -> "Poupe".equals(ClientCameraView.name()), 40);
			context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
			context.waitFor(minecraft -> "Proue".equals(ClientCameraView.name()), 40);
			context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
			context.waitFor(minecraft -> "Quille".equals(ClientCameraView.name()), 40);
			context.waitTicks(3);
			eye = checkEye(context);
			expect(eye == null, eye);
			String frame = checkFrame(context);
			log("« Quille » (roulée) : " + (frame == null ? "avant et haut de la vue ceux de la caméra" : frame));
			expect(frame == null, frame);
			Shots.take(context, "camera_07_roulis");
			context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
			context.waitFor(minecraft -> !ClientCameraView.isActive(), 40);
			context.waitTicks(3);
			String back = context.computeOnClient(minecraft -> {
				if (!ClientSeat.isSeated()) {
					return "le joueur n'est plus assis";
				}
				double fov = minecraft.gameRenderer.mainCamera().getFov();
				return Math.abs(fov - options) > 1.0 ? "champ de vision " + fov + " après la sortie" : null;
			});
			expect(back == null, back);
			expect(!server.computeOnServer(minecraftServer -> CameraViews.isViewing(player(minecraftServer))
				|| RemoteView.anchorOf(player(minecraftServer), ViewAnchor.Kind.LOCAL_CAMERA) != null), "vue encore ouverte côté serveur");
			Shots.take(context, "camera_05_retour");

			// F5 puis ] : première personne pendant la vue ; Maj sort sans lever le joueur, la troisième personne revient.
			context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
			context.waitTicks(2);
			context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
			context.waitFor(minecraft -> ClientCameraView.isActive(), 40);
			context.waitTicks(2);
			expect(context.computeOnClient(minecraft -> minecraft.options.getCameraType() == CameraType.FIRST_PERSON),
				"vue de caméra : première personne");
			context.getInput().pressKey(options1 -> options1.keyShift);
			context.waitFor(minecraft -> !ClientCameraView.isActive(), 40);
			context.waitTicks(5);
			String exit = context.computeOnClient(minecraft -> !ClientSeat.isSeated() ? "Maj a levé le joueur"
				: minecraft.options.getCameraType() != CameraType.THIRD_PERSON_BACK ? "mode de vue d'avant non rendu : "
					+ minecraft.options.getCameraType() : null);
			log("Maj : " + (exit == null ? "vue fermée, toujours assis, troisième personne rendue" : exit));
			expect(exit == null, exit);
			expect(server.computeOnServer(minecraftServer -> player(minecraftServer).getVehicle() != null), "levé côté serveur");
			context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));

			// Maj tenu une seconde pendant la fin de la vue : vue fermée, le joueur reste assis (client et serveur).
			context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
			context.waitFor(minecraft -> ClientCameraView.isActive(), 40);
			context.waitTicks(2);
			context.getInput().holdKey(options1 -> options1.keyShift);
			context.waitFor(minecraft -> !ClientCameraView.isActive(), 40);
			for (int tick = 0; tick < 20; tick++) {
				if (tick % 2 == 0) {
					repeatShift(context);
				}
				context.waitTick();
			}
			String held = context.computeOnClient(minecraft -> !ClientSeat.isSeated() ? "Maj tenu a levé le joueur"
				: minecraft.player != null && minecraft.player.isShiftKeyDown() ? "le corps s'accroupit" : null);
			context.getInput().releaseKey(options1 -> options1.keyShift);
			context.waitTicks(5);
			log("Maj tenu 1 s : " + (held == null ? "vue fermée, toujours assis" : held));
			expect(held == null, held);
			expect(context.computeOnClient(minecraft -> ClientSeat.isSeated()), "levé après le relâchement de Maj");
			expect(server.computeOnServer(minecraftServer -> player(minecraftServer).getVehicle() != null), "Maj tenu : levé côté serveur");

			// Les répétitions de ce Maj tenu sont restées en attente : la vue ouverte ensuite ne se referme pas d'elle-même.
			int startsBefore = context.computeOnClient(minecraft -> ClientCameraView.starts);
			context.getInput().pressKey(ModKeyMappings.CAMERA_NEXT);
			context.waitFor(minecraft -> ClientCameraView.starts > startsBefore, 40);
			context.waitTicks(10);
			expect(context.computeOnClient(minecraft -> ClientCameraView.isActive()), "les répétitions du Maj d'avant ont refermé la vue (fin : "
				+ context.computeOnClient(minecraft -> ClientCameraView.lastEnd()) + ")");
			context.getInput().pressKey(options1 -> options1.keyShift);
			context.waitFor(minecraft -> !ClientCameraView.isActive(), 40);
			context.waitTicks(5);
			expect(context.computeOnClient(minecraft -> ClientSeat.isSeated()), "Maj a levé le joueur en fermant la vue");
			// Maj lâché, puis appuyé de nouveau hors vue : le joueur se lève (un appui plus court qu'un tick ne lève personne).
			context.getInput().holdKey(options1 -> options1.keyShift);
			context.waitTicks(5);
			context.getInput().releaseKey(options1 -> options1.keyShift);
			context.waitTicks(5);
			String stood = context.computeOnClient(minecraft -> ClientSeat.isSeated() ? "nouvel appui de Maj hors vue : le joueur reste assis" : null);
			log("Maj après la vue : " + (stood == null ? "le joueur se lève" : stood));
			expect(stood == null, stood);
			expect(server.computeOnServer(minecraftServer -> player(minecraftServer).getVehicle() == null), "nouvel appui de Maj : assis côté serveur");
		}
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

	/** Le nom de la caméra de la vue est {@code name}. */
	private static void expectName(ClientGameTestContext context, String name) {
		String shown = context.computeOnClient(minecraft -> ClientCameraView.name());
		expect(name.equals(shown), "caméra « " + shown + " » au lieu de « " + name + " »");
	}

	/** Caméra du jeu à l'œil de la caméra de la vue (pose de rendu de son vaisseau), et panneau dessiné ; null si tout va bien. */
	private static @Nullable String checkEye(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = ClientCameraView.ship();
			if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state) || ClientCameraView.camera() == null) {
				return "vaisseau de la caméra inconnu du client";
			}
			BlockPos pos = ClientCameraView.camera().pos();
			Vector3d local = CameraBlock.eyeLocal(pos, CameraBlock.frame(ship.getBlockState(pos)), new Vector3d());
			Vector3d expected = state.renderTransform(1.0F).localToWorld(local, new Vector3d());
			Vec3 camera = minecraft.gameRenderer.mainCamera().position();
			double gap = camera.distanceTo(new Vec3(expected.x, expected.y, expected.z));
			if (gap > 0.3) {
				return "caméra " + camera + " loin de l'œil " + expected + " : " + gap + " m";
			}
			return CameraHud.drawn == 0 ? "panneau de la caméra jamais dessiné" : null;
		});
	}

	/**
	 * Avant et haut de la caméra du jeu ({@code forwardVector}, {@code upVector}) : ceux de la caméra de la vue (repère de son
	 * orientation entière, roulis compris, tourné par la pose de rendu de son vaisseau), à 2° près ; null si tout va bien.
	 */
	private static @Nullable String checkFrame(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = ClientCameraView.ship();
			if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state) || ClientCameraView.camera() == null) {
				return "vaisseau de la caméra inconnu du client";
			}
			ShapeOrientation orientation = CameraBlock.frame(ship.getBlockState(ClientCameraView.camera().pos()));
			Quaterniondc rotation = state.renderTransform(1.0F).rotation();
			Vector3d forward = rotation.transform(new Vector3d(orientation.north().getStepX(), orientation.north().getStepY(),
				orientation.north().getStepZ()));
			Vector3d up = rotation.transform(new Vector3d(orientation.up().getStepX(), orientation.up().getStepY(), orientation.up().getStepZ()));
			Vector3fc seenForward = minecraft.gameRenderer.mainCamera().forwardVector();
			Vector3fc seenUp = minecraft.gameRenderer.mainCamera().upVector();
			double forwardGap = Math.toDegrees(forward.angle(new Vector3d(seenForward.x(), seenForward.y(), seenForward.z())));
			double upGap = Math.toDegrees(up.angle(new Vector3d(seenUp.x(), seenUp.y(), seenUp.z())));
			if (forwardGap > 2.0 || upGap > 2.0) {
				return String.format(Locale.ROOT, "vue : avant %s (attendu %s, %.1f°), haut %s (attendu %s, %.1f°)", seenForward, forward,
					forwardGap, seenUp, up, upGap);
			}
			return null;
		});
	}

	/**
	 * Nomme les trois caméras du vaisseau : « Quille » (roulée, à l'ouest du poste), « Proue » (vers le nord, z le plus petit) et
	 * « Poupe ». Null si tout va bien.
	 */
	private static @Nullable String nameCameras(MinecraftServer server) {
		ShipEntity ship = own(server);
		var host = ship.blockEntityHost();
		if (host == null) {
			return "vaisseau sans block entities";
		}
		int cameras = 0;
		for (SEBlockEntity blockEntity : host.context().grid().blockEntities()) {
			if (blockEntity instanceof CameraBlockEntity camera) {
				Vec3 world = ship.getTransform().toWorld(Vec3.atCenterOf(camera.gridPos()));
				camera.setCustomName(world.x < 0.0 ? "Quille" : world.z < SHIP_Z ? "Proue" : "Poupe");
				cameras++;
			}
		}
		return cameras == 3 ? null : cameras + " caméra(s) à bord au lieu de 3";
	}

	/** Vaisseau du joueur : celui qui a un poste. */
	private static ShipEntity own(MinecraftServer server) {
		for (ShipEntity ship : ShipManager.get(server.overworld()).ships()) {
			if (ship.seats().firstCockpit() != null) {
				return ship;
			}
		}
		throw new AssertionError("vaisseau du joueur introuvable");
	}

	private static ShipEntity target(MinecraftServer server) {
		for (ShipEntity ship : ShipManager.get(server.overworld()).ships()) {
			if (ship.seats().firstCockpit() == null) {
				return ship;
			}
		}
		throw new AssertionError("cube cible introuvable");
	}

	/** Cube cible de 3 × 3 × 3 d'armure lourde, posé au sol à 27 m devant le vaisseau. */
	private static void buildTarget(TestServerContext server) {
		server.runCommand("fill -1 " + FLOOR_Y + " " + (TARGET_Z - 1) + " 1 " + (FLOOR_Y + 2) + " " + (TARGET_Z + 1)
			+ " spacecraft:heavy_armor_block");
	}

	/**
	 * Vaisseau au sol : plancher 3 × 5 d'armure lourde, poste de pilotage au centre (regard au nord), batterie chargée, caméra au bout
	 * nord (lentille au nord), au bout sud (lentille au sud) et à l'ouest du poste, roulée (lentille à l'ouest, haut de l'image au nord).
	 */
	private static void buildShip(TestServerContext server) {
		int z = SHIP_Z;
		int y = FLOOR_Y + 1;
		server.runCommand("fill -1 " + FLOOR_Y + " " + (z - 2) + " 1 " + FLOOR_Y + " " + (z + 2) + " spacecraft:heavy_armor_block");
		server.runCommand("setblock 0 " + y + " " + z + " spacecraft:pilot_seat[facing=north]");
		server.runCommand("setblock 1 " + y + " " + z + " spacecraft:battery[orientation=south_up]");
		server.runCommand("setblock 0 " + y + " " + (z - 2) + " spacecraft:camera[orientation=north_up]");
		server.runCommand("setblock 0 " + y + " " + (z + 2) + " spacecraft:camera[orientation=south_up]");
		server.runCommand("setblock -1 " + y + " " + z + " spacecraft:camera[orientation=west_north]");
		server.runOnServer(minecraftServer -> TestBatteries.at(minecraftServer.overworld(), new BlockPos(1, y, z)).setStored(1.0));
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
		SpaceCraft.LOGGER.info("[CameraViewTest] {}", message);
	}
}
