package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.PassengerLook;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Pilotage de bout en bout, côté client (captures dans build/run/clientGameTest/screenshots) : petit vaisseau (deux
 * postes, 6 propulseurs, gyroscope, batterie chargée, coque), assemblé ; le joueur s'assoit au poste ; entrées simulées
 * par les vraies touches et la souris : avancer et monter, rouler (horizon incliné), descendre + chiffre (choix de
 * l'emplacement, pas de sauvegarde de la barre d'outils), tangage à la souris ; sans entrée, les amortisseurs et les
 * gyroscopes arrêtent le vaisseau ; sortie par la touche s'accroupir. Enfin, passager à l'autre poste pendant qu'un
 * second joueur pilote : sa souris tourne son regard sans piloter le vaisseau.
 */
public class ShipPilotClientGameTest implements FabricClientGameTest {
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
			server.runCommand("gamemode creative @a");
			server.runCommand("tp @a 0 -57 6 180 10");
			// Objet en main : le roulis (Q) ne doit pas le jeter, ni E ouvrir l'inventaire (mixin M10).
			server.runCommand("give @a minecraft:diamond 3");
			buildShip(server);
			context.waitTicks(5);
			server.runCommand("spacecraft ship assemble 0 -58 0");
			context.waitTicks(5);

			// Le joueur de test s'assoit au poste (côté serveur, comme après un clic droit validé).
			String seated = server.computeOnServer(minecraftServer -> {
				ServerLevel level = minecraftServer.overworld();
				ShipEntity ship = ShipManager.get(level).ships().iterator().next();
				ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
				InteractionResult result = ship.trySeat(player, ship.seats().firstCockpit());
				return result + " passager=" + (player.getVehicle() == ship);
			});
			SpaceCraft.LOGGER.info("[ShipPilotTest] installation au poste : {}", seated);
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			assertPiloting(context, true);
			Shots.take(context, "pilot_01_poste");
			log(context, server, "au poste");

			// Avancer et monter.
			context.getInput().holdKey(options -> options.keyUp);
			context.getInput().holdKey(options -> options.keyJump);
			context.waitTicks(6);
			context.getInput().releaseKey(options -> options.keyUp);
			context.getInput().releaseKey(options -> options.keyJump);
			context.waitTicks(4);
			Shots.take(context, "pilot_02_avant_haut");
			log(context, server, "après avant + haut");

			// Roulis à droite (E), un peu à gauche (Q) : l'horizon doit s'incliner ; ni inventaire ouvert ni objet jeté.
			context.getInput().holdKey(ModKeyMappings.ROLL_RIGHT);
			context.waitTicks(14);
			context.getInput().releaseKey(ModKeyMappings.ROLL_RIGHT);
			context.getInput().holdKey(ModKeyMappings.ROLL_LEFT);
			context.waitTicks(2);
			context.getInput().releaseKey(ModKeyMappings.ROLL_LEFT);
			context.waitTicks(15);
			String hands = context.computeOnClient(minecraft -> (minecraft.gui.screen() == null ? "aucun écran" : "écran " + minecraft.gui.screen())
				+ ", main : " + minecraft.player.getMainHandItem());
			if (!hands.equals("aucun écran, main : 3 minecraft:diamond")) {
				throw new AssertionError("Q/E ont agi pendant le pilotage : " + hands);
			}
			world.getConnection().waitForChunksRender();
			Shots.take(context, "pilot_03_roulis");
			log(context, server, "après roulis");

			// Descendre (C) est aussi l'activateur « sauvegarder la barre d'outils » du créatif : C + 3 doit choisir
			// l'emplacement 3, pas écraser une barre sauvegardée (M10).
			context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
			context.waitTicks(2);
			context.getInput().pressKey(options -> options.keyHotbarSlots[2]);
			context.waitTicks(2);
			context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
			int slot = context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
			if (slot != 2) {
				throw new AssertionError("C + 3 pendant le pilotage aurait dû choisir l'emplacement 3 : emplacement " + (slot + 1));
			}
			context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
			context.waitTicks(2);

