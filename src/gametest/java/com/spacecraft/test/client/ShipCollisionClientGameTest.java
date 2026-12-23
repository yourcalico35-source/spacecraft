package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Vérification visuelle des collisions vaisseau↔monde (captures dans build/run/clientGameTest/screenshots) :
 * un vaisseau assemblé en l'air tombe sur une pente en escalier (captures pendant la chute, au contact, posé),
 * un second est lancé latéralement contre un mur. Contrôle aussi, côté serveur, qu'aucun échantillon de coque
 * n'entre dans le terrain et, côté client, que la pose ne tremble pas une fois posé.
 */
public class ShipCollisionClientGameTest implements FabricClientGameTest {
	/** Sol du monde plat de test : dessus de l'herbe en y = −60. */
	private static final int GROUND = -60;
	/** Pente : marches de 2 blocs de large et 1 de haut montant vers +x, de x = 0 à 13, z de −5 à 4. */
	private static final int STAIRS_MIN_X = 0;
	private static final int STAIRS_MAX_X = 13;
	/** Vue d'ensemble de la pente, assez haute pour suivre la chute. */
	private static final Vec3 STAIRS_EYE = new Vec3(-14.0, -46.0, 18.0);
	private static final Vec3 STAIRS_TARGET = new Vec3(6.0, -51.0, 0.0);
	/** Le client affiche les poses avec 2 à 3 ticks de retard (interpolation) : délai avant une capture « au contact ». */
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
			buildTerrain(server);
			look(server, STAIRS_EYE, STAIRS_TARGET);
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();

