package com.spacecraft.test.client;

import com.spacecraft.ship.ShipSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Réapparition à bord d'un vaisseau chargé sur un vrai serveur dédié (P5, étape 10) : les paquets de réapparition, de
 * téléportation et d'attache imposée passent par le réseau, dans cet ordre ; le client réapparaît attaché au point
 * d'arrivée de la salle médicale du vaisseau. Puis le vaisseau voyage (loin, en vol, dans le Nether) : le point le suit.
 */
public class SurvivalRespawnDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		boolean gravity = ShipSettings.gravityEnabled;
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			ShipSettings.gravityEnabled = false;
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				SurvivalRespawnClientGameTest.prepare(context, server);
				SurvivalRespawnClientGameTest.buildShip(context, server);
				SurvivalRespawnClientGameTest.shipRespawn(context, server, "respawn_dedie_01_vaisseau");
				SurvivalRespawnClientGameTest.voyageRespawns(context, server, "respawn_dedie");
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}
}