			// Tangage à la souris : souris vers le haut pendant 10 ticks.
			for (int tick = 0; tick < 10; tick++) {
				context.getInput().moveCursor(0, -40);
				context.waitTick();
			}
			context.waitTicks(15);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "pilot_04_tangage");
			log(context, server, "après tangage");

			// Plus aucune entrée : amortisseurs et gyroscopes arrêtent le vaisseau.
			context.waitTicks(60);
			String motion = server.computeOnServer(minecraftServer -> {
				ShipEntity ship = ShipManager.get(minecraftServer.overworld()).ships().iterator().next();
				return String.format(Locale.ROOT, "%.4f %.5f", ship.getVelocity().length(), ship.getAngularVelocity().length());
			});
			String[] parts = motion.split(" ");
			if (Double.parseDouble(parts[0]) > 0.05 || Double.parseDouble(parts[1]) > 0.01) {
				throw new AssertionError("Le vaisseau ne s'est pas arrêté : vitesse et rotation = " + motion);
			}
			Shots.take(context, "pilot_05_arret");
			log(context, server, "arrêté");

			// Sortie du poste (touche s'accroupir), puis regard vers le vaisseau.
			context.getInput().holdKey(options -> options.keyShift);
			context.waitTicks(3);
			context.getInput().releaseKey(options -> options.keyShift);
			context.waitTicks(10);
			assertPiloting(context, false);
			BlockPos center = context.computeOnClient(minecraft -> ShipManager.get(minecraft.level).ships().iterator().next().blockPosition());
			context.getInput().lookAt(center);
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "pilot_06_sortie");
			log(context, server, "après la sortie");

			passengerLooksAround(context, server);
		}
	}

	/**
	 * Un second joueur (joueur fictif côté serveur) prend le premier poste, aux commandes ; le joueur de test s'assoit à
	 * l'autre poste : passager, sa souris tourne son regard (caméra et visée vanilla) dans le repère du siège, sans
	 * commander le vaisseau, qui ne tourne pas.
	 */
	private static void passengerLooksAround(ClientGameTestContext context, TestServerContext server) {
		int pilotId = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			ShipEntity ship = ShipManager.get(level).ships().iterator().next();
			CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "Pilote"), false);
			ServerPlayer pilot = new ServerPlayer(minecraftServer, level, cookie.gameProfile(), cookie.clientInformation());
			Connection connection = new Connection(PacketFlow.SERVERBOUND);
			new EmbeddedChannel(connection);
			minecraftServer.getPlayerList().placeNewPlayer(connection, pilot, cookie);
			if (ship.trySeat(pilot, ship.seats().firstCockpit()) != InteractionResult.SUCCESS) {
				throw new AssertionError("le second joueur doit prendre le premier poste");
			}
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			if (ship.trySeat(player, ship.seats().firstFreeCockpit()) != InteractionResult.SUCCESS) {
				throw new AssertionError("le joueur de test doit prendre l'autre poste");
			}
			return pilot.getId();
		});
		try {
			context.waitTicks(10);
			boolean passenger = context.computeOnClient(minecraft -> PilotView.isPiloting() && !PilotView.isControlling());
			if (!passenger) {
				throw new AssertionError("le joueur de test devrait être passager (assis, pas aux commandes)");
			}
			Vector3f before = cameraForward(context);
			for (int tick = 0; tick < 8; tick++) {
				context.getInput().moveCursor(60, 0);
				context.waitTick();
			}
			context.waitTicks(10);
			Vector3f after = cameraForward(context);
			double turned = Math.toDegrees(before.angle(after));
			float lookYaw = context.computeOnClient(minecraft -> PassengerLook.yaw());
			// Visée vanilla = regard de la caméra : les lancers de rayon suivent le regard libre.
			double aimGap = context.computeOnClient(minecraft -> {
				Vector3f forward = new Vector3f(0, 0, -1).rotate(minecraft.gameRenderer.mainCamera().rotation());
				Vec3 view = minecraft.player.getViewVector(1.0F);
				return Math.toDegrees(forward.angle(new Vector3f((float) view.x, (float) view.y, (float) view.z)));
			});
			double spin = server.computeOnServer(minecraftServer ->
				ShipManager.get(minecraftServer.overworld()).ships().iterator().next().getAngularVelocity().length());
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPilotTest] passager : regard tourné de %.1f° (lacet libre %.1f°), "
				+ "écart visée/caméra %.2f°, rotation du vaisseau %.4f rad/s", turned, lookYaw, aimGap, spin));
			if (turned < 20.0) {
				throw new AssertionError("la souris d'un passager doit tourner son regard : " + turned + "°");
			}
			if (aimGap > 1.0) {
				throw new AssertionError("la visée du passager ne suit pas son regard : écart " + aimGap + "°");
			}
			if (spin > 1.0e-3) {
				throw new AssertionError("la souris d'un passager ne doit pas piloter le vaisseau : ω = " + spin);
			}
			Shots.take(context, "pilot_07_passager_regard");
		} finally {
			server.runOnServer(minecraftServer -> {
				if (minecraftServer.overworld().getEntity(pilotId) instanceof ServerPlayer pilot) {
					minecraftServer.getPlayerList().remove(pilot);
				}
			});
			context.getInput().holdKey(options -> options.keyShift);
			context.waitTicks(3);
			context.getInput().releaseKey(options -> options.keyShift);
			context.waitTicks(5);
		}
	}

	private static Vector3f cameraForward(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> new Vector3f(0, 0, -1).rotate(minecraft.gameRenderer.mainCamera().rotation()));
	}

	/**
	 * Petit vaisseau flottant au-dessus du sol plat : plancher 3×5 en armure lourde, poste à l'avant (regard au nord,
	 * rien devant), propulseurs sur les 6 directions (tuyère vers l'extérieur), gyroscope, batterie chargée.
	 */
	private static void buildShip(TestServerContext server) {
		server.runCommand("fill -1 -58 -2 1 -58 2 spacecraft:heavy_armor_block");
		server.runCommand("setblock 0 -57 -2 spacecraft:cockpit[orientation=north_up]");
		// Second poste (passager), à droite du premier.
		server.runCommand("setblock 1 -57 -2 spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock 0 -57 2 spacecraft:atmospheric_thruster[orientation=south_up]");
		server.runCommand("setblock -1 -57 -2 spacecraft:atmospheric_thruster[orientation=north_up]");
		// Propulseur du bas de 1×1×2 (fiche 07) : dos (case principale) au-dessus du plancher, ventilateur à la place du plancher
		// central, en 0 -58 0 (garde au sol d'un bloc de plus que l'ancien d'une case, en 0 -59 0).
		server.runCommand("setblock 0 -58 0 air");
		server.runCommand("setblock 0 -57 0 spacecraft:atmospheric_thruster[orientation=down_north]");
		server.runCommand("setblock 0 -56 0 spacecraft:atmospheric_thruster[orientation=up_north]");
		server.runCommand("setblock -2 -58 0 spacecraft:atmospheric_thruster[orientation=west_up]");
		server.runCommand("setblock 2 -58 0 spacecraft:atmospheric_thruster[orientation=east_up]");
		server.runCommand("setblock -1 -57 0 spacecraft:gyroscope");
		server.runCommand("setblock 1 -57 0 spacecraft:battery[orientation=south_up]");
		server.runOnServer(minecraftServer -> {
			TestBatteries.at(minecraftServer.overworld(), new BlockPos(1, -57, 0)).setStored(1.0);
		});
	}

	private static void assertPiloting(ClientGameTestContext context, boolean expected) {
		boolean piloting = context.computeOnClient(minecraft -> PilotView.isPiloting());
		if (piloting != expected) {
			throw new AssertionError(expected ? "Le joueur devrait piloter" : "Le joueur aurait dû quitter le poste");
		}
	}

	/** État serveur (pose, vitesses) et client (orientation caméra : roulis) pour le journal du test. */
	private static void log(ClientGameTestContext context, TestServerContext server, String moment) {
		String serverState = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ShipManager.get(minecraftServer.overworld()).ships().iterator().next();
			return String.format(Locale.ROOT, "pos %s v=%.3f m/s ω=%.3f rad/s amortisseurs=%s poussée=%.2f énergie=%.2f",
				ship.getTransform().position(), ship.getVelocity().length(), ship.getAngularVelocity().length(),
				ship.control().dampeners(), ship.control().lastThrottle(), ship.control().powerFactor());
		});
		String camera = context.computeOnClient(minecraft -> {
			Quaternionf rotation = minecraft.gameRenderer.mainCamera().rotation();
			Vector3f up = new Vector3f(0, 1, 0).rotate(rotation);
			Vector3f forward = new Vector3f(0, 0, -1).rotate(rotation);
			// Roulis : angle entre le haut de la caméra et le plan vertical contenant l'axe avant.
			Vector3f right = new Vector3f(forward).cross(0, 1, 0);
			double roll = right.lengthSquared() < 1.0e-6 ? 0.0 : Math.toDegrees(Math.asin(Math.clamp(up.dot(right.normalize()), -1.0F, 1.0F)));
			return String.format(Locale.ROOT, "caméra avant=(%.2f, %.2f, %.2f) roulis=%.1f°", forward.x, forward.y, forward.z, roll);
		});
		SpaceCraft.LOGGER.info("[ShipPilotTest] {} : serveur {} ; client {}", moment, serverState, camera);
	}
}
