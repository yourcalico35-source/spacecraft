package com.spacecraft.test.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Prédiction du vaisseau piloté en solo (P8_DESIGN §15, E4), latence simulée de 4 ticks dans chaque sens : réponse au tick
 * suivant l'appui (au moins 2N + 2 ticks sans prédiction), écart permanent en vol libre sous 0,05 bloc, atterrissage sans saut
 * visible de plus de 0,1 bloc ({@link ShipPredictionScenario}).
 */
public class ShipPredictionClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			ShipPredictionScenario.setUp(context, world.getServer(), () -> world.getConnection().waitForChunksRender());
			Shots.take(context, "pred_01_poste");
			ShipPredictionScenario.response(context, "pred_");
			ShipPredictionScenario.freeFlight(context, "pred_");
			ShipPredictionScenario.landing(context, world.getServer(), "pred_");
			ShipPredictionScenario.realTimingFlight(context, "pred_");
			ShipPredictionScenario.splitInFlight(context, world.getServer(), "pred_");
		} finally {
			ShipPredictionScenario.restore(context);
		}
	}
}
