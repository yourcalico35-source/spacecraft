package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.test.ShipShipCollisionGameTests;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Vérification visuelle des collisions vaisseau↔vaisseau (P8 lot A, captures dans build/run/clientGameTest/screenshots) : un
 * vaisseau d'armure lourde est lancé au sol contre un vaisseau d'armure légère, qu'il pousse (captures avant, au contact,
 * après) ; puis un petit vaisseau est lâché sur le second et s'y pose (captures pendant la chute, posé, gros plan). Côté
 * serveur, aucune interpénétration des coques ; côté client, poses immobiles une fois posés.
 */
public class ShipShipCollisionClientGameTest implements FabricClientGameTest {
	/** Sol du monde plat de test : dessus de l'herbe en y = −60. */
	private static final int GROUND = -60;
	/** Le client affiche les poses avec 2 à 3 ticks de retard (interpolation). */
	private static final int CLIENT_DELAY_TICKS = 3;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			look(server, new Vec3(6.0, -52.0, 14.0), new Vec3(6.0, -59.0, 1.5));
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();

			// Vaisseau-cible d'armure légère (4 × 3 × 4) et projectile d'armure lourde (3 × 2 × 3), posés au sol.
			server.runCommand(String.format(Locale.ROOT, "fill 8 %d 0 11 %d 3 spacecraft:light_armor_block", GROUND, GROUND + 2));
			server.runCommand(String.format(Locale.ROOT, "fill 0 %d 0 2 %d 2 spacecraft:heavy_armor_block", GROUND, GROUND + 1));
			context.waitTicks(2);
			server.runCommand(String.format(Locale.ROOT, "spacecraft ship assemble 8 %d 0", GROUND));
			server.runCommand(String.format(Locale.ROOT, "spacecraft ship assemble 0 %d 0", GROUND));
			int target = shipNear(server, new Vec3(10.0, GROUND + 1.5, 2.0));
			int bullet = shipNear(server, new Vec3(1.5, GROUND + 1.0, 1.5));
			context.waitTicks(10);
			Shots.take(context, "shipship_01_avant");
			Vector3d targetStart = position(server, target);

			server.runCommand("spacecraft ship velocity " + bullet + " 12 0 0");
			double[] deepest = {0.0};
			boolean touched = false;
			for (int tick = 0; tick < 40 && !touched; tick++) {
				context.waitTick();
				deepest[0] = Math.max(deepest[0], server.computeOnServer(s -> overlap(s, bullet, target)));
				touched = server.computeOnServer(s -> ship(s, target).getCollisionBody().hasShipContact());
			}
			if (!touched) {
				throw new AssertionError("Le vaisseau lancé n'a pas touché le vaisseau-cible");
			}
			context.waitTicks(CLIENT_DELAY_TICKS);
			Shots.take(context, "shipship_02_contact");
			boolean asleep = false;
			for (int tick = 0; tick < 300 && !asleep; tick++) {
				context.waitTick();
				deepest[0] = Math.max(deepest[0], server.computeOnServer(s -> overlap(s, bullet, target)));
				asleep = server.computeOnServer(s -> ship(s, target).isAsleep() && ship(s, bullet).isAsleep());
			}
			double pushed = position(server, target).distance(targetStart);
			SpaceCraft.LOGGER.info("[ShipShipTest] client : cible poussée de {} bloc, interpénétration maximale {}", String.format(Locale.ROOT, "%.3f", pushed),
				String.format(Locale.ROOT, "%.4f", deepest[0]));
			if (!asleep) {
				throw new AssertionError("Les deux vaisseaux ne se sont pas endormis après le choc");
			}
			if (pushed < 0.3) {
				throw new AssertionError("Le vaisseau-cible n'a pas été poussé : " + pushed);
			}
			if (deepest[0] > 0.1) {
				throw new AssertionError("Interpénétration des coques : " + deepest[0]);
			}
			Shots.take(context, "shipship_03_apres");

