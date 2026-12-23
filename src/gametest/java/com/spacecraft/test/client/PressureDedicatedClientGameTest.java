package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Souffle de décompression sur un vrai serveur dédié (P7_DESIGN §16, étape 9 ; connexion réseau, anticheat vanilla complet) :
 * <ol>
 *   <li>pièce du monde pleine, joueur debout dedans ; une paroi remplacée par des barreaux (l'air passe, pas le joueur) : il
 *       est poussé vers la brèche et reste connecté, sans aucune téléportation de correction (« moved wrongly » ou « moved too
 *       quickly ») ;</li>
 *   <li>même chose dans la pièce d'un vaisseau assemblé, joueur attaché : poussé dans le repère du vaisseau, toujours attaché,
 *       sans correction.</li>
 * </ol>
 */
public class PressureDedicatedClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Pièce du monde : coquille (−3, −61, −3)–(3, −57, 3), intérieur 5 × 3 × 5 ; brèche à l'est en (3, −59, 0). */
	private static final BlockPos WORLD_CENTER = new BlockPos(0, -59, 0);
	private static final BlockPos WORLD_BREACH = new BlockPos(3, -59, 0);
	/** Pièce du vaisseau : coquille (20, −61, −3)–(26, −57, 3) ; brèche à l'est en (26, −59, 0). */
	private static final BlockPos SHIP_CENTER = new BlockPos(23, -59, 0);
	private static final BlockPos SHIP_BREACH = new BlockPos(26, -59, 0);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				server.runCommand("time set noon");
				server.runCommand("weather clear");
				server.runCommand("gamerule advance_time false");
				server.runCommand("gamemode survival @a");
				server.runCommand("effect give @a minecraft:resistance infinite 4 true");
				worldRoom(context, server, connection);
				shipRoom(context, server, connection);
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private static void worldRoom(ClientGameTestContext context, TestDedicatedServerContext server, TestDedicatedServerConnection connection) {
		server.runCommand("fill -3 -61 -3 3 -57 3 spacecraft:light_armor_block hollow");
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 -90 10");
		context.waitTicks(20);
		connection.waitForChunksRender();
		server.runCommand("spacecraft room fill 100 0 -59 0");
		context.waitTicks(5);
		Room room = server.computeOnServer(s -> PressureService.world(s.overworld()).roomAt(WORLD_CENTER));
		if (room == null || !room.isSealed() || room.level() < 0.999F) {
			throw new AssertionError("Pièce du monde : " + room);
		}
		int teleports = teleports(server);
		double before = context.computeOnClient(minecraft -> minecraft.player.getX());
		server.runCommand("setblock " + WORLD_BREACH.getX() + " " + WORLD_BREACH.getY() + " " + WORLD_BREACH.getZ() + " minecraft:iron_bars");
		context.waitTicks(10);
		Shots.take(context, "pressure_dedie_01_souffle_monde");
		context.waitTicks(25);
		double after = context.computeOnClient(minecraft -> minecraft.player.getX());
		RoomStatus status = server.computeOnServer(s -> {
			Room now = PressureService.world(s.overworld()).roomAt(WORLD_CENTER);
			return now == null ? null : now.status();
		});
		assertConnected(context);
		int corrections = teleports(server) - teleports;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[PressureDedicatedTest] souffle dans le monde : x %.3f -> %.3f, pièce %s, %d téléportation(s)",
			before, after, status, corrections));
		if (status != RoomStatus.LEAKING || after - before < 0.2 || corrections != 0) {
			throw new AssertionError(String.format(Locale.ROOT, "Souffle dans le monde : pièce %s, déplacement %.3f, %d téléportation(s)",
				status, after - before, corrections));
		}
	}

	private static void shipRoom(ClientGameTestContext context, TestDedicatedServerContext server, TestDedicatedServerConnection connection) {
		ShipSettings.gravityEnabled = false;
		server.runCommand("fill 20 -61 -3 26 -57 3 spacecraft:light_armor_block hollow");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 20 -61 -3");
		context.waitTicks(5);
		server.runCommand("tp @a 23.5 " + FLOOR_Y + " 0.5 -90 10");
		context.waitTicks(20);
		connection.waitForChunksRender();
		boolean attached = server.computeOnServer(s -> ShipAttachable.isAttached(player(s)));
		if (!attached) {
			throw new AssertionError("Joueur non attaché au vaisseau");
		}
		server.runCommand("spacecraft room fill 100 23 -59 0");
		context.waitTicks(5);
		int teleports = teleports(server);
		int corrections = server.computeOnServer(s -> ServerShipAttachments.session(player(s)).corrections);
		double before = server.computeOnServer(s -> ShipAttachable.of(player(s)).feet.x);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(SHIP_BREACH)));
			ship.setBlockState(local, Blocks.IRON_BARS.defaultBlockState());
		});
		context.waitTicks(10);
		Shots.take(context, "pressure_dedie_02_souffle_vaisseau");
		context.waitTicks(25);
		assertConnected(context);
		String state = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			Room room = ship.rooms().roomAt(BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(SHIP_CENTER))));
			return String.valueOf(room);
		});
		ShipAttachment attachment = server.computeOnServer(s -> ShipAttachable.of(player(s)));
		double after = attachment == null ? Double.NaN : server.computeOnServer(s -> ShipAttachable.of(player(s)).feet.x);
		int teleported = teleports(server) - teleports;
		int corrected = server.computeOnServer(s -> ServerShipAttachments.session(player(s)).corrections) - corrections;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT,
			"[PressureDedicatedTest] souffle à bord : x local %.3f -> %.3f, pièce %s, %d téléportation(s), %d correction(s)",
			before, after, state, teleported, corrected));
		if (attachment == null || !state.contains("LEAKING") || after - before < 0.2 || teleported != 0 || corrected >= 3) {
			throw new AssertionError(String.format(Locale.ROOT, "Souffle à bord : attaché %s, pièce %s, déplacement %.3f, %d téléportation(s), %d correction(s)",
				attachment != null, state, after - before, teleported, corrected));
		}
		server.runCommand("spacecraft ship delete nearest");
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static int teleports(TestDedicatedServerContext server) {
		return server.computeOnServer(s -> ServerShipAttachments.session(player(s)).teleports);
	}

	private static void assertConnected(ClientGameTestContext context) {
		boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null && minecraft.level != null);
		if (!connected) {
			throw new AssertionError("Le client a été déconnecté du serveur dédié");
		}
	}
}
