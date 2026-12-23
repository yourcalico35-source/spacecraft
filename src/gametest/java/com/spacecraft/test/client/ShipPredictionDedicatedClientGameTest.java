package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Prédiction du vaisseau piloté sur un vrai serveur dédié (P8_DESIGN §15, E4, variante) : connexion réseau, paquets réels, la
 * latence du réseau local plus 4 ticks simulés dans chaque sens ; même scénario que le solo ({@link ShipPredictionScenario}),
 * puis le client doit être resté connecté (aucune expulsion).
 */
public class ShipPredictionDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestDedicatedServerContext server = context.worldBuilder().createServer();
				TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			ShipPredictionScenario.setUp(context, server, () -> connection.waitForChunksRender());
			Shots.take(context, "pred_dedie_01_poste");
			ShipPredictionScenario.response(context, "pred_dedie_");
			ShipPredictionScenario.freeFlight(context, "pred_dedie_");
			ShipPredictionScenario.landing(context, server, "pred_dedie_");
			ShipPredictionScenario.realTimingFlight(context, "pred_dedie_");
			ShipPredictionScenario.splitInFlight(context, server, "pred_dedie_");
			context.waitTicks(20);
			boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null
				&& minecraft.level != null);
			if (!connected) {
				throw new AssertionError("Le client a été déconnecté du serveur dédié");
			}
		} finally {
			ShipPredictionScenario.restore(context);
		}
	}
}