			// Petit vaisseau lâché sur la cible.
			Vector3d top = position(server, target);
			int topY = (int) Math.floor(top.y) + 6;
			int topX = (int) Math.floor(top.x);
			int topZ = (int) Math.floor(top.z);
			server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d spacecraft:light_armor_block", topX - 1, topY, topZ - 1, topX, topY, topZ));
			server.runCommand(String.format(Locale.ROOT, "spacecraft ship assemble %d %d %d", topX, topY, topZ));
			int dropped = shipNear(server, new Vec3(topX, topY + 0.5, topZ));
			look(server, new Vec3(top.x - 7.0, top.y + 4.0, top.z + 7.0), new Vec3(top.x, top.y + 1.0, top.z));
			context.waitTicks(4);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "shipship_04_chute");
			boolean rested = false;
			double[] deepestTop = {0.0};
			for (int tick = 0; tick < 300 && !rested; tick++) {
				context.waitTick();
				deepestTop[0] = Math.max(deepestTop[0], server.computeOnServer(s -> overlap(s, dropped, target)));
				rested = server.computeOnServer(s -> ship(s, dropped).isAsleep() && ship(s, target).isAsleep());
			}
			SpaceCraft.LOGGER.info("[ShipShipTest] client : vaisseau posé sur un autre, interpénétration maximale {}",
				String.format(Locale.ROOT, "%.4f", deepestTop[0]));
			if (!rested) {
				throw new AssertionError("Le vaisseau lâché sur l'autre ne s'est pas endormi");
			}
			if (deepestTop[0] > 0.1) {
				throw new AssertionError("Le vaisseau posé est entré dans l'autre de " + deepestTop[0]);
			}
			Shots.take(context, "shipship_05_pose");
			checkSteady(context, dropped, "vaisseau posé sur un autre");
			look(server, new Vec3(top.x - 3.5, top.y + 1.2, top.z + 3.5), new Vec3(top.x, top.y + 1.0, top.z));
			context.waitTicks(3);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "shipship_06_gros_plan");
		}
	}

	private static double overlap(MinecraftServer server, int first, int second) {
		ShipEntity a = ship(server, first);
		ShipEntity b = ship(server, second);
		return Math.max(ShipShipCollisionGameTests.overlapDepth(a, b), ShipShipCollisionGameTests.overlapDepth(b, a));
	}

	private static Vector3d position(TestServerContext server, int id) {
		return server.computeOnServer(s -> new Vector3d(ship(s, id).getTransform().position()));
	}

	/** Place la caméra (spectateur) en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	private static int shipNear(TestServerContext server, Vec3 point) {
		return server.computeOnServer(s -> ShipManager.get(s.overworld()).nearest(point, 3.0)
			.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé près de " + point)).getId());
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("Vaisseau " + id + " introuvable");
		}
		return ship;
	}

	/** Posé, le vaisseau ne tremble pas : la pose de rendu client reste fixe pendant une seconde. */
	private static void checkSteady(ClientGameTestContext context, int shipId, String label) {
		List<Vector3d> positions = new ArrayList<>();
		for (int tick = 0; tick < 20; tick++) {
			positions.add(context.computeOnClient(minecraft -> {
				ShipEntity ship = ShipManager.get(minecraft.level).byId(shipId);
				if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state)) {
					throw new AssertionError("Vaisseau " + shipId + " absent côté client");
				}
				return new Vector3d(state.renderTransform(0.5F).position());
			}));
			context.waitTick();
		}
		double spread = 0.0;
		for (Vector3d position : positions) {
			spread = Math.max(spread, position.distance(positions.getFirst()));
		}
		SpaceCraft.LOGGER.info("[ShipShipTest] {} : écart de la pose client au repos sur 1 s = {}", label, String.format(Locale.ROOT, "%.6f", spread));
		if (spread > 1.0e-3) {
			throw new AssertionError("Le vaisseau posé tremble côté client (" + label + ") : écart " + spread);
		}
	}
}
