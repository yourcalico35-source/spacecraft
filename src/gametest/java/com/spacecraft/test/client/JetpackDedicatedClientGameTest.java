package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitService;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Jetpack sur un vrai serveur dédié ({@code createServer().connect()} : connexion réseau, anticheat vanilla complet, pas
 * de « propriétaire solo ») : 400 ticks de vol stationnaire à une dizaine de blocs du sol, 200 ticks de vol horizontal,
 * 200 ticks en apesanteur dans l'espace, panne d'hydrogène (retombée, vanilla reprend la main), puis le jetpack à bord
 * d'un vaisseau en vol ({@link JetpackShipScenario}).
 *
 * <p>Critères : le joueur reste connecté (ni « flying », ni « moved too quickly ») et le serveur ne le téléporte jamais
 * (« moved wrongly » le renverrait en arrière par une téléportation, que le mixin C3c compte).
 */
public class JetpackDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				server.runCommand("time set noon");
				server.runCommand("weather clear");
				server.runCommand("gamerule advance_time false");
				server.runCommand("gamemode survival @a");
				server.runCommand("effect give @a minecraft:resistance infinite 4 true");
				server.runCommand("tp @a 0.5 -60 0.5 0 10");
				context.waitTicks(20);
				connection.waitForChunksRender();
				int teleports = teleports(server);

				JetpackClientGameTest.toggleJetpack(context, server, true);
				context.getInput().holdKey(options -> options.keyJump);
				context.waitTicks(14);
				context.getInput().releaseKey(options -> options.keyJump);
				context.waitTicks(20);
				double start = JetpackClientGameTest.y(context);
				for (int tick = 0; tick < 400; tick++) {
					context.waitTick();
				}
				double drift = JetpackClientGameTest.y(context) - start;
				Shots.take(context, "jetpack_dedie_01_stationnaire");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[JetpackTest] serveur dédié : 400 ticks de vol stationnaire à %.1f blocs du sol, dérive %.4f",
					start + 60.0, drift));
				assertState(context, server, teleports, "vol stationnaire");

				context.getInput().holdKey(options -> options.keyUp);
				context.waitTicks(200);
				context.getInput().releaseKey(options -> options.keyUp);
				context.waitTicks(20);
				Shots.take(context, "jetpack_dedie_02_vol_horizontal");
				assertState(context, server, teleports, "vol horizontal");

				server.runCommand("spacecraft space @a");
				context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
				context.waitTicks(10);
				teleports = teleports(server);
				server.runCommand("execute in spacecraft:space run tp @a 0.5 75 0.5 -90 0");
				context.waitTicks(10);
				teleports = teleports(server);
				context.getInput().holdKey(options -> options.keyUp);
				context.waitTicks(10);
				context.getInput().releaseKey(options -> options.keyUp);
				context.waitTicks(200);
				Shots.take(context, "jetpack_dedie_03_apesanteur");
				assertState(context, server, teleports, "apesanteur");

				server.runCommand("spacecraft space return @a");
				context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE, 600);
				context.waitTicks(20);
				server.runCommand("tp @a 0.5 -45 0.5");
				context.waitTicks(10);
				teleports = teleports(server);
				// Panne sèche en l'air : le joueur retombe, l'anticheat vanilla reprend la main, sans expulsion.
				server.runCommand("spacecraft suit @a set hydrogen 0");
				context.waitFor(minecraft -> minecraft.player.onGround(), 200);
				context.waitTicks(100);
				assertState(context, server, teleports, "panne d'hydrogène");

				server.runCommand("spacecraft suit @a fill");
				context.waitTicks(5);
				teleports = teleports(server);
				int corrections = server.computeOnServer(s -> ServerShipAttachments.session(player(s)).corrections);
				JetpackShipScenario.run(context, server, () -> connection.waitForChunksRender(), "jetpack_dedie");
				context.waitTicks(20);
				assertConnected(context);
				DriftWitness.assertHonest(server, "jetpack");
				// Une seule téléportation attendue : celle du scénario (devant le hangar).
				int shipTeleports = teleports(server) - teleports;
				int shipCorrections = server.computeOnServer(s -> ServerShipAttachments.session(player(s)).corrections) - corrections;
				SpaceCraft.LOGGER.info("[JetpackTest] serveur dédié, vaisseau en vol : {} téléportation(s) serveur (dont celle du scénario), {} correction(s)",
					shipTeleports, shipCorrections);
				if (shipTeleports > 1 || shipCorrections >= 3) {
					throw new AssertionError("Jetpack à bord : " + shipTeleports + " téléportation(s), " + shipCorrections + " correction(s)");
				}
			}
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static int teleports(TestDedicatedServerContext server) {
		return server.computeOnServer(s -> ServerShipAttachments.session(player(s)).teleports);
	}

	private static void assertState(ClientGameTestContext context, TestDedicatedServerContext server, int teleportsBefore, String phase) {
		assertConnected(context);
		int teleports = teleports(server) - teleportsBefore;
		String suit = server.computeOnServer(s -> {
			var runtime = SuitService.runtime(player(s));
			return String.format(Locale.ROOT, "H2 %.2f L, énergie %.4f, remises à zéro anticheat %d", runtime.hydrogen(), runtime.energy(),
				runtime.flyingResets);
		});
		SpaceCraft.LOGGER.info("[JetpackTest] serveur dédié, {} : connecté, {} téléportation(s) serveur ; {}", phase, teleports, suit);
		if (teleports != 0) {
			throw new AssertionError(phase + " : " + teleports + " téléportation(s) serveur (anticheat « moved wrongly » ou « too quickly »)");
		}
	}

	private static void assertConnected(ClientGameTestContext context) {
		boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null && minecraft.level != null);
		if (!connected) {
			throw new AssertionError("Le client a été déconnecté du serveur dédié");
		}
	}
}
