package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;

/**
 * Prédiction d'un véhicule à roues sur un vrai serveur dédié (WHEELS_DESIGN, lot R3, A12, variante) : paquets réels (braquage de la
 * pose quantifié, roues et modèle de vol encodés), réseau local plus 4 ticks simulés dans chaque sens ; même scénario que le solo
 * ({@link WheelPredictionScenario}), puis le client doit être resté connecté (aucune expulsion).
 */
public class WheelPredictionDedicatedClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestDedicatedServerContext server = context.worldBuilder().createServer();
				TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			WheelPredictionScenario.setUp(context, server, () -> connection.waitForChunksRender());
			WheelPredictionScenario.response(context, "wheels_pred_dedie_");
			WheelPredictionScenario.drive(context, server, "wheels_pred_dedie_");
			WheelPredictionScenario.handbrake(context, "wheels_pred_dedie_");
			context.waitTicks(20);
			boolean connected = context.computeOnClient(minecraft -> minecraft.getConnection() != null && minecraft.player != null
				&& minecraft.level != null);
			if (!connected) {
				throw new AssertionError("Le client a été déconnecté du serveur dédié");
			}
		} finally {
			WheelPredictionScenario.restore(context);
		}
	}
}
