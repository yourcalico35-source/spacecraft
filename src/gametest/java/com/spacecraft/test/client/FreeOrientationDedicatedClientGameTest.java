package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Orientation libre en jetpack (P6, point 7) sur un vrai serveur dédié (connexion réseau, anticheat vanilla complet) :
 * roulis, tête en bas, inventaire par I, poussée dans le repère du corps, autre joueur incliné vu par ce client,
 * orientation du joueur réel suivie par le serveur ; puis 400 ticks de vol libre en roulis (roulis alternés, poussées,
 * vraie souris). Critères : le joueur reste connecté et aucune téléportation serveur (« moved wrongly ») n'a lieu après la
 * mise en place. Enfin reconnexion (étape 7) : le roulis est perdu, le vol libre reprend depuis le regard sauvegardé.
 */
public class FreeOrientationDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			float[] look;
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				FreeOrientationScenario.setUp(context, server, () -> connection.waitForChunksRender());
				int teleportsAfterSetUp = FreeOrientationScenario.teleports(server);
				FreeOrientationScenario.rollKeys(context, server, "orientation_dedie");
				FreeOrientationScenario.thrustUpsideDown(context, server);
				FreeOrientationScenario.remotePlayer(context, server, "orientation_dedie");
				FreeOrientationScenario.longFlight(context, 400);
				context.waitTicks(20);
				FreeOrientationScenario.expect(FreeOrientationScenario.connected(context), "le client a été déconnecté du serveur dédié");
				int teleports = FreeOrientationScenario.teleports(server) - teleportsAfterSetUp;
				SpaceCraft.LOGGER.info("[FreeOrientationTest] serveur dédié : {} téléportation(s) serveur après la mise en place", teleports);
				FreeOrientationScenario.expect(teleports == 0, teleports + " téléportation(s) serveur (anticheat « moved wrongly ») pendant le vol libre");
				DriftWitness.assertHonest(server, "vol libre");
				Shots.take(context, "orientation_dedie_07_apres_vol");
				FreeOrientationScenario.rollTo(context, 90.0);
				look = context.computeOnClient(minecraft -> new float[] {minecraft.player.getYRot(), minecraft.player.getXRot()});
			}
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				FreeOrientationScenario.afterReconnection(context, server, look);
				Shots.take(context, "orientation_dedie_08_reconnexion");
			}
		}
	}
}
