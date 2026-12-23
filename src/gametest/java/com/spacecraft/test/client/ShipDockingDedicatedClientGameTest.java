package com.spacecraft.test.client;

import com.spacecraft.ship.ShipSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Amarrage sur un vrai serveur dédié (P8_DESIGN §15, B8, variante ; lot G) : connexion réseau, paquets réels (composition du
 * groupe, poses dérivées du repère côté client, touche P par le paquet d'entrée du pilote) ; même scénario que le solo
 * ({@link ShipDockingScenario}, captures {@code dock_dedie_*}), puis le client doit être resté connecté (aucune expulsion).
 */
public class ShipDockingDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer();
				TestDedicatedServerConnection connection = server.connect()) {
			server.runOnServer(s -> ShipSettings.gravityEnabled = false);
			ShipDockingScenario.run(context, server, () -> connection.waitForChunksRender(), "dock_dedie_");
			context.waitTicks(20);
			boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null
				&& minecraft.level != null);
			if (!connected) {
				throw new AssertionError("Le client a été déconnecté du serveur dédié");
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}
}