			dropOntoStairs(context, world, server);
			launchIntoWall(context, world, server);
		}
	}

	/** Escalier de pierre (marches de 2 blocs, pente moyenne ~27°) et mur de pierre plus loin. */
	private static void buildTerrain(TestServerContext server) {
		for (int x = STAIRS_MIN_X; x <= STAIRS_MAX_X; x++) {
			int height = Math.floorDiv(x, 2) + 1;
			server.runCommand(String.format(Locale.ROOT, "fill %d %d -5 %d %d 4 stone", x, GROUND, x, GROUND + height - 1));
		}
		server.runCommand("fill 12 -60 26 12 -55 34 stone");
	}

	// --- Chute sur la pente ---------------------------------------------------------------------

	private static void dropOntoStairs(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		// Plancher 4×4 d'armure légère, rehaussé d'une croix d'armure lourde et d'une fenêtre : assemblé à 13 blocs du sol.
		server.runCommand("fill 4 -44 -2 7 -44 1 spacecraft:light_armor_block");
		server.runCommand("fill 5 -43 -1 6 -43 0 spacecraft:heavy_armor_block");
		server.runCommand("setblock 5 -42 -1 spacecraft:window_block");
		context.waitTicks(2);
		Shots.take(context, "collision_01_avant_assemblage");

		server.runCommand("spacecraft ship assemble 4 -44 -2");
		int shipId = shipNear(server, new Vec3(5.5, -43.5, -0.5));
		context.waitTicks(10);
		Shots.take(context, "collision_02_chute");

		// Premier contact : on attend que le serveur signale des points de contact, puis on capture aussitôt.
		boolean touched = false;
		for (int tick = 0; tick < 60 && !touched; tick++) {
			context.waitTick();
			touched = server.computeOnServer(s -> ship(s, shipId).getCollisionBody().lastContactCount() > 0);
		}
		if (!touched) {
			throw new AssertionError("Le vaisseau lâché n'a jamais touché la pente");
		}
		context.waitTicks(CLIENT_DELAY_TICKS);
		Shots.take(context, "collision_03_contact");

		double[] deepest = {0.0};
		boolean asleep = false;
		for (int tick = 0; tick < 300 && !asleep; tick++) {
			context.waitTick();
			deepest[0] = Math.max(deepest[0], server.computeOnServer(s -> penetration(ship(s, shipId))));
			asleep = server.computeOnServer(s -> ship(s, shipId).isAsleep());
		}
		String state = server.computeOnServer(s -> describe(ship(s, shipId)));
		SpaceCraft.LOGGER.info("[ShipCollisionTest] pente : {} ; pénétration maximale {}", state, String.format(Locale.ROOT, "%.4f", deepest[0]));
		if (!asleep) {
			throw new AssertionError("Le vaisseau posé sur la pente ne s'est pas endormi : " + state);
		}
		if (deepest[0] > 0.1) {
			throw new AssertionError("La coque est entrée dans la pente de " + deepest[0] + " bloc");
		}
		Shots.take(context, "collision_04_pose");
		checkSteady(context, shipId, "pente");
		// Gros plans : de biais au-dessus du flanc des marches, puis depuis le bas de la pente.
		Vec3 rest = server.computeOnServer(s -> {
			var position = ship(s, shipId).getTransform().position();
			return new Vec3(position.x(), position.y(), position.z());
		});
		look(server, rest.add(-4.0, 4.5, -8.5), rest.add(0.0, -1.0, 0.0));
		context.waitTicks(3);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "collision_05_pose_gros_plan");
		look(server, rest.add(-8.0, 1.0, -1.0), rest.add(0.0, -1.0, 0.0));
		context.waitTicks(3);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "collision_05b_pose_bas_de_pente");
	}

	// --- Lancer contre un mur -------------------------------------------------------------------

	private static void launchIntoWall(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		// Bloc 3×2×3 posé au sol, lancé à 12 m/s vers le mur (x = 12).
		server.runCommand("fill 2 -60 29 4 -59 31 spacecraft:light_armor_block");
		server.runCommand("setblock 3 -58 30 spacecraft:heavy_armor_block");
		look(server, new Vec3(3.0, -55.0, 40.0), new Vec3(9.0, -59.0, 30.5));
		context.waitTicks(3);
		world.getConnection().waitForChunksRender();
		server.runCommand("spacecraft ship assemble 2 -60 29");
		int shipId = shipNear(server, new Vec3(3.5, -59.5, 30.5));
		context.waitTicks(5);
		Shots.take(context, "collision_06_mur_avant");
		server.runCommand("spacecraft ship velocity " + shipId + " 12 0 0");

		double[] front = {-Double.MAX_VALUE};
		boolean touched = false;
		for (int tick = 0; tick < 40 && !touched; tick++) {
			context.waitTick();
			front[0] = Math.max(front[0], server.computeOnServer(s -> frontX(ship(s, shipId))));
			touched = front[0] > 11.9;
		}
		if (!touched) {
			throw new AssertionError("Le vaisseau lancé n'a pas atteint le mur : x max " + front[0]);
		}
		context.waitTicks(CLIENT_DELAY_TICKS);
		Shots.take(context, "collision_07_mur_contact");
		boolean asleep = false;
		for (int tick = 0; tick < 200 && !asleep; tick++) {
			context.waitTick();
			front[0] = Math.max(front[0], server.computeOnServer(s -> frontX(ship(s, shipId))));
			asleep = server.computeOnServer(s -> ship(s, shipId).isAsleep());
		}
		String state = server.computeOnServer(s -> describe(ship(s, shipId)));
		SpaceCraft.LOGGER.info("[ShipCollisionTest] mur : {} ; avancée maximale x = {}", state, String.format(Locale.ROOT, "%.4f", front[0]));
		if (front[0] > 12.05) {
			throw new AssertionError("La coque est entrée dans le mur : x max " + front[0]);
		}
		if (!asleep) {
			throw new AssertionError("Le vaisseau arrêté contre le mur ne s'est pas endormi : " + state);
		}
		Shots.take(context, "collision_08_mur_arret");
		checkSteady(context, shipId, "mur");
	}

	// --- Outils ---------------------------------------------------------------------------------

	/** Place la caméra (spectateur) en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		// La position donnée par /tp est celle des pieds ; les yeux d'un joueur sont 1,62 bloc plus haut.
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	private static int shipNear(TestServerContext server, Vec3 point) {
		return server.computeOnServer(s -> ShipManager.get(s.overworld()).nearest(point, 4.0)
			.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé près de " + point)).getId());
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("Vaisseau " + id + " introuvable");
		}
		return ship;
	}

	private static String describe(ShipEntity ship) {
		return String.format(Locale.ROOT, "vaisseau %d %s, pose %s, vitesse %.4f m/s, rotation %.4f rad/s, %d contacts",
			ship.getId(), ship.getMotionState(), ship.getTransform().position(), ship.getVelocity().length(),
			ship.getAngularVelocity().length(), ship.getCollisionBody().lastContactCount());
	}

	/** Pénétration maximale des échantillons de coque dans les blocs du monde (lecture non chargeante). */
	private static double penetration(ShipEntity ship) {
		Level level = ship.level();
		HullSamples hull = ship.getCollisionBody().hull();
		ShipTransform pose = ship.getTransform();
		Vector3d p = new Vector3d();
		double deepest = 0.0;
		for (int i = 0; i < hull.size(); i++) {
			pose.localToWorld(hull.x(i), hull.y(i), hull.z(i), p);
			int bx = Mth.floor(p.x);
			int by = Mth.floor(p.y);
			int bz = Mth.floor(p.z);
			if (level.getChunkSource().getChunkNow(bx >> 4, bz >> 4) == null || !full(level, bx, by, bz)) {
				continue;
			}
			// Profondeur sous la face libre la plus proche (dessus, flancs exposés des marches).
			double depth = 1.0;
			if (!full(level, bx, by + 1, bz)) {
				depth = Math.min(depth, by + 1 - p.y);
			}
			if (!full(level, bx - 1, by, bz)) {
				depth = Math.min(depth, p.x - bx);
			}
			if (!full(level, bx + 1, by, bz)) {
				depth = Math.min(depth, bx + 1 - p.x);
			}
			deepest = Math.max(deepest, depth);
		}
		return deepest;
	}

	private static boolean full(Level level, int x, int y, int z) {
		BlockPos pos = new BlockPos(x, y, z);
		return level.getBlockState(pos).isCollisionShapeFullBlock(level, pos);
	}

	private static double frontX(ShipEntity ship) {
		HullSamples hull = ship.getCollisionBody().hull();
		ShipTransform pose = ship.getTransform();
		Vector3d p = new Vector3d();
		double max = -Double.MAX_VALUE;
		for (int i = 0; i < hull.size(); i++) {
			max = Math.max(max, pose.localToWorld(hull.x(i), hull.y(i), hull.z(i), p).x);
		}
		return max;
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
		SpaceCraft.LOGGER.info("[ShipCollisionTest] {} : écart de la pose client au repos sur 1 s = {}", label, String.format(Locale.ROOT, "%.6f", spread));
		if (spread > 1.0e-3) {
			throw new AssertionError("Le vaisseau posé tremble côté client (" + label + ") : écart " + spread);
		}
	}
}
