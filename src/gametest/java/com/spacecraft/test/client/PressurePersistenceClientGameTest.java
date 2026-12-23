package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * Persistance de l'O2 de bout en bout (P7_DESIGN §16, étape 10 ; critère d'acceptation 5) : une salle du monde à 73 % et le
 * coffre d'un vaisseau à 41 %, loin du point d'apparition (aucun chunk retenu par lui).
 * <ol>
 *   <li>sauvegarde, fermeture et réouverture du monde : 73 % et 41 % (± 1 %) ;</li>
 *   <li>téléportation à 2 000 blocs (les chunks des deux pièces et le vaisseau sont déchargés), puis retour : mêmes valeurs.</li>
 * </ol>
 */
public class PressurePersistenceClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Salle du monde : coquille (400, −60, 400)–(406, −56, 406), intérieur 5 × 3 × 5. */
	private static final BlockPos WORLD_CENTER = new BlockPos(403, -58, 403);
	/** Coffre du vaisseau : coquille (420, −60, 400)–(426, −56, 406), posé au sol. */
	private static final BlockPos SHIP_CENTER = new BlockPos(423, -58, 403);
	private static final double WORLD_LEVEL = 0.73;
	private static final double SHIP_LEVEL = 0.41;
	private static final double TOLERANCE = 0.01;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		TestWorldSave save;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			server.runCommand("tp @a 413.5 " + FLOOR_Y + " 396.5 0 10");
			context.waitTicks(40);
			world.getConnection().waitForChunksRender();
			server.runCommand("fill 400 -60 400 406 -56 406 spacecraft:light_armor_block hollow");
			server.runCommand("fill 420 -60 400 426 -56 406 spacecraft:light_armor_block hollow");
			context.waitTicks(3);
			server.runCommand("spacecraft ship assemble 420 -60 400");
			context.waitTicks(10);
			server.runCommand("spacecraft room fill 73 " + pos(WORLD_CENTER));
			server.runCommand("spacecraft room fill 41 " + pos(SHIP_CENTER));
			context.waitTicks(5);
			expectLevels(context, server, "avant la sauvegarde", 0);
			save = world.getWorldSave();
		}

		try (TestSingleplayerContext world = save.open()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("execute as @a run spacecraft pressure debug on");
			expectLevels(context, server, "après réouverture du monde", 200);
			server.runCommand("tp @a 413.5 " + FLOOR_Y + " 384.5 0 5");
			context.waitTicks(20);
			world.getConnection().waitForChunksRender();
			Shots.takeFromFrame(context, "pressure_persist_01_reouverture");

			// Loin : les chunks des pièces et le vaisseau (dont les tickets tombent après sa période d'inactivité) se déchargent.
			server.runCommand("tp @a 2413.5 " + FLOOR_Y + " 2396.5");
			boolean unloaded = false;
			for (int i = 0; i < 80 && !unloaded; i++) {
				context.waitTicks(10);
				unloaded = server.computeOnServer(PressurePersistenceClientGameTest::unloaded);
			}
			if (!unloaded) {
				throw new AssertionError("Chunks des pièces encore chargés à 2 000 blocs : " + server.computeOnServer(PressurePersistenceClientGameTest::state));
			}
			log(server, "chunks des pièces et vaisseau déchargés : " + server.computeOnServer(PressurePersistenceClientGameTest::state));
			server.runCommand("tp @a 413.5 " + FLOOR_Y + " 384.5 0 5");
			expectLevels(context, server, "après déchargement et retour", 300);
			world.getConnection().waitForChunksRender();
			context.waitTicks(10);
			Shots.takeFromFrame(context, "pressure_persist_02_retour");
		}
	}

	/** Attend (au plus {@code maxTicks} ticks) que les deux pièces aient les niveaux attendus, à 1 % près. */
	private static void expectLevels(ClientGameTestContext context, TestServerContext server, String moment, int maxTicks) {
		String state = server.computeOnServer(PressurePersistenceClientGameTest::state);
		for (int waited = 0; waited < maxTicks && !matches(server); waited += 10) {
			context.waitTicks(10);
		}
		state = server.computeOnServer(PressurePersistenceClientGameTest::state);
		log(server, moment + " : " + state);
		if (!matches(server)) {
			throw new AssertionError("O2 " + moment + " : " + state);
		}
	}

	private static boolean matches(TestServerContext server) {
		return server.computeOnServer(s -> {
			Room world = worldRoom(s);
			Room ship = shipRoom(s);
			return world != null && world.isSealed() && Math.abs(world.level() - WORLD_LEVEL) <= TOLERANCE
				&& ship != null && ship.isSealed() && Math.abs(ship.level() - SHIP_LEVEL) <= TOLERANCE;
		});
	}

	private static Room worldRoom(MinecraftServer server) {
		var manager = PressureService.existingWorld(server.overworld());
		return manager == null ? null : manager.roomAt(WORLD_CENTER);
	}

	private static Room shipRoom(MinecraftServer server) {
		ShipEntity ship = ship(server);
		if (ship == null || ship.existingRooms() == null) {
			return null;
		}
		return ship.existingRooms().roomAt(BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(SHIP_CENTER))));
	}

	private static ShipEntity ship(MinecraftServer server) {
		var ships = ShipManager.get(server.overworld()).ships();
		return ships.isEmpty() ? null : ships.iterator().next();
	}

	private static boolean unloaded(MinecraftServer server) {
		ServerLevel level = server.overworld();
		return level.getChunkSource().getChunkNow(WORLD_CENTER.getX() >> 4, WORLD_CENTER.getZ() >> 4) == null
			&& level.getChunkSource().getChunkNow(SHIP_CENTER.getX() >> 4, SHIP_CENTER.getZ() >> 4) == null && ship(server) == null;
	}

	private static String state(MinecraftServer server) {
		Room world = worldRoom(server);
		Room ship = shipRoom(server);
		return String.format(Locale.ROOT, "salle %s (%.4f), coffre %s (%.4f), vaisseaux chargés %d", world, world == null ? Double.NaN : world.level(),
			ship, ship == null ? Double.NaN : ship.level(), ShipManager.get(server.overworld()).size());
	}

	private static void log(TestServerContext server, String message) {
		server.runOnServer(s -> SpaceCraft.LOGGER.info("[PressurePersistenceTest] {}", message));
	}

	private static String pos(BlockPos pos) {
		return String.format(Locale.ROOT, "%d %d %d", pos.getX(), pos.getY(), pos.getZ());
	}
}
